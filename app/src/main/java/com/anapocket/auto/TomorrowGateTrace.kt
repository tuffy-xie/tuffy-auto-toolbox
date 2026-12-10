package com.anapocket.auto

/** Per-delivery telemetry only; never claims an alarm, reevaluates a rule or launches a task. */
internal class TomorrowGateTrace(private val emit:(String)->Unit) {
    var detail="gate=not_entered"; private set
    fun evaluate(rule:()->TomorrowGateResult):TomorrowGateResult {
        detail="gate=evaluating"
        val result=rule()
        when(result){
            is TomorrowGateResult.Skip->{detail="gate=skip/"+result.reason;emit("gate skip "+result.reason)}
            is TomorrowGateResult.Defer->{detail="gate=defer/"+result.reason;emit("gate defer "+result.reason+" next=fixed_schedule")}
            TomorrowGateResult.Start->detail="gate=eligible"
        }
        return result
    }
    fun admitted(ok:Boolean){detail="gate=start/admitted="+ok}
}
