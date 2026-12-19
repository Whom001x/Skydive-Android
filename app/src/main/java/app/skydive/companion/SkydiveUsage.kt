package app.skydive.companion

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Only called for a response to /wham/usage?source=skydive. */
internal object SkydiveUsage {
    fun describe(payload:JSONObject):String {
        val extra=payload.optJSONArray("additional_rate_limits")
        val explicit=(0 until (extra?.length() ?: 0)).mapNotNull { extra?.optJSONObject(it) }
            .firstOrNull {
                it.optString("limit_name").equals("skydive",true) ||
                    it.optString("metered_feature").equals("skydive",true)
            }
        val named=payload.optJSONObject("skydive_rate_limit") ?: explicit
        val limits=if(named!=null) named.optJSONObject("rate_limit") ?: named else {
            val source=payload.opt("source") as? String
            if(!source.isNullOrBlank() && !source.equals("skydive",true)) return "未确认额度来源"
            payload.optJSONObject("rate_limit") ?: return "未返回额度"
        }
        val windows=listOf("primary_window","secondary_window").mapNotNull { key ->
            val w=limits.optJSONObject(key) ?: return@mapNotNull null
            val used=w.optDouble("used_percent")
            if(!used.isFinite()||used<0) return@mapNotNull null
            val sec=w.optLong("limit_window_seconds")
            val span=when {
                sec>0 && sec%86400L==0L -> "${sec/86400} 天"
                sec>0 && sec%3600L==0L -> "${sec/3600} 小时"
                sec>0 && sec%60L==0L -> "${sec/60} 分钟"
                else -> ""
            }
            val remaining=(100-used).coerceIn(0.0,100.0)
            val amount=when {
                remaining==0.0 -> "0%"
                remaining<1 -> "<1%"
                remaining%1.0==0.0 -> "${remaining.toInt()}%"
                else -> String.format(Locale.US,"%.1f%%",remaining)
            }
            val reset=w.optLong("reset_at",0)
            val whenReset=if(reset>0) {
                val millis=if(reset>100000000000L)reset else reset*1000L
                val time=SimpleDateFormat("MM/dd HH:mm",Locale.getDefault()).format(Date(millis))
                "\n$time 重置"
            } else ""
            "$span 剩余 $amount$whenReset".trim()
        }
        return if(windows.isNotEmpty()) windows.joinToString("\n")
        else if(limits.optBoolean("limit_reached")) "额度已用完" else "未返回额度"
    }
}
