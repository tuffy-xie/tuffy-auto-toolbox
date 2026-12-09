package com.anapocket.auto

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** 四种移动方式。jp 为 App 内日文原文，defaultKm 为默认最大接取公里数。 */
enum class Cat(val jp: String, val defaultKm: Int) {
    MOV_ANY("移動手段問わず", 40),
    WALK("徒歩", 5),
    BIKE("自転車", 5),
    CAR("車", 40),
    SHINKANSEN("新幹線", 0),
    FLIGHT("飛行機", 0);

    val longDistance:Boolean get() = this==SHINKANSEN || this==FLIGHT
    val title:String get() = when(this){MOV_ANY->"移动不限";WALK->"徒步";BIKE->"自行车";CAR->"汽车";SHINKANSEN->"新干线";FLIGHT->"飞机"}
    val maxKm:Int get() = if(longDistance)20000 else 200

    companion object {
        fun ofName(n: String?): Cat? = values().firstOrNull { it.name == n }
        fun ofJp(s: String?): Cat? = values().firstOrNull { it.jp == s }
    }
}

object Dates {
    fun of(offset: Int): String {
        val c = Calendar.getInstance()
        c.add(Calendar.DAY_OF_YEAR, offset)
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(c.time)
    }

    fun today(): String = of(0)
    fun tomorrow(): String = of(1)
}

/**
 * 全部用户设置。持久化在 DataStore（Preferences），
 * 不写死在 Kotlin 里：公里数、目标次数、日期选择都由 UI 配置。
 */
data class AppSettings(
    val enabled: Boolean = true,
    val hour: Int = 9,
    val minute: Int = 5,

    val adEnabled: Boolean = true,
    /** 兼容旧配置字段，但固定为 25，不再由 UI 修改。 */
    val adTarget: Int = DAILY_AD_LIMIT,
    val adNotify: Boolean = true,

    val dayToday: Boolean = true,
    val dayTomorrow: Boolean = false,

    val catEnabled: Map<String, Boolean> = valuesMap { !it.longDistance },
    val catKm: Map<String, Int> = valuesMap { it.defaultKm },

    val notifySummary: Boolean = true,

    /** 默认关闭：仅在节点不可读时，用「位置猜测 + 详情页强校验」作为兜底。 */
    val allowPositionalFallback: Boolean = false,

    /** 领取已完成挑战的报酬（看广告的选项），在其他任务之后执行。默认关闭。 */
    val rewardEnabled: Boolean = false,
    /** RewardRange 名称：按受取期限筛选。 */
    val rewardRange: String = RewardRange.TODAY.name,
    /** H14 R4e「接限定任务」：默认关闭；只在用户勾选后、常规任务结束后，于已开启的分类里加入无需广告的限定移动任务。 */
    val limitedEnabled: Boolean = false,
    /** H14 R5: AnaMode name. Default today only = exactly the behaviour before R5. */
    val anaMode: String = AnaMode.TODAY.name,
    /** H14 R5: start of the evening pass that reserves tomorrow's cards (user 12/05: 19:00). */
    val tomorrowHour: Int = TomorrowWindowPolicy.DEFAULT_HOUR,
    val tomorrowMinute: Int = TomorrowWindowPolicy.DEFAULT_MINUTE
) {
    val mode: AnaMode get() = AnaMode.of(anaMode)
    fun catOn(c: Cat): Boolean = catEnabled[c.name] ?: !c.longDistance
    fun kmOf(c: Cat): Int = (catKm[c.name] ?: c.defaultKm).let{if(c.longDistance && it==0)0 else it.coerceIn(1,c.maxKm)}

    fun toJson(): String {
        val o = JSONObject()
        o.put("enabled", enabled)
        o.put("hour", hour)
        o.put("minute", minute)
        o.put("adEnabled", adEnabled)
        o.put("adTarget", DAILY_AD_LIMIT)
        o.put("adNotify", adNotify)
        o.put("dayToday", dayToday)
        o.put("dayTomorrow", dayTomorrow)
        o.put("notifySummary", notifySummary)
        o.put("allowPositionalFallback", allowPositionalFallback)
        o.put("rewardEnabled", rewardEnabled)
        o.put("rewardRange", RewardRange.of(rewardRange).name)
        o.put("limitedEnabled", limitedEnabled)
        o.put("anaMode", AnaMode.of(anaMode).name)
        o.put("tomorrowHour", tomorrowHour.coerceIn(0, 23))
        o.put("tomorrowMinute", tomorrowMinute.coerceIn(0, 59))
        val ce = JSONObject()
        val ck = JSONObject()
        for (c in Cat.values()) {
            ce.put(c.name, catOn(c))
            ck.put(c.name, kmOf(c))
        }
        o.put("catEnabled", ce)
        o.put("catKm", ck)
        return o.toString()
    }

    companion object {
        private fun <T> valuesMap(v: (Cat) -> T): Map<String, T> {
            val m = LinkedHashMap<String, T>()
            for (c in Cat.values()) m[c.name] = v(c)
            return m
        }

        fun fromJson(s: String?): AppSettings {
            if (s.isNullOrBlank()) return AppSettings()
            return try {
                val o = JSONObject(s)
                val d = AppSettings()
                val ce = o.optJSONObject("catEnabled")
                val ck = o.optJSONObject("catKm")
                val en = LinkedHashMap<String, Boolean>()
                val km = LinkedHashMap<String, Int>()
                for (c in Cat.values()) {
                    en[c.name] = ce?.optBoolean(c.name, d.catOn(c)) ?: d.catOn(c)
                    km[c.name] = ck?.optInt(c.name, d.kmOf(c)) ?: d.kmOf(c)
                }
                AppSettings(
                    enabled = o.optBoolean("enabled", d.enabled),
                    hour = o.optInt("hour", d.hour),
                    minute = o.optInt("minute", d.minute),
                    adEnabled = o.optBoolean("adEnabled", d.adEnabled),
                    adTarget = DAILY_AD_LIMIT,
                    adNotify = o.optBoolean("adNotify", d.adNotify),
                    dayToday = o.optBoolean("dayToday", d.dayToday),
                    dayTomorrow = o.optBoolean("dayTomorrow", d.dayTomorrow),
                    catEnabled = en,
                    catKm = km,
                    notifySummary = o.optBoolean("notifySummary", d.notifySummary),
                    allowPositionalFallback = o.optBoolean("allowPositionalFallback", d.allowPositionalFallback),
                    rewardEnabled = o.optBoolean("rewardEnabled", d.rewardEnabled),
                    rewardRange = RewardRange.of(o.optString("rewardRange", d.rewardRange)).name,
                    limitedEnabled = o.optBoolean("limitedEnabled", false),
                    anaMode = AnaMode.of(o.optString("anaMode", d.anaMode)).name,
                    tomorrowHour = o.optInt("tomorrowHour", d.tomorrowHour).coerceIn(0, 23),
                    tomorrowMinute = o.optInt("tomorrowMinute", d.tomorrowMinute).coerceIn(0, 59)
                )
            } catch (t: Throwable) {
                AppSettings()
            }
        }
    }
}

private val Context.settingStore: DataStore<Preferences> by preferencesDataStore(name = "ana_settings_v9")

object Prefs {
    private val KEY = stringPreferencesKey("json")

    suspend fun load(ctx: Context): AppSettings {
        return loadFromStore(ctx.settingStore)
    }

    private val RETRY_EPOCH=stringPreferencesKey("regular_retry_selection_epoch")
    private val TM_EPOCH=stringPreferencesKey("tomorrow_alarm_configuration_epoch")
    private val FIXED_EPOCH=stringPreferencesKey("fixed_sweep_configuration_epoch_v1")
    internal val fixedRevision=java.util.concurrent.atomic.AtomicLong()
    internal val fixedWrites=java.util.concurrent.atomic.AtomicInteger()
    internal fun fixedLive(revision:Long)=fixedWrites.get()==0&&fixedRevision.get()==revision
    private val DAY_REVIEW_EPOCH=stringPreferencesKey("day_review_scope_epoch")
    internal suspend fun retrySettings(store:DataStore<Preferences>):RetrySettings=
        store.data.first().let{RetrySettings(AppSettings.fromJson(it[KEY]),it[RETRY_EPOCH]?:RetrySettings.INITIAL,it[TM_EPOCH]?:TomorrowSlot.INITIAL,it[DAY_REVIEW_EPOCH]?:DayReviewFacts.INITIAL)}
    internal fun retrySettingsBlocking(ctx:Context)=runBlocking{retrySettings(ctx.settingStore)}

    // Never let the historical permissive JSON decoder synthesize a disabled reservation from unreadable data.
    // Even if the surrounding DataStore is healthy, a corrupt scheduling key must not cancel a valid OS alarm.
    internal fun strictTomorrowSelection(raw:String?,regular:String?,tm:String?,dayReview:String?=null):RetrySettings? {
        if(raw==null)return null // no authoritative reservation configuration; do not cancel an existing OS slot
        val o=try{JSONObject(raw)}catch(e:org.json.JSONException){return null}
        val enabled=o.opt("enabled") as? Boolean?:return null
        val mode=(o.opt("anaMode") as? String)?.let{v->AnaMode.entries.firstOrNull{it.name==v}}?:return null
        fun integer(k:String,range:IntRange):Int?{
            val v=o.opt(k);if(v !is Int&&v !is Long)return null
            val n=(v as Number).toLong();return n.takeIf{it in range.first.toLong()..range.last.toLong()}?.toInt()
        }
        val h=integer("tomorrowHour",0..23)?:return null;val m=integer("tomorrowMinute",0..59)?:return null
        val s=AppSettings.fromJson(raw)
        if(s.enabled!=enabled||s.mode!=mode||s.tomorrowHour!=h||s.tomorrowMinute!=m)return null
        return RetrySettings(s,regular?:RetrySettings.INITIAL,tm?:TomorrowSlot.INITIAL,dayReview?:DayReviewFacts.INITIAL)
    }
    internal fun fixedSweepSelection(c:Context):RetrySettings?=runBlocking{ kotlinx.coroutines.withTimeoutOrNull(750L){
        c.settingStore.data.first().let{v->val raw=v[KEY]?:return@let null
            val selected=strictTomorrowSelection(raw,v[RETRY_EPOCH],v[TM_EPOCH],v[DAY_REVIEW_EPOCH])?:return@let null
            val o=JSONObject(raw);val h=o.opt("hour");val m=o.opt("minute");val a=o.opt("adEnabled")
            if(h !is Int||h !in 0..23||m !is Int||m !in 0..59||a !is Boolean||
                Cat.entries.any{o.optJSONObject("catEnabled")?.opt(it.name) !is Boolean ||o.optJSONObject("catKm")?.opt(it.name) !is Int})null else selected.copy(fixedEpoch=v[FIXED_EPOCH]?:"fixed-initial")
        }} }
    internal fun tomorrowSelectionForAlarm(ctx:Context,remainingMs:Long)=runBlocking{
        kotlinx.coroutines.withTimeoutOrNull(remainingMs.coerceIn(0L,1500L)){ctx.settingStore.data.first().let{strictTomorrowSelection(it[KEY],it[RETRY_EPOCH],it[TM_EPOCH],it[DAY_REVIEW_EPOCH])}}
    }
    // Bound the new authoritative read on an already-delivered BroadcastReceiver; unrelated OS I/O remains unchanged.
    internal suspend fun timedSelection(store:DataStore<Preferences>,limitMs:Long)=
        kotlinx.coroutines.withTimeoutOrNull(limitMs){retrySettings(store)}
    internal fun retrySelectionForAlarm(ctx:Context)=runBlocking{timedSelection(ctx.settingStore,1500L)}

    internal suspend fun saveInStore(store:DataStore<Preferences>,s:AppSettings,expected:Boolean,
                                     fence:RetrySelectionFence=RegularRetrySelection.fence,
                                     expectedSchedule:ScheduleSelectionWrites.Key?=null) {
        val selected=RegularRetrySelection.selected(s)
        suspend fun persist(){
            TravelSelection.mutex.lock()
            fixedWrites.incrementAndGet()
            try{store.edit { values->
                val saved=AppSettings.fromJson(values[KEY])
                if(expectedSchedule!=null)check(ScheduleSelectionWrites.key(saved)==expectedSchedule){"schedule_changed_reload"}
                val previous=RegularRetrySelection.selected(saved)
                if(DayReviewFacts.scope(saved)!=DayReviewFacts.scope(s)||saved.adEnabled!=s.adEnabled){
                    fixedRevision.incrementAndGet();values[FIXED_EPOCH]=java.util.UUID.randomUUID().toString()
                }
                check(previous==expected){"selection_changed_reload"}
                if(DayReviewFacts.scope(saved)!=DayReviewFacts.scope(s))values[DAY_REVIEW_EPOCH]=java.util.UUID.randomUUID().toString()
                if(TomorrowSlot.config(saved)!=TomorrowSlot.config(s))values[TM_EPOCH]=java.util.UUID.randomUUID().toString()
                if(previous!=selected)values[RETRY_EPOCH]=java.util.UUID.randomUUID().toString()
                values[KEY]=s.toJson() // same durable transaction as the invalidation, both directions
            }}finally{fixedRevision.incrementAndGet();fixedWrites.decrementAndGet();TravelSelection.mutex.unlock()}
        }
        // Register the existing regular-retry transition before *any* suspend/read; its historical admission priority is unchanged.
        // Writers always take regular -> tomorrow -> TravelSelection; no receiver waits on these writers.
        val tmChanges=expectedSchedule?.let{it.enabled!=s.enabled||it.mode!=s.mode||it.tmHour!=s.tomorrowHour||it.tmMinute!=s.tomorrowMinute}?:true
        suspend fun tomorrow(){if(tmChanges)TomorrowSlot.configFence.change{persist()} else persist()}
        if(expected!=selected)fence.change{tomorrow()} else tomorrow()
    }
    suspend fun save(ctx:Context,s:AppSettings)=save(ctx,s,null,null)
    internal suspend fun save(ctx: Context, s: AppSettings, expected:Boolean?, expectedSchedule:ScheduleSelectionWrites.Key?=null) {
        val observed=expected?:RegularRetrySelection.selected(load(ctx))
        saveInStore(ctx.settingStore,s,observed,expectedSchedule=expectedSchedule)
        FixedSweepScheduler.refresh(ctx)
        Evidence.write(ctx,"settings_snapshot.json",s.toJson())
    }

    internal suspend fun loadFromStore(store:DataStore<Preferences>)=AppSettings.fromJson(store.data.first()[KEY])
    suspend fun setCategory(ctx:Context,cat:Cat,on:Boolean):AppSettings {
        val result=setCategoryInStore(ctx.settingStore,cat,on)
        FixedSweepScheduler.refresh(ctx)
        Evidence.write(ctx,"settings_snapshot.json",result.toJson())
        Logger.i("SELECTION","cat=$cat selected=$on km="+result.kmOf(cat))
        return result
    }
    suspend fun toggleCategory(ctx:Context,cat:Cat):AppSettings {
        val result=toggleCategoryInStore(ctx.settingStore,cat)
        FixedSweepScheduler.refresh(ctx)
        Evidence.write(ctx,"settings_snapshot.json",result.toJson())
        Logger.i("SELECTION","cat=$cat selected="+result.catOn(cat)+" km="+result.kmOf(cat))
        return result
    }
    internal suspend fun toggleCategoryInStore(store:DataStore<Preferences>,cat:Cat)=updateCategoryInStore(store,cat,null)
    internal suspend fun setCategoryInStore(store:DataStore<Preferences>,cat:Cat,on:Boolean)=updateCategoryInStore(store,cat,on)
    private suspend fun updateCategoryInStore(store:DataStore<Preferences>,cat:Cat,on:Boolean?):AppSettings {
        var result=AppSettings()
        TravelSelection.mutex.lock();fixedWrites.incrementAndGet();try{store.edit { p->val old=AppSettings.fromJson(p[KEY]);result=old.copy(catEnabled=old.catEnabled+(cat.name to (on?:!old.catOn(cat))))
            if(old.catOn(cat)!=result.catOn(cat)){fixedRevision.incrementAndGet();p[FIXED_EPOCH]=java.util.UUID.randomUUID().toString();p[DAY_REVIEW_EPOCH]=java.util.UUID.randomUUID().toString()};p[KEY]=result.toJson() }}finally{fixedRevision.incrementAndGet();fixedWrites.decrementAndGet();TravelSelection.mutex.unlock()}
        return result
    }
    /** 供无障碍服务/闹钟接收器等非协程上下文使用。 */
    fun loadBlocking(ctx: Context): AppSettings = runBlocking { load(ctx) }

    fun saveBlocking(ctx:Context,s:AppSettings)=runBlocking{save(ctx,s)}
    internal fun saveBlocking(ctx: Context, s: AppSettings, expected:Boolean?, expectedSchedule:ScheduleSelectionWrites.Key?=null) =
        runBlocking { save(ctx,s,expected,expectedSchedule) }
}
