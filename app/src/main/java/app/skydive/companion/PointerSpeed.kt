package app.skydive.companion

import android.content.Context

/** Local Android touch timings. Server-side reasoning and billing choices are independent. */
internal enum class PointerSpeed(val key:String,val title:String,val english:String,val help:String,
                                 val tapMs:Long,val edgeMs:Long) {
    DELIBERATE("deliberate","慢速","Deliberate","放慢点按与拖动，方便跟着看。",100,40),
    BALANCED("balanced","默认","Default","沿用原来的速度，兼顾速度与稳定性。",50,24),
    FAST("fast","最快","Fastest","缩短点按和滑动时间，长按保持不变。",20,16);

    fun dragMs(dp:Double):Long = when(this){
        DELIBERATE -> (dp / .75).toLong().coerceIn(68,720)
        BALANCED -> (dp / 1.4).toLong().coerceIn(32,420)
        FAST -> (dp / 3.5).toLong().coerceIn(24,155)
    }
    fun scrollMs(dp:Float):Int = when(this){
        DELIBERATE -> (dp*2.5f).toInt().coerceIn(240,420)
        BALANCED -> (dp*1.55f).toInt().coerceIn(125,220)
        FAST -> (dp*.78f).toInt().coerceIn(70,120)
    }
    companion object {
        private const val KEY="skydive.cursorSpeed"
        @Volatile var current=BALANCED
            private set
        fun load(context:Context){
            val key=context.getSharedPreferences("skydive_settings",Context.MODE_PRIVATE).getString(KEY,null)
            current=entries.firstOrNull{it.key==key}?:BALANCED
        }
        fun choose(context:Context,value:PointerSpeed) {
            current=value
            context.getSharedPreferences("skydive_settings",Context.MODE_PRIVATE).edit().putString(KEY,value.key).apply()
        }
    }
}
