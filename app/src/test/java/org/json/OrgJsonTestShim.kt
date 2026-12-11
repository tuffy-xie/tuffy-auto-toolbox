package org.json

/*
 * H14 R4 test-only stand-in for Android's org.json (the plain unit-test android.jar only has stubs that throw, and no
 * org.json artifact is in the offline cache). It exists so the JVM tests can run the production CheckinStore class
 * itself. It mirrors the Android behaviour the store relies on: put(null) removes, optString of a missing key is "",
 * optString of NULL is "null", numbers parse to Int/Long/Double and coerce in opt*, toString round-trips.
 * Test sources only; never packaged.
 */

open class JSONException(message:String?):Exception(message)

private object JsonText {
    fun quote(s:String):String {
        val b=StringBuilder("\"")
        for(c in s)when(c){
            '"'->b.append("\\\"");'\\'->b.append("\\\\");'/'->b.append("\\/")
            '\n'->b.append("\\n");'\r'->b.append("\\r");'\t'->b.append("\\t");'\b'->b.append("\\b");'\u000c'->b.append("\\f")
            else->if(c<' ')b.append(String.format("\\u%04x",c.code)) else b.append(c)
        }
        return b.append('"').toString()
    }
    fun value(v:Any?):String=when(v){
        null->"null"
        JSONObject.NULL->"null"
        is String->quote(v)
        is JSONObject->v.toString()
        is JSONArray->v.toString()
        is Double->if(v==Math.floor(v)&&!v.isInfinite()&&Math.abs(v)<1e15)v.toLong().toString() else v.toString()
        is Float->value(v.toDouble())
        is Number->v.toString()
        is Boolean->v.toString()
        else->quote(v.toString())
    }
    fun toStringOrNull(v:Any?):String?=when(v){null->null;is String->v;else->if(v===JSONObject.NULL)"null" else v.toString()}
    fun toBoolean(v:Any?):Boolean?=when(v){is Boolean->v;is String->when(v.lowercase()){"true"->true;"false"->false;else->null};else->null}
    fun toDouble(v:Any?):Double?=when(v){is Number->v.toDouble();is String->v.toDoubleOrNull();else->null}
    fun toInt(v:Any?):Int?=when(v){is Int->v;is Number->v.toInt();is String->v.toDoubleOrNull()?.toInt();else->null}
    fun toLong(v:Any?):Long?=when(v){is Long->v;is Number->v.toLong();is String->v.toDoubleOrNull()?.toLong();else->null}
    fun checkDouble(d:Double):Double{if(d.isNaN()||d.isInfinite())throw JSONException("Forbidden numeric value: $d");return d}
    // Android's Map constructor wraps container values recursively, unlike put(name, null).
    fun wrapEntry(value:Any?):Any? {
        if(value==null)return JSONObject.NULL
        if(value is JSONObject||value is JSONArray||value==JSONObject.NULL)return value
        return try {
            when {
                value is Collection<*>->JSONArray().also{array->value.forEach{array.put(wrapEntry(it))}}
                value.javaClass.isArray->JSONArray().also{array->
                    repeat(java.lang.reflect.Array.getLength(value)){array.put(wrapEntry(java.lang.reflect.Array.get(value,it)))}
                }
                value is Map<*,*>->JSONObject(value)
                value is String||value is Boolean||value is Byte||value is Short||value is Int||
                    value is Long||value is Double||value is Float||value is Char->value
                value.javaClass.`package`?.name?.startsWith("java.")==true->value.toString()
                else->null
            }
        }catch(_:Exception){null}
    }
}

private class JsonParser(private val s:String) {
    private var i=0
    fun parse():Any?{val v=next();skip();if(i!=s.length)throw JSONException("trailing characters at $i");return v}
    private fun skip(){while(i<s.length&&s[i].isWhitespace())i++}
    fun next():Any?{
        skip();if(i>=s.length)throw JSONException("end of input")
        return when(val c=s[i]){
            '{'->obj();'['->arr();'"'->str()
            else->if(c=='-'||c.isDigit())num() else lit()
        }
    }
    private fun obj():JSONObject{
        val o=JSONObject();i++;skip()
        if(s[i]=='}'){i++;return o}
        while(true){
            skip();val k=str();skip();if(s[i]!=':')throw JSONException("expected : at $i");i++
            o.put(k,next());skip()
            when(s[i]){','->{i++};'}'->{i++;return o};else->throw JSONException("expected , or } at $i")}
        }
    }
    private fun arr():JSONArray{
        val a=JSONArray();i++;skip()
        if(s[i]==']'){i++;return a}
        while(true){
            a.put(next());skip()
            when(s[i]){','->{i++};']'->{i++;return a};else->throw JSONException("expected , or ] at $i")}
        }
    }
    private fun str():String{
        if(s[i]!='"')throw JSONException("expected string at $i");i++
        val b=StringBuilder()
        while(true){
            val c=s[i++]
            when(c){
                '"'->return b.toString()
                '\\'->{val e=s[i++];when(e){
                    'n'->b.append('\n');'r'->b.append('\r');'t'->b.append('\t');'b'->b.append('\b');'f'->b.append('\u000c')
                    'u'->{b.append(s.substring(i,i+4).toInt(16).toChar());i+=4}
                    else->b.append(e)}}
                else->b.append(c)
            }
        }
    }
    private fun num():Any{
        val start=i;while(i<s.length&&(s[i].isDigit()||s[i] in "+-.eE"))i++
        val t=s.substring(start,i)
        if(t.none{it=='.'||it=='e'||it=='E'}){val l=t.toLong();return if(l in Int.MIN_VALUE..Int.MAX_VALUE)l.toInt() else l}
        return t.toDouble()
    }
    private fun lit():Any?{
        for((w,v) in listOf("true" to true,"false" to false,"null" to JSONObject.NULL))if(s.startsWith(w,i)){i+=w.length;return v}
        throw JSONException("unexpected token at $i")
    }
}

class JSONObject() {
    private val map=LinkedHashMap<String,Any?>()
    constructor(copyFrom:Map<*,*>):this(){
        copyFrom.forEach{(key,value)->
            val name=(key?:throw NullPointerException("key == null")) as String
            map[name]=JsonText.wrapEntry(value)
        }
    }
    constructor(json:String):this(){
        val v=JsonParser(json).parse() as? JSONObject?:throw JSONException("Value is not a JSONObject")
        map.putAll(v.map)
    }
    companion object {
        @JvmField val NULL:Any=object{
            override fun equals(other:Any?)=other==null||other===this
            override fun hashCode()=0
            override fun toString()="null"
        }
        @JvmStatic fun quote(data:String?):String=JsonText.quote(data?:"")
    }
    fun length()=map.size
    fun put(name:String,value:Boolean):JSONObject{map[name]=value;return this}
    fun put(name:String,value:Double):JSONObject{map[name]=JsonText.checkDouble(value);return this}
    fun put(name:String,value:Int):JSONObject{map[name]=value;return this}
    fun put(name:String,value:Long):JSONObject{map[name]=value;return this}
    fun put(name:String,value:Any?):JSONObject{
        if(value==null){map.remove(name);return this}
        if(value is Double)JsonText.checkDouble(value)
        map[name]=value;return this
    }
    fun putOpt(name:String?,value:Any?):JSONObject{if(name==null||value==null)return this;return put(name,value)}
    fun remove(name:String?):Any?=map.remove(name)
    fun isNull(name:String?):Boolean{val v=map[name];return v==null||v===NULL}
    fun has(name:String?)=map.containsKey(name)
    fun opt(name:String?):Any?=map[name]
    fun get(name:String):Any=map[name]?:throw JSONException("No value for $name")
    fun getBoolean(name:String)=JsonText.toBoolean(get(name))?:throw JSONException("not a boolean: $name")
    fun optBoolean(name:String?)=optBoolean(name,false)
    fun optBoolean(name:String?,fallback:Boolean)=JsonText.toBoolean(opt(name))?:fallback
    fun getDouble(name:String)=JsonText.toDouble(get(name))?:throw JSONException("not a double: $name")
    fun optDouble(name:String?)=optDouble(name,Double.NaN)
    fun optDouble(name:String?,fallback:Double)=JsonText.toDouble(opt(name))?:fallback
    fun getInt(name:String)=JsonText.toInt(get(name))?:throw JSONException("not an int: $name")
    fun optInt(name:String?)=optInt(name,0)
    fun optInt(name:String?,fallback:Int)=JsonText.toInt(opt(name))?:fallback
    fun getLong(name:String)=JsonText.toLong(get(name))?:throw JSONException("not a long: $name")
    fun optLong(name:String?)=optLong(name,0L)
    fun optLong(name:String?,fallback:Long)=JsonText.toLong(opt(name))?:fallback
    fun getString(name:String)=JsonText.toStringOrNull(get(name))!!
    fun optString(name:String?)=optString(name,"")
    fun optString(name:String?,fallback:String?)=JsonText.toStringOrNull(opt(name))?:fallback
    fun getJSONArray(name:String)=get(name) as? JSONArray?:throw JSONException("not a JSONArray: $name")
    fun optJSONArray(name:String?)=opt(name) as? JSONArray
    fun getJSONObject(name:String)=get(name) as? JSONObject?:throw JSONException("not a JSONObject: $name")
    fun optJSONObject(name:String?)=opt(name) as? JSONObject
    fun keys():MutableIterator<String> = map.keys.toMutableList().iterator()
    fun names():JSONArray?=if(map.isEmpty())null else JSONArray().also{a->map.keys.forEach{a.put(it)}}
    override fun toString()="{"+map.entries.joinToString(","){JsonText.quote(it.key)+":"+JsonText.value(it.value)}+"}"
    fun toString(@Suppress("UNUSED_PARAMETER") indentSpaces:Int)=toString()
}

class OrgJsonMapConstructorTest {
    @org.junit.Test fun androidMapConstructorPreservesNumbersNullAndNestedContainers(){
        val child=JSONObject().put("live",true)
        val mutable=linkedMapOf<String,Any?>("count" to 12,"wide" to 9_000_000_001L,"label" to "Today",
            "empty" to null,"array" to listOf(mapOf("seen" to true),null,intArrayOf(3,5)),"child" to child)
        val wrapped=JSONObject(mutable)
        mutable["count"]=0
        org.junit.Assert.assertEquals(12,wrapped.getInt("count"))
        org.junit.Assert.assertEquals(9_000_000_001L,wrapped.getLong("wide"))
        org.junit.Assert.assertEquals("Today",wrapped.getString("label"))
        org.junit.Assert.assertTrue(wrapped.has("empty"))
        org.junit.Assert.assertSame(JSONObject.NULL,wrapped.get("empty"))
        org.junit.Assert.assertSame(child,wrapped.getJSONObject("child"))
        val array=wrapped.getJSONArray("array")
        org.junit.Assert.assertTrue(array.getJSONObject(0).getBoolean("seen"))
        org.junit.Assert.assertTrue(array.isNull(1))
        org.junit.Assert.assertEquals(5,array.getJSONArray(2).getInt(1))
        org.junit.Assert.assertEquals(12,JSONObject(wrapped.toString()).getInt("count"))
    }
    @org.junit.Test fun androidMapConstructorRefusesNullAndNonStringKeys(){
        org.junit.Assert.assertTrue(runCatching{JSONObject(mapOf(null to 1))}.exceptionOrNull() is NullPointerException)
        org.junit.Assert.assertTrue(runCatching{JSONObject(mapOf(1 to "not a key"))}.exceptionOrNull() is ClassCastException)
    }
}

class JSONArray() {
    private val list=ArrayList<Any?>()
    constructor(json:String):this(){
        val v=JsonParser(json).parse() as? JSONArray?:throw JSONException("Value is not a JSONArray")
        list.addAll(v.list)
    }
    constructor(copyFrom:Collection<*>?):this(){copyFrom?.forEach{list.add(it)}}
    fun length()=list.size
    fun put(value:Boolean):JSONArray{list.add(value);return this}
    fun put(value:Double):JSONArray{list.add(JsonText.checkDouble(value));return this}
    fun put(value:Int):JSONArray{list.add(value);return this}
    fun put(value:Long):JSONArray{list.add(value);return this}
    fun put(value:Any?):JSONArray{list.add(value);return this}
    fun put(index:Int,value:Any?):JSONArray{while(list.size<=index)list.add(null);list[index]=value;return this}
    fun isNull(index:Int)=opt(index).let{it==null||it===JSONObject.NULL}
    fun opt(index:Int):Any?=list.getOrNull(index)
    fun get(index:Int):Any=opt(index)?:throw JSONException("Value at $index is null.")
    fun remove(index:Int):Any?=if(index in list.indices)list.removeAt(index) else null
    fun getJSONObject(index:Int)=get(index) as? JSONObject?:throw JSONException("not a JSONObject at $index")
    fun optJSONObject(index:Int)=opt(index) as? JSONObject
    fun getJSONArray(index:Int)=get(index) as? JSONArray?:throw JSONException("not a JSONArray at $index")
    fun optJSONArray(index:Int)=opt(index) as? JSONArray
    fun getString(index:Int)=JsonText.toStringOrNull(get(index))!!
    fun optString(index:Int)=optString(index,"")
    fun optString(index:Int,fallback:String?)=JsonText.toStringOrNull(opt(index))?:fallback
    fun getInt(index:Int)=JsonText.toInt(get(index))?:throw JSONException("not an int at $index")
    fun optInt(index:Int)=JsonText.toInt(opt(index))?:0
    fun getLong(index:Int)=JsonText.toLong(get(index))?:throw JSONException("not a long at $index")
    fun optLong(index:Int)=JsonText.toLong(opt(index))?:0L
    fun getBoolean(index:Int)=JsonText.toBoolean(get(index))?:throw JSONException("not a boolean at $index")
    fun optBoolean(index:Int)=JsonText.toBoolean(opt(index))?:false
    override fun toString()="["+list.joinToString(","){JsonText.value(it)}+"]"
    fun toString(@Suppress("UNUSED_PARAMETER") indentSpaces:Int)=toString()
}
