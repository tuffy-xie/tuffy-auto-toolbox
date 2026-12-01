package com.anapocket.auto

import android.content.SharedPreferences
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * H14 R4 test-only SharedPreferences: every commit is written to one file (temp file + atomic move) and a new instance
 * reads that file back, so "a new instance" stands for a restarted process. [failCommits] makes the next commits return
 * false with nothing written, like a failed disk write. No device, no Android runtime.
 */
/** Thrown by a test hook to stand for the process being killed: an Error, so production `catch(Exception)` cannot hold it. */
class ProcessDeath(at:String):Error(at)

class FileSharedPreferences(private val file:File):SharedPreferences {
    private val values=LinkedHashMap<String,Any>()
    var failCommits=0
    var commits=0
    /** Commit attempts so far; [onCommit] sees (attempt, applied) right before (false) and right after (true) a write. */
    var attempts=0
    var onCommit:((Int,Boolean)->Unit)?=null
    init{if(file.exists())file.readLines().filter{it.isNotBlank()}.forEach{line->
        val(type,k,v)=line.split('\t').let{Triple(it[0],dec(it[1]),dec(it.getOrElse(2){""}))}
        values[k]=when(type){"s"->v;"b"->v.toBoolean();"i"->v.toInt();"l"->v.toLong();"f"->v.toFloat();
            "set"->v.split('\u0001').filter{it.isNotEmpty()}.toSet();else->error("bad type $type")}
    }}
    private fun enc(s:String)=URLEncoder.encode(s,"UTF-8")
    private fun dec(s:String)=URLDecoder.decode(s,"UTF-8")
    private fun persist(){
        val text=values.entries.joinToString("\n"){(k,v)->val type=when(v){is String->"s";is Boolean->"b";is Int->"i";is Long->"l";is Float->"f";is Set<*>->"set";else->error("type")}
            val raw=if(v is Set<*>)v.joinToString("\u0001") else v.toString();type+"\t"+enc(k)+"\t"+enc(raw)}
        file.parentFile?.mkdirs()
        val tmp=File(file.path+".tmp");tmp.writeText(text)
        Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE)
    }
    @Synchronized override fun getAll():MutableMap<String,*> = LinkedHashMap(values)
    @Synchronized override fun getString(key:String?,defValue:String?)=values[key] as? String?:defValue
    @Suppress("UNCHECKED_CAST")
    @Synchronized override fun getStringSet(key:String?,defValues:MutableSet<String>?)=(values[key] as? Set<String>)?.toMutableSet()?:defValues
    @Synchronized override fun getInt(key:String?,defValue:Int)=values[key] as? Int?:defValue
    @Synchronized override fun getLong(key:String?,defValue:Long)=values[key] as? Long?:defValue
    @Synchronized override fun getFloat(key:String?,defValue:Float)=values[key] as? Float?:defValue
    @Synchronized override fun getBoolean(key:String?,defValue:Boolean)=values[key] as? Boolean?:defValue
    @Synchronized override fun contains(key:String?)=values.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(listener:SharedPreferences.OnSharedPreferenceChangeListener?){}
    override fun unregisterOnSharedPreferenceChangeListener(listener:SharedPreferences.OnSharedPreferenceChangeListener?){}
    override fun edit():SharedPreferences.Editor=object:SharedPreferences.Editor{
        private val puts=LinkedHashMap<String,Any?>();private var clear=false
        override fun putString(key:String,value:String?)=apply{puts[key]=value}
        override fun putStringSet(key:String,values:MutableSet<String>?)=apply{puts[key]=values?.toSet()}
        override fun putInt(key:String,value:Int)=apply{puts[key]=value}
        override fun putLong(key:String,value:Long)=apply{puts[key]=value}
        override fun putFloat(key:String,value:Float)=apply{puts[key]=value}
        override fun putBoolean(key:String,value:Boolean)=apply{puts[key]=value}
        override fun remove(key:String)=apply{puts[key]=null}
        override fun clear()=apply{clear=true}
        override fun commit():Boolean=synchronized(this@FileSharedPreferences){
            val attempt=++attempts
            onCommit?.invoke(attempt,false)
            if(failCommits>0){failCommits--;return@synchronized false}
            val before=LinkedHashMap(values)
            if(clear)values.clear()
            for((k,v) in puts)if(v==null)values.remove(k) else values[k]=v
            try{persist()}catch(e:Exception){values.clear();values.putAll(before);return@synchronized false}
            commits++
            onCommit?.invoke(attempt,true)
            true
        }
        override fun apply(){commit()}
    }
}

/** A JVM CheckinStore over a file, plus a fresh instance over the same file (a restarted process). */
class StoreFixture(val root:File,val app:CheckinApp=CheckinApp.TIKTOK) {
    val prefsFile=File(root,"checkin_v1_"+app.name+".prefs")
    var prefs=FileSharedPreferences(prefsFile)
    var store=CheckinStore(prefs,{root},app)
    fun restart():CheckinStore{prefs=FileSharedPreferences(prefsFile);store=CheckinStore(prefs,{root},app);return store}
    fun runLog(run:String)=File(root,"checkins/"+app.name+"/"+run.replace(Regex("[^a-zA-Z0-9_-]"),"_")+"/events.log").let{if(it.exists())it.readText() else ""}
}
