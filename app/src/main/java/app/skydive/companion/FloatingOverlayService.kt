package app.skydive.companion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/**
 * Android port of Skydive's Windows floating "Control computer" composer:
 * a pill-shaped gradient overlay with text input and a microphone.
 */
class FloatingOverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var root: LinearLayout? = null
    private var editText: EditText? = null
    private var micView: ImageView? = null
    private var sendView: ImageView? = null
    private var params: WindowManager.LayoutParams? = null
    private var savedNormalY = 0
    private val uiHandler = Handler(Looper.getMainLooper())
    private val statusListener: (String) -> Unit = { uiHandler.post { if(visible){updateMicAppearance();syncOverlay()} } }

    private var cloud:SkyCloud?=null
    private var cloudParams:WindowManager.LayoutParams?=null
    private var bubble:TextView?=null
    private var bubbleManager:WindowManager?=null
    private var shownRevision=-1
    private val clearBubble=Runnable { removeBubble() }
    private fun removeBubble(){
        uiHandler.removeCallbacks(clearBubble)
        bubble?.let {runCatching {bubbleManager?.removeViewImmediate(it)}}
        bubble=null
        bubbleManager=null
    }
    private fun syncOverlay(){
        val status=SkydiveRuntime.status
        cloud?.state=when {
            status=="idle" -> "Skydive"
            status=="connecting" -> "Connecting"
            SkydiveRuntime.micMuted -> "Muted"
            SkydiveRuntime.client?.microphoneOn()==true -> "Listening"
            else -> "Connected"
        }
        if(shownRevision==SkydiveRuntime.revision)return
        shownRevision=SkydiveRuntime.revision
        val text=SkydiveRuntime.reply
        if(text.isBlank()){removeBubble();return}
        val wm=windowManager?:return
        val feedback=SkydiveAccessibilityService.instance?.getSystemService(WINDOW_SERVICE) as? WindowManager
        val dm=resources.displayMetrics
        val view=bubble?:TextView(this).apply {
            setTextColor(Color.WHITE);textSize=18f
            setLineSpacing(dp(5).toFloat(),1f)
            maxWidth=(dm.widthPixels*.86f).toInt()
            maxLines=7;ellipsize=android.text.TextUtils.TruncateAt.END
            background=GradientDrawable().apply{setColor(Color.BLACK);cornerRadius=dp(18).toFloat()}
            setPadding(dp(14),dp(9),dp(14),dp(9))
            accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        view.text=text
        view.measure(0,0)
        val lp=WindowManager.LayoutParams(-2,-2,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT).apply {
            gravity=Gravity.TOP or Gravity.START
            if(Build.VERSION.SDK_INT>=31) alpha=.79f
            val pt=SkydiveRuntime.anchor
            val limit=maxOf(dp(40),dm.heightPixels-view.measuredHeight-dp(85))
            x=(pt?.first?:dp(15)).coerceIn(dp(8),maxOf(dp(8),dm.widthPixels-view.measuredWidth-dp(8)))
            y=(pt?.second?:dp(190)).coerceIn(dp(40),limit)
            val other=if(cloud?.visibility==View.VISIBLE)cloudParams else params
            if(other!=null && y<other.y+other.height && y+view.measuredHeight>other.y)
                y=if(other.y+other.height+dp(10)<=limit) other.y+other.height+dp(10) else maxOf(dp(40),other.y-view.measuredHeight-dp(10))
        }
        fun attach(manager:WindowManager,assistive:Boolean):Boolean {
            lp.type=if(assistive)WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            lp.alpha=if(!assistive && Build.VERSION.SDK_INT>=31) .79f else 1f
            lp.token=null
            return runCatching {
                if(view.isAttachedToWindow && bubbleManager!==manager)removeBubble()
                if(view.isAttachedToWindow)manager.updateViewLayout(view,lp) else manager.addView(view,lp)
                bubbleManager=manager
                bubble=view
            }.isSuccess
        }
        if((feedback==null || !attach(feedback,true)) && !attach(wm,false)) {
            Toast.makeText(this,text,Toast.LENGTH_LONG).show()
            return
        }
        uiHandler.removeCallbacks(clearBubble)
        uiHandler.postDelayed(clearBubble,20000)
    }
    private fun choose(compact:Boolean){
        val wm=windowManager?:return
        val bar=root?:return
        finishEditing()
        cloudMode=compact
        if(compact && cloud==null){
            val dm=resources.displayMetrics
            val lp=WindowManager.LayoutParams(dp(112),dp(102),WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT).apply{
                gravity=Gravity.TOP or Gravity.START
                x=maxOf(0,dm.widthPixels-width-dp(12));y=dp(94)
            }
            cloudParams=lp
            val v=SkyCloud(this)
            cloud=v
            v.setOnClickListener{
                v.visibility=View.GONE;bar.visibility=View.VISIBLE
                bar.post {if(bar.isAttachedToWindow)beginEditing()}
            }
            v.setOnLongClickListener{toggleMute();syncOverlay();true}
            v.stop.setOnClickListener{
                if(SkydiveRuntime.status=="idle")stopSelf() else SkydiveRuntime.stopSession()
            }
            val hold=Runnable{if(!dragging)v.performLongClick()}
            var held=false
            val longPress=Runnable {if(!dragging){held=true;hold.run()}}
            v.setOnTouchListener { _,e ->
                when(e.actionMasked){
                    MotionEvent.ACTION_DOWN->{startX=lp.x;startY=lp.y;downRawX=e.rawX.toInt();downRawY=e.rawY.toInt();held=false;dragging=false;uiHandler.postDelayed(longPress,550)}
                    MotionEvent.ACTION_MOVE->{
                        val dx=e.rawX.toInt()-downRawX;val dy=e.rawY.toInt()-downRawY
                        if(abs(dx)+abs(dy)>dp(6))dragging=true
                        if(dragging){
                            lp.x=(startX+dx).coerceIn(0,maxOf(0,dm.widthPixels-lp.width))
                            lp.y=(startY+dy).coerceIn(dp(32),maxOf(dp(32),dm.heightPixels-lp.height-dp(10)))
                            wm.updateViewLayout(v,lp)
                        }
                    }
                    MotionEvent.ACTION_UP->{uiHandler.removeCallbacks(longPress);if(!dragging&&!held)v.performClick()}
                    MotionEvent.ACTION_CANCEL->uiHandler.removeCallbacks(longPress)
                };true
            }
            wm.addView(v,lp)
        }
        bar.visibility=if(compact)View.GONE else View.VISIBLE
        cloud?.visibility=if(compact)View.VISIBLE else View.GONE
        syncOverlay()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            SkydiveRuntime.stopSession()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (root == null) {
            startForegroundCompat()
            showOverlay()
        }
        if(visible) choose(intent?.getBooleanExtra("cloud",true)?:true)
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Skydive 悬浮输入条", NotificationManager.IMPORTANCE_LOW))
        }
        val stopIntent = Intent(this, FloatingOverlayService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else @Suppress("DEPRECATION") Notification.Builder(this)
        val notif = builder
            .setContentTitle("Skydive 悬浮输入条")
            .setContentText("悬浮输入条正在显示")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .addAction(0, "停止", stopPi)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private var editing = false
    private var stopView: View? = null

    private fun showOverlay() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager = wm
        val metrics = android.util.DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }
        val width = minOf(metrics.widthPixels - dp(24),dp(360))
        val scale = width/360f
        fun unit(n:Float) = (scale*n+.5f).toInt()
        val height = maxOf(dp(48),unit(54f), (24*resources.displayMetrics.scaledDensity).toInt()+dp(12))
        val bg = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(
            0xFF4A3348.toInt(),0xFF423B50.toInt(),0xFF354B6A.toInt(),0xFF265882.toInt(),
            0xFF305071.toInt(),0xFF424352.toInt(),0xFF46444B.toInt(),0xFF454344.toInt(),
            0xFF434145.toInt(),0xFF43454D.toInt(),0xFF424A52.toInt()
        )).apply {
            cornerRadius = height/2f
            setStroke(unit(3f),0xFFBC87C3.toInt())
        }
        val bar=LinearLayout(this).apply {
            orientation=LinearLayout.HORIZONTAL
            gravity=Gravity.CENTER_VERTICAL
            background=bg;clipToOutline=true
            isFocusableInTouchMode=true
            setPadding(unit(22.5f),0,maxOf(0,unit(27f)-dp(24)),0)
        }
        root=bar
        val edit=object : EditText(this@FloatingOverlayService) {
            override fun onKeyPreIme(keyCode:Int, event:KeyEvent):Boolean {
                if(keyCode==KeyEvent.KEYCODE_BACK && editing) {
                    if(event.action==KeyEvent.ACTION_UP) finishEditing()
                    return true
                }
                return super.onKeyPreIme(keyCode,event)
            }
        }.apply {
            hint="Control computer"
            setHintTextColor(0xFFD7D7DC.toInt());setTextColor(Color.WHITE)
            textSize=(19.5f*scale/metrics.density).coerceIn(16f,19.5f)
            typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL)
            includeFontPadding=false;gravity=Gravity.CENTER_VERTICAL
            background=null;isSingleLine=true
            inputType=android.text.InputType.TYPE_CLASS_TEXT
            imeOptions=EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            highlightColor=0xFF3F638B.toInt()
            if(Build.VERSION.SDK_INT>=29) textCursorDrawable=GradientDrawable().apply {
                setColor(0xFF62B7FF.toInt());setSize(dp(2),dp(22))
            }
            setPadding(0,0,dp(3),0)
            setOnEditorActionListener { _,action,event ->
                if(action==EditorInfo.IME_ACTION_SEND || (event?.keyCode==KeyEvent.KEYCODE_ENTER && event.action==KeyEvent.ACTION_DOWN)) {
                    sendCurrentText();true
                } else false
            }
            setOnKeyListener { _,key,event ->
                if(event.action==KeyEvent.ACTION_UP && key==KeyEvent.KEYCODE_ESCAPE) {
                    text?.clear();finishEditing();true
                } else false
            }
        }
        editText=edit
        bar.addView(edit,LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.MATCH_PARENT,1f))
        fun control(description:String, action:()->Unit):ImageView {
            val v=ImageView(this).apply {
                contentDescription=description;scaleType=ImageView.ScaleType.CENTER_INSIDE
                setOnClickListener { action() }
            }
            bar.addView(v,LinearLayout.LayoutParams(dp(48),dp(48)))
            return v
        }
        val mic=control("麦克风，长按静音"){ensureLiveMic()}
        micView=mic
        mic.setOnLongClickListener {toggleMute();true}
        fun roundControl(description:String,symbol:String,fill:Int,ink:Int,action:()->Unit):ImageView {
            val v=control(description,action)
            v.setImageDrawable(Glyph(symbol,ink,unit(25f)))
            val d=GradientDrawable().apply {shape=GradientDrawable.OVAL;setColor(fill)}
            v.background=android.graphics.drawable.InsetDrawable(d,(dp(48)-unit(36f))/2)
            v.visibility=View.GONE
            return v
        }
        sendView=roundControl("发送任务","up",0xFF92C7F9.toInt(),0xFF102436.toInt()){sendCurrentText()}
        stopView=roundControl("结束会话","stop",0xFFECECEE.toInt(),0xFF202022.toInt()){
            finishEditing();SkydiveRuntime.stopSession()
        }
        edit.addTextChangedListener(object:TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) {}
            override fun afterTextChanged(s:Editable?) { updateMicAppearance() }
        })
        val lp=WindowManager.LayoutParams(width,height,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity=Gravity.TOP or Gravity.START
            x=(metrics.widthPixels-width)/2
            y=(metrics.heightPixels-height-dp(14)).coerceAtLeast(dp(32))
            softInputMode=WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        params=lp
        val touch=View.OnTouchListener { _,event ->
            when(event.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> {finishEditing();false}
                MotionEvent.ACTION_DOWN -> {
                    downRawX=event.rawX.toInt();downRawY=event.rawY.toInt();startX=lp.x;startY=lp.y;dragging=false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx=event.rawX.toInt()-downRawX
                    val dy=event.rawY.toInt()-downRawY
                    if(abs(dx)>dp(6)||abs(dy)>dp(6)) dragging=true
                    if(dragging) {
                        lp.x=(startX+dx).coerceIn(0,maxOf(0,metrics.widthPixels-width))
                        lp.y=(startY+dy).coerceIn(dp(32),maxOf(dp(32),metrics.heightPixels-height-dp(14)))
                        wm.updateViewLayout(bar,lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if(!dragging) beginEditing()
                    true
                }
                else -> false
            }
        }
        bar.setOnTouchListener(touch)
        edit.setOnTouchListener { v,event -> if(editing) false else touch.onTouch(v,event) }
        if(Build.VERSION.SDK_INT>=30) {
            bar.setOnApplyWindowInsetsListener { _,insets ->
                val ime=insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
                if(editing && insets.isVisible(android.view.WindowInsets.Type.ime())) {
                    sawKeyboard=true
                    val target=if(ime>dp(120)) minOf(savedNormalY,metrics.heightPixels-ime-height-dp(16)).coerceAtLeast(dp(32)) else lp.y
                    if(target!=lp.y) {lp.y=target;bar.post { if(bar.isAttachedToWindow) wm.updateViewLayout(bar,lp) }}
                } else if(editing && sawKeyboard) bar.post {finishEditing()}
                insets
            }
        }
        try {
            wm.addView(bar,lp)
            visible=true
            SkydiveRuntime.addStatusListener(statusListener)
            updateMicAppearance()
        } catch(e:Exception) {stopSelf()}
    }
    override fun onConfigurationChanged(newConfig:android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val bar=root?:return
        val lp=params?:return
        finishEditing()
        val dm=android.util.DisplayMetrics().also { windowManager?.defaultDisplay?.getRealMetrics(it) }
        lp.width=minOf(dm.widthPixels-dp(24),dp(360))
        lp.x=(dm.widthPixels-lp.width)/2
        lp.y=maxOf(dp(32),dm.heightPixels-lp.height-dp(14))
        if(bar.isAttachedToWindow) windowManager?.updateViewLayout(bar,lp)
    }
    private var sawKeyboard=false
    private var downRawX=0
    private var downRawY=0
    private var startX=0
    private var startY=0
    private var dragging=false
    private fun beginEditing() {
        val bar=root?:return
        val lp=params?:return
        if(editing) return
        editing=true;sawKeyboard=false
        savedNormalY=lp.y
        lp.y=minOf(lp.y,(resources.displayMetrics.heightPixels * 0.52f).toInt()-lp.height-dp(12))
        lp.flags=lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        windowManager?.updateViewLayout(bar,lp)
        editText?.requestFocus()
        editText?.postDelayed({
            if(editing) editText?.let { (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(it,InputMethodManager.SHOW_IMPLICIT) }
        },130)
    }
    private fun finishEditing() {
        if(!editing) return
        val bar=root?:return
        val lp=params?:return
        editing=false;sawKeyboard=false
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(bar.windowToken,0)
        bar.requestFocus()
        lp.y=savedNormalY
        lp.flags=lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if(bar.isAttachedToWindow) windowManager?.updateViewLayout(bar,lp)
        if(cloudMode){bar.visibility=View.GONE;cloud?.visibility=View.VISIBLE}
    }
    private fun sendCurrentText() {
        val edit=editText?:return
        val text=edit.text?.toString()?.trim().orEmpty()
        if(text.isEmpty()) return
        if(SkydiveRuntime.client==null) {
            Toast.makeText(this,"请先打开 Skydive 并开始会话",Toast.LENGTH_SHORT).show()
            return
        }
        if(SkydiveRuntime.submitText(text)) { edit.setText("");finishEditing() }
    }
    private fun liveSessionActive() = SkydiveRuntime.client!=null && SkydiveRuntime.status in setOf("ready","working","sending")
    private fun updateMicAppearance() {
        val mic=micView?:return
        val active=liveSessionActive()
        val has=!editText?.text.isNullOrBlank()
        val muted=active && SkydiveRuntime.micMuted
        mic.visibility=if(has) View.GONE else View.VISIBLE
        sendView?.visibility=if(has) View.VISIBLE else View.GONE
        stopView?.visibility=if(active && !has) View.VISIBLE else View.GONE
        if(active && !muted) {
            mic.clearColorFilter()
            mic.setImageDrawable(Glyph("wave",Color.WHITE,dp(24)))
        } else {
            mic.setImageResource(R.drawable.ic_mic_outline)
            mic.setColorFilter(if(muted) 0xFFFFACA5.toInt() else 0xFFD5D6DB.toInt())
        }
        editText?.hint=when {
            muted -> "麦克风已静音"
            active -> "正在聆听…"
            SkydiveRuntime.status=="connecting" -> "正在连接…"
            else -> "Control computer"
        }
    }

    private fun ensureLiveMic() {
        if (!liveSessionActive()) {
            Toast.makeText(this, "请先点“开始会话”建立连接", Toast.LENGTH_SHORT).show()
            return
        }
        if (!SkydiveRuntime.micMuted) {
            Toast.makeText(this, "麦克风正在实时发送语音；长按麦克风可静音", Toast.LENGTH_SHORT).show()
            return
        }
        toggleMute()
    }

    private fun toggleMute() {
        if (!liveSessionActive()) {
            Toast.makeText(this, "请先点“开始会话”建立连接", Toast.LENGTH_SHORT).show()
            return
        }
        val muted = SkydiveRuntime.toggleMic()
        if (muted == null) {
            Toast.makeText(this, "麦克风未接入：请确认已授予麦克风权限并开始会话", Toast.LENGTH_SHORT).show()
            return
        }
        updateMicAppearance()
        Toast.makeText(
            this,
            if (muted) "麦克风已静音" else "麦克风已开启（实时发送语音）",
            Toast.LENGTH_SHORT
        ).show()
    }

    override fun onDestroy() {
        visible=false
        cloudMode=false
        uiHandler.removeCallbacksAndMessages(null)
        removeBubble()
        cloud?.let{runCatching{windowManager?.removeViewImmediate(it)}}
        cloud=null
        editing=false
        SkydiveRuntime.removeStatusListener(statusListener)
        try {
            root?.let { windowManager?.removeView(it) }
        } catch (_: Exception) {}
        root = null
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        super.onDestroy()
    }

    companion object {
        @Volatile var cloudMode=false
            private set
        @Volatile var visible=false
            private set
        private const val CHANNEL_ID = "skydive_overlay"
        private const val NOTIFICATION_ID = 1002
        const val ACTION_STOP = "app.skydive.companion.STOP_OVERLAY"
        fun startIntent(context: android.content.Context): Intent = Intent(context, FloatingOverlayService::class.java).apply {
            action = "app.skydive.companion.START_OVERLAY"
        }
    }
}
