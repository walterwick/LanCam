package com.lancam

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import org.webrtc.Camera2Enumerator
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStatsCollectorCallback
import org.webrtc.RTCStatsReport
import org.webrtc.RendererCommon
import org.webrtc.RtpParameters
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CameraStreamer(
    private val context: Context,
    private val preview: SurfaceViewRenderer,
    private val listener: Listener
) {

    interface Listener {
        fun onStatus(text: String)
        fun onServerReady(url: String)
        fun onStreamingChanged(streaming: Boolean)
    }

    companion object {
        private const val TAG = "LanCam"
        private const val PORT_START = 8080
        private const val PORT_ATTEMPTS = 10
        private const val STREAM_ID = "lancam"
        private var webrtcInitialized = false
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    @Volatile
    var isStreaming: Boolean = false
        private set

    private var width = 1280
    private var height = 720
    private var fps = 30
    private var bitrateBps = 4_000_000

    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var capturer: VideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var peerConnection: PeerConnection? = null
    private var iceLatch: CountDownLatch? = null
    private var httpServer: HttpServer? = null
    private var frontCamera = false
    private var previewInitialized = false
    @Volatile
    private var previewAttached = true

    @Volatile
    private var phoneStats: JSONObject? = null
    private var lastEncFrames = -1L
    private var lastEncTime = 0.0
    private val statsRunner = object : Runnable {
        override fun run() {
            if (!isStreaming) return
            pollPhoneStats()
            mainHandler.postDelayed(this, 1000)
        }
    }

    fun resolutionLabel(): String = when {
        width >= 1920 -> "1080p"
        width >= 1280 -> "720p"
        else -> "480p"
    }

    fun isFrontCamera(): Boolean = synchronized(lock) { frontCamera }

    fun stateJson(): JSONObject = synchronized(lock) {
        JSONObject()
            .put("resolution", resolutionLabel())
            .put("width", width)
            .put("height", height)
            .put("fps", fps)
            .put("bitrateBps", bitrateBps)
            .put("camera", if (frontCamera) "front" else "back")
            .put("streaming", isStreaming)
            .put("stats", phoneStats ?: JSONObject())
    }

    private fun pollPhoneStats() {
        val pc: PeerConnection = synchronized(lock) { peerConnection } ?: return
        try {
            pc.getStats(object : RTCStatsCollectorCallback {
                override fun onStatsDelivered(report: RTCStatsReport?) {
                    if (report == null) return
                    try {
                        val stats = report.statsMap
                        val out = JSONObject()
                        var encoder = ""
                        var quality = ""
                        var encodeMs = Double.NaN
                        var rttMs = Double.NaN
                        var availBps = Double.NaN
                        var bestPairScore = -1
                        for (s in stats.values) {
                            val m = s.members
                            when (s.type) {
                                "outbound-rtp" -> {
                                    val kind = m["kind"]?.toString() ?: m["mediaType"]?.toString()
                                    if (kind != "video") continue
                                    (m["encoderImplementation"] as? String)?.let { if (it.isNotEmpty()) encoder = it }
                                    (m["qualityLimitationReason"] as? String)?.let { if (it.isNotEmpty()) quality = it }
                                    val frames = (m["framesEncoded"] as? Number)?.toLong() ?: 0L
                                    val encTime = (m["totalEncodeTime"] as? Number)?.toDouble() ?: 0.0
                                    if (lastEncFrames >= 0 && frames > lastEncFrames && encTime >= lastEncTime && encTime > 0.0) {
                                        encodeMs = (encTime - lastEncTime) * 1000.0 / (frames - lastEncFrames)
                                    }
                                    lastEncFrames = frames
                                    lastEncTime = encTime
                                }
                                "candidate-pair" -> {
                                    val rtt = (m["currentRoundTripTime"] as? Number)?.toDouble() ?: continue
                                    val nominated = m["nominated"] == true
                                    val bytesSent = (m["bytesSent"] as? Number)?.toLong() ?: 0L
                                    val score = when {
                                        nominated && bytesSent > 0 -> 3
                                        nominated -> 2
                                        bytesSent > 0 -> 1
                                        else -> 0
                                    }
                                    if (score > bestPairScore) {
                                        bestPairScore = score
                                        rttMs = rtt * 1000.0
                                        (m["availableOutgoingBitrate"] as? Number)?.let { availBps = it.toDouble() }
                                    }
                                }
                            }
                        }
                        if (encoder.isNotEmpty()) out.put("encoder", encoder)
                        if (!encodeMs.isNaN()) out.put("encodeMs", round1(encodeMs))
                        if (!rttMs.isNaN()) out.put("rttMs", Math.round(rttMs))
                        if (!availBps.isNaN()) out.put("availMbps", round1(availBps / 1_000_000.0))
                        if (quality.isNotEmpty()) out.put("quality", quality)
                        phoneStats = out
                    } catch (t: Throwable) {
                        Log.w(TAG, "stats parse: ${t.message}")
                    }
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "getStats: ${t.message}")
        }
    }

    private fun round1(value: Double): Double = Math.round(value * 10.0) / 10.0

    fun applyControl(request: JSONObject): JSONObject {
        var sourceChanged = false
        var sourceStatus: String? = null
        var bitrateChanged = false

        synchronized(lock) {
            if (request.has("resolution")) {
                val res = request.optString("resolution")
                val dims: Triple<Int, Int, Int> = when (res) {
                    "480p" -> Triple(854, 480, 2_000_000)
                    "720p" -> Triple(1280, 720, 4_000_000)
                    "1080p" -> Triple(1920, 1080, 8_000_000)
                    else -> throw IllegalArgumentException("geçersiz çözünürlük: $res")
                }
                if (width != dims.first || height != dims.second) {
                    width = dims.first
                    height = dims.second
                    bitrateBps = dims.third
                    sourceChanged = true
                    sourceStatus = "Çözünürlük: ${resolutionLabel()}"
                    bitrateChanged = true
                }
            }
            if (request.has("camera")) {
                val cam = request.optString("camera")
                val wantFront = when (cam) {
                    "front" -> true
                    "back" -> false
                    else -> throw IllegalArgumentException("geçersiz kamera: $cam")
                }
                if (wantFront != frontCamera) {
                    frontCamera = wantFront
                    sourceChanged = true
                    sourceStatus = if (frontCamera) "Ön kamera" else "Arka kamera"
                }
            }
            if (request.has("fps")) {
                val wantFps = request.optInt("fps", -1)
                if (wantFps != 30 && wantFps != 60) throw IllegalArgumentException("geçersiz fps: $wantFps")
                if (fps != wantFps) {
                    fps = wantFps
                    sourceChanged = true
                    if (sourceStatus == null) sourceStatus = "FPS: $wantFps"
                }
            }
            if (request.has("bitrateBps")) {
                val bps = request.optLong("bitrateBps", -1)
                if (bps < 300_000 || bps > 20_000_000) throw IllegalArgumentException("geçersiz bitrate: $bps")
                if (bitrateBps.toLong() != bps) {
                    bitrateBps = bps.toInt()
                    bitrateChanged = true
                }
            }
        }

        if (sourceChanged) {
            if (isStreaming) applyConfig(sourceStatus ?: "Ayarlar güncellendi") else listener.onStatus(sourceStatus ?: "")
        } else if (bitrateChanged) {
            val bps = bitrateBps
            var applied = false
            if (isStreaming) {
                applied = mainHandler.post {
                    if (!isStreaming) return@post
                    synchronized(lock) { peerConnection?.let { configureSender(it) } }
                    listener.onStatus(formatBitrateStatus(bps))
                }
            }
            if (!applied) listener.onStatus(formatBitrateStatus(bps))
        }
        return stateJson()
    }

    private fun formatBitrateStatus(bps: Int): String {
        val mbps = bps / 1_000_000.0
        val text = if (mbps == Math.rint(mbps)) mbps.toLong().toString() else String.format(java.util.Locale.US, "%.1f", mbps)
        return "Bitrate: $text Mbps"
    }

    fun toggleResolution() {
        synchronized(lock) {
            if (width >= 1920) {
                width = 1280
                height = 720
                bitrateBps = 4_000_000
            } else {
                width = 1920
                height = 1080
                bitrateBps = 8_000_000
            }
        }
        if (!isStreaming) {
            listener.onStatus("Çözünürlük: ${resolutionLabel()}")
            return
        }
        applyConfig("Çözünürlük: ${resolutionLabel()}")
    }

    fun switchCamera() {
        if (!isStreaming) return
        synchronized(lock) { frontCamera = !frontCamera }
        applyConfig(if (isFrontCamera()) "Ön kamera" else "Arka kamera")
    }

    private fun applyConfig(status: String) {
        mainHandler.post {
            if (!isStreaming) return@post
            try {
                startCapturer()
                synchronized(lock) {
                    peerConnection?.let { configureSender(it) }
                }
                preview.setMirror(frontCamera)
                listener.onStatus(status)
            } catch (t: Throwable) {
                Log.e(TAG, "applyConfig failed", t)
                listener.onStatus("Kamera değiştirilemedi: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    fun start() {
        if (isStreaming) return
        try {
            listener.onStatus("Başlatılıyor...")
            ensureFactory()
            val egl = eglBase ?: throw IllegalStateException("EGL yok")
            if (!previewInitialized) {
                preview.init(egl.eglBaseContext, null)
                preview.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                preview.setEnableHardwareScaler(true)
                preview.setMirror(frontCamera)
                previewInitialized = true
            }
            preview.visibility = View.VISIBLE

            val src = factory!!.createVideoSource(false)
            videoSource = src
            videoTrack = factory!!.createVideoTrack("lancam-video", src)
            if (previewAttached) videoTrack?.addSink(preview)

            startCapturer()

            val boundPort = startHttpServer()
            val ip = findLocalIp() ?: "telefon-ip"
            isStreaming = true
            listener.onServerReady("http://$ip:$boundPort")
            listener.onStatus("Hazır. Tarayıcıdan adresi aç.")
            mainHandler.postDelayed(statsRunner, 1000)
            listener.onStreamingChanged(true)
        } catch (t: Throwable) {
            Log.e(TAG, "start failed", t)
            cleanup()
            listener.onStatus("Başlatılamadı: ${t.message ?: t.javaClass.simpleName}")
            listener.onStreamingChanged(false)
        }
    }

    fun stop() {
        if (!isStreaming && httpServer == null && capturer == null && videoTrack == null) return
        isStreaming = false
        cleanup()
        listener.onStatus("Durduruldu")
        listener.onStreamingChanged(false)
    }

    fun detachPreview() {
        previewAttached = false
        try {
            videoTrack?.removeSink(preview)
        } catch (t: Throwable) {
            Log.w(TAG, "preview detach: ${t.message}")
        }
    }

    fun attachPreview() {
        previewAttached = true
        try {
            if (isStreaming) videoTrack?.addSink(preview)
        } catch (t: Throwable) {
            Log.w(TAG, "preview attach: ${t.message}")
        }
    }

    fun release() {
        isStreaming = false
        cleanup()
        try {
            if (previewInitialized) preview.release()
        } catch (t: Throwable) {
            Log.w(TAG, "preview release: ${t.message}")
        }
        previewInitialized = false
        try {
            factory?.dispose()
        } catch (t: Throwable) {
            Log.w(TAG, "factory dispose: ${t.message}")
        }
        factory = null
        try {
            eglBase?.release()
        } catch (t: Throwable) {
            Log.w(TAG, "egl release: ${t.message}")
        }
        eglBase = null
    }

    private fun startHttpServer(): Int {
        var lastError: Throwable? = null
        for (port in PORT_START until PORT_START + PORT_ATTEMPTS) {
            val server = try {
                HttpServer(
                    port,
                    context,
                    object : HttpServer.Callbacks {
                        override fun onOffer(sdp: String): String = handleOffer(sdp)
                        override fun onClose() = closePeerConnection()
                        override fun onState(): JSONObject = stateJson()
                        override fun onControl(body: JSONObject): JSONObject = applyControl(body)
                    }
                )
            } catch (t: Throwable) {
                lastError = t
                continue
            }
            try {
                server.start()
                httpServer = server
                return port
            } catch (t: Throwable) {
                lastError = t
                Log.w(TAG, "port $port unavailable: ${t.message}")
                try {
                    server.stop()
                } catch (_: Throwable) {
                }
            }
        }
        throw IllegalStateException("Boş port bulunamadı (${lastError?.message ?: "bilinmeyen hata"})")
    }

    private fun cleanup() {
        mainHandler.removeCallbacks(statsRunner)
        phoneStats = null
        lastEncFrames = -1L
        lastEncTime = 0.0
        try {
            httpServer?.stop()
        } catch (t: Throwable) {
            Log.w(TAG, "server stop: ${t.message}")
        }
        httpServer = null
        synchronized(lock) { closePeerConnectionLocked() }
        stopCapturer()
        try {
            videoTrack?.removeSink(preview)
        } catch (t: Throwable) {
            Log.w(TAG, "preview sink remove: ${t.message}")
        }
        try {
            videoTrack?.dispose()
        } catch (t: Throwable) {
            Log.w(TAG, "track dispose: ${t.message}")
        }
        videoTrack = null
        try {
            videoSource?.dispose()
        } catch (t: Throwable) {
            Log.w(TAG, "source dispose: ${t.message}")
        }
        videoSource = null
        try {
            if (previewInitialized) preview.clearImage()
        } catch (t: Throwable) {
            Log.w(TAG, "preview clear: ${t.message}")
        }
    }

    private fun ensureFactory() {
        if (factory != null) return
        if (!webrtcInitialized) {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
            )
            webrtcInitialized = true
        }
        val egl = EglBase.create()
        eglBase = egl
        val encoderFactory = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)
        val decoderFactory = DefaultVideoDecoderFactory(egl.eglBaseContext)
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .setOptions(PeerConnectionFactory.Options())
            .createPeerConnectionFactory()
    }

    private fun startCapturer() {
        val egl = eglBase ?: throw IllegalStateException("EGL yok")
        val source = videoSource ?: throw IllegalStateException("Video kaynağı yok")
        val enumerator = Camera2Enumerator(context)
        val names = enumerator.deviceNames
        if (names.isEmpty()) throw IllegalStateException("Kamera bulunamadı")
        val wanted = names.firstOrNull {
            if (frontCamera) enumerator.isFrontFacing(it) else enumerator.isBackFacing(it)
        } ?: names.first()
        frontCamera = enumerator.isFrontFacing(wanted)

        stopCapturer()
        val newCapturer = enumerator.createCapturer(wanted, null)
            ?: throw IllegalStateException("Kamera açılamadı")
        val helper = SurfaceTextureHelper.create("LanCamCapture", egl.eglBaseContext)
        capturer = newCapturer
        surfaceTextureHelper = helper
        newCapturer.initialize(helper, context, source.capturerObserver)
        newCapturer.startCapture(width, height, fps)
        preview.setMirror(frontCamera)
    }

    private fun stopCapturer() {
        try {
            capturer?.stopCapture()
        } catch (t: Throwable) {
            Log.w(TAG, "stopCapture: ${t.message}")
        }
        try {
            capturer?.dispose()
        } catch (t: Throwable) {
            Log.w(TAG, "capturer dispose: ${t.message}")
        }
        capturer = null
        try {
            surfaceTextureHelper?.dispose()
        } catch (t: Throwable) {
            Log.w(TAG, "helper dispose: ${t.message}")
        }
        surfaceTextureHelper = null
    }

    private fun handleOffer(offerSdp: String): String {
        synchronized(lock) {
            closePeerConnectionLocked()
            val f = factory ?: throw IllegalStateException("WebRTC hazır değil")
            val track = videoTrack ?: throw IllegalStateException("Video hazır değil")
            val latch = CountDownLatch(1)
            iceLatch = latch

            val config = PeerConnection.RTCConfiguration(emptyList()).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            }
            val observer = object : PeerConnection.Observer {
                override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}

                override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                    Log.i(TAG, "ICE state: $newState")
                    when (newState) {
                        PeerConnection.IceConnectionState.CONNECTED -> listener.onStatus("İzleyici bağlandı")
                        PeerConnection.IceConnectionState.DISCONNECTED,
                        PeerConnection.IceConnectionState.FAILED -> listener.onStatus("İzleyici ayrıldı")
                        else -> {}
                    }
                }

                override fun onIceConnectionReceivingChange(receiving: Boolean) {}

                override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {
                    if (newState == PeerConnection.IceGatheringState.COMPLETE) latch.countDown()
                }

                override fun onIceCandidate(candidate: IceCandidate?) {}

                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}

                override fun onAddStream(stream: MediaStream?) {}

                override fun onRemoveStream(stream: MediaStream?) {}

                override fun onDataChannel(channel: DataChannel?) {}

                override fun onRenegotiationNeeded() {}

                override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}

                override fun onTrack(transceiver: RtpTransceiver?) {}
            }

            val pc = f.createPeerConnection(config, observer)
                ?: throw IllegalStateException("PeerConnection kurulamadı")
            peerConnection = pc
            try {
                pc.addTrack(track, listOf(STREAM_ID))
                configureSender(pc)

                if (!setRemoteDescription(pc, SessionDescription(SessionDescription.Type.OFFER, offerSdp))) {
                    throw IllegalStateException("Offer reddedildi")
                }
                val answer = createAnswer(pc) ?: throw IllegalStateException("Answer üretilemedi")
                if (!setLocalDescription(pc, answer)) {
                    throw IllegalStateException("Answer ayarlanamadı")
                }
                latch.await(3, TimeUnit.SECONDS)
                val local = pc.localDescription ?: answer
                return local.description
            } catch (t: Throwable) {
                closePeerConnectionLocked()
                throw t
            }
        }
    }

    private fun setRemoteDescription(pc: PeerConnection, sdp: SessionDescription): Boolean {
        val latch = CountDownLatch(1)
        var success = false
        pc.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) {}
            override fun onSetSuccess() {
                success = true
                latch.countDown()
            }
            override fun onCreateFailure(error: String?) {}
            override fun onSetFailure(error: String?) {
                Log.w(TAG, "setRemoteDescription failed: $error")
                latch.countDown()
            }
        }, sdp)
        latch.await(5, TimeUnit.SECONDS)
        return success
    }

    private fun createAnswer(pc: PeerConnection): SessionDescription? {
        val latch = CountDownLatch(1)
        var answer: SessionDescription? = null
        pc.createAnswer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) {
                answer = desc
                latch.countDown()
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String?) {
                Log.w(TAG, "createAnswer failed: $error")
                latch.countDown()
            }
            override fun onSetFailure(error: String?) {}
        }, MediaConstraints())
        latch.await(5, TimeUnit.SECONDS)
        return answer
    }

    private fun setLocalDescription(pc: PeerConnection, sdp: SessionDescription): Boolean {
        val latch = CountDownLatch(1)
        var success = false
        pc.setLocalDescription(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) {}
            override fun onSetSuccess() {
                success = true
                latch.countDown()
            }
            override fun onCreateFailure(error: String?) {}
            override fun onSetFailure(error: String?) {
                Log.w(TAG, "setLocalDescription failed: $error")
                latch.countDown()
            }
        }, sdp)
        latch.await(5, TimeUnit.SECONDS)
        return success
    }

    private fun configureSender(pc: PeerConnection) {
        try {
            for (sender in pc.senders) {
                if (sender.track()?.kind() != "video") continue
                val params = sender.parameters ?: continue
                for (encoding in params.encodings) {
                    encoding.maxBitrateBps = bitrateBps
                    encoding.minBitrateBps = 300_000
                }
                params.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
                sender.parameters = params
            }
        } catch (t: Throwable) {
            Log.w(TAG, "sender params: ${t.message}")
        }
    }

    private fun closePeerConnection() {
        synchronized(lock) { closePeerConnectionLocked() }
    }

    private fun closePeerConnectionLocked() {
        iceLatch?.countDown()
        iceLatch = null
        val pc = peerConnection
        peerConnection = null
        if (pc != null) {
            try {
                pc.close()
            } catch (t: Throwable) {
                Log.w(TAG, "pc close: ${t.message}")
            }
            try {
                pc.dispose()
            } catch (t: Throwable) {
                Log.w(TAG, "pc dispose: ${t.message}")
            }
        }
    }

    private fun findLocalIp(): String? {
        try {
            val candidates = mutableListOf<Pair<Int, String>>()
            for (nif in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.lowercase()
                val score = when {
                    name.startsWith("wlan") || name.startsWith("wifi") -> 0
                    name.startsWith("ap") || name.startsWith("swlan") -> 1
                    name.startsWith("eth") -> 2
                    name.startsWith("rndis") || name.startsWith("usb") -> 4
                    else -> 3
                }
                for (addr in Collections.list(nif.inetAddresses)) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        addr.hostAddress?.let { candidates.add(score to it) }
                    }
                }
            }
            return candidates.sortedBy { it.first }.firstOrNull()?.second
        } catch (t: Throwable) {
            Log.w(TAG, "ip lookup: ${t.message}")
        }
        return null
    }
}
