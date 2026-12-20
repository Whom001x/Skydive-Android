package app.skydive.companion

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.*
import kotlin.math.roundToInt

@Suppress("DEPRECATION")
class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("skydive_settings", MODE_PRIVATE) }
    private lateinit var client: SkydiveClient
    private lateinit var colors: Palette
    private lateinit var root: FrameLayout
    private lateinit var taskView: EditText
    private lateinit var auto: Switch
    private lateinit var title: TextView
    private lateinit var caption: TextView
    private lateinit var access: TextView
    private lateinit var floating: TextView
    private lateinit var cloudChoice:TextView
    private lateinit var latest:TextView
    private lateinit var allowance:TextView
    private lateinit var inferenceLabel:TextView
    private var modelPlan="未知"
    private var quotaText=""
    private var checking=false
    private var lastCheck=0L
    private fun checkQuota(force:Boolean=false){
        if(token.isBlank()||account.isBlank()){allowance.text="未配置账号";return}
        if(checking || (!force && android.os.SystemClock.elapsedRealtime()-lastCheck<60000 && quotaText.isNotEmpty())){
            allowance.text=quotaText;return
        }
        val who=account
        val credential=token
        checking=true;quotaText="正在查询…";allowance.text=quotaText
        client.quota(token,account,proxy){ s,plan ->
            checking=false
            if(isDestroyed)return@quota
            if(account!=who || token!=credential){checkQuota(true);return@quota}
            lastCheck=android.os.SystemClock.elapsedRealtime()
            modelPlan=plan
            inferenceLabel.text=if(plan=="未知") "默认" else "默认 · $plan"
            quotaText=s;allowance.text=s
        }
    }
    private lateinit var mainAction: TextView
    private lateinit var stop: TextView
    private lateinit var art: FlightArt
    private var page = "home"
    private var lastState = ""
    private var compactInput = false
    private var homeBody: LinearLayout? = null
    private var grantPending = false
    private var draft = ""
    private var autoStart = true
    private var token = ""
    private var account = ""
    private var platform = ""
    private var proxy = ""
    private var channel = ""
    private var lastNotice = ""
    private val observer: (String) -> Unit = { runOnUiThread { refresh() } }
    private val tick = object: Runnable {
        override fun run() {
            refresh()
            root.postDelayed(this, 700)
        }
    }
    private val reqMic = 4104
    private val reqScreen = 4101
    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private fun dp(n:Int) = (n * resources.displayMetrics.density).roundToInt()
    private fun lp(w:Int=match,h:Int=wrap,weight:Float=0f) = LinearLayout.LayoutParams(w,h,weight)
    private fun shape(fill:Int,r:Int) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(r).toFloat()
    }
    private fun ripple(fill:Int, radius:Int) = RippleDrawable(
        ColorStateList.valueOf(if(colors.night) 0x33ffffff else 0x20123480),
        shape(fill,radius), shape(Color.WHITE,radius))
    private fun row() = LinearLayout(this).apply {
        orientation=LinearLayout.HORIZONTAL
        gravity=Gravity.CENTER_VERTICAL
    }
    private fun column() = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun LinearLayout.put(v:View,w:Int=match,h:Int=wrap,top:Int=0,weight:Float=0f) {
        addView(v,lp(w,h,weight).apply { topMargin=dp(top) })
    }
    private fun LinearLayout.space(size:Int) { put(Space(this@MainActivity),dp(size),dp(size)) }
    private fun label(value:String,size:Int=15,tint:Int=colors.ink,bold:Boolean=false) = TextView(this).apply {
        text=value; textSize=size.toFloat();setTextColor(tint)
        includeFontPadding=false
        if(bold) typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    }
    private fun icon(name:String,desc:String,action:()->Unit) = ImageButton(this).apply {
        setImageDrawable(Glyph(name,colors.ink,dp(23)))
        background=ripple(Color.TRANSPARENT,24)
        contentDescription=desc
        setOnClickListener { action() }
    }
    private fun button(name:String, primary:Boolean=true) = label(name,16,if(primary) Color.WHITE else colors.danger,true).apply {
        gravity=Gravity.CENTER
        minHeight=dp(52)
        setPadding(dp(12),dp(12),dp(12),dp(12))
        background=ripple(if(primary) colors.action else colors.field,16)
        isFocusable=true
        accessibilityDelegate=object:View.AccessibilityDelegate(){
            override fun onInitializeAccessibilityNodeInfo(host:View,info:android.view.accessibility.AccessibilityNodeInfo){
                super.onInitializeAccessibilityNodeInfo(host,info);info.className=Button::class.java.name
            }
        }
    }
    private fun textField(value:String,placeholder:String,secret:Boolean=false) = EditText(this).apply {
        setSingleLine(true); textSize=16f;setTextColor(colors.ink);setHintTextColor(colors.sub)
        setPadding(dp(15),dp(12),dp(15),dp(12));minHeight=dp(52)
        background=shape(colors.panel,14)
        hint=placeholder;contentDescription=placeholder
        inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            (if(secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0)
        if(secret) {
            isSaveEnabled=false
            imeOptions=imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            transformationMethod=PasswordTransformationMethod.getInstance()
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        setText(value)
        highlightColor=0x605B9DFF
        if(Build.VERSION.SDK_INT>=29) textCursorDrawable=shape(colors.link,1).apply { setSize(dp(2),dp(22)) }
    }
    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken,0)
        currentFocus?.clearFocus()
    }
    private fun message(s:String) = Toast.makeText(this,s,Toast.LENGTH_SHORT).show()
    private fun readConfig() {
        val saved=runCatching { AccountStore.load(prefs) }.getOrElse {
            message("无法读取本机凭据，请重新填写")
            null
        }
        token=saved?.first.orEmpty()
        account=saved?.second.orEmpty()
        platform=prefs.getString("platform","windows").orEmpty()
        proxy=prefs.getString("proxy","").orEmpty()
        channel=prefs.getString("label","data").orEmpty()
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        PointerSpeed.load(this)
        readConfig()
        autoStart=prefs.getBoolean("autoSend",true)
        val night=resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        colors=Palette(prefs.getBoolean("dark",night))
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        root=FrameLayout(this)
        setContentView(root)
        root.viewTreeObserver.addOnGlobalLayoutListener {
            if(page=="home" && ::art.isInitialized) {
                val keyboard = if(Build.VERSION.SDK_INT>=30)
                    root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                else root.height < resources.displayMetrics.heightPixels * .76f
                val compact = keyboard && taskView.hasFocus()
                if(compactInput!=compact) {
                    compactInput=compact
                    art.visibility=if(compact) View.GONE else View.VISIBLE
                    title.visibility=if(compact) View.GONE else View.VISIBLE
                    caption.visibility=if(compact) View.GONE else View.VISIBLE
                    if(!compact) (homeBody?.parent as? ScrollView)?.post {
                        (homeBody?.parent as? ScrollView)?.scrollTo(0,0)
                    }
                }
            }
        }
        if(Build.VERSION.SDK_INT>=30) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { v,i ->
                val b=i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(b.left,b.top,b.right,b.bottom)
                i
            }
            root.requestApplyInsets()
        }
        client=SkydiveClient(this) { msg -> runOnUiThread { if(!isDestroyed) { lastNotice=msg.take(52); refresh() } } }
        SkydiveRuntime.bind(client)
        SkydiveRuntime.addStatusListener(observer)
        home()
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),4102)
    }
    private fun screen(name:String):LinearLayout {
        hideKeyboard()
        page=name
        if(name=="连接设置") window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        lastState=""
        root.removeAllViews()
        val top=if(name=="home") colors.sky else colors.page
        window.statusBarColor=if(Build.VERSION.SDK_INT>=30) Color.TRANSPARENT else top
        window.navigationBarColor=colors.page
        if(Build.VERSION.SDK_INT>=30) {
            val flags=android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if(colors.night) 0 else flags,flags)
        } else window.decorView.systemUiVisibility=if(colors.night) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        root.background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(top,colors.page,colors.page))
        val canvas=column().apply { isFocusableInTouchMode=true;setPadding(0,dp(6),0,dp(20)) }
        val scroll=ScrollView(this).apply {
            isFillViewport=true; isVerticalScrollBarEnabled=false
            addView(canvas,FrameLayout.LayoutParams(match,wrap))
        }
        val width=if(resources.configuration.screenWidthDp>560) dp(560) else match
        root.addView(scroll,FrameLayout.LayoutParams(width,match,Gravity.CENTER_HORIZONTAL))
        canvas.requestFocus()
        return canvas
    }
    private fun home() {
        val body=screen("home")
        homeBody=body
        compactInput=false
        val bar=row().apply {
            setPadding(dp(22),0,dp(10),0)
            put(label("Skydive",24,colors.ink,true).apply {
                letterSpacing=-.035f;typeface=Typeface.create("sans-serif",Typeface.BOLD)
            },0,wrap,weight=1f)
            put(icon(if(colors.night) "sun" else "moon",if(colors.night) "切换浅色" else "切换深色"){
                draft=taskView.text.toString();autoStart=auto.isChecked
                colors=Palette(!colors.night);prefs.edit().putBoolean("dark",colors.night).apply();home()
            },dp(48),dp(48))
            put(icon("tune","连接设置"){ remember();settings() },dp(48),dp(48))
        }
        body.put(bar)
        art=FlightArt(this,colors)
        val height=resources.configuration.screenHeightDp
        body.put(art,match,dp((height-693).coerceIn(82,132)),6)
        title=label("",25,colors.ink,true).apply { gravity=Gravity.CENTER;paint.isFakeBoldText=true;accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE }
        caption=label("",14,colors.sub).apply { gravity=Gravity.CENTER;setPadding(dp(18),0,dp(18),0) }
        body.put(title,top=4);body.put(caption,top=7)
        latest=label("",16,Color.WHITE).apply {
            setPadding(dp(15),dp(10),dp(15),dp(10))
            background=shape(Color.BLACK,16)
            visibility=View.GONE
        }
        body.addView(latest,lp(wrap,wrap).apply {setMargins(dp(18),dp(10),dp(18),0);gravity=Gravity.CENTER_HORIZONTAL})
        val content=column().apply { setPadding(dp(18),0,dp(18),0) }
        body.put(content,top=15)
        val composer=column().apply {
            background=shape(colors.panel,22)
            setPadding(dp(16),dp(12),dp(16),dp(16))
        }
        content.put(composer)
        taskView=textField(draft,"想让 Skydive 做什么？").apply {
            background=null
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(false);minLines=2;maxLines=5;setHorizontallyScrolling(false)
            textSize=18f;gravity=Gravity.TOP or Gravity.START
            setLineSpacing(dp(2).toFloat(),1f)
            setPadding(dp(3),dp(7),dp(3),dp(4))
            minHeight=dp(69)
            setOnTouchListener { v,e ->
                if(v.canScrollVertically(1)||v.canScrollVertically(-1)) v.parent.requestDisallowInterceptTouchEvent(e.actionMasked!=android.view.MotionEvent.ACTION_UP)
                false
            }
        }
        composer.put(taskView)
        auto=Switch(this).apply {
            text="连接后自动发送";textSize=14f;setTextColor(colors.sub);isChecked=autoStart
            minHeight=dp(48);gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(3),0,0,0)
            val states=arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf())
            thumbTintList=ColorStateList(states,intArrayOf(colors.link,colors.sub))
            trackTintList=ColorStateList(states,intArrayOf(colors.color("#B4D0FF","#395B94"),colors.line))
            setOnCheckedChangeListener { _,checked -> autoStart=checked;prefs.edit().putBoolean("autoSend",checked).apply() }
        }
        composer.put(auto)
        val actions=row()
        mainAction=button("开始会话").apply { setOnClickListener { submit() } }
        stop=button("结束",false).apply {
            setOnClickListener { client.close(true);lastNotice="";refresh() }
        }
        actions.put(mainAction,0,wrap,weight=1f)
        actions.addView(stop,lp(wrap,wrap).apply { leftMargin=dp(10) })
        composer.put(actions,top=5)
        val tools=column().apply { setPadding(dp(4),0,dp(4),0) }
        content.put(tools,top=16)
        fun item(symbol:String,name:String,click:()->Unit):TextView {
            val value=label("",14,colors.sub)
            val line=row().apply {
                minimumHeight=dp(50);background=ripple(Color.TRANSPARENT,12);isFocusable=true
                setPadding(dp(4),dp(8),0,dp(8))
                put(label(name,16).apply {
                    setCompoundDrawablesWithIntrinsicBounds(Glyph(symbol,colors.sub,dp(22)),null,null,null)
                    compoundDrawablePadding=dp(12)
                },0,wrap,weight=1f)
                put(value,wrap,wrap)
                space(5)
                put(ImageView(this@MainActivity).apply {setImageDrawable(Glyph("next",colors.sub,dp(17)))},dp(18),dp(22))
                setOnClickListener { click() }
            }
            if(tools.childCount>0) tools.addView(View(this).apply { setBackgroundColor(colors.line) },lp(match,1).apply {leftMargin=dp(38)})
            tools.put(line)
            return value
        }
        val style=row()
        style.put(label("悬浮窗",16).apply {
            setCompoundDrawablesWithIntrinsicBounds(Glyph("float",colors.sub,dp(22)),null,null,null)
            compoundDrawablePadding=dp(12);setPadding(dp(4),0,0,0)
        },0,wrap,weight=1f)
        fun choice(text:String,cloud:Boolean):TextView {
            val v=label(text,14,colors.link,true).apply {
                gravity=Gravity.CENTER
                setOnClickListener {toggleOverlay(cloud)}
            }
            style.put(v,dp(72),dp(48))
            return v
        }
        cloudChoice=choice("云朵",true)
        style.space(6)
        floating=choice("胶囊",false)
        tools.put(style)
        val fpsRow=row().apply {
            setPadding(dp(4),dp(4),0,dp(4))
            put(label("画面上限",16).apply{
                setCompoundDrawablesWithIntrinsicBounds(Glyph("wave",colors.sub,dp(22)),null,null,null)
                compoundDrawablePadding=dp(12)
            },0,wrap,weight=1f)
        }
        val capWidth = dp(if (resources.configuration.screenWidthDp < 360) 48 else 58)
        val caps = VideoAdmission.frameCaps.associateWith { fps ->
            label("$fps 帧",14,colors.link,true).apply {
                gravity=Gravity.CENTER
                contentDescription="自适应，最高每秒 $fps 帧"
                fpsRow.space(6)
                fpsRow.put(this,capWidth,dp(48))
            }
        }
        fun showCap(){
            caps.forEach { (fps,btn) ->
                val selected = client.frameCap == fps
                btn.isSelected=selected
                btn.setTextColor(if(selected)Color.WHITE else colors.link)
                btn.background=ripple(if(selected)colors.action else colors.panel,14)
            }
        }
        caps.forEach { (fps,btn) ->
            btn.setOnClickListener {
                client.chooseFrameCap(fps)
                showCap()
            }
        }
        showCap()
        tools.put(fpsRow)
        lateinit var speedLabel:TextView
        speedLabel=item("speed","鼠标速度"){speedPicker(speedLabel)}
        speedLabel.text=PointerSpeed.current.title
        speedLabel.setTextColor(colors.link)
        inferenceLabel=item("plane","模型速度"){
            val why=when(modelPlan){
                "Plus","Free","Business","Enterprise"->"当前账号为 $modelPlan。官方 Fastest 仅对 Pro 500 开放。"
                "未知"->"尚未确认套餐。请点击下方 Skydive 额度刷新。"
                else->"当前套餐为 $modelPlan。尚未确认这个账号可用的 Fastest 模型标识。"
            }
            android.app.AlertDialog.Builder(this)
                .setTitle("模型速度")
                .setMessage("默认 · sd-fast\n\n$why\n\n鼠标速度只影响本机手势，调快鼠标不会切换模型。")
                .setPositiveButton("知道了",null).show()
        }
        inferenceLabel.text=if(modelPlan=="未知") "默认" else "默认 · $modelPlan"
        lateinit var effortLabel: TextView
        fun showEffort() {
            effortLabel.text = if(prefs.getBoolean("quickReasoning",false)) "轻量 · low" else "原设置 · xhigh"
            effortLabel.setTextColor(colors.link)
        }
        effortLabel=item("speed","推理强度") {
            if (SkydiveRuntime.status!="idle" || grantPending) {
                message("请先结束会话，再切换推理强度")
            } else {
                fun choose(quick: Boolean) {
                    prefs.edit().putBoolean("quickReasoning",quick).apply()
                    showEffort()
                }
                android.app.AlertDialog.Builder(this)
                    .setTitle("推理强度")
                    .setMessage("轻量适合连续操作，可能降低复杂任务的准确率。只调整新会话的推理请求，保留当前模型和套餐。实际效果取决于服务端。")
                    .setPositiveButton("轻量 · low") { _,_ -> choose(true) }
                    .setNegativeButton("原设置 · xhigh") { _,_ -> choose(false) }.show()
            }
        }
        showEffort()
        lateinit var muteLabel: TextView
        fun showMute() {
            muteLabel.text=if(prefs.getBoolean("startMuted",false)) "静音" else "开启"
        }
        muteLabel=item("wave","会话开始时的麦克风") {
            prefs.edit().putBoolean("startMuted",!prefs.getBoolean("startMuted",false)).apply()
            showMute()
            if(SkydiveRuntime.status!="idle") message("新设置将在下次会话生效")
        }
        showMute()
        allowance=item("wave","Skydive 额度"){checkQuota(true)}.apply {
            gravity=Gravity.END
            textAlignment=View.TEXT_ALIGNMENT_GRAVITY
            maxWidth=dp(176)
            setLineSpacing(dp(3).toFloat(),1f)
            contentDescription=null
        }
        checkQuota()
        access=item("access","无障碍服务"){startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))}
        refresh()
    }
    private fun speedPicker(value:TextView) {
        val dialog=android.app.Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val options=column().apply {
            background=shape(colors.panel,22)
            setPadding(dp(12),dp(19),dp(12),dp(13))
            put(label("鼠标速度",20,colors.ink,true).apply{setPadding(dp(12),0,0,dp(12))})
        }
        for(speed in PointerSpeed.entries){
            val selected=speed==PointerSpeed.current
            val line=row().apply{
                setPadding(dp(12),dp(13),dp(12),dp(13))
                background=ripple(if(selected)colors.field else Color.TRANSPARENT,14)
                isFocusable=true
                isSelected=selected
            }
            val pair=column().apply{
                put(label("${speed.title}   ${speed.english}",16,if(selected)colors.link else colors.ink,true))
                put(label(speed.help,13,colors.sub),top=5)
            }
            line.put(pair,0,wrap,weight=1f)
            line.put(ImageView(this).apply {
                if(selected)setImageDrawable(Glyph("check",colors.link,dp(22)))
            },dp(26),dp(28))
            line.setOnClickListener {
                PointerSpeed.choose(this,speed)
                value.text=speed.title
                message("鼠标速度已切为${speed.title}，下个动作生效")
                dialog.dismiss()
            }
            options.put(line)
        }
        dialog.setContentView(ScrollView(this).apply{addView(options)})
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setLayout(minOf(resources.displayMetrics.widthPixels-dp(36),dp(410)),wrap)
    }
    private fun remember() {
        draft=taskView.text.toString()
        autoStart=auto.isChecked
    }
    private fun refresh() {
        if(page!="home" || !::mainAction.isInitialized) return
        val state=SkydiveRuntime.status
        val active=state!="idle"
        val busy=state=="connecting" || grantPending
        val bound=SkydiveAccessibilityService.isConnected()
        val missing=token.isBlank()||account.isBlank()
        val overlay=FloatingOverlayService.visible
        val key="${FloatingOverlayService.cloudMode}/${SkydiveRuntime.revision}/$state/$grantPending/$bound/$missing/$overlay/$lastNotice/${ScreenFrameBus.capturing}/${SkydiveRuntime.micMuted}"
        if(key==lastState) return
        lastState=key
        art.connected=active
        title.text=when {
            grantPending -> "等待授权"
            busy -> "正在连接…"
            active -> "会话进行中"
            missing -> "连接你的账号"
            !bound -> "开启无障碍服务"
            else -> "准备就绪"
        }
        caption.text=when {
            grantPending -> "请在系统弹窗中确认共享范围"
            busy -> "正在建立实时连接"
            active && !bound -> "无障碍已断开，点下方服务重新开启"
            active && state=="sending" -> "任务已发送，等待确认"
            active && !ScreenFrameBus.capturing -> "当前没有共享屏幕"
            active && SkydiveRuntime.micMuted -> "正在共享屏幕，麦克风已静音"
            active -> "正在共享屏幕，可随时追加任务"
            missing -> "在连接设置中填写账号信息"
            !bound -> "允许 Skydive 执行点击和输入"
            lastNotice.isNotBlank() -> lastNotice
            else -> "输入任务，开始控制这台设备"
        }
        mainAction.text=when {
            busy -> "请稍候…"
            active -> "发送任务"
            missing -> "连接设置"
            !bound -> "打开无障碍设置"
            else -> "开始会话"
        }
        mainAction.isEnabled=!busy
        mainAction.alpha=if(busy) .62f else 1f
        stop.visibility=if(active) View.VISIBLE else View.GONE
        auto.visibility=if(active) View.GONE else View.VISIBLE
        val small=FloatingOverlayService.cloudMode
        fun select(v:TextView,yes:Boolean,name:String){
            v.text=if(yes) "隐藏$name" else name
            v.background=ripple(if(yes)colors.action else colors.panel,14)
            v.setTextColor(if(yes)Color.WHITE else colors.link)
        }
        select(cloudChoice,overlay&&small,"云朵")
        select(floating,overlay&&!small,"胶囊")
        latest.text=SkydiveRuntime.reply
        latest.visibility=if(latest.text.isNotEmpty()&&!overlay)View.VISIBLE else View.GONE
        homeBody?.setPadding(0,dp(6),0,dp(if(overlay) 98 else 20))
        access.text=if(bound) "已连接" else "未连接"
        access.setTextColor(if(bound) colors.good else colors.warn)
    }
    private fun section(name:String):LinearLayout {
        val panel=screen(name)
        val toolbar=row().apply {
            setPadding(dp(6),0,dp(12),0)
            put(icon("back","返回主页"){home()},dp(48),dp(48))
            put(label(name,21,colors.ink,true),0,wrap,weight=1f)
        }
        panel.put(toolbar)
        return column().apply {
            setPadding(dp(21),0,dp(21),0)
            panel.put(this,top=12)
        }
    }
    private fun settings() {
        val fields=section("连接设置")
        if(SkydiveRuntime.status!="idle") {
            fields.put(label("会话结束后才能修改账号信息。",15,colors.sub),top=14)
            fields.put(button("返回会话").apply { setOnClickListener {home()} },top=22)
            return
        }
        fun field(name:String, value:String,hint:String,secret:Boolean=false):EditText {
            fields.put(label(name,14,colors.sub,true),top=17)
            return textField(value,hint,secret).also { fields.put(it,top=8) }
        }
        val t=field("访问令牌",token,"输入访问令牌",true)
        val a=field("账号 ID",account,"输入账号 ID",true)
        fields.put(label("凭据加密保存在本机。请勿向他人提供令牌。",13,colors.sub),top=10)
        val advanced=column()
        val more=label("高级选项",16,colors.ink,true).apply {
            gravity=Gravity.CENTER_VERTICAL;minHeight=dp(52)
            background=ripple(Color.TRANSPARENT,12);isFocusable=true
            setCompoundDrawablesWithIntrinsicBounds(null,null,Glyph("next",colors.sub,dp(18)),null)
            setOnClickListener {
                val show=advanced.visibility==View.GONE
                advanced.visibility=if(show) View.VISIBLE else View.GONE
                setCompoundDrawablesWithIntrinsicBounds(null,null,Glyph(if(show)"up" else "next",colors.sub,dp(18)),null)
            }
        }
        fields.put(more,top=16)
        fields.put(advanced)
        fun option(name:String,value:String,hint:String):EditText {
            advanced.put(label(name,14,colors.sub,true),top=10)
            return textField(value,hint).also {advanced.put(it,top=7)}
        }
        val pl=option("平台标识",platform,"windows")
        val pr=option("HTTP 代理",proxy,"留空时使用手机网络")
        val ch=option("数据通道",channel,"data")
        advanced.visibility=View.GONE
        fields.put(button("保存设置").apply { setOnClickListener {
            if(t.text.isBlank() || a.text.isBlank()) {
                val target=if(t.text.isBlank()) t else a
                target.error="请填写此项";target.requestFocus()
                return@setOnClickListener
            }
            val encrypted=runCatching {
                AccountStore.encrypt(t.text.toString().trim(),a.text.toString().trim())
            }.getOrElse {
                message("本机无法加密凭据，设置未保存")
                return@setOnClickListener
            }
            prefs.edit().putString(AccountStore.PREF,encrypted)
                .putString("proxy",pr.text.toString().trim()).putString("platform",pl.text.toString().trim().ifBlank{"windows"})
                .putString("label",ch.text.toString().trim().ifBlank{"data"}).apply()
            readConfig();quotaText="";modelPlan="未知";home()
            message(if(SkydiveRuntime.status=="idle") "设置已保存" else "设置将在下次会话生效")
        } },top=20)
        fields.put(label("Skydive  0.8.9",13,colors.sub).apply {gravity=Gravity.CENTER},top=32)
    }
    private fun toggleOverlay(cloud:Boolean) {
        val intent=Intent(this,FloatingOverlayService::class.java)
        if(FloatingOverlayService.visible && FloatingOverlayService.cloudMode==cloud) {
            stopService(intent)
        } else if(!Settings.canDrawOverlays(this)) {
            message("请允许 Skydive 显示在其他应用上层")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:$packageName")))
        } else {
            hideKeyboard()
            startForegroundService(intent.putExtra("cloud",cloud))
        }
        root.postDelayed({refresh()},180)
    }
    private fun clearAccepted(sent:String) {
        if(draft==sent) draft=""
        if(taskView.text.toString()==sent) taskView.setText("")
    }
    private fun submit() {
        if(grantPending) return
        remember()
        hideKeyboard()
        if(SkydiveRuntime.status!="idle") {
            if(SkydiveRuntime.status=="connecting") return
            if(draft.isBlank()) { taskView.error="请输入任务";taskView.requestFocus();return }
            val sent=draft
            client.sendTypedInput(sent.trim()) { clearAccepted(sent) }
            return
        }
        if(token.isBlank()||account.isBlank()) {settings();return}
        if(!SkydiveAccessibilityService.isConnected()) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));return
        }
        lastNotice=""
        prefs.edit().putBoolean("autoSend",autoStart).apply()
        grantPending=true
        refresh()
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),reqMic)
        else capture()
    }
    private fun capture() {
        val m=getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(m.createScreenCaptureIntent(),reqScreen)
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==reqMic) {
            if(grantResults.firstOrNull()!=PackageManager.PERMISSION_GRANTED) message("未授权麦克风，语音输入不可用")
            capture()
        }
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=reqScreen) return
        grantPending=false
        if(resultCode!=RESULT_OK || data==null) {
            lastNotice="已取消屏幕共享，未开始会话"
            refresh()
            return
        }
        ScreenCaptureService.start(this,resultCode,data)
        val sent=draft
        client.onInitialAccepted={clearAccepted(sent)}
        client.start(token,account,sent,platform,autoStart,proxy,channel)
    }
    override fun onResume() {super.onResume();root.post(tick);if(::allowance.isInitialized && page=="home")checkQuota()}
    override fun onPause() {
        if (SkydiveRuntime.status != "idle") ScreenFrameBus.transition()
        root.removeCallbacks(tick)
        super.onPause()
    }
    override fun onBackPressed() {if(page!="home") home() else super.onBackPressed()}
    override fun onConfigurationChanged(newConfig:Configuration) {
        super.onConfigurationChanged(newConfig)
        if(page=="home") {remember();home()}
    }
    override fun onDestroy() {
        SkydiveRuntime.removeStatusListener(observer)
        if(SkydiveRuntime.client===client) {
            ScreenCaptureService.stop(this)
            client.close(false)
            SkydiveRuntime.bind(null)
        }
        super.onDestroy()
    }
}
