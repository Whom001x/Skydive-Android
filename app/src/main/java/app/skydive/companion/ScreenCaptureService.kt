package app.skydive.companion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.view.WindowManager
import kotlin.math.roundToInt

class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var imageHandler: Handler? = null
    private var sourceWidth = 0
    private var sourceHeight = 0
    private var targetWidth = 480
    private var targetHeight = 0
    private var pump:ScreenFramePump?=null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat()
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startCapture(resultCode, data)
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(CHANNEL_ID, "Skydive 屏幕采集", NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(ch)
        }
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else @Suppress("DEPRECATION") Notification.Builder(this)
        val notification = builder
            .setContentTitle("Skydive 屏幕采集")
            .setContentText("正在采集屏幕画面")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIFICATION_ID, notification, types)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        try {
            // A previous MediaProjection/ImageReader may still be alive when the user starts a new session.
            stopCapture()
            val metrics = if (Build.VERSION.SDK_INT >= 30) {
                val wm = getSystemService(WINDOW_SERVICE) as WindowManager
                val b = wm.currentWindowMetrics.bounds
                Pair(b.width(), b.height())
            } else {
                val dm = resources.displayMetrics
                Pair(dm.widthPixels, dm.heightPixels)
            }
            sourceWidth = metrics.first
            sourceHeight = metrics.second
            targetWidth = 480
            targetHeight = ((targetWidth.toFloat() * sourceHeight / sourceWidth).roundToInt() / 2) * 2
            if (targetHeight < 2) targetHeight = 2

            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = mpm.getMediaProjection(resultCode, data)
            if (mp == null) {
                stopSelf()
                return
            }
            projection = mp
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    if(projection===mp) {
                        SkydiveRuntime.stopSession()
                        stopCapture()
                        stopSelf()
                    }
                }
            }
            projectionCallback = callback
            mp.registerCallback(callback, Handler(mainLooper))

            handlerThread = HandlerThread("SkydiveScreenCapture").also { it.start() }
            imageHandler = Handler(handlerThread!!.looper)

            val reader = ImageReader.newInstance(targetWidth,targetHeight,PixelFormat.RGBA_8888,3)
            imageReader=reader
            lateinit var stream:ScreenFramePump
            stream=ScreenFramePump(reader,imageHandler!!,{ScreenFrameBus.ready(stream)}){ buffer,stamp,fresh ->
                ScreenFrameBus.deliver(stream,buffer,stamp,fresh)
            }
            pump=stream
            ScreenFrameBus.attach(stream,targetWidth,targetHeight,sourceWidth,sourceHeight)
            virtualDisplay = mp.createVirtualDisplay(
                "SkydiveScreenCapture",
                targetWidth,
                targetHeight,
                resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                imageHandler
            )
        } catch (e: Exception) {
            stopCapture()
            stopSelf()
        }
    }

    private fun stopCapture() {
        try { projectionCallback?.let { projection?.unregisterCallback(it) } } catch (_: Exception) {}
        projectionCallback = null
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        val old=pump
        pump=null
        if(old!=null){
            ScreenFrameBus.detach(old)
            old.stop()
        } else {
            try { imageReader?.close() } catch (_: Exception) {}
        }
        imageReader = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        try { handlerThread?.quitSafely() } catch (_: Exception) {}
        handlerThread = null
        imageHandler = null
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "skydive_screen"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "app.skydive.companion.STOP_SCREEN_CAPTURE"
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_RESULT_DATA = "result_data"

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = "app.skydive.companion.START_SCREEN_CAPTURE"
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScreenCaptureService::class.java))
        }
    }
}
