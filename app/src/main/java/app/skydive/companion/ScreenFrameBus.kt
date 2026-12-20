package app.skydive.companion

import org.webrtc.CapturerObserver
import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame
import kotlin.math.roundToInt

/** Only the capture thread feeds WebRTC. Commands never acquire the delivery lock. */
object ScreenFrameBus {
    @Volatile var frameWidth: Int = 0
        private set
    @Volatile var frameHeight: Int = 0
        private set
    @Volatile var realWidth: Int = 0
        private set
    @Volatile var realHeight: Int = 0
        private set
    @Volatile var capturing: Boolean = false
        private set
    @Volatile private var active:ScreenFramePump?=null
    @Volatile private var sink:CapturerObserver?=null
    @Volatile var latestFreshMs=0L
        private set
    private val gate=Any()
    @Volatile var focusBarrierMs = 0L
        private set

    internal fun transition() { active?.transition() }
    internal fun queueFeedback(delayMs: Int) { active?.queueFeedback(delayMs) }

    internal fun focusChanged(atMs: Long) {
        if (active == null) return
        focusBarrierMs = maxOf(focusBarrierMs,atMs)
        transition()
        requestFresh()
    }

    internal fun attach(source:ScreenFramePump,w:Int,h:Int,sw:Int,sh:Int) {
        synchronized(gate) {
            active=source
            focusBarrierMs=0L
            latestFreshMs=0L
            frameWidth=w;frameHeight=h
            realWidth=sw;realHeight=sh
            capturing=false
        }
        if(sink!=null)source.requestFresh()
    }
    internal fun detach(source:ScreenFramePump) {
        synchronized(gate) {
            if(active!==source)return
            active=null
            focusBarrierMs=0L
            latestFreshMs=0L
            frameWidth=0;frameHeight=0;realWidth=0;realHeight=0
            capturing=false
        }
    }

    fun subscribe(receiver:CapturerObserver) {
        synchronized(gate){sink=receiver}
        active?.requestFresh()
    }
    fun unsubscribe(receiver:CapturerObserver) {
        synchronized(gate){if(sink===receiver)sink=null}
    }
    internal fun ready(source:ScreenFramePump)=active===source && sink!=null
    fun requestFresh(){active?.requestFresh()}
    fun pressure(level:Int,fps:Int){
        active?.let { it.pressure=level; it.fpsLimit=fps;it.requestFresh() }
    }

    internal fun deliver(source:ScreenFramePump,buffer:JavaI420Buffer,stamp:Long,fresh:Boolean=true) {
        synchronized(gate) {
            if(active!==source)return
            val receiver=sink?:return
            buffer.retain()
            val frame=VideoFrame(buffer,0,stamp)
            try {
                receiver.onFrameCaptured(frame)
                if(fresh)latestFreshMs=android.os.SystemClock.elapsedRealtime()-
                    ((System.nanoTime()-stamp).coerceAtLeast(0L)/1_000_000L)
                capturing=true
            } finally {frame.release()}
        }
    }

    /** Map picture pixels to touch coordinates for the corresponding display. */
    fun toScreen(x: Float, y: Float): Pair<Int, Int> {
        val fw=frameWidth;val fh=frameHeight
        val rw=realWidth;val rh=realHeight
        if(fw<=0 || fh<=0 || rw<=0 || rh<=0)return x.roundToInt() to y.roundToInt()
        val sx=(x*rw/fw).roundToInt().coerceIn(0,rw-1)
        val sy=(y*rh/fh).roundToInt().coerceIn(0,rh-1)
        return sx to sy
    }
}
