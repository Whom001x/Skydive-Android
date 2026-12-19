package app.skydive.companion

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.view.View
import kotlin.math.*

internal class Palette(val night: Boolean) {
    fun color(day: String, dark: String) = Color.parseColor(if (night) dark else day)
    val page = color("#F2F6FC","#0F1523")
    val sky = color("#C4E2FF","#172E5A")
    val panel = color("#FFFFFF","#1B2538")
    val field = color("#E8EFFA","#111B2E")
    val line = color("#DEE6F1","#2B374C")
    val ink = color("#122440","#F4F7FF")
    val sub = color("#526783","#AEC1DD")
    val link = color("#1857CE","#9AC4FF")
    val action = color("#215DEC","#3368E9")
    val good = color("#087557","#62DBB8")
    val warn = color("#AC4C0A","#FFB974")
    val danger = color("#BE364D","#FF9B9F")
}

internal class Glyph(private val name: String, tint: Int, private val pixels: Int) : Drawable() {
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    override fun getIntrinsicWidth() = pixels
    override fun getIntrinsicHeight() = pixels
    override fun setAlpha(alpha: Int) { brush.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { brush.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun draw(c: Canvas) {
        c.save()
        c.translate(bounds.left.toFloat(),bounds.top.toFloat())
        c.scale(bounds.width()/24f,bounds.height()/24f)
        val p = brush
        fun path(vararg a: Int) {
            val q = Path()
            q.moveTo(a[0].toFloat(),a[1].toFloat())
            for(i in 2 until a.size step 2) q.lineTo(a[i].toFloat(),a[i+1].toFloat())
            c.drawPath(q,p)
        }
        fun circle(x: Float, y: Float, r: Float) = c.drawCircle(x,y,r,p)
        p.style = Paint.Style.STROKE
        when(name) {
            "sun" -> {
                circle(12f,12f,4f)
                repeat(8) { path(12,2,12,4); c.rotate(45f,12f,12f) }
            }
            "moon" -> c.drawPath(Path().apply {
                moveTo(20.9f,14.3f); cubicTo(18f,24f,3f,23f,3f,11.5f)
                quadTo(3f,5f,10.2f,3f); cubicTo(7.5f,10f,14f,17f,20.9f,14.3f); close()
            },p)
            "tune" -> {
                path(3,7,6,7);circle(9f,7f,2.6f);path(12,7,21,7)
                path(3,17,12,17);circle(15f,17f,2.6f);path(18,17,21,17)
            }
            "float" -> {
                c.drawRoundRect(2.5f,4f,21.5f,19.5f,3f,3f,p)
                c.drawRoundRect(9f,11f,18f,16f,2.5f,2.5f,p)
            }
            "access" -> {
                circle(12f,4f,2f); path(4,8,12,9,20,8)
                path(12,9,12,14,8,21); path(12,14,16,21)
            }
            "history" -> {
                c.drawArc(3f,3f,21f,21f,205f,298f,false,p)
                path(3,4,3,9,8,9);path(12,7,12,12,16,14)
            }
            "next" -> path(9,6,15,12,9,18)
            "speed" -> {
                c.drawArc(2f,3f,22f,23f,150f,240f,false,p)
                path(4,18,20,18);path(12,14,17,8)
                circle(12f,14f,1.4f)
            }
            "back" -> {path(10,5,3,12,10,19);path(4,12,21,12)}
            "up" -> {path(5,11,12,4,19,11);path(12,5,12,20)}
            "go" -> {path(14,5,21,12,14,19);path(3,12,20,12)}
            "stop" -> {p.style=Paint.Style.FILL;c.drawRoundRect(7f,7f,17f,17f,2f,2f,p)}
            "close" -> {path(6,6,18,18);path(6,18,18,6)}
            "plane" -> {path(3,10,21,3,14,21,10,14,3,10);path(10,14,21,3)}
            "check" -> path(4,12,10,18,20,6)
            "wave" -> {path(4,10,4,14);path(9,4,9,20);path(14,7,14,17);path(19,9,19,15)}
        }
        c.restore()
    }
}

/** Paper aircraft and its flight path, drawn in a 372 by 164 viewport. */
internal class FlightArt(context: Context, private val colors: Palette): View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    var connected = false
        set(value) {
            if (field == value) return
            field = value
            animate().translationY(if(value) -5f*resources.displayMetrics.density else 0f)
                .setDuration(360).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            invalidate()
        }
    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val s = min(width/372f,height/164f)
        c.save()
        c.translate((width-372*s)/2f,(height-164*s)/2f)
        c.scale(s,s)
        fun paint(a: String,b: String) { p.shader=null; p.color=colors.color(a,b) }
        fun cloud(x: Float, y: Float, scale: Float, alpha: Int) {
            c.save(); c.translate(x,y);c.scale(scale,scale)
            paint("#FFFFFF","#7298D8");p.alpha=alpha
            c.drawPath(Path().apply {
                moveTo(0f,18f);cubicTo(0f,11f,6f,8f,13f,9f)
                cubicTo(18f,-4f,38f,-4f,42f,12f);quadTo(55f,10f,56f,21f)
                lineTo(3f,21f);quadTo(0f,21f,0f,18f);close()
            },p)
            c.restore()
        }
        val n = colors.night
        cloud(14f,47f,.76f,if(n) 32 else 163)
        cloud(264f,85f,1.28f,if(n) 33 else 167)
        cloud(304f,62f,.55f,if(n) 22 else 118)
        cloud(115f,117f,.72f,if(n) 20 else 118)
        paint("#4987D1","#9ABFFA")
        p.alpha=165;p.style=Paint.Style.STROKE;p.strokeWidth=1.65f;p.strokeCap=Paint.Cap.ROUND
        p.pathEffect=DashPathEffect(floatArrayOf(4.8f,5.3f),0f)
        c.drawPath(Path().apply {
            moveTo(-12f,123f);cubicTo(19f,130f,95f,105f,85f,83f)
            cubicTo(75f,65f,48f,110f,93f,115f);quadTo(121f,118f,167f,86f)
        },p)
        p.pathEffect=null;p.style=Paint.Style.FILL
        fun star(x:Float,y:Float,r:Float) {
            paint("#FFFFFF","#CFEBFF")
            c.drawPath(Path().apply {
                moveTo(x,y-r);quadTo(x+1,y-1,x+r*.75f,y);quadTo(x+1,y+1,x,y+r)
                quadTo(x-1,y+1,x-r*.75f,y);quadTo(x-1,y-1,x,y-r)
            },p)
        }
        star(113f,36f,6f);star(270f,60f,7f);star(239f,114f,4f)
        for((x,y) in listOf(66 to 18,150 to 17,227 to 11,302 to 25,203 to 139,59 to 138,336 to 121,105 to 70)) {
            c.drawCircle(x.toFloat(),y.toFloat(),1.3f,p)
        }
        c.save()
        c.rotate(if(connected) -5f else 0f,186f,80f)
        fun face(a:String,b:String,x:Float,y:Float,xx:Float,yy:Float,vararg v:Int) {
            p.shader=LinearGradient(x,y,xx,yy,Color.parseColor(a),Color.parseColor(b),Shader.TileMode.CLAMP)
            val q=Path()
            q.moveTo(v[0].toFloat(),v[1].toFloat())
            for(i in 2 until v.size step 2) q.lineTo(v[i].toFloat(),v[i+1].toFloat())
            q.close();c.drawPath(q,p)
        }
        face("#245ED5","#102F89",164f,79f,183f,115f, 159,79,251,20,173,119)
        face("#73AEFF","#2A63D6",175f,91f,181f,116f, 173,119,182,88,208,97)
        face("#FFFFFF","#89C7FF",154f,49f,185f,76f, 112,61,251,20,159,80)
        face("#A9DFFF","#2E78F6",198f,34f,215f,120f, 179,88,251,20,214,128)
        face("#E0FAFF","#539AFF",232f,36f,184f,88f, 179,88,251,20,181,90)
        c.restore();c.restore()
    }
}
