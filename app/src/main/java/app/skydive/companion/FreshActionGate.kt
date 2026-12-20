package app.skydive.companion

/** Called only on the serial action executor. All local times are monotonic milliseconds. */
internal class FreshActionGate {
    private var previousClick=-1L
    private var previousTarget=Long.MIN_VALUE
    private var previousStamp=0L
    private var stoppedAt=-1L
    private var needsMove=false
    fun invalidatePosition(){needsMove=true}

    fun checkFrameProgress(type:String,target:Long,age:Long?,received:Long,lastFrame:Long):String? {
        if(type!="computer.click" || age!=null || previousClick<0 || target!=previousTarget)return null
        if(received-previousClick<=200)return null
        if(lastFrame<=previousClick)return "无时间戳且上次点击后未送新画面"
        return null
    }

    fun reject(type:String,target:Long,stamp:Long,age:Long?,received:Long,now:Long,
               focusMs:Long=0L, freshMs:Long=0L):String? {
        // Releases, stops and text replies must still be delivered.
        if(type !in inputs)return null
        // Do not replay inputs derived from the old window. Release and stop always pass.
        if (focusMs > 0L && (freshMs <= focusMs || received < focusMs ||
            (age != null && received - age < focusMs))) return "焦点已切换，请按新画面重新定位"
        if(needsMove && (type=="computer.click" || type=="computer.scroll" || type=="computer.drag"))
            return "上次定位失效，请重新定位"
        val wait=(now-received).coerceAtLeast(0)
        if(wait>1800)return "本地指令等待超时"
        if(age==null)return null
        if(age+wait>3000)return "指令引用的画面超过3秒"
        val captured=received-age
        if(stoppedAt>=0 && received>stoppedAt && captured<stoppedAt-100)
            return "引用了上一轮结束前的画面"
        if(type=="computer.click" && previousClick>=0 && target==previousTarget) {
            // A very close pair based on the same frame may be an intentional double click.
            val pair=stamp==previousStamp && received-previousClick<=200
            if(!pair && captured<previousClick-90) return "同位置重复点击依据的是上一次点击前的画面"
        }
        return null
    }
    fun done(type:String,target:Long,stamp:Long,now:Long) {
        when(type){
            "computer.move" -> needsMove=false
            "computer.click" -> {previousClick=now;previousTarget=target;previousStamp=stamp}
            "computer.stop","computer.hangup" -> stoppedAt=now
        }
    }
    private companion object {
        val inputs=setOf("computer.click","computer.drag","computer.scroll","computer.press",
            "computer.text","computer.hold","computer.move")
    }
}
