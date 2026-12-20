package app.skydive.companion

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.CapturerObserver
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SkydiveClient(
    context: Context,
    private val onDisconnect: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var http: OkHttpClient = buildHttp(null)
    private var decoder=ReplyDecoder()
    fun microphoneOn()=sessionCreated && !closed && !SkydiveRuntime.micMuted && fakeAudioTrack?.enabled()==true
    fun quota(token:String,account:String,proxy:String,show:(String,String)->Unit) {
        Thread {
            var tier="未知"
            val result=runCatching {
                // The bare usage endpoint may return a different set of windows.
                val req=Request.Builder().url("https://chatgpt.com/backend-api/wham/usage?source=skydive")
                    .header("Authorization","Bearer $token").header("ChatGPT-Account-ID",account)
                    .cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
                    .header("User-Agent","Skydive/1.0 (windows) SkydiveEvents/1").build()
                buildHttp(proxy).newBuilder().followRedirects(false).callTimeout(12,TimeUnit.SECONDS).build().newCall(req).execute().use { res ->
                    if(!res.isSuccessful) return@use "额度查询失败 · HTTP ${res.code}"
                    if(res.request.url.queryParameter("source")!="skydive") return@use "未确认额度来源"
                    val payload=JSONObject(res.body?.string().orEmpty())
                    tier=when(payload.optString("plan_type").lowercase(Locale.ROOT)){
                        "plus"->"Plus"
                        "pro"->"Pro"
                        "pro_500","pro500"->"Pro 500"
                        "free"->"Free"
                        "business","team"->"Business"
                        "enterprise"->"Enterprise"
                        else->"未知"
                    }
                    SkydiveUsage.describe(payload)
                }
            }.getOrDefault("额度查询失败，点此重试")
            mainHandler.post{show(result,tier)}
        }.start()
    }

    private fun buildHttp(proxySpec: String?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
        if (!proxySpec.isNullOrBlank()) {
            val parts = proxySpec.trim().split(":", limit = 2)
            if (parts.size == 2) {
                val port = parts[1].trim().toIntOrNull()
                if (port != null && port in 1..65535) {
                    builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(parts[0].trim(), port)))
                }
            }
        }
        return builder.build()
    }

    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var audioManager: AudioManager? = null
    private var dataChannel: DataChannel? = null
    private var sessionId: String? = null
    private var platform: String = "windows"
    private var pendingTask: String = ""
    private var dataChannelLabel: String = "data"
    private val commandExecutor = Executors.newSingleThreadExecutor()
    private var fakeVideoSource: VideoSource? = null
    private var fakeVideoTrack: VideoTrack? = null
    private var fakeAudioSource: AudioSource? = null
    private var fakeAudioTrack: AudioTrack? = null
    private var fakeVideoObserver: CapturerObserver? = null
    private var autoSend: Boolean = true
    private var sessionCreated = false
    private var pendingTaskSent = false
    private var iceComplete = false
    private var offerSent = false
    @Volatile private var closed = false
    @Volatile private var generation = 0L
    private data class PendingInput(val number: Int, val onAccepted: (() -> Unit)?)
    private val waiting = mutableMapOf<String, PendingInput>()
    var onInitialAccepted: (() -> Unit)? = null
    private var memory: SessionMemory? = null
    private var serial = 0
    private var readyCount = 0
    private var seenCommands = mutableSetOf<String>()
    private var gate=FreshActionGate()
    private var videoSender:org.webrtc.RtpSender?=null
    private var admission = VideoAdmission()
    private var offerAt = -1L
    private var openedAt = -1L
    // Main-thread batch. Never hold a command result while waiting for telemetry.
    private val pendingMetrics = ArrayList<JSONObject>()
    private val flushMetrics = Runnable { emitMetrics() }

    private fun emitMetrics() {
        mainHandler.removeCallbacks(flushMetrics)
        if (pendingMetrics.isEmpty()) return
        val batch = JSONArray()
        pendingMetrics.forEach { batch.put(it) }
        pendingMetrics.clear()
        if (!sessionCreated || closed || SkydiveRuntime.client !== this) return
        sendJson(JSONObject().put("type","telemetry.report")
            .put("event_id",uuid()).put("records",batch))

    }

    private fun queueMetric(record: JSONObject) {
        if (pendingMetrics.isEmpty()) mainHandler.postDelayed(flushMetrics,1000)
        pendingMetrics.add(record)
        if (pendingMetrics.size >= 32) emitMetrics()
    }

    private fun timedRecord(type: String, data: JSONObject, observed: Long): JSONObject =
        JSONObject().put("type",type).put("data",data).put("observed_at_ntp_ms",observed)

    private var effort = "xhigh"
    private var startMuted = false
    private val settings by lazy { appContext.getSharedPreferences("skydive_settings",Context.MODE_PRIVATE) }
    var frameCap=if(appContext.getSharedPreferences("skydive_settings",Context.MODE_PRIVATE).getInt("fpsLimit",30)==15)15 else 30
        private set
    fun chooseFrameCap(value:Int) {
        frameCap=if(value==15)15 else 30
        appContext.getSharedPreferences("skydive_settings",Context.MODE_PRIVATE).edit().putInt("fpsLimit",frameCap).apply()
        setRate()
    }
    private fun setRate() {
        val sender = videoSender ?: return
        val budget = admission.budget(frameCap)
        ScreenFrameBus.pressure(admission.level, budget.fps)
        runCatching {
            val params = sender.parameters
            for (encoding in params.encodings) {
                // Lower capture pressure first without choking the pacer on a
                // transient keyframe burst when no loss is observed.
                encoding.maxBitrateBps = admission.senderBitrateBps(frameCap)
                encoding.maxFramerate = budget.fps
            }
            sender.setParameters(params)

        }
    }

    private fun sampleNetwork(epoch: Long) {
        val connection = pc ?: return
        if (!current(epoch) || videoSender == null) return
        val state = admission
        connection.getStats { report ->
            mainHandler.post {
                if (!current(epoch) || pc !== connection || state !== admission) return@post
                mainHandler.postDelayed({ if (current(epoch)) sampleNetwork(epoch) }, 100)
                val stats = report.statsMap
                val video = stats.values.firstOrNull {
                    it.type == "outbound-rtp" && (it.members["kind"] ?: it.members["mediaType"]) == "video"
                } ?: return@post
                val selected = stats.values.firstOrNull { it.type == "transport" }
                    ?.members?.get("selectedCandidatePairId") as? String
                val pair = selected?.let { stats[it] } ?: stats.values.firstOrNull {
                    it.type == "candidate-pair" && it.members["nominated"] == true && it.members["state"] == "succeeded"
                }
                val capacity = (pair?.members?.get("availableOutgoingBitrate") as? Number)?.toLong() ?: -1L
                val count = (video.members["packetsSent"] as? Number)?.toLong() ?: return@post
                val delay = (video.members["totalPacketSendDelay"] as? Number)?.toDouble() ?: return@post
                val encoded = (video.members["framesEncoded"] as? Number)?.toLong() ?: -1L
                val remote = (video.members["remoteId"] as? String)?.let { stats[it] }
                    ?: stats.values.firstOrNull { it.type == "remote-inbound-rtp" && it.members["localId"] == video.id }
                val lost = (remote?.members?.get("fractionLost") as? Number)?.toDouble()
                val loss = lost?.let { (it * 10_000).toInt() } ?: -1
                val bitrateBefore = state.senderBitrateBps(frameCap)
                val changed = state.sample(video.id, count, delay, encoded, capacity, loss)
                ScreenFrameBus.queueFeedback(state.delayMs)

                if (changed || bitrateBefore != state.senderBitrateBps(frameCap)) setRate()
            }
        }
    }

    private fun current(epoch: Long) = !closed && generation == epoch && SkydiveRuntime.client === this

    private fun notice(msg: String) {
        android.widget.Toast.makeText(appContext, msg, android.widget.Toast.LENGTH_LONG).show()
    }

    private fun disconnected(reason: String) {
        if (closed) return
        onDisconnect(reason)
        notice(reason)
        close(false)
    }

    fun start(token: String, accountId: String, taskText: String, platform: String, autoSend: Boolean, proxySpec: String = "", label: String = "data") {
        mainHandler.post {
            generation++
            decoder=ReplyDecoder()
            SkydiveAccessibilityService.instance?.resetPointer()
            waiting.clear()
            serial = 0
            readyCount = 0
            seenCommands = mutableSetOf()
            gate=FreshActionGate()
            admission = VideoAdmission()
            pendingMetrics.clear()
            mainHandler.removeCallbacks(flushMetrics)
            offerAt = -1L
            openedAt = -1L
            effort = if (settings.getBoolean("quickReasoning",false)) "low" else "xhigh"
            startMuted = settings.getBoolean("startMuted",false)
            cleanup()
            memory = SessionMemory()
            http = buildHttp(proxySpec)
            dataChannelLabel = label.ifBlank { "data" }
            SkydiveRuntime.micMuted = false
            closed = false
            this.platform = platform.ifBlank { "windows" }
            pendingTask = taskText
            this.autoSend = autoSend
            lastToken = token
            lastAccount = accountId
            pendingToken = token
            pendingAccount = accountId
            sessionId = null
            sessionCreated = false
            pendingTaskSent = false
            iceComplete = false
            offerSent = false
            ensureWebRtcInitialized()
            SkydiveRuntime.setStatus("connecting")
            startPeerConnection(token, accountId)
            val epoch = generation
            mainHandler.postDelayed({
                if (current(epoch) && !sessionCreated) disconnected("等待建立会话超时，请重试")
            }, 45000)
        }
    }

    fun sendTypedInput(text: String, onAccepted: (() -> Unit)? = null): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (text.isBlank()) return false
        if (!current(generation) || !sessionCreated) {
            notice(if (!closed && SkydiveRuntime.status == "connecting") "正在连接，请稍后重试" else "会话未连接，请回到应用开始会话")
            return false
        }
        if (!SkydiveAccessibilityService.isConnected()) {
            notice("无障碍未连接，请在系统设置中重新开启 Skydive 后再发")
            return false
        }
        val id = uuid()
        val event = JSONObject().put("type", "input.text.append")
            .put("event_id", id).put("submission_id", id)
            .put("source", "typed").put("text", text)
        if (!sendJson(event)) {
            if (dataChannel?.state() != DataChannel.State.OPEN) disconnected("数据通道已断开，请重新开始会话")
            else notice("发送失败，请重试")
            return false
        }
        decoder=ReplyDecoder()
        SkydiveRuntime.publish(SkyReply(""))
        val n = ++serial
        val epoch = generation
        waiting[id] = PendingInput(n, onAccepted)
        SkydiveRuntime.setStatus("sending")
        mainHandler.postDelayed({
            if (current(epoch) && waiting.containsKey(id)) {
                notice("第 $n 条 10 秒内未获服务端确认，请查看连接状态")
            }
        }, 10000)
        return true
    }

    fun setMicMuted(muted: Boolean): Boolean {
        val track = fakeAudioTrack ?: return false
        return try {
            track.setEnabled(!muted)
            track.setVolume(if (muted) 0.0 else 1.0)
            SkydiveRuntime.micMuted = muted
            true
        } catch (e: Exception) {
            false
        }
    }

    fun close(sendCloseEvent: Boolean = true) {
        val doClose = {
            if (!closed) {
                if (sendCloseEvent) emitMetrics()
                mainHandler.removeCallbacks(flushMetrics)
                pendingMetrics.clear()
                closed = true
                fakeVideoObserver?.let { ScreenFrameBus.unsubscribe(it) }
                if (SkydiveRuntime.client === this) SkydiveAccessibilityService.instance?.resetPointer()
                if (sendCloseEvent && dataChannel != null && sessionCreated) {
                    val event = JSONObject()
                        .put("type", "session.close")
                        .put("event_id", uuid())
                    sendJson(event)
                }
                sessionCreated = false
                waiting.clear()
                if (SkydiveRuntime.client === this) {
                    SkydiveRuntime.setStatus("idle")
                    ScreenCaptureService.stop(appContext)
                }
                val epoch = generation
                mainHandler.postDelayed({ if (generation == epoch && closed) cleanup() }, 700)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) doClose() else mainHandler.post(doClose)
    }

    private fun ensureWebRtcInitialized() {
        synchronized(Companion) {
            if (!initialized) {
                val options = PeerConnectionFactory.InitializationOptions.builder(appContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
                PeerConnectionFactory.initialize(options)
                initialized = true
            }
        }
    }

    private fun startPeerConnection(token: String, accountId: String) {
        try {
            val egl = EglBase.create()
            eglBase = egl
            val pcOptions = PeerConnectionFactory.Options().apply {
                // Let Android's default routing (including the active VPN) carry WebRTC sockets.
                // Without this, Chromium's network monitor binds sockets to the Wi-Fi network,
                // bypassing Android VPN and making ICE fail when a VPN is connected.
                disableNetworkMonitor = true
            }
            val f = PeerConnectionFactory.builder()
                .setOptions(pcOptions)
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
                .createPeerConnectionFactory()
            factory = f

            val rtcConfig = PeerConnection.RTCConfiguration(ArrayList())
            val connection = f.createPeerConnection(rtcConfig, pcObserver(generation))
            if (connection == null) {
                disconnected("无法建立实时连接")
                return
            }
            pc = connection


            setupMediaTracks(connection)

            // Create the data channel used for all Skydive v1 JSON events.
            val dcInit = DataChannel.Init().apply { negotiated = true; id = 0 }
            val dc = connection.createDataChannel(dataChannelLabel, dcInit)
            if (dc == null) {
                disconnected("无法创建数据通道")
                return
            }
            dataChannel = dc
            dc.registerObserver(dataChannelObserver(dc, generation))
            val constraints = org.webrtc.MediaConstraints()
            offerAt = SystemClock.elapsedRealtime()
            connection.createOffer(object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription?) {
                    if (sdp == null) { mainHandler.post { if(connection===pc) disconnected("未生成连接请求") }; return }
                    val patched = SdpPatcher.forceSendRecv(sdp.description)
                    mainHandler.post {
                        if (connection !== pc || closed) return@post
                        connection.setLocalDescription(localSetObserver(generation), SessionDescription(sdp.type, patched))
                    }
                }
                override fun onSetSuccess() {}
                override fun onCreateFailure(error: String?) { mainHandler.post { if(connection===pc) disconnected("生成连接请求失败") } }
                override fun onSetFailure(error: String?) { mainHandler.post { if(connection===pc) disconnected("配置本机连接失败") } }
            }, constraints)

            // If ICE gathering takes too long, still try with whatever candidates are in the SDP.
            mainHandler.postDelayed({
                if (connection === pc && !offerSent && !closed) {
                    iceComplete = true
                    maybePostOffer(token, accountId)
                }
            }, 3000)
        } catch (e: Exception) {
            disconnected("启动 WebRTC 出错：${e.javaClass.simpleName}")
        }
    }

    private fun localSetObserver(epoch: Long) = object : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription?) {}
        override fun onSetSuccess() {
            mainHandler.post {
                if (!current(epoch)) return@post
                mainHandler.postDelayed({
                    if (current(epoch) && !offerSent) {
                        iceComplete = true
                        maybePostOffer(lastToken, lastAccount)
                    }
                }, 2000)
            }
        }
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) { mainHandler.post { if(current(epoch)) disconnected("连接协商失败") } }
    }

    private var pendingToken: String = ""
    private var pendingAccount: String = ""

    private fun maybePostOffer(token: String, accountId: String) {
        if (offerSent || closed) return
        if (!iceComplete) return
        val local = pc?.localDescription ?: return
        offerSent = true
        pendingToken = token
        pendingAccount = accountId
        postOfferLater(local.description)
    }

    private fun postOfferLater(offerSdp: String) {
        if (closed) return
        val epoch = generation
        val requestedEffort = effort
        val token = pendingToken.ifBlank { lastToken }
        val account = pendingAccount.ifBlank { lastAccount }
        if (token.isBlank() || account.isBlank()) {
            return
        }
        Thread {
            try {
                val body = buildRequestJson(offerSdp, requestedEffort)
                val request = Request.Builder()
                    .url("https://chatgpt.com/realtime/sd")
                    .header("Authorization", "Bearer $token")
                    .header("Chatgpt-Account-Id", account)
                    .header("User-Agent", "Skydive/1.0 (windows) SkydiveEvents/1")
                    .header("Accept-Language", "en")
                    .post(body.toRequestBody(JSON_MEDIA))
                    .build()
                http.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        mainHandler.post {
                            if (current(epoch)) {
                                val detail = if (requestedEffort == "low" && response.code in listOf(400,422))
                                    "，可切回原推理强度重试" else ""
                                disconnected("连接失败（HTTP ${response.code}）$detail")
                            }
                        }
                        return@use
                    }
                    val root = JSONObject(text)
                    val sid = root.optJSONObject("session")?.optString("id").orEmpty()
                    val answer = root.optJSONObject("transport")?.optString("sdp").orEmpty()
                    mainHandler.post {
                        if (!current(epoch)) return@post
                        if (answer.isBlank()) {
                            disconnected("服务器响应中没有 transport.sdp")
                            return@post
                        }
                        sessionId = sid
                        applyAnswer(answer)
                    }
                }
            } catch (e: Exception) {
                mainHandler.post { if (current(epoch)) disconnected("网络错误：${e.javaClass.simpleName}") }
            }
        }.start()
    }

    private var lastToken: String = ""
    private var lastAccount: String = ""

    private fun applyAnswer(answerSdp: String) {
        val connection = pc ?: return
        val answer = SessionDescription(SessionDescription.Type.ANSWER, answerSdp)
        connection.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {}
            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String?) {}
            override fun onSetFailure(error: String?) { mainHandler.post { if (connection === pc) disconnected("设置远端描述失败") } }
        }, answer)
    }

    private fun buildRequestJson(offerSdp: String, requestedEffort: String): String {
        val keys = JSONArray(listOf(
            "f1", "f2", "f3", "f4", "f5", "f6", "f7", "f8", "f9", "f10", "f11", "f12"
        ))
        val keyboard = JSONObject()
            .put("keys", keys)
            .put("symbolic_hotkeys", JSONArray())
        val drawing = JSONObject()
            .put("supported", JSONArray(listOf("ink", "annotations.clear")))
        val timing = JSONObject()
            .put("client_monotonic", true)
            .put("sleep_mode", "relative")
            .put("client_action_freshness", true)
        val computer = JSONObject()
            .put("platform", platform)
            .put("reasoning_effort", requestedEffort)
            .put("inspect", true)
            .put("previews", JSONArray(listOf("label_text")))
            .put("keyboard", keyboard)
            .put("drawing", drawing)
            .put("timing", timing)
            .put("command_extensions", JSONArray(listOf("confirm", "hangup")))

        val history = JSONObject()
            .put("id", uuid())
            .put("number", 1)
            .put("resume", false)
            .put("remaining_items", 0)
            .put("retention_days", 30)

        val snapshot = JSONObject()
            .put("version", 1)
            .put("revision", 0)
            .put("next_task_id", 1)
            .put("tasks", JSONArray())
            .put("files", JSONArray())
            .put("deferred_files", JSONArray())
            .put("last_update_id", uuid().lowercase(Locale.US))

        val frameW = if (ScreenFrameBus.frameWidth > 0) ScreenFrameBus.frameWidth else 480
        val frameH = if (ScreenFrameBus.frameHeight > 0) ScreenFrameBus.frameHeight else 1066
        val contextText = "Screen ${frameW}×${frameH}, inspect ${frameW}×${frameH}.\nDefault text1 SIZE=12\nDefault save folder: \"/sdcard/Documents/Skydive\""
        val session = JSONObject()
            .put("type", "skydive")
            .put("model", "sd-fast")
            .put("context", contextText)
            .put("computer", computer)
            .put("input", JSONArray())
            .put("frame_telemetry", true)
            .put("history", history)
            .put("state_snapshot", snapshot)

        val transport = JSONObject()
            .put("type", "webrtc")
            .put("instant_connect", true)
            .put("dcid", 0)
            .put("sdp", offerSdp)

        return JSONObject().put("session", session).put("transport", transport).toString()
    }

    private fun setupMediaTracks(connection: PeerConnection) {
        try {
            val f = factory ?: return
            val hasMicPermission = appContext.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (hasMicPermission) {
                try {
                    val constraints = org.webrtc.MediaConstraints().apply {
                        mandatory.add(org.webrtc.MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                        mandatory.add(org.webrtc.MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                        mandatory.add(org.webrtc.MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                        mandatory.add(org.webrtc.MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
                    }
                    val audioSource = f.createAudioSource(constraints)
                    val audioTrack = f.createAudioTrack("audio0", audioSource)
                    fakeAudioSource = audioSource
                    fakeAudioTrack = audioTrack
                    audioTrack.setEnabled(!startMuted)
                    audioTrack.setVolume(if(startMuted) 0.0 else 1.0)
                    SkydiveRuntime.micMuted = startMuted
                    connection.addTrack(audioTrack, listOf("audio"))
                } catch (e: Exception) {
                    val aInit = RtpTransceiver.RtpTransceiverInit(
                        RtpTransceiver.RtpTransceiverDirection.SEND_RECV, listOf("audio")
                    )
                    connection.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO, aInit)
                }
            } else {
                val aInit = RtpTransceiver.RtpTransceiverInit(
                    RtpTransceiver.RtpTransceiverDirection.SEND_RECV, listOf("audio")
                )
                connection.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO, aInit)
            }

            val videoSource = f.createVideoSource(true)
            val videoTrack = f.createVideoTrack("video0", videoSource)
            fakeVideoSource = videoSource
            fakeVideoTrack = videoTrack
            val observer = videoSource.capturerObserver
            fakeVideoObserver = observer
            observer.onCapturerStarted(true)
            videoSender=connection.addTrack(videoTrack, listOf("screen"))
            setRate()
            ScreenFrameBus.subscribe(observer)
        } catch (e: Exception) {
            throw e
        }
    }

    private fun pcObserver(epoch: Long) = object : PeerConnection.Observer {
        override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {
            if (newState == PeerConnection.IceGatheringState.COMPLETE) {
                mainHandler.post {
                    if (current(epoch)) {
                        iceComplete = true
                        maybePostOffer(lastToken, lastAccount)
                    }
                }
            }
        }
        override fun onIceCandidate(candidate: IceCandidate?) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(channel: DataChannel?) {
            mainHandler.post {
                if (!current(epoch) || channel == null) return@post
                if (dataChannel != null) {
                    channel.dispose()
                    return@post
                }
                dataChannel = channel
                channel.registerObserver(dataChannelObserver(channel, epoch))
            }
        }
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {}
        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
            if (!current(epoch)) return
            if (newState == PeerConnection.PeerConnectionState.FAILED || newState == PeerConnection.PeerConnectionState.CLOSED) {
                mainHandler.post { if (current(epoch)) disconnected("连接已中断，请重新开始会话") }
            }
            if (newState == PeerConnection.PeerConnectionState.CONNECTED) {
                configureAudioRoute()
            }
        }
    }

    private fun dataChannelObserver(dc: DataChannel, epoch: Long) = object : DataChannel.Observer {
        override fun onBufferedAmountChange(previousAmount: Long) {}
        override fun onStateChange() {
            mainHandler.post {
                if (!current(epoch) || dc !== dataChannel) return@post
                val state = dc.state()
                if (state == DataChannel.State.OPEN && openedAt < 0) openedAt = SystemClock.elapsedRealtime()
                if (state == DataChannel.State.CLOSING || state == DataChannel.State.CLOSED)
                    disconnected("数据通道已关闭，请重新开始会话")
            }
        }
        override fun onMessage(buffer: DataChannel.Buffer) {
            val received = SystemClock.elapsedRealtime()
            val ntp = System.currentTimeMillis() + 2208988800000L
            if (buffer.binary) return
            val bytes = ByteArray(buffer.data.remaining())
            buffer.data.get(bytes)
            val text = String(bytes, Charsets.UTF_8)
            mainHandler.post { if (current(epoch) && dc === dataChannel) handleServerEvent(text,received,ntp) }
        }
    }

    private fun handleServerEvent(text: String, received:Long, ntp:Long) {
        val obj = try { JSONObject(text) } catch (e: Exception) {
            return
        }
        val type = obj.optString("type")
        when (type) {
            "session.created" -> {
                if (sessionCreated) return
                sessionCreated = true
                if (offerAt >= 0 && openedAt in offerAt..received) {
                    queueMetric(timedRecord("startup", JSONObject()
                        .put("offer_to_data_channel_open_ms", openedAt - offerAt)
                        .put("data_channel_open_to_session_created_ms", received - openedAt), ntp))
                }
                setRate()
                sampleNetwork(generation)
                val s = obj.optJSONObject("session")
                sessionId = s?.optString("id") ?: sessionId
                SkydiveRuntime.setStatus("ready")
                if (autoSend && !pendingTaskSent && pendingTask.isNotBlank()) {
                    pendingTaskSent = true
                    sendTypedInput(pendingTask, onInitialAccepted)
                }
            }
            "computer.commands" -> {
                val replies=decoder
                val updates = obj.optJSONArray("updates") ?: JSONArray()
                SkydiveRuntime.setStatus("working")
                if (!sessionCreated) return
                val epoch = generation
                val seen = seenCommands
                val guard=gate
                readyCount += (0 until updates.length()).count { updates.optJSONObject(it)?.optString("op") == "ready" }
                if (!SkydiveAccessibilityService.isConnected()) notice("收到指令，但无障碍服务已断开")
                commandExecutor.execute {
                    val results = JSONArray()
                    val metrics = ArrayList<JSONObject>()
                    for (i in 0 until updates.length()) {
                        val u = updates.optJSONObject(i) ?: continue
                        val cid = u.optString("command_id")
                        val cmd = u.optJSONObject("command")
                        val op = u.optString("op")
                        if (!current(epoch)) return@execute
                        if(op=="ready" && (cid.isBlank() || !seen.add(cid)))continue
                        val response=replies.read(u)
                        if(response!=null) mainHandler.post {
                            if(current(epoch) && replies===decoder) {
                                if(op!="ready") readyCount++
                                SkydiveRuntime.publish(response)
                            }
                        }
                        if (op != "ready") {
                            continue
                        }
                        val started=SystemClock.elapsedRealtime()
                        val startSeconds=System.nanoTime() / 1_000_000_000.0
                        val kind=cmd?.optString("type").orEmpty()
                        val stamp=u.optLong("input_video_capture_ntp_ms",0)
                        val frameAge=(ntp-stamp).takeIf {stamp>2208988800000L && it>=0L}
                        val target=SkydiveAccessibilityService.instance?.targetKey()?:Long.MIN_VALUE
                        val rejection=guard.reject(kind,target,stamp,frameAge,received,started,
                            ScreenFrameBus.focusBarrierMs,ScreenFrameBus.latestFreshMs)
                            ?:guard.checkFrameProgress(kind,target,frameAge,received,ScreenFrameBus.latestFreshMs)
                        val res = if(rejection!=null) {
                            if(kind=="computer.drag" || kind=="computer.move")SkydiveAccessibilityService.instance?.resetPointer()
                            ScreenFrameBus.requestFresh()
                            SkydiveAccessibilityService.Result(false,"stale_context",rejection)
                        } else if(response!=null) SkydiveAccessibilityService.Result(true) else runCatching { cmd?.let { command ->
                            val service=SkydiveAccessibilityService.instance
                            service?.execute(command) {
                                current(epoch) && service === SkydiveAccessibilityService.instance &&
                                    guard.reject(kind,target,stamp,frameAge,received,SystemClock.elapsedRealtime(),
                            ScreenFrameBus.focusBarrierMs,ScreenFrameBus.latestFreshMs)==null
                            }
                        } }.getOrNull()
                            ?: SkydiveAccessibilityService.Result(false, "execution_failed")
                        val ended=SystemClock.elapsedRealtime()
                        if(res.success)guard.done(kind,target,stamp,ended)
                        else if(kind=="computer.move" || kind=="computer.drag")guard.invalidatePosition()
                        if(res.success && current(epoch)) {
                            when(kind) {
                                "computer.click","computer.press","computer.scroll","computer.text",
                                "computer.release","computer.drag" -> ScreenFrameBus.requestFresh()
                            }
                        }
                        val why = res.reason?.let { "（$it）" }.orEmpty()
                        val item = JSONObject()
                            .put("command_id", cid)
                            .put("status", when {
                                res.success -> "succeeded"
                                rejection != null -> "skipped"
                                else -> "failed"
                            })
                        if (res.success) {
                            item.put("timestamp", startSeconds)
                            if (kind != "computer.inspect") {
                                val timing = JSONObject().put("command_id",cid)
                                    .put("ready_to_start_ms",started-received)
                                    .put("execution_ms",ended-started)
                                if (frameAge != null) timing.put("capture_to_ready_ms",frameAge)
                                    .put("input_video_capture_ntp_ms",stamp)
                                metrics.add(timedRecord("command",timing,ntp + (ended-received)))
                            }
                        }
                        if (!res.success) {
                            item.put("code", res.code ?: "execution_failed")
                            if (rejection==null && SkydiveAccessibilityService.isConnected()) mainHandler.post {
                                if (current(epoch)) notice("动作执行失败：${cmd?.optString("type") ?: "缺少动作内容"}$why")
                            }
                        }
                        results.put(item)
                    }
                    if (results.length() > 0) {
                        val reply = JSONObject()
                            .put("type", "computer.command.results")
                            .put("event_id", uuid())
                            .put("held_modifiers", JSONArray())
                            .put("results", results)
                        mainHandler.post {
                            if (current(epoch)) {
                                if (sendJson(reply)) metrics.forEach { queueMetric(it) }
                                else disconnected("动作结果回传失败，请重连")
                            }
                        }
                    }
                }
            }
            "input.accepted" -> {
                val delivery = waiting.remove(obj.optString("client_event_id"))
                delivery?.onAccepted?.invoke()
                val n = delivery?.number
                if (n != null) {
                    if (waiting.isEmpty() && SkydiveRuntime.status == "sending") SkydiveRuntime.setStatus("ready")
                    val before = readyCount
                    val epoch = generation
                    mainHandler.postDelayed({
                        if (current(epoch) && serial == n && readyCount == before)
                            {
                                notice("确认后 15 秒内没有新动作，录屏=${ScreenFrameBus.capturing}，无障碍=${SkydiveAccessibilityService.isConnected()}")
                            }
                    }, 15000)
                }
            }
            "session.closed" -> {
                disconnected("服务端已结束会话，请重新开始")
            }
            "error" -> {
                val code = obj.optJSONObject("error")?.optString("code")
                notice("服务端错误：$code")
            }
            "memory.update" -> {
                val update = obj.optJSONObject("update") ?: return
                val items=update.optJSONArray("upsert_items")
                if(items!=null)for(i in 0 until items.length()){
                    val item=items.optJSONObject(i)?:continue
                    if(item.optString("kind")!="assistant_text")continue
                    val body=item.opt("text") as? String ?:continue
                    if(body.isNotBlank()){readyCount++;SkydiveRuntime.publish(SkyReply(body.take(4096)))}
                }
                val epoch = generation
                val uid = update.optString("update_id")
                memory?.applyUpdate(update) { result ->
                    mainHandler.post {
                        if (!current(epoch)) return@post
                        val revision = result.getOrElse {
                            notice("状态保存失败：${it.javaClass.simpleName}，未发送回执")
                            return@post
                        }
                        val ack = JSONObject().put("type", "memory.updated")
                            .put("event_id", uuid()).put("update_id", uid)
                            .put("revision", revision).put("outcome", "committed")
                        if (!sendJson(ack)) disconnected("状态回执发送失败，请重连")
                    }
                }
            }
            "memory.history.request" -> {
            }
            "computer.inspect.started" -> {
            }
            else -> {
            }
        }
    }

    private fun sendJson(event: JSONObject): Boolean {
        val dc = dataChannel
        if (dc == null) return false
        if (dc.state() != DataChannel.State.OPEN) {
            return false
        }
        val bytes = event.toString().toByteArray(Charsets.UTF_8)
        val direct = ByteBuffer.allocateDirect(bytes.size)
        direct.put(bytes)
        direct.rewind()
        val ok = runCatching { dc.send(DataChannel.Buffer(direct, false)) }.getOrDefault(false)
        return ok
    }

    private fun cleanup() {
        videoSender=null
        memory?.close()
        memory = null
        fakeVideoObserver?.let { ScreenFrameBus.unsubscribe(it) }
        try { fakeVideoObserver?.onCapturerStopped() } catch (_: Exception) {}
        fakeVideoObserver = null
        try { fakeVideoTrack?.dispose() } catch (_: Exception) {}
        fakeVideoTrack = null
        try { fakeVideoSource?.dispose() } catch (_: Exception) {}
        fakeVideoSource = null
        try { fakeAudioTrack?.dispose() } catch (_: Exception) {}
        fakeAudioTrack = null
        try { fakeAudioSource?.dispose() } catch (_: Exception) {}
        fakeAudioSource = null
        SkydiveRuntime.micMuted = false
        try { dataChannel?.unregisterObserver(); dataChannel?.dispose() } catch (_: Exception) {}
        dataChannel = null
        try { pc?.dispose() } catch (_: Exception) {}
        pc = null
        try { factory?.dispose() } catch (_: Exception) {}
        factory = null
        try { eglBase?.release() } catch (_: Exception) {}
        eglBase = null
    }

    private fun configureAudioRoute() {
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager = am
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            val hasHeadset = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            }
            if (!hasHeadset) {
                if (Build.VERSION.SDK_INT >= 31) {
                    am.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }?.let { am.setCommunicationDevice(it) }
                } else {
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = true
                }
            } else {
            }
        } catch (e: Exception) {
        }
    }

    private fun uuid(): String = UUID.randomUUID().toString().uppercase(Locale.US)

    companion object {
        private val JSON_MEDIA = "application/json".toMediaType()
        @Volatile private var initialized = false
    }
}

/** Patch the generated offer so audio/video m-lines advertise sendrecv, matching captured Skydive offers. */
object SdpPatcher {
    private val directionLines = setOf("a=sendrecv", "a=recvonly", "a=sendonly", "a=inactive")

    fun forceSendRecv(sdp: String): String {
        val eol = if (sdp.contains("\r\n")) "\r\n" else "\n"
        val lines = sdp.split(eol).toMutableList()
        val starts = lines.indices.filter { lines[it].startsWith("m=") }
        for (si in starts.indices.reversed()) {
            val start = starts[si]
            val end = if (si + 1 < starts.size) starts[si + 1] else lines.size
            val header = lines[start]
            if (header.startsWith("m=application")) {
                val sec = lines.subList(start, end)
                if (sec.none { it.startsWith("a=sctp-init:") }) {
                    val kept = sec.toMutableList()
                    var insertAt = kept.size
                    while (insertAt > 0 && kept[insertAt - 1].isBlank()) insertAt--
                    kept.add(insertAt, "a=sctp-init:AQAAHr/cbjUAUAAA/////7NTFaXAAAAEgABoLA")
                    lines.subList(start, end).clear()
                    lines.addAll(start, kept)
                }
                continue
            }
            if (!header.startsWith("m=audio") && !header.startsWith("m=video")) continue
            val kept = lines.subList(start, end).filter { it.trim() !in directionLines }.toMutableList()
            var insertAt = kept.size
            while (insertAt > 0 && kept[insertAt - 1].isBlank()) insertAt--
            kept.add(insertAt, "a=sendrecv")
            lines.subList(start, end).clear()
            lines.addAll(start, kept)
        }
        return lines.joinToString(eol)
    }
}
