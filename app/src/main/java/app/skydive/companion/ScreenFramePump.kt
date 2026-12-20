package app.skydive.companion

import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.SystemClock
import org.webrtc.JavaI420Buffer
import org.webrtc.YuvHelper

/**
 * A single rate limiter on the capture thread. Always keep the last image in a burst.
 * The receiver borrows the I420 buffer during deliver() and may retain it for WebRTC.
 */
internal class ScreenFramePump(
    private val reader: ImageReader,
    private val handler: Handler,
    private val receiverReady: () -> Boolean,
    private val deliver: (JavaI420Buffer, Long, Boolean) -> Unit
) {
    @Volatile private var stopped=false
    @Volatile var pressure=0
    @Volatile var fpsLimit=30
    private var pending:Image?=null
    private var cached:JavaI420Buffer?=null
    private var lastFresh=0L
    private var lastTimestamp=0L
    private var capturedAt=0L
    private var nextDue=0L
    private var transitionUntil=0L
    private var nextProbe=0L
    private var lastSwitch=-1000L

    // Discard animation frames before they reach the encoder. Keep a bounded
    // probe interval and keep static refresh alive even if no new frame arrives.
    fun transition() {
        handler.post {
            val now=SystemClock.uptimeMillis()
            if(stopped || now-lastSwitch < 800) return@post
            lastSwitch=now
            transitionUntil=now+180
            handler.removeCallbacks(refresh)
            if (cached != null) handler.postAtTime(refresh, maxOf(transitionUntil, now + 450L))
            schedule()
        }
    }
    fun queueFeedback(delayMs:Int) {
        handler.post {
            if(stopped) return@post
            val now=SystemClock.uptimeMillis()
            nextProbe=when {
                delayMs>=120 -> minOf(lastFresh+450,now+220)
                delayMs>=60 -> minOf(lastFresh+240,now+110)
                delayMs>=0 -> 0L
                else -> nextProbe
            }
            schedule()
        }
    }
    private val flush=Runnable {
        nextDue=0L
        // Pressure can change while this callback is queued. Recheck the budget.
        schedule()
    }
    private val refresh=object:Runnable {
        override fun run() {
            if(stopped) return
            val buffer=cached ?: return
            if(pending==null && receiverReady() && pressure==0 &&
                SystemClock.uptimeMillis() >= maxOf(transitionUntil,nextProbe) &&
                ScreenFrameBus.latestFreshMs > ScreenFrameBus.focusBarrierMs) {
                lastTimestamp=System.nanoTime()
                runCatching { deliver(buffer,lastTimestamp,false) }
            }
            handler.postDelayed(this,450)
        }
    }
    init {
        reader.setOnImageAvailableListener({ src ->
            if(stopped)return@setOnImageAvailableListener
            val image=try {src.acquireLatestImage()} catch(_:IllegalStateException){null}
                ?:return@setOnImageAvailableListener
            pending?.close()
            pending=image
            val now=System.nanoTime()
            // Screen capture clocks vary by device. Reject unrelated sensor time bases.
            capturedAt=image.timestamp.takeIf { it>0 && now-it in 0..2_000_000_000L } ?: now
            schedule()
        },handler)
    }

    fun requestFresh() {
        handler.post {
            if(!stopped){
                schedule()
            }
        }
    }

    private fun schedule() {
        if(stopped || pending==null || !receiverReady())return
        val now=SystemClock.uptimeMillis()
        val gap=1000L/fpsLimit.coerceIn(5,30)
        val nowGap=if (now < transitionUntil+250L && lastSwitch>=0) maxOf(100L,gap) else gap
        val due=maxOf(lastFresh+nowGap,transitionUntil,nextProbe)
        if(due<=now){
            if(nextDue!=0L) handler.removeCallbacks(flush)
            nextDue=0L
            pushLatest()
        } else if(nextDue!=due) {
            handler.removeCallbacks(flush)
            nextDue=due
            handler.postAtTime(flush,due)
        }
    }

    private fun pushLatest(){
        if(stopped || !receiverReady()) return
        // A timer may run before the queued ImageReader callback. Drain it right here.
        val newest=try {reader.acquireLatestImage()} catch(_:IllegalStateException){null}
        if(newest!=null) {
            pending?.close()
            pending=newest
            val now=System.nanoTime()
            capturedAt=newest.timestamp.takeIf { it>0 && now-it in 0..2_000_000_000L } ?: now
        }
        val img=pending ?: return
        pending=null
        val startUptime=SystemClock.uptimeMillis()
        val sourceTime=capturedAt
        val out=try { img.use { convert(it) } } catch(e:Exception) {
            return
        }
        if(stopped){ out.release();return }
        lastFresh=startUptime
        cached?.release()
        cached=out
        handler.removeCallbacks(refresh)
        try {
            lastTimestamp=maxOf(sourceTime,lastTimestamp+1)
            deliver(out,lastTimestamp,true)
        } catch(e:Exception) {
        }
        if(!stopped) handler.postDelayed(refresh,450)
    }

    private fun convert(image:Image):JavaI420Buffer {
        val plane=image.planes[0]
        val w=image.width
        val h=image.height
        val input=plane.buffer
        val stride=plane.rowStride
        require(w>0 && h>0 && w%2==0 && h%2==0 && plane.pixelStride==4 &&
                stride>=w*4 && input.isDirect && input.remaining()>=(h-1)*stride+w*4)
        val out=JavaI420Buffer.allocate(w,h)
        try {
            // Android RGBA_8888 bytes correspond to libyuv's little-endian ABGR layout.
            YuvHelper.ABGRToI420(input.slice(),stride,out.dataY,out.strideY,
                out.dataU,out.strideU,out.dataV,out.strideV,w,h)
            return out
        } catch(e:Throwable) {
            out.release()
            throw e
        }
    }

    fun stop() {
        if(stopped)return
        stopped=true
        reader.setOnImageAvailableListener(null,null)
        handler.post {
            handler.removeCallbacks(flush)
            handler.removeCallbacks(refresh)
            pending?.close();pending=null
            cached?.release();cached=null
            reader.close()
        }
    }
}
