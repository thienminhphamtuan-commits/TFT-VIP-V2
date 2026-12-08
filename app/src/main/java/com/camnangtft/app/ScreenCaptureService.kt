package com.camnangtft.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.ImageReader
import android.media.MediaPlayer
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

class ScreenCaptureService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "tft_v1157_pro"
        private const val NOTIF_ID = 1157
        private const val AUTO_INTERVAL_SEC = 20
        private const val VISION_MODEL = "gemini-3.8-flash"
        private const val TTS_MODEL = "gemini-3.8-flash-tts"
    }

    private val voiceList = listOf(
        Pair("Kore", "Nữ ấm áp"),
        Pair("Aoede", "Nữ dịu dàng"),
        Pair("Puck", "Nam sôi nổi"),
        Pair("Charon", "Nam trầm ấm"),
        Pair("Fenrir", "Nam quyết đoán")
    )
    private var voiceIdx = 0

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var mediaPlayer: MediaPlayer? = null
    private var fallbackTts: TextToSpeech? = null
    private var fallbackTtsReady = false

    private var toolbarView: View? = null
    private var orbView: GlowingHexOrb? = null
    private var expandedGroup: LinearLayout? = null
    private var btnAutoView: TextView? = null
    private var btnVoiceView: TextView? = null
    private var resultOverlayView: View? = null
    private var voiceBadgeView: TextView? = null

    private var isCapturing = false
    private var isAutoEnabled = false
    private var isVoiceEnabled = true
    private var isCollapsed = false
    private var autoCountdown = AUTO_INTERVAL_SEC

    private var lastAnalysisText = ""
    private var lastAudioFile: File? = null
    private val recentMemory = ArrayDeque<String>()

    private val autoTickRunnable = object : Runnable {
        override fun run() {
            if (!isAutoEnabled) return
            autoCountdown--
            if (autoCountdown <= 0) {
                autoCountdown = AUTO_INTERVAL_SEC
                if (!isCapturing) captureAndAnalyzeScreen(silentToast = true)
            }
            btnAutoView?.text = "AUTO ${autoCountdown}s"
            mainHandler.postDelayed(this, 1000L)
        }
    }

    // Custom Vector Neon Hexagon Orb View (No crude emoji button!)
    inner class GlowingHexOrb(context: Context) : View(context) {
        private var phase = 0f
        var activePulse = false
            set(value) {
                field = value
                invalidate()
            }

        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = Color.parseColor("#F5C451")
        }
        private val hexFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#111936")
        }
        private val hexStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
            color = Color.parseColor("#38BDF8")
        }
        private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#FDE047")
        }
        private val hexPath = Path()

        private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 2400L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
        }

        init {
            animator.start()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val r = (minOf(width, height) / 2f) - 6f

            // Outer radial neon glow
            val glowColor = if (activePulse) Color.parseColor("#8838BDF8") else Color.parseColor("#55C084FC")
            glowPaint.shader = RadialGradient(cx, cy, r + 6f, glowColor, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, r + 5f, glowPaint)

            // Draw Hexagon
            hexPath.reset()
            for (i in 0 until 6) {
                val angle = Math.toRadians((60 * i - 30).toDouble())
                val px = cx + (r * 0.78f) * cos(angle).toFloat()
                val py = cy + (r * 0.78f) * sin(angle).toFloat()
                if (i == 0) hexPath.moveTo(px, py) else hexPath.lineTo(px, py)
            }
            hexPath.close()
            canvas.drawPath(hexPath, hexFillPaint)
            hexStrokePaint.color = if (activePulse) Color.parseColor("#34D399") else Color.parseColor("#38BDF8")
            canvas.drawPath(hexPath, hexStrokePaint)

            // Rotating arc halo when scanning/speaking
            ringPaint.color = if (activePulse) Color.parseColor("#34D399") else Color.parseColor("#F5C451")
            canvas.drawArc(cx - r, cy - r, cx + r, cy + r, phase, if (activePulse) 160f else 75f, false, ringPaint)

            // Inner diamond core
            val cr = r * 0.28f
            val corePath = Path().apply {
                moveTo(cx, cy - cr)
                lineTo(cx + cr, cy)
                lineTo(cx, cy + cr)
                lineTo(cx - cr, cy)
                close()
            }
            canvas.drawPath(corePath, corePaint)
        }

        fun release() {
            animator.cancel()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = fallbackTts?.setLanguage(Locale("vi", "VN"))
            fallbackTtsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            fallbackTts?.setSpeechRate(1.05f)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode == Activity.RESULT_OK && resultData != null) {
            fallbackTts = TextToSpeech(this, this)
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpm.getMediaProjection(resultCode, resultData)
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopSelf()
                }
            }, mainHandler)
            windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            showFloatingCapsule()
        } else {
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()

    private fun gradBox(startHex: String, endHex: String, strokeHex: String, radiusDp: Float = 99f, strokeDp: Float = 1.2f): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(Color.parseColor(startHex), Color.parseColor(endHex))
        ).apply {
            cornerRadius = radiusDp * resources.displayMetrics.density
            setStroke(dp(strokeDp), Color.parseColor(strokeHex))
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingCapsule() {
        if (toolbarView != null) return

        val rootBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = gradBox("#E6090F21", "#E6141A33", "#334155", 99f, 1.2f)
            setPadding(dp(5f), dp(4f), dp(8f), dp(4f))
            elevation = 18f
        }

        val orb = GlowingHexOrb(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40f), dp(40f))
        }
        orbView = orb

        val group = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        expandedGroup = group

        val btnScan = TextView(this).apply {
            text = "SOI NGAY"
            textSize = 10.5f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#090D1A"))
            background = gradBox("#FDE047", "#F59E0B", "#FEF9C3", 99f, 1f)
            setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
            setOnClickListener { captureAndAnalyzeScreen(silentToast = false) }
        }

        val btnAuto = TextView(this).apply {
            text = "AUTO 20s"
            textSize = 10.5f
            letterSpacing = 0.04f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#CBD5E1"))
            background = gradBox("#162038", "#1E293B", "#475569", 99f, 1f)
            setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
            setOnClickListener { toggleAutoCoach() }
        }
        btnAutoView = btnAuto

        val btnVoice = TextView(this).apply {
            text = "LOA: BẬT"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#6EE7B7"))
            background = gradBox("#064E3B", "#065F46", "#34D399", 99f, 1f)
            setPadding(dp(9f), dp(7f), dp(9f), dp(7f))
            setOnClickListener { toggleVoice() }
        }
        btnVoiceView = btnVoice

        val btnMini = TextView(this).apply {
            text = "‹"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(dp(8f), dp(2f), dp(4f), dp(2f))
            setOnClickListener { setCollapsed(true) }
        }

        val lp = {
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6f) }
        }

        group.addView(btnScan, lp())
        group.addView(btnAuto, lp())
        group.addView(btnVoice, lp())
        group.addView(btnMini)

        rootBar.addView(orb)
        rootBar.addView(group)

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12f)
            y = dp(44f)
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        orb.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) moved = true
                    params.x = initialX + dx
                    params.y = initialY + dy
                    windowManager.updateViewLayout(rootBar, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        if (isCollapsed) setCollapsed(false) else captureAndAnalyzeScreen(silentToast = false)
                    }
                    true
                }
                else -> false
            }
        }

        toolbarView = rootBar
        windowManager.addView(rootBar, params)
    }

    private fun setCollapsed(collapse: Boolean) {
        isCollapsed = collapse
        expandedGroup?.visibility = if (collapse) View.GONE else View.VISIBLE
        toolbarView?.setPadding(
            dp(if (collapse) 3f else 5f),
            dp(if (collapse) 3f else 4f),
            dp(if (collapse) 3f else 8f),
            dp(if (collapse) 3f else 4f)
        )
    }

    private fun toggleAutoCoach() {
        isAutoEnabled = !isAutoEnabled
        mainHandler.removeCallbacks(autoTickRunnable)
        if (isAutoEnabled) {
            autoCountdown = AUTO_INTERVAL_SEC
            btnAutoView?.text = "AUTO ${autoCountdown}s"
            btnAutoView?.setTextColor(Color.parseColor("#090D1A"))
            btnAutoView?.background = gradBox("#34D399", "#10B981", "#A7F3D0", 99f, 1f)
            Toast.makeText(this, "TFT V1.157: Bật tự động soi mỗi 20 giây", Toast.LENGTH_SHORT).show()
            captureAndAnalyzeScreen(silentToast = true)
            mainHandler.postDelayed(autoTickRunnable, 1000L)
        } else {
            btnAutoView?.text = "AUTO 20s"
            btnAutoView?.setTextColor(Color.parseColor("#CBD5E1"))
            btnAutoView?.background = gradBox("#162038", "#1E293B", "#475569", 99f, 1f)
        }
    }

    private fun toggleVoice() {
        isVoiceEnabled = !isVoiceEnabled
        if (isVoiceEnabled) {
            btnVoiceView?.text = "LOA: BẬT"
            btnVoiceView?.setTextColor(Color.parseColor("#6EE7B7"))
            btnVoiceView?.background = gradBox("#064E3B", "#065F46", "#34D399", 99f, 1f)
        } else {
            stopAllAudio()
            btnVoiceView?.text = "LOA: TẮT"
            btnVoiceView?.setTextColor(Color.parseColor("#FDA4AF"))
            btnVoiceView?.background = gradBox("#4C0519", "#881337", "#FB7185", 99f, 1f)
        }
    }

    private fun stopAllAudio() {
        orbView?.activePulse = false
        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        } catch (_: Exception) {}
        mediaPlayer = null
        fallbackTts?.stop()
    }

    private fun playAudioFile(file: File) {
        stopAllAudio()
        try {
            orbView?.activePulse = true
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    orbView?.activePulse = false
                    try { it.release() } catch (_: Exception) {}
                    if (mediaPlayer === it) mediaPlayer = null
                }
                prepare()
                start()
            }
        } catch (_: Exception) {
            orbView?.activePulse = false
            speakFallback(lastAnalysisText)
        }
    }

    private fun speakFallback(rawText: String) {
        if (!isVoiceEnabled || !fallbackTtsReady) return
        val clean = rawText.replace("*", "").replace("#", "").replace("|", ". ").trim()
        fallbackTts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "tft_fallback")
    }

    private fun callGeminiTts(cleanText: String, apiKey: String, voiceName: String, usePrebuiltSchema: Boolean): Pair<File?, String> {
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$TTS_MODEL:generateContent?key=$apiKey")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                connectTimeout = 15000
                readTimeout = 28000
                doOutput = true
            }

            val partObj = JSONObject().put("text", cleanText)
            val voiceCfg = if (usePrebuiltSchema) {
                JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName))
            } else {
                partObj.put("speechMetadata", JSONObject().put(
                    "style",
                    "warm, expressive, natural Vietnamese esports coach speaking fluently with human cadence, clear pauses, and encouraging tone"
                ))
                JSONObject().put("voice", voiceName)
            }

            val body = JSONObject()
                .put("contents", JSONArray().put(
                    JSONObject().put("role", "user").put("parts", JSONArray().put(partObj))
                ))
                .put("generationConfig", JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put("speechConfig", JSONObject().put("voiceConfig", voiceCfg))
                )

            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                return Pair(null, "HTTP $code: ${err.take(90)}")
            }

            val respText = conn.inputStream.bufferedReader().use { it.readText() }
            val part = JSONObject(respText)
                .getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0)

            val inlineObj = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
            val base64Audio = inlineObj?.optString("data") ?: return Pair(null, "No audio data")
            val audioBytes = Base64.decode(base64Audio, Base64.DEFAULT)
            val outFile = File(cacheDir, "tft_v1157_studio.wav")
            outFile.writeBytes(audioBytes)
            Pair(outFile, "OK")
        } catch (e: Exception) {
            Pair(null, e.message ?: "Error")
        }
    }

    private fun speakWithGeminiAiVoice(textToSpeak: String, apiKey: String) {
        if (!isVoiceEnabled) return
        val cleanText = textToSpeak
            .replace("NHỊP ĐỘ:", "")
            .replace("ĐỘI HÌNH & ĐỒ:", "")
            .replace("MẸO XẾP BÀI:", "")
            .replace("*", "").replace("#", "").replace("\n", ". ").trim()

        val voiceName = voiceList[voiceIdx].first
        voiceBadgeView?.text = "⏳ Đang tạo giọng AI Studio..."

        serviceScope.launch {
            val result = withContext(Dispatchers.IO) {
                // Attempt 1: Gemini 3.8 native voice + expressive style
                val r1 = callGeminiTts(cleanText, apiKey, voiceName, usePrebuiltSchema = false)
                if (r1.first != null) r1
                else callGeminiTts(cleanText, apiKey, voiceName, usePrebuiltSchema = true)
            }

            if (result.first != null && isVoiceEnabled) {
                lastAudioFile = result.first
                voiceBadgeView?.text = "🎙️ Giọng AI 3.8 Studio ($voiceName)"
                voiceBadgeView?.setTextColor(Color.parseColor("#34D399"))
                playAudioFile(result.first!!)
            } else {
                voiceBadgeView?.text = "⚠️ Giọng máy (TTS API: ${result.second.take(36)})"
                voiceBadgeView?.setTextColor(Color.parseColor("#FBBF24"))
                speakFallback(cleanText)
            }
        }
    }

    private fun captureAndAnalyzeScreen(silentToast: Boolean) {
        if (isCapturing) return
        val mp = mediaProjection ?: return
        isCapturing = true
        orbView?.activePulse = true
        if (!silentToast) {
            Toast.makeText(this, "TFT V1.157 đang phân tích bàn đấu...", Toast.LENGTH_SHORT).show()
        }

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val width = (metrics.widthPixels / 2).coerceAtLeast(480)
        val height = (metrics.heightPixels / 2).coerceAtLeast(360)
        val density = metrics.densityDpi

        imageReader?.close()
        virtualDisplay?.release()

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mp.createVirtualDisplay(
            "TFTV1157Capture",
            width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null, null
        )

        mainHandler.postDelayed({
            try {
                val image = imageReader?.acquireLatestImage()
                if (image != null) {
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * width
                    val bmp = Bitmap.createBitmap(width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888)
                    bmp.copyPixelsFromBuffer(buffer)
                    image.close()

                    val cropped = Bitmap.createBitmap(bmp, 0, 0, width, height)
                    bmp.recycle()

                    val baos = ByteArrayOutputStream()
                    cropped.compress(Bitmap.CompressFormat.JPEG, 76, baos)
                    cropped.recycle()
                    val base64Img = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)

                    virtualDisplay?.release()
                    imageReader?.close()
                    sendToGeminiVision(base64Img)
                } else {
                    isCapturing = false
                    orbView?.activePulse = false
                }
            } catch (e: Exception) {
                isCapturing = false
                orbView?.activePulse = false
            }
        }, 260)
    }

    private fun sendToGeminiVision(base64Img: String) {
        val apiKey = getSharedPreferences("tft_prefs", Context.MODE_PRIVATE).getString("gemini_api_key", "") ?: ""
        if (apiKey.isBlank()) {
            isCapturing = false
            orbView?.activePulse = false
            showStructuredHud("Chưa có Gemini API Key. Mở TFT V1.157 → nhấn 🔑 Key để dán mã.")
            return
        }

        val memoryBlock = if (recentMemory.isEmpty()) "" else "\nDiễn biến vòng trước: ${recentMemory.joinToString(" | ")}"

        serviceScope.launch {
            val reply = withContext(Dispatchers.IO) {
                try {
                    val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$VISION_MODEL:generateContent?key=$apiKey")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        setRequestProperty("Content-Type", "application/json")
                        connectTimeout = 20000
                        readTimeout = 35000
                        doOutput = true
                    }

                    val prompt = """
                        Bạn là HLV Thách Đấu ĐTCL Mùa 19 (Patch 19.1b) đang đồng hành trực tiếp cùng người chơi bằng văn nói tiếng Việt cực kỳ tự nhiên, gần gũi, không dùng dấu * hay #.
                        Hãy trả lời đúng 3 dòng ngắn gọn theo cấu trúc sau (mỗi dòng 1 câu súc tích):
                        NHỊP ĐỘ: (nên lên cấp, giữ 50 vàng hay xả tiền cứu máu ngay lúc này)
                        ĐỘI HÌNH & ĐỒ: (bài meta 19.1b hợp nhất hoặc xoay bài cứu nguy + món đồ nên ghép ngay / ưu tiên nhặt ở chợ)
                        MẸO XẾP BÀI: (1 mẹo xếp vị trí hoặc điều kiện mở khóa tướng Mùa 19 cần làm ngay)$memoryBlock
                    """.trimIndent()

                    val body = JSONObject().put(
                        "contents", JSONArray().put(
                            JSONObject().put(
                                "parts", JSONArray()
                                    .put(JSONObject().put("text", prompt))
                                    .put(
                                        JSONObject().put(
                                            "inline_data", JSONObject()
                                                .put("mime_type", "image/jpeg")
                                                .put("data", base64Img)
                                        )
                                    )
                            )
                        )
                    )

                    conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val respText = stream.bufferedReader().use { it.readText() }
                    if (code !in 200..299) {
                        "Lỗi API ($code): $respText"
                    } else {
                        JSONObject(respText)
                            .getJSONArray("candidates").getJSONObject(0)
                            .getJSONObject("content").getJSONArray("parts")
                            .getJSONObject(0).getString("text")
                    }
                } catch (e: Exception) {
                    "Lỗi kết nối AI: ${e.message}"
                }
            }
            isCapturing = false
            orbView?.activePulse = false
            lastAnalysisText = reply
            if (!reply.startsWith("Lỗi")) {
                if (recentMemory.size >= 3) recentMemory.removeFirst()
                recentMemory.addLast(reply.take(120))
                showStructuredHud(reply)
                speakWithGeminiAiVoice(reply, apiKey)
            } else {
                showStructuredHud(reply)
            }
        }
    }

    private fun makeMiniCard(label: String, text: String, accentHex: String, bgHex: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = gradBox(bgHex, "#0F172A", accentHex, 14f, 1f)
            setPadding(dp(11f), dp(8f), dp(11f), dp(8f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(7f) }

            addView(TextView(context).apply {
                this.text = label
                textSize = 10f
                letterSpacing = 0.05f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(accentHex))
            })
            addView(TextView(context).apply {
                this.text = text
                textSize = 12f
                setTextColor(Color.parseColor("#F1F5F9"))
                setLineSpacing(3f, 1.16f)
                setPadding(0, dp(3f), 0, 0)
            })
        }
    }

    private fun showStructuredHud(textContent: String) {
        removeSideHud()

        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val isLandscape = screenW > screenH
        val hudWidth = if (isLandscape) (screenW * 0.38).toInt() else (screenW * 0.86).toInt()
        val hudMaxScrollH = if (isLandscape) (screenH * 0.56).toInt() else (screenH * 0.38).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = gradBox("#EE090E1F", "#EE131B36", "#38BDF8", 20f, 1.4f)
            setPadding(dp(13f), dp(11f), dp(13f), dp(11f))
            elevation = 20f
            alpha = 0f
            translationX = 80f
        }

        // Top Header
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6f))
        }

        val title = TextView(this).apply {
            text = "TFT V1.157 • 3.8 FLASH"
            textSize = 11.5f
            letterSpacing = 0.05f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#F5C451"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnVoicePick = TextView(this).apply {
            text = voiceList[voiceIdx].second
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#E9D5FF"))
            background = gradBox("#3B0764", "#581C87", "#C084FC", 99f, 1f)
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
            setOnClickListener {
                voiceIdx = (voiceIdx + 1) % voiceList.size
                text = voiceList[voiceIdx].second
                Toast.makeText(this@ScreenCaptureService, "Giọng AI: ${voiceList[voiceIdx].first} (${voiceList[voiceIdx].second})", Toast.LENGTH_SHORT).show()
            }
        }

        val btnReplay = TextView(this).apply {
            text = "▶"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#7DD3FC"))
            background = gradBox("#0C4A6E", "#075985", "#38BDF8", 99f, 1f)
            layoutParams = LinearLayout.LayoutParams(dp(26f), dp(26f)).apply { marginStart = dp(6f) }
            setOnClickListener {
                val f = lastAudioFile
                if (f != null && f.exists()) playAudioFile(f) else speakFallback(lastAnalysisText)
            }
        }

        val btnClose = TextView(this).apply {
            text = "✕"
            textSize = 11f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FFE4E6"))
            background = gradBox("#4C0519", "#881337", "#FB7185", 99f, 1f)
            layoutParams = LinearLayout.LayoutParams(dp(26f), dp(26f)).apply { marginStart = dp(6f) }
            setOnClickListener {
                stopAllAudio()
                removeSideHud()
            }
        }

        headerRow.addView(title)
        headerRow.addView(btnVoicePick)
        headerRow.addView(btnReplay)
        headerRow.addView(btnClose)

        // Voice Engine Status Line
        val badge = TextView(this).apply {
            text = "🎙️ Sẵn sàng giọng AI 3.8 Studio"
            textSize = 10f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 0, 0, dp(8f))
        }
        voiceBadgeView = badge

        // Structured Cards
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, hudMaxScrollH)
        }
        val cardsWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val lines = textContent.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size >= 2 && !textContent.startsWith("Lỗi")) {
            val l1 = lines.find { it.startsWith("NHỊP ĐỘ", true) }?.substringAfter(":")?.trim() ?: lines.getOrNull(0).orEmpty()
            val l2 = lines.find { it.startsWith("ĐỘI HÌNH", true) }?.substringAfter(":")?.trim() ?: lines.getOrNull(1).orEmpty()
            val l3 = lines.find { it.startsWith("MẸO", true) }?.substringAfter(":")?.trim() ?: lines.drop(2).joinToString(" ")
            if (l1.isNotEmpty()) cardsWrap.addView(makeMiniCard("NHỊP ĐỘ & KINH TẾ", l1, "#F5C451", "#1E1B2E"))
            if (l2.isNotEmpty()) cardsWrap.addView(makeMiniCard("ĐỘI HÌNH & GHÉP ĐỒ", l2, "#38BDF8", "#10203A"))
            if (l3.isNotEmpty()) cardsWrap.addView(makeMiniCard("XẾP BÀI & MỞ KHÓA", l3, "#34D399", "#0D2626"))
        } else {
            cardsWrap.addView(makeMiniCard("THÔNG BÁO", textContent, "#FB7185", "#261221"))
        }

        scroll.addView(cardsWrap)
        container.addView(headerRow)
        container.addView(badge)
        container.addView(scroll)

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            hudWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = dp(12f)
            y = 0
        }

        resultOverlayView = container
        windowManager.addView(container, params)
        container.animate().alpha(1f).translationX(0f).setDuration(220L).setInterpolator(DecelerateInterpolator()).start()
    }

    private fun removeSideHud() {
        resultOverlayView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            resultOverlayView = null
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "TFT V1.157 Pro Coach", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("TFT V1.157 • HLV 3.8 Flash đang chạy")
            .setContentText("Chạm biểu tượng lục giác Neon để soi trận đấu bằng giọng nói AI.")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        isAutoEnabled = false
        mainHandler.removeCallbacks(autoTickRunnable)
        stopAllAudio()
        fallbackTts?.shutdown()
        orbView?.release()
        serviceScope.cancel()
        removeSideHud()
        toolbarView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
    }
}
