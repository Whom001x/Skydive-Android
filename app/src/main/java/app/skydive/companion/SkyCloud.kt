package app.skydive.companion

import android.content.Context
import android.graphics.*
import android.view.*
import android.widget.*
import android.os.*
import org.json.JSONObject
import kotlin.math.*

internal class SkyCloud(context:Context):FrameLayout(context) {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    private val b=Path().apply {
        moveTo(39f,17f)
        cubicTo(41f,1f,60f,-4f,72f,7f)
        cubicTo(88f,1f,101f,15f,97f,31f)
        cubicTo(111f,41f,105f,60f,89f,65f)
        cubicTo(84f,81f,67f,86f,55f,75f)
        cubicTo(39f,80f,27f,68f,30f,52f)
        cubicTo(18f,40f,23f,22f,39f,17f);close()
    }
    private val arrow=Path().apply{
        moveTo(52.4f,35f);cubicTo(51f,30f,55f,27f,59f,29f)
        lineTo(74f,34f);cubicTo(80f,36f,79f,43f,73f,44f)
        quadTo(68f,45f,68f,50f);cubicTo(67f,57f,59f,57f,57f,52f);close()
    }
    private val stops=floatArrayOf(0f,.18f,.32f,.5f,.68f,.85f,1f)
    private fun fill(vararg colors:String)=LinearGradient(0f,1f,0f,81f,colors.map{Color.parseColor("#"+it)}.toIntArray(),stops,Shader.TileMode.CLAMP)
    private val blue=fill("C8DEF1","A9CBE1","98BBD4","88A7CB","7A96C2","93ADD3","B4C6DE")
    private val shine=RadialGradient(64f,41f,41f,intArrayOf(0x00FFFFFF,0x00FFFFFF,0x58FFFFFF),floatArrayOf(0f,.54f,1f),Shader.TileMode.CLAMP)
    private val face=LinearGradient(0f,0f,128f,0f,0xFF473743.toInt(),0xFF464549.toInt(),Shader.TileMode.CLAMP)
    val stop=View(context)
    var state="Skydive"
        set(value) {
            if(field==value)return
            field=value
            contentDescription="$value，点按展开输入，长按静音，拖动调整位置"
            stop.contentDescription=if(value=="Skydive") "隐藏悬浮窗" else "结束会话"
            invalidate()
        }
    init{
        setWillNotDraw(false)
        contentDescription="Skydive，点按展开输入，拖动调整位置"
        stop.contentDescription="隐藏悬浮窗"
        val size=(44*resources.displayMetrics.density).toInt()
        addView(stop,LayoutParams(size,size,Gravity.BOTTOM or Gravity.END))
        isFocusable=true
    }
    override fun onDraw(c:Canvas){
        super.onDraw(c)
        c.save()
        c.scale(width/128f,height/116f)
        p.style=Paint.Style.FILL;p.shader=face;p.alpha=255
        c.drawRoundRect(1f,73f,127f,113f,20f,20f,p)
        p.shader=null;p.style=Paint.Style.STROKE;p.strokeWidth=1.4f;p.color=0x66000000
        c.drawRoundRect(1f,73f,127f,113f,20f,20f,p)
        p.style=Paint.Style.FILL;p.color=Color.WHITE;p.textSize=if(state.length>9)14f else 17f
        p.typeface=Typeface.create("sans-serif",Typeface.NORMAL)
        p.textAlign=Paint.Align.CENTER
        c.drawText(state,49f,93f-(p.ascent()+p.descent())/2,p)
        p.color=0xffececee.toInt();c.drawCircle(107f,93f,12f,p)
        p.color=0xff202022.toInt()
        if(state=="Skydive"){
            p.strokeCap=Paint.Cap.ROUND;p.strokeWidth=2.2f
            c.drawLine(103f,89f,111f,97f,p);c.drawLine(111f,89f,103f,97f,p)
        } else c.drawRoundRect(102.6f,88.6f,111.4f,97.4f,2f,2f,p)
        p.color=Color.WHITE;p.shader=blue;c.drawPath(b,p)
        p.shader=shine;c.drawPath(b,p);p.shader=null
        p.style=Paint.Style.STROKE;p.strokeJoin=Paint.Join.ROUND
        for(i in 1..3){
            c.save();val z=1-i*.044f;c.scale(z,z,64f,41f)
            p.strokeWidth=2.6f*i;p.color=if(i==1) 0x44ffffff else 0x28ffffff
            c.drawPath(b,p);c.restore()
        }
        p.color=0x42000000;p.strokeWidth=1.3f;c.drawPath(b,p)
        p.style=Paint.Style.FILL;p.color=0xff314051.toInt()
        c.drawPath(arrow,p);c.restore()
    }
}

internal data class SkyReply(val text:String,val pos:Pair<Int,Int>?=null)

internal class ReplyDecoder {
    // A Windows text bubble can consist of multiple text1 commands, each with its own preview.
    // Keep the committed lines and replace the preview in place when its ready event arrives.
    private val pending = linkedMapOf<String,SkyReply>()
    private val lines = linkedMapOf<String,SkyReply>()
    private var lastTextAt = 0L

    private fun finishBlock() {
        pending.clear()
        lines.clear()
        lastTextAt = 0L
    }

    fun read(u:JSONObject):SkyReply? {
        val op=u.optString("op","ready")
        val id=u.optString("command_id")
        val cmd=u.optJSONObject("command")?:u.optJSONObject("preview")?:u.optJSONObject("delta")?:u
        val type=u.optJSONObject("command")?.optString("type")
            ?:u.optString("command_type",cmd.optString("type"))
        val tool=cmd.optString("tool")
        if(type=="computer.annotations.clear"||type=="annotations.clear"||
            (type=="computer.ink" && cmd.optString("gesture")=="clear")) {
            finishBlock()
            return SkyReply("")
        }
        if(type=="computer.stop" || type=="computer.hangup") {
            // Close the group, without removing the user's last visible answer.
            finishBlock()
            return null
        }
        if(type=="computer.text" || type=="computer.press" || tool=="bg")return null
        if(op=="cancel" || op=="cancelled") {
            pending.remove(id)
            return null
        }
        if(op !in listOf("begin","delta","end","ready"))return null
        val now=android.os.SystemClock.uptimeMillis()
        if(now-lastTextAt>5500L)finishBlock()
        val prev=pending[id]
        val preview=u.optJSONObject("preview")?:cmd.optJSONObject("preview")?:cmd
        val label=preview.optString("type")=="label_text"||preview.has("label_text")||preview.optString("kind")=="label_text"
        if(prev==null && !label && !(type=="computer.ink" &&
                (tool.startsWith("text")||tool=="label"||tool.isBlank()&&cmd.has("text"))))return null
        val point=cmd.optJSONArray("points")?.opt(0)
        val coords=when(point){
            is String -> point.split(",").mapNotNull{it.trim().toFloatOrNull()}
            is JSONObject -> listOf(point.optDouble("x").toFloat(),point.optDouble("y").toFloat())
            else -> emptyList()
        }
        val pos=if(coords.size==2&&coords.all{it.isFinite()}) ScreenFrameBus.toScreen(coords[0],coords[1]) else prev?.pos
        val t=sequenceOf(cmd.opt("text"),preview.opt("label_text"),preview.opt("text"),
            preview.opt("delta"),u.opt("delta"),u.opt("text_delta")).filterIsInstance<String>().firstOrNull().orEmpty()
        val before=prev?.text.orEmpty()
        val msg=when {
            t.isEmpty()->before
            op=="delta" && !t.startsWith(before)->before+t
            else->t
        }.take(4096)
        lastTextAt=now
        val line=SkyReply(msg,pos)
        if(op=="ready") {
            pending.remove(id)
            if(msg.isNotBlank()) {
                if(lines.size>=32)lines.remove(lines.keys.first())
                lines[id]=line
            }
        } else {
            if(pending.size>=32)pending.remove(pending.keys.first())
            pending[id]=line
        }
        if(msg.isBlank())return null
        val block=lines.values.toMutableList()
        if(op!="ready" && !lines.containsKey(id))block.add(line)
        val body=block.joinToString("\n"){it.text.trim('\r','\n')}.take(8192)
        return SkyReply(body,block.firstNotNullOfOrNull{it.pos})
    }
}
