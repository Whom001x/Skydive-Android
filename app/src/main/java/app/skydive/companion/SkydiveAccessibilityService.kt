package app.skydive.companion

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Executes Skydive computer.commands on Android via AccessibilityService. */
class SkydiveAccessibilityService : AccessibilityService() {

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var lastX = 0
    @Volatile private var lastY = 0
    @Volatile private var positioned = false
    private val pointer by lazy { DragController(this) }
    fun targetKey():Long = (lastX.toLong() shl 32) or (lastY.toLong() and 0xffffffffL)

    fun resetPointer() {
        positioned=false
        pointer.abort()
    }

    private fun gesture(reason:String?) =
        if(reason==null) Result(true) else Result(false,"execution_failed",reason)

    override fun onServiceConnected() {
        super.onServiceConnected()
        PointerSpeed.load(this)
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        resetPointer()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        resetPointer()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private var windowId = -1
    private var windowOwner = ""
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val owner = event.packageName?.toString() ?: return
        val id = event.windowId
        if (id < 0 || owner.isEmpty() || (id == windowId && owner == windowOwner)) return
        if (owner == packageName && event.className?.toString() != MainActivity::class.java.name) return
        windowId = id
        windowOwner = owner
        if (SkydiveRuntime.status == "idle" || !ScreenFrameBus.capturing) return
        val time = android.os.SystemClock.elapsedRealtime() -
            (android.os.SystemClock.uptimeMillis() - event.eventTime).coerceIn(0L,300L)
        ScreenFrameBus.focusChanged(time)
        resetPointer()
    }
    override fun onInterrupt() { resetPointer() }

    data class Result(val success: Boolean, val code: String? = null, val reason:String?=null)

    /** Called from a background thread. */
    fun execute(command: JSONObject, valid:()->Boolean = { instance===this }): Result {
        return try {
            if(!valid()) return gesture("会话已结束")
            when (command.optString("type")) {
                "computer.move" -> {
                    val x = axisValue(command.opt("x"))
                    val y = axisValue(command.opt("y"))
                    if (x == null || y == null || !x.isFinite() || !y.isFinite()) {
                        resetPointer()
                        return gesture("缺少有效坐标")
                    }
                    val p = ScreenFrameBus.toScreen(x, y)
                    val reason = pointer.move(p.first,p.second,valid)
                    if(reason!=null || !valid()) return gesture(reason ?: "会话已结束")
                    lastX = p.first; lastY = p.second
                    positioned=true
                    Result(true)
                }
                "computer.drag" -> {
                    val button=command.optString("button","left")
                    if(!button.equals("left",true)) return gesture("仅支持左键拖拽")
                    if(!positioned) return gesture("拖拽前缺少起点")
                    gesture(pointer.down(lastX,lastY,valid))
                }
                "computer.click" -> {
                    val button = command.optString("button", "left")
                    if (!positioned) centerScreen()
                    val reason=pointer.beforeIndependentAction(valid)
                    if(reason!=null || !valid()) return gesture(reason ?: "会话已结束")
                    val ok = tap(lastX, lastY, longPress = button.equals("right", true), valid=valid)
                    if (ok) Result(true) else Result(false, "execution_failed")
                }
                "computer.press" -> {
                    val key = command.optString("key")
                    val character = command.optString("character")
                    if (key.isNotEmpty()) {
                        val ok = when (key.lowercase()) {
                            "win", "home" -> performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                            "back", "escape" -> performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                            "recents", "tab" -> performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)
                            "enter" -> appendText("\n")
                            "space" -> appendText(" ")
                            else -> false
                        }
                        if (ok) Result(true) else Result(false, "execution_failed")
                    } else if (character.isNotEmpty()) {
                        val ok = appendText(character)
                        if (ok) Result(true) else Result(false, "execution_failed")
                    } else Result(false, "execution_failed")
                }
                "computer.text" -> {
                    val text = command.optString("text")
                    if (text.isEmpty()) return Result(true)
                    val ok = appendText(text)
                    if (ok) Result(true) else Result(false, "execution_failed")
                }
                "computer.hold" -> {
                    Result(true)
                }
                "computer.release" -> {
                    gesture(pointer.release(valid))
                }
                "computer.sleep" -> {
                    val ms = command.optLong("ms", 0L).coerceIn(0L, 5000L)
                    Thread.sleep(ms)
                    Result(true)
                }
                "computer.scroll" -> {
                    val dy = command.optInt("dy", 0)
                    val dx = command.optInt("dx", 0)
                    if(dy==0 && dx==0) return Result(true)
                    if (!positioned) centerScreen()
                    val reason=pointer.beforeIndependentAction(valid)
                    if(reason!=null || !valid()) return gesture(reason ?: "会话已结束")
                    val sw = if (ScreenFrameBus.realWidth > 0) ScreenFrameBus.realWidth else resources.displayMetrics.widthPixels
                    val sh = if (ScreenFrameBus.realHeight > 0) ScreenFrameBus.realHeight else resources.displayMetrics.heightPixels
                    var ex = lastX
                    var ey = lastY
                    if (abs(dy) >= abs(dx)) {
                        ey = (lastY + if (dy > 0) 350 else -350).coerceIn(2, sh - 2)
                    } else {
                        ex = (lastX + if (dx > 0) -350 else 350).coerceIn(2, sw - 2)
                    }
                    // Wheel deltas are not milliseconds. Preserve direction and travel;
                    // bound the time occupied by the touch without skipping requested waits.
                    val distance=maxOf(abs(ey-lastY),abs(ex-lastX))
                    if(distance==0)return gesture("滚动起点已在屏幕边缘")
                    val ms=PointerSpeed.current.scrollMs(distance / resources.displayMetrics.density.coerceAtLeast(1f))
                    val ok = swipe(lastX, lastY, ex, ey, ms,valid)
                    if (ok) Result(true) else Result(false, "execution_failed")
                }
                "computer.inspect" -> {
                    Result(true)
                }
                "computer.stop", "computer.hangup" -> {
                    gesture(pointer.beforeIndependentAction(valid))
                }
                "computer.ink" -> {
                    if(command.optString("tool")=="bg") Result(true) else gesture("未支持的标注工具")
                }
                else -> {
                    gesture("暂未支持此动作")
                }
            }
        } catch (e: Exception) {
            Result(false, "execution_failed")
        }
    }

    private fun axisValue(v: Any?): Float? = when (v) {
        null -> null
        is Number -> v.toFloat()
        is JSONObject -> if (v.has("absolute")) v.optDouble("absolute").toFloat() else null
        is String -> v.toFloatOrNull()
        else -> null
    }

    private fun centerScreen() {
        val w = if (ScreenFrameBus.realWidth > 0) ScreenFrameBus.realWidth else resources.displayMetrics.widthPixels
        val h = if (ScreenFrameBus.realHeight > 0) ScreenFrameBus.realHeight else resources.displayMetrics.heightPixels
        lastX = w / 2
        lastY = h / 2
        positioned=true
    }

    private fun postAndWait(timeoutMs: Long = 1500, block: () -> Unit): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) { block(); return true }
        val latch = CountDownLatch(1)
        mainHandler.post {
            try { block() } finally { latch.countDown() }
        }
        return latch.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    private fun performGlobal(action: Int): Boolean {
        var ok = false
        postAndWait { ok = performGlobalAction(action) }
        return ok
    }

    private fun tap(x: Int, y: Int, longPress: Boolean,valid:()->Boolean): Boolean {
        val latch = CountDownLatch(1)
        var ok = false
        mainHandler.post {
            try {
                if(!valid()){latch.countDown();return@post}
                val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
                val stroke = GestureDescription.StrokeDescription(path, 0, if (longPress) 600L else PointerSpeed.current.tapMs)
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription) {
                        ok = true
                        latch.countDown()
                    }
                    override fun onCancelled(gestureDescription: GestureDescription) {
                        ok = false
                        latch.countDown()
                    }
                }, null)
                if (!dispatched) latch.countDown()
            } catch (e: Exception) {
                latch.countDown()
            }
        }
        latch.await(2000, TimeUnit.MILLISECONDS)
        return ok
    }

    private fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int,valid:()->Boolean): Boolean {
        val latch = CountDownLatch(1)
        var ok = false
        mainHandler.post {
            try {
                if(!valid()){latch.countDown();return@post}
                val path = Path().apply {
                    moveTo(x1.toFloat(), y1.toFloat())
                    lineTo(x2.toFloat(), y2.toFloat())
                }
                val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.toLong().coerceIn(50L, 1000L))
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription) { ok = true; latch.countDown() }
                    override fun onCancelled(gestureDescription: GestureDescription) { ok = false; latch.countDown() }
                }, null)
                if (!dispatched) latch.countDown()
            } catch (e: Exception) {
                latch.countDown()
            }
        }
        latch.await(2000, TimeUnit.MILLISECONDS)
        return ok
    }

    private fun appendText(text: String): Boolean {
        var ok = false
        postAndWait {
            val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (node != null) {
                try {
                    val existing = node.text?.toString().orEmpty()
                    val args = Bundle()
                    args.putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        existing + text
                    )
                    ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                } catch (e: Exception) {
                }
            } else {
            }
        }
        return ok
    }

    companion object {
        @Volatile var instance: SkydiveAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }
}
