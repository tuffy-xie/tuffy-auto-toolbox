package com.anapocket.auto
import android.content.Context
import android.util.AtomicFile
import java.io.File
import org.json.JSONObject

/** Per-JST-day export, bounded by actual fixed slots. An interrupted admission remains explicitly unknown. */
internal object FixedSweepTrace{
    @Synchronized fun put(c:Context,at:Long,rail:String,stage:String,reason:String="",run:String=""):Boolean=try{
        require(at>0&&rail in setOf("SLOT","TODAY","TOMORROW")&&stage in setOf("received","admitted","started","blocked","terminal","note"))
        val dir=File(c.getExternalFilesDir(null)?:c.filesDir,"evidence")
        check(dir.isDirectory||dir.mkdirs())
        val f=AtomicFile(File(dir,"fixed_sweep_"+FixedSweepPlan.date(at)+".json"))
        val j=try{f.openRead().use{require(it.channel.size()<=98304);JSONObject(it.readBytes().toString(Charsets.UTF_8))}}
            catch(e:java.io.FileNotFoundException){if(f.baseFile.exists())throw e else JSONObject()}
        val id=at.toString()+"_"+rail
        val row=j.optJSONObject(id)?:JSONObject();require(j.length()<128||j.has(id))
        if(stage=="note"){
            check(row.optString("run")==run&&UnifiedSweepFacts.id(run,"FX")&&reason.matches(Regex("[a-f0-9]{12}:[A-Z_]{1,48}:(true|false)")))
            val notes=row.optJSONArray("notes")?:org.json.JSONArray();if(notes.length()<12){notes.put(reason);row.put("notes",notes)}
        }
        if(stage=="received")row.put("deliveries",row.optInt("deliveries")+1)
        if(stage=="received"&&!row.has("received"))row.put("received",System.currentTimeMillis())
        if(stage!="received")row.put(stage,System.currentTimeMillis())
        row.put("scheduled",at).put("rail",rail).put("outcome",when{
            stage=="note"->row.optString("outcome","unknown_until_terminal")
            stage=="received"->if(row.has("outcome"))row.optString("outcome") else "received_no_admission_proof"
            stage=="admitted"||stage=="started"->"unknown_until_terminal"
            else->reason.take(220)})
        if(UnifiedSweepFacts.id(run,"FX"))row.put("run",run)
        j.put(id,row);val out=f.startWrite()
        try{out.write(j.toString().toByteArray(Charsets.UTF_8));f.finishWrite(out)}
        catch(e:Exception){f.failWrite(out);throw e}
        f.openRead().use{it.readBytes().contentEquals(j.toString().toByteArray(Charsets.UTF_8))}
    }catch(e:Exception){Logger.w("FIXED_SWEEP","trace_unverified "+e.javaClass.simpleName);false}
}
