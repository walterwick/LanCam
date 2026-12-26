package com.lancam

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.webrtc.SurfaceViewRenderer

class MainActivity : Activity(), CameraStreamer.Listener {

    companion object {
        private const val TAG = "LanCam"
        private const val REQ_PERMISSIONS = 100
        private val BG = Color.parseColor("#0B1220")
        private val PREVIEW_BG = Color.parseColor("#0F1A2B")
        private val CARD_BG = Color.parseColor("#111E31")
        private val STROKE = Color.parseColor("#1E2D44")
        private val ACCENT = Color.parseColor("#2DD4BF")
        private val ACCENT_DARK = Color.parseColor("#0F3D3A")
        private val ON_ACCENT = Color.parseColor("#04201C")
        private val TEXT = Color.parseColor("#F1F5F9")
        private val MUTED = Color.parseColor("#8CA3BC")
        private val DANGER = Color.parseColor("#F43F5E")
        private val SECONDARY_BG = Color.parseColor("#16263D")
    }

    private lateinit var streamer: CameraStreamer
    private lateinit var preview: SurfaceViewRenderer
    private lateinit var statusPill: TextView
    private lateinit var statusText: TextView
    private lateinit var urlView: TextView
    private lateinit var hintView: TextView
    private lateinit var copyButton: TextView
    private lateinit var qrImage: ImageView
    private lateinit var startButton: Button
    private lateinit var resolutionButton: Button
    private lateinit var cameraButton: Button
    private var pendingStart = false
    private var currentUrl: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        streamer = CameraStreamer(applicationContext, preview, this)
        StreamManager.streamer = streamer
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != 0) setStroke(dp(1), strokeColor)
        }

    private fun buildUi() {
        val pad = dp(18)
        val baseTop = dp(12)
        val baseBottom = dp(14)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(pad, baseTop, pad, baseBottom)
            setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val bars = insets.getInsets(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                    )
                    view.setPadding(pad + bars.left, baseTop + bars.top, pad + bars.right, baseBottom + bars.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    view.setPadding(
                        pad + insets.systemWindowInsetLeft,
                        baseTop + insets.systemWindowInsetTop,
                        pad + insets.systemWindowInsetRight,
                        baseBottom + insets.systemWindowInsetBottom
                    )
                }
                insets
            }
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(this).apply {
            text = "LanCam"
            setTextColor(TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 27f)
            setTypeface(typeface, Typeface.BOLD)
        }
        val subtitle = TextView(this).apply {
            text = "Telefonunu kablosuz kameraya çevir"
            setTextColor(MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        }
        titles.addView(title)
        titles.addView(subtitle)
        header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        statusPill = TextView(this).apply {
            text = "Hazır"
            setTextColor(MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = rounded(SECONDARY_BG, 999)
        }
        header.addView(statusPill)
        root.addView(header)

        statusText = TextView(this).apply {
            text = "Başlat'a bas, adresi tarayıcıda aç."
            setTextColor(MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(8), 0, dp(10))
            maxLines = 2
        }
        root.addView(statusText)

        // Preview card
        val previewCard = FrameLayout(this).apply {
            background = rounded(PREVIEW_BG, 22, STROKE)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            clipToOutline = true
            setBackgroundColor(Color.BLACK)
        }
        preview = SurfaceViewRenderer(this).apply { setBackgroundColor(Color.BLACK) }
        previewCard.addView(
            preview,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        root.addView(
            previewCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                bottomMargin = dp(12)
            }
        )

        // Address card
        val addressCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(CARD_BG, 18, STROKE)
            setPadding(dp(16), dp(14), dp(14), dp(14))
        }
        val addressLeft = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val addressLabel = TextView(this).apply {
            text = "TARAYICIDA AÇ"
            setTextColor(MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.12f
        }
        urlView = TextView(this).apply {
            text = ""
            setTextColor(ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextIsSelectable(true)
            visibility = View.GONE
            setPadding(0, dp(3), 0, 0)
        }
        hintView = TextView(this).apply {
            text = "Başlat'a bas. Ekranda çıkan adresi aynı Wi-Fi ağındaki cihazın tarayıcısında aç."
            setTextColor(TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(4), 0, 0)
        }
        copyButton = TextView(this).apply {
            text = "Adresi kopyala"
            setTextColor(ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = rounded(ACCENT_DARK, 10)
            visibility = View.GONE
            setOnClickListener { copyUrl() }
        }
        addressLeft.addView(addressLabel)
        addressLeft.addView(urlView)
        addressLeft.addView(hintView)
        addressLeft.addView(
            copyButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        )
        addressCard.addView(addressLeft, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        qrImage = ImageView(this).apply {
            visibility = View.GONE
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = rounded(Color.WHITE, 12)
        }
        addressCard.addView(
            qrImage,
            LinearLayout.LayoutParams(dp(94), dp(94)).apply { marginStart = dp(12) }
        )
        root.addView(addressCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Controls
        startButton = Button(this).apply {
            text = "Başlat"
            isAllCaps = false
            setTextColor(ON_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTypeface(typeface, Typeface.BOLD)
            stateListAnimator = null
            minHeight = 0
            minimumHeight = 0
            background = rounded(ACCENT, 16)
        }
        root.addView(
            startButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)).apply {
                topMargin = dp(12)
            }
        )

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        resolutionButton = makeSecondaryButton("Çözünürlük: 720p")
        cameraButton = makeSecondaryButton("Kamera: Arka")
        row.addView(
            resolutionButton,
            LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(5) }
        )
        row.addView(
            cameraButton,
            LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(5) }
        )
        root.addView(
            row,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        )

        setContentView(root)

        startButton.setOnClickListener { toggleStreaming() }
        resolutionButton.setOnClickListener {
            streamer.toggleResolution()
            resolutionButton.text = "Çözünürlük: ${streamer.resolutionLabel()}"
        }
        cameraButton.setOnClickListener {
            streamer.switchCamera()
            cameraButton.text = cameraLabel()
        }
        cameraButton.isEnabled = false
        cameraButton.alpha = 0.45f
    }

    private fun makeSecondaryButton(label: String): Button = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setTypeface(typeface, Typeface.BOLD)
        stateListAnimator = null
        minHeight = 0
        minimumHeight = 0
        background = rounded(SECONDARY_BG, 14, STROKE)
    }

    private fun cameraLabel(): String = "Kamera: ${if (streamer.isFrontCamera()) "Ön" else "Arka"}"

    private fun setPill(streaming: Boolean) {
        if (streaming) {
            statusPill.text = "● Yayında"
            statusPill.setTextColor(ACCENT)
            statusPill.background = rounded(ACCENT_DARK, 999)
        } else {
            statusPill.text = "Hazır"
            statusPill.setTextColor(MUTED)
            statusPill.background = rounded(SECONDARY_BG, 999)
        }
    }

    private fun setStreamingUi(streaming: Boolean) {
        if (streaming) {
            startButton.text = "Durdur"
            startButton.setTextColor(Color.WHITE)
            startButton.background = rounded(DANGER, 16)
            urlView.visibility = if (currentUrl.isNotEmpty()) View.VISIBLE else View.GONE
            copyButton.visibility = if (currentUrl.isNotEmpty()) View.VISIBLE else View.GONE
            hintView.visibility = View.GONE
            qrImage.visibility = if (qrImage.drawable != null) View.VISIBLE else View.GONE
            cameraButton.isEnabled = true
            cameraButton.alpha = 1f
        } else {
            startButton.text = "Başlat"
            startButton.setTextColor(ON_ACCENT)
            startButton.background = rounded(ACCENT, 16)
            urlView.visibility = View.GONE
            copyButton.visibility = View.GONE
            hintView.visibility = View.VISIBLE
            qrImage.visibility = View.GONE
            cameraButton.isEnabled = false
            cameraButton.alpha = 0.45f
        }
    }

    private fun copyUrl() {
        if (currentUrl.isEmpty()) return
        try {
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("LanCam adresi", currentUrl))
            Toast.makeText(this, "Adres kopyalandı", Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            Log.w(TAG, "clipboard: ${t.message}")
        }
    }

    private fun makeQr(text: String, sizePx: Int): Bitmap? {
        return try {
            val hints = mapOf(
                EncodeHintType.MARGIN to 1,
                EncodeHintType.CHARACTER_SET to "UTF-8"
            )
            val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val w = matrix.width
            val h = matrix.height
            val pixels = IntArray(w * h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    pixels[y * w + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, w, 0, 0, w, h)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "qr: ${t.message}")
            null
        }
    }

    private fun toggleStreaming() {
        if (streamer.isStreaming) {
            streamer.stop()
            return
        }
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) {
            streamer.start()
        } else {
            pendingStart = true
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMISSIONS) return
        val cameraIndex = permissions.indexOf(Manifest.permission.CAMERA)
        val cameraGranted = if (cameraIndex >= 0 && cameraIndex < grantResults.size) {
            grantResults[cameraIndex] == PackageManager.PERMISSION_GRANTED
        } else {
            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        }
        if (cameraGranted) {
            if (pendingStart) {
                pendingStart = false
                streamer.start()
            }
        } else {
            pendingStart = false
            statusText.text = "Kamera izni gerekli"
        }
    }

    override fun onStatus(text: String) {
        runOnUiThread {
            statusText.text = text
            if (text.startsWith("Çözünürlük: ")) resolutionButton.text = text
            if (text == "Ön kamera" || text == "Arka kamera") cameraButton.text = cameraLabel()
        }
    }

    override fun onServerReady(url: String) {
        StreamManager.url = url
        currentUrl = url
        val qr = makeQr(url, dp(94) * 2)
        runOnUiThread {
            urlView.text = url
            qrImage.setImageBitmap(qr)
            if (streamer.isStreaming) setStreamingUi(true)
        }
    }

    override fun onStreamingChanged(streaming: Boolean) {
        runOnUiThread {
            setPill(streaming)
            setStreamingUi(streaming)
            if (streaming) {
                resolutionButton.text = "Çözünürlük: ${streamer.resolutionLabel()}"
                cameraButton.text = cameraLabel()
                StreamService.start(this)
            } else {
                currentUrl = ""
                stopService(Intent(this, StreamService::class.java))
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (::streamer.isInitialized && streamer.isStreaming) streamer.attachPreview()
    }

    override fun onStop() {
        if (::streamer.isInitialized) streamer.detachPreview()
        super.onStop()
    }

    override fun onDestroy() {
        StreamManager.url = ""
        if (StreamManager.streamer === streamer) StreamManager.streamer = null
        streamer.release()
        stopService(Intent(this, StreamService::class.java))
        super.onDestroy()
    }
}
