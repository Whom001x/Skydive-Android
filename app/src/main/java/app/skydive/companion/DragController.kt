package app.skydive.companion

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.hypot

/** Pointer operations are serialized by the command executor. Android callbacks run on main. */
internal class DragController(private val service: AccessibilityService) {
    private val main = Handler(Looper.getMainLooper())
    private data class Touch(val stroke: GestureDescription.StrokeDescription, val x: Int, val y: Int)
    private var touch: Touch? = null
    private var inFlight = false
    private var endWhenDone = false
    private var interrupted = false
    @Volatile private var generation = 0L

    private val expire = Runnable {
        if (touch != null) {
            abort()
        }
    }

    fun abort() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            val cleared=CountDownLatch(1)
            main.post { try { abort() } finally { cleared.countDown() } }
            cleared.await(1500,TimeUnit.MILLISECONDS)
            return
        }
        generation++
        main.removeCallbacks(expire)
        if (inFlight) {
            endWhenDone = true
        } else if (touch != null) {
            interrupted = true
            finishQuietly()
        }
    }

    private fun finishQuietly() {
        val last = touch ?: return
        touch = null
        val path = Path().apply { moveTo(last.x.toFloat(),last.y.toFloat()) }
        runCatching {
            val up = last.stroke.continueStroke(path,0,20,false)
            service.dispatchGesture(GestureDescription.Builder().addStroke(up).build(),null,main)
        }
    }

    fun down(x:Int,y:Int,valid:()->Boolean) = run(Action.DOWN,x,y,valid)
    fun move(x:Int,y:Int,valid:()->Boolean) = run(Action.MOVE,x,y,valid)
    fun release(valid:()->Boolean) = run(Action.UP,0,0,valid)
    fun beforeIndependentAction(valid:()->Boolean) = run(Action.RESET,0,0,valid)
    private enum class Action { DOWN, MOVE, UP, RESET }

    // Returns null only for success. A pointer move outside a drag is cursor positioning.
    private fun run(action: Action, x: Int, y: Int, valid: () -> Boolean): String? {
        check(Looper.myLooper() != Looper.getMainLooper())
        val epoch=generation
        val latch=CountDownLatch(1)
        var error:String?="手势超时"
        fun done(reason:String?) { error=reason; latch.countDown() }
        main.post {
            if(epoch!=generation || !valid()) { done("会话已结束");return@post }
            if(inFlight) { done("上一段手势尚未结束");return@post }
            val previous=touch
            if(action==Action.DOWN && previous!=null) {
                abort();done("重复按下，已释放旧手势");return@post
            }
            if(previous==null && action!=Action.DOWN) {
                val lost=interrupted
                if(action==Action.UP || action==Action.RESET) interrupted=false
                done(if(lost && action==Action.UP) "拖拽已中断" else null)
                return@post
            }
            if(action==Action.DOWN) interrupted=false
            main.removeCallbacks(expire)
            val fromX=previous?.x ?: x
            val fromY=previous?.y ?: y
            val keep=action==Action.DOWN || action==Action.MOVE
            val toX=if(keep) x else fromX
            val toY=if(keep) y else fromY
            val distance=hypot((toX-fromX).toDouble(),(toY-fromY).toDouble())
            val density=service.resources.displayMetrics.density.coerceAtLeast(1f)
            val speed=PointerSpeed.current
            val ms=if(action==Action.MOVE) speed.dragMs(distance/density) else speed.edgeMs
            val path=Path().apply {
                moveTo(fromX.toFloat(),fromY.toFloat())
                if(distance>0) lineTo(toX.toFloat(),toY.toFloat())
            }
            try {
                val stroke=previous?.stroke?.continueStroke(path,0,ms,keep)
                    ?: GestureDescription.StrokeDescription(path,0,ms,keep)
                val gesture=GestureDescription.Builder().addStroke(stroke).build()
                inFlight=true
                endWhenDone=false
                val accepted=service.dispatchGesture(gesture,object:AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription) {
                        inFlight=false
                        touch=if(keep) Touch(stroke,toX,toY) else null
                        if(endWhenDone || epoch!=generation || !valid()) {
                            interrupted=true
                            finishQuietly()
                            done("手势中断")
                        } else {
                            if(keep) main.postDelayed(expire,3500L)
                            done(null)
                        }
                    }
                    override fun onCancelled(gestureDescription: GestureDescription) {
                        inFlight=false
                        touch=null
                        interrupted=true
                        done("系统取消手势")
                    }
                },main)
                if(!accepted) {
                    inFlight=false; interrupted=true; finishQuietly()
                    done("系统未接受手势")
                }
            } catch(e:Exception) {
                inFlight=false; interrupted=true; finishQuietly()
                done("手势参数无效（${e.javaClass.simpleName}）")
            }
        }
        if(!latch.await(2000,TimeUnit.MILLISECONDS)) {
            main.post { if(epoch==generation) abort() }
            return "手势回调超时"
        }
        return error
    }
}
