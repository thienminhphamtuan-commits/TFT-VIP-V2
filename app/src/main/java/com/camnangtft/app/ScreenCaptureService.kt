package com.camnangtft.app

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
import android.graphics.Color
import android.graphics.PixelFormat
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

class ScreenCaptureService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "tft_v1157_live"
        private const val NOTIF_ID = 1157
        private const val AUTO_INTERVAL_SEC = 20
        private const val VISION_MODEL = "gemini-3.8-flash"
        private const val TTS_MODEL = "gemini-3.8-flash-lite-tts"
    }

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
    private var expandedGroup: LinearLayout? = null
    private var miniOrbBtn: TextView? = null
    private var btnAutoView: TextView? = null
    private var btnVoiceView: TextView? = null
    private var resultOverlayView: View? = null

    private var isCapturing = false
    private var isAutoEnabled = false
    private var isVoiceEnabled = true
    private var isCollapsed = false
    private var selectedVoice = "Kore"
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
            btnAutoView?.text = "⏱ ${autoCountdown}s"
            mainHandler.postDelayed(this, 1000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = fallbackTts?.setLanguage(Locale("vi", "VN"))
            fallbackTtsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            fallbackTts?.setSpeechRate(1.06f)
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

    private fun gradPill(startHex: String, endHex: String, strokeHex: String, radiusDp: Float = 99f): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(Color.parseColor(startHex), Color.parseColor(endHex))
        ).apply {
            cornerRadius = radiusDp * resources.displayMetrics.density
            setStroke(dp(1.3f), Color.parseColor(strokeHex))
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingCapsule() {
        if (toolbarView != null) return

        val rootBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = gradPill("#D90B1124", "#D9171B36", "#C084FC", 99f)
            setPadding(dp(6f), dp(5f), dp(8f), dp(5f))
            elevation = 16f
        }

        // Glowing Orb (drag to move, tap to expand when collapsed or scan)
        val orb = TextView(this).apply {
            text = "⚡"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#090D1A"))
            background = gradPill("#FDE047", "#F59E0B", "#FEF9C3", 99f)
            layoutParams = LinearLayout.LayoutParams(dp(34f), dp(34f))
            elevation = 8f
        }
        miniOrbBtn = orb

        val group = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        expandedGroup = group

        val btnScan = TextView(this).apply {
            text = "Soi"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FEF08A"))
            background = gradPill("#1E293B", "#2E1A47", "#F5C451", 99f)
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            setOnClickListener { captureAndAnalyzeScreen(silentToast = false) }
        }

        val btnAuto = TextView(this).apply {
            text = "⏱ 20s"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#CBD5E1"))
            background = gradPill("#162038", "#1E293B", "#475569", 99f)
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            setOnClickListener { toggleAutoCoach() }
        }
        btnAutoView = btnAuto

        val btnVoice = TextView(this).apply {
            text = "🔊"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#6EE7B7"))
            background = gradPill("#064E3B", "#065F46", "#34D399", 99f)
            layoutParams = LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { marginStart = dp(6f) }
            setOnClickListener { toggleVoice() }
        }
        btnVoiceView = btnVoice

        val btnMini = TextView(this).apply {
            text = "◀"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(dp(8f), dp(6f), dp(4f), dp(6f))
            setOnClickListener { setCollapsed(true) }
        }

        val lpItem = {
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6f) }
        }

        group.addView(btnScan, lpItem())
        group.addView(btnAuto, lpItem())
        group.addView(btnVoice)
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
            y = dp(48f)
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
            dp(if (collapse) 4f else 6f),
            dp(if (collapse) 4f else 5f),
            dp(if (collapse) 4f else 8f),
            dp(if (collapse) 4f else 5f)
        )
    }

    private fun toggleAutoCoach() {
        isAutoEnabled = !isAutoEnabled
        mainHandler.removeCallbacks(autoTickRunnable)
        if (isAutoEnabled) {
            autoCountdown = AUTO_INTERVAL_SEC
            btnAutoView?.text = "⏱ ${autoCountdown}s"
            btnAutoView?.setTextColor(Color.parseColor("#090D1A"))
            btnAutoView?.background = gradPill("#34D399", "#10B981", "#A7F3D0", 99f)
            Toast.makeText(this, "TFT V1.157: Bật tự động soi mỗi 20s!", Toast.LENGTH_SHORT).show()
            captureAndAnalyzeScreen(silentToast = true)
            mainHandler.postDelayed(autoTickRunnable, 1000L)
        } else {
            btnAutoView?.text = "⏱ 20s"
            btnAutoView?.setTextColor(Color.parseColor("#CBD5E1"))
            btnAutoView?.background = gradPill("#162038", "#1E293B", "#475569", 99f)
            Toast.makeText(this, "Đã tắt tự động soi.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleVoice() {
        isVoiceEnabled = !isVoiceEnabled
        if (isVoiceEnabled) {
            btnVoiceView?.text = "🔊"
            btnVoiceView?.setTextColor(Color.parseColor("#6EE7B7"))
            btnVoiceView?.background = gradPill("#064E3B", "#065F46", "#34D399", 99f)
            Toast.makeText(this, "Bật giọng nói AI ($selectedVoice)", Toast.LENGTH_SHORT).show()
        } else {
            stopAllAudio()
            btnVoiceView?.text = "🔇"
            btnVoiceView?.setTextColor(Color.parseColor("#FDA4AF"))
            btnVoiceView?.background = gradPill("#4C0519", "#881337", "#FB7185", 99f)
            Toast.makeText(this, "Đã tắt giọng nói", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopAllAudio() {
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
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    try { it.release() } catch (_: Exception) {}
                    if (mediaPlayer === it) mediaPlayer = null
                }
                prepare()
                start()
            }
        } catch (_: Exception) {
            speakFallback(lastAnalysisText)
        }
    }

    private fun speakFallback(rawText: String) {
        if (!isVoiceEnabled || !fallbackTtsReady) return
        val clean = rawText.replace("*", "").replace("#", "").replace("•", ",").trim()
        fallbackTts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "tft_fallback_voice")
    }

    private fun speakWithGeminiAiVoice(textToSpeak: String, apiKey: String) {
        if (!isVoiceEnabled) return
        val cleanText = textToSpeak.replace("*", "").replace("#", "").replace("•", ",").trim()
        serviceScope.launch {
            val wavFile = withContext(Dispatchers.IO) {
                try {
                    val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$TTS_MODEL:generateContent?key=$apiKey")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        setRequestProperty("Content-Type", "application/json")
                        connectTimeout = 15000
                        readTimeout = 25000
                        doOutput = true
                    }

                    val styleDesc = if (selectedVoice == "Kore") {
                        "warm, natural, expressive Vietnamese female esports coach speaking briskly and encouragingly like a real human friend"
                    } else {
                        "energetic, natural, confident Vietnamese male esports caster speaking smoothly and conversationally"
                    }

                    val body = JSONObject()
                        .put("contents", JSONArray().put(
                            JSONObject()
                                .put("role", "user")
                                .put("parts", JSONArray().put(
                                    JSONObject()
                                        .put("text", cleanText)
                                        .put("speechMetadata", JSONObject().put("style", styleDesc))
                                ))
                        ))
                        .put("generationConfig", JSONObject()
                            .put("responseModalities", JSONArray().put("AUDIO"))
                            .put("speechConfig", JSONObject().put(
                                "voiceConfig", JSONObject().put("voice", selectedVoice)
                            ))
                        )

                    conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                    if (conn.responseCode !in 200..299) return@withContext null

                    val respText = conn.inputStream.bufferedReader().use { it.readText() }
                    val part = JSONObject(respText)
                        .getJSONArray("candidates")
                        .getJSONObject(0)
                        .getJSONObject("content")
                        .getJSONArray("parts")
                        .getJSONObject(0)

                    val inlineObj = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
                    val base64Audio = inlineObj?.optString("data") ?: return@withContext null
                    if (base64Audio.isBlank()) return@withContext null

                    val audioBytes = Base64.decode(base64Audio, Base64.DEFAULT)
                    val outFile = File(cacheDir, "tft_v1157_voice.wav")
                    outFile.writeBytes(audioBytes)
                    outFile
                } catch (_: Exception) {
                    null
                }
            }

            if (wavFile != null && isVoiceEnabled) {
                lastAudioFile = wavFile
                playAudioFile(wavFile)
            } else {
                speakFallback(cleanText)
            }
        }
    }

    private fun captureAndAnalyzeScreen(silentToast: Boolean) {
        if (isCapturing) return
        val mp = mediaProjection ?: return
        isCapturing = true
        if (!silentToast) {
            Toast.makeText(this, "⚡ TFT V1.157 đang soi trận đấu...", Toast.LENGTH_SHORT).show()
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
                    if (!silentToast) Toast.makeText(this, "Chưa bắt được khung hình, bấm lại nhé!", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                isCapturing = false
                if (!silentToast) Toast.makeText(this, "Lỗi chụp màn hình: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }, 260)
    }

    private fun sendToGeminiVision(base64Img: String) {
        val apiKey = getSharedPreferences("tft_prefs", Context.MODE_PRIVATE).getString("gemini_api_key", "") ?: ""
        if (apiKey.isBlank()) {
            isCapturing = false
            showSideHud("Chưa có Gemini API Key. Hãy mở TFT V1.157 → nhấn 🔑 Key để dán mã.")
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
                        Bạn là HLV Thách Đấu ĐTCL Mùa 19 (Patch 19.1b) đang nói chuyện trực tiếp với người chơi bằng giọng nói tiếng Việt tự nhiên, gần gũi (không dùng ký hiệu *, #, gạch đầu dòng).
                        Nhìn màn hình trận đấu hiện tại và nói ngắn gọn đúng 3 đến 4 câu súc tích:
                        1) Đánh giá nhịp độ ngay lúc này (nếu máu thấp thì báo xả tiền cứu Top 4, giàu thì báo lên cấp hay giữ 50 vàng).
                        2) Gợi ý bài meta 19.1b hợp nhất hoặc cách xoay bài khi gặp bất lợi.
                        3) Nên ghép ngay món đồ nào từ mảnh đang có hoặc ưu tiên nhặt mảnh gì ở vòng chợ.
                        4) Một mẹo xếp bài hoặc mở khóa tướng Mùa 19.$memoryBlock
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
                        val json = JSONObject(respText)
                        json.getJSONArray("candidates")
                            .getJSONObject(0)
                            .getJSONObject("content")
                            .getJSONArray("parts")
                            .getJSONObject(0)
                            .getString("text")
                    }
                } catch (e: Exception) {
                    "Lỗi kết nối AI: ${e.message}"
                }
            }
            isCapturing = false
            lastAnalysisText = reply
            if (!reply.startsWith("Lỗi")) {
                if (recentMemory.size >= 3) recentMemory.removeFirst()
                recentMemory.addLast(reply.take(120))
                showSideHud(reply)
                speakWithGeminiAiVoice(reply, apiKey)
            } else {
                showSideHud(reply)
            }
        }
    }

    private fun showSideHud(textContent: String) {
        removeSideHud()

        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val isLandscape = screenW > screenH
        val hudWidth = if (isLandscape) (screenW * 0.36).toInt() else (screenW * 0.84).toInt()
        val hudMaxScrollH = if (isLandscape) (screenH * 0.48).toInt() else (screenH * 0.34).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = gradPill("#E60B1124", "#E6161C38", "#38BDF8", 20f)
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            elevation = 16f
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8f))
        }

        val title = TextView(this).apply {
            text = "⚡ TFT V1.157"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#F5C451"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnSwitchVoice = TextView(this).apply {
            text = if (selectedVoice == "Kore") "👩 Nữ" else "👨 Nam"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#E9D5FF"))
            background = gradPill("#3B0764", "#581C87", "#C084FC", 99f)
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
            setOnClickListener {
                selectedVoice = if (selectedVoice == "Kore") "Puck" else "Kore"
                text = if (selectedVoice == "Kore") "👩 Nữ" else "👨 Nam"
                Toast.makeText(this@ScreenCaptureService, "Giọng AI: $selectedVoice", Toast.LENGTH_SHORT).show()
            }
        }

        val btnReplay = TextView(this).apply {
            text = "🔊"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#7DD3FC"))
            background = gradPill("#0C4A6E", "#075985", "#38BDF8", 99f)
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
            background = gradPill("#4C0519", "#881337", "#FB7185", 99f)
            layoutParams = LinearLayout.LayoutParams(dp(26f), dp(26f)).apply { marginStart = dp(6f) }
            setOnClickListener {
                stopAllAudio()
                removeSideHud()
            }
        }

        headerRow.addView(title)
        headerRow.addView(btnSwitchVoice)
        headerRow.addView(btnReplay)
        headerRow.addView(btnClose)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                hudMaxScrollH
            )
        }

        val body = TextView(this).apply {
            text = textContent
            textSize = 12f
            setTextColor(Color.parseColor("#F1F5F9"))
            setLineSpacing(4f, 1.2f)
        }
        scroll.addView(body)

        container.addView(headerRow)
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
    }

    private fun removeSideHud() {
        resultOverlayView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            resultOverlayView = null
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "TFT V1.157 HLV Trực Tiếp", NotificationManager.IMPORTANCE_LOW)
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
            .setContentTitle("TFT V1.157 đang chạy nổi")
            .setContentText("Chạm nút ⚡ để soi trận đấu hoặc thu gọn gọn gàng.")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        isAutoEnabled = false
        mainHandler.removeCallbacks(autoTickRunnable)
        stopAllAudio()
        fallbackTts?.shutdown()
        serviceScope.cancel()
        removeSideHud()
        toolbarView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
    }
}
