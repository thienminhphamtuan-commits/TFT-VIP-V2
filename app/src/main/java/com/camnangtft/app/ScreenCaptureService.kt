package com.camnangtft.app

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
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
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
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
        private const val TTS_MODEL_BACKUP = "gemini-2.5-flash-tts"
        private const val TTS_MODEL = "gemini-3.8-flash-tts"
        private const val MEMORY_TIMEOUT_MS = 12 * 60 * 1000L
    }

    private val fixedFemaleVoice = "Kore" // 1 giọng nữ ấm áp, nhẹ nhàng duy nhất
    // 7 independent Free-Tier Vision models (empty thinkingLevel = omit thinkingConfig for Gemini 2.0)
    private val visionModels = listOf(
        Pair("gemini-3.5-flash-lite", "MINIMAL"),
        Pair("gemini-3.1-flash-lite", "MINIMAL"),
        Pair("gemini-2.0-flash-lite", ""),
        Pair("gemini-3.6-flash", "MINIMAL"),
        Pair("gemini-2.5-flash-lite", "LOW"),
        Pair("gemini-2.0-flash", ""),
        Pair("gemini-3.8-flash", "LOW")
    )
    private var visionModelIdx = 0
    private var apiKeyIdx = 0

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var mediaPlayer: MediaPlayer? = null
    private var fallbackTts: TextToSpeech? = null
    private var fallbackTtsReady = false
    private var speechRecognizer: SpeechRecognizer? = null

    private var toolbarView: View? = null
    private var toolbarParams: WindowManager.LayoutParams? = null
    private var orbView: GlowingHexOrb? = null
    private var expandedGroup: LinearLayout? = null
    private var btnAutoView: TextView? = null
    private var btnMicView: TextView? = null
    private var btnHudToggleView: TextView? = null
    private var btnNewbieView: TextView? = null
    private var resultOverlayView: View? = null
    private var quickAskOverlayView: View? = null
    private var voiceBadgeView: TextView? = null

    private var isCapturing = false
    private var isAutoEnabled = false
    private var isVoiceEnabled = true
    private var isHudEnabled = true
    private var isCollapsed = false
    private var isListening = false
    private var isNewbieMode = true
    private var autoCountdown = AUTO_INTERVAL_SEC

    private var lastAnalysisText = ""
    private var lastAnalysisMode = "NORMAL"
    private var lastAudioFile: File? = null
    private var lastCapturedBase64: String? = null
    private var lastCapturedTime = 0L
    private var lastScanTimestamp = 0L
    private val recentMemory = ArrayDeque<String>()

    private val autoTickRunnable = object : Runnable {
        override fun run() {
            if (!isAutoEnabled) return
            autoCountdown--
            if (autoCountdown <= 0) {
                autoCountdown = AUTO_INTERVAL_SEC
                if (!isCapturing) captureAndAnalyzeScreen("NORMAL", null, silentToast = true)
            }
            btnAutoView?.text = "${autoCountdown}s"
            mainHandler.postDelayed(this, 1000L)
        }
    }

    // Zero-allocation 60fps Neon Hex Orb (pre-computes Path & RadialGradient in onSizeChanged)
    inner class GlowingHexOrb(context: Context) : View(context) {
        private var phase = 0f
        var activePulse = false
            set(value) {
                field = value
                invalidate()
            }

        private var cx = 0f
        private var cy = 0f
        private var radius = 0f
        private var idleShader: RadialGradient? = null
        private var activeShader: RadialGradient? = null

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
        private val corePath = Path()

        private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 2600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
        }

        init { animator.start() }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            cx = w / 2f
            cy = h / 2f
            radius = (minOf(w, h) / 2f) - 5f
            if (radius <= 0f) return

            idleShader = RadialGradient(cx, cy, radius + 6f, Color.parseColor("#66EC4899"), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            activeShader = RadialGradient(cx, cy, radius + 6f, Color.parseColor("#8838BDF8"), Color.TRANSPARENT, Shader.TileMode.CLAMP)

            hexPath.reset()
            for (i in 0 until 6) {
                val angle = Math.toRadians((60 * i - 30).toDouble())
                val px = cx + (radius * 0.78f) * cos(angle).toFloat()
                val py = cy + (radius * 0.78f) * sin(angle).toFloat()
                if (i == 0) hexPath.moveTo(px, py) else hexPath.lineTo(px, py)
            }
            hexPath.close()

            val cr = radius * 0.28f
            corePath.reset()
            corePath.moveTo(cx, cy - cr)
            corePath.lineTo(cx + cr, cy)
            corePath.lineTo(cx, cy + cr)
            corePath.lineTo(cx - cr, cy)
            corePath.close()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (radius <= 0f) return

            glowPaint.shader = if (activePulse) activeShader else idleShader
            canvas.drawCircle(cx, cy, radius + 5f, glowPaint)

            canvas.drawPath(hexPath, hexFillPaint)
            hexStrokePaint.color = if (activePulse) Color.parseColor("#34D399") else Color.parseColor("#38BDF8")
            canvas.drawPath(hexPath, hexStrokePaint)

            ringPaint.color = if (activePulse) Color.parseColor("#34D399") else Color.parseColor("#F5C451")
            canvas.drawArc(cx - radius, cy - radius, cx + radius, cy + radius, phase, if (activePulse) 170f else 80f, false, ringPaint)

            canvas.drawPath(corePath, corePaint)
        }

        fun release() { animator.cancel() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = fallbackTts?.setLanguage(Locale("vi", "VN"))
            fallbackTtsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            fallbackTts?.setSpeechRate(0.96f)
            fallbackTts?.setPitch(1.06f)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Automatically adapt VirtualDisplay & capsule position when rotating Portrait <-> Landscape (entering TFT!)
        mainHandler.postDelayed({
            if (mediaProjection != null) {
                lastCapturedBase64 = null
                setupPersistentVirtualDisplay()
            }
            clampToolbarToScreen()
        }, 250L)
    }

    private fun clampToolbarToScreen() {
        val bar = toolbarView ?: return
        val params = toolbarParams ?: return
        val maxX = (resources.displayMetrics.widthPixels - dp(56f)).coerceAtLeast(0)
        val maxY = (resources.displayMetrics.heightPixels - dp(56f)).coerceAtLeast(0)
        params.x = params.x.coerceIn(0, maxX)
        params.y = params.y.coerceIn(dp(8f), maxY)
        try { windowManager.updateViewLayout(bar, params) } catch (_: Exception) {}
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }

        val prefs = getSharedPreferences("tft_prefs", Context.MODE_PRIVATE)
        isHudEnabled = prefs.getBoolean("hud_enabled", true)
        isNewbieMode = prefs.getBoolean("newbie_mode", true)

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
                override fun onStop() { stopSelf() }
            }, mainHandler)
            windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            setupPersistentVirtualDisplay()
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
            background = gradBox("#E60B1024", "#E61B163A", "#8B5CF6", 99f, 1.3f)
            setPadding(dp(5f), dp(4f), dp(8f), dp(4f))
            elevation = 18f
        }

        val orb = GlowingHexOrb(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38f), dp(38f))
        }
        orbView = orb

        val group = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        expandedGroup = group

        val btnScan = TextView(this).apply {
            text = "SOI"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#090D1A"))
            background = gradBox("#FDE047", "#F59E0B", "#FEF9C3", 99f, 1f)
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            setOnClickListener { captureAndAnalyzeScreen("NORMAL", null, silentToast = false) }
        }

        val btnAugment = TextView(this).apply {
            text = "🃏 LÕI"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FCE7F3"))
            background = gradBox("#BE185D", "#7E22CE", "#F472B6", 99f, 1f)
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
            setOnClickListener { captureAndAnalyzeScreen("AUGMENT", null, silentToast = false) }
        }

        val btnItem = TextView(this).apply {
            text = "🛠️ ĐỒ"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FEF3C7"))
            background = gradBox("#B45309", "#D97706", "#FBBF24", 99f, 1f)
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
            setOnClickListener { captureAndAnalyzeScreen("ITEM", null, silentToast = false) }
        }

        val btnMic = TextView(this).apply {
            text = "🎤 HỎI"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#E0F2FE"))
            background = gradBox("#0369A1", "#1D4ED8", "#38BDF8", 99f, 1f)
            setPadding(dp(9f), dp(6f), dp(9f), dp(6f))
            setOnClickListener { startVoiceQuestion() }
            setOnLongClickListener { showQuickAskPanel(); true }
        }
        btnMicView = btnMic

        val btnAuto = TextView(this).apply {
            text = "20s"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#CBD5E1"))
            background = gradBox("#162038", "#1E293B", "#475569", 99f, 1f)
            setPadding(dp(9f), dp(6f), dp(9f), dp(6f))
            setOnClickListener { toggleAutoCoach() }
        }
        btnAutoView = btnAuto

        val btnNewbie = TextView(this).apply {
            text = if (isNewbieMode) "🌱 MỚI" else "🏆 PRO"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(if (isNewbieMode) "#052E16" else "#E2E8F0"))
            background = if (isNewbieMode) gradBox("#86EFAC", "#22C55E", "#DCFCE7", 99f, 1f)
            else gradBox("#334155", "#1E293B", "#64748B", 99f, 1f)
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
            setOnClickListener { toggleNewbieMode() }
        }
        btnNewbieView = btnNewbie

        val btnHudToggle = TextView(this).apply {
            text = if (isHudEnabled) "📋 BẢNG" else "📋 ẨN"
            textSize = 10f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(if (isHudEnabled) "#090D1A" else "#CBD5E1"))
            background = if (isHudEnabled) gradBox("#38BDF8", "#0EA5E9", "#BAE6FD", 99f, 1f)
            else gradBox("#162038", "#1E293B", "#475569", 99f, 1f)
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
            setOnClickListener { toggleHudPanel() }
        }
        btnHudToggleView = btnHudToggle

        val btnMini = TextView(this).apply {
            text = "‹"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(dp(7f), dp(2f), dp(5f), dp(2f))
            setOnClickListener { setCollapsed(true) }
        }

        val btnPowerOff = TextView(this).apply {
            text = "⏻"
            textSize = 11.5f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FFE4E6"))
            background = gradBox("#BE123C", "#881337", "#FDA4AF", 99f, 1f)
            layoutParams = LinearLayout.LayoutParams(dp(26f), dp(26f)).apply { marginStart = dp(3f) }
            setOnClickListener {
                Toast.makeText(this@ScreenCaptureService, "⏻ Đã tắt HLV nổi TFT V1.157", Toast.LENGTH_SHORT).show()
                stopSelf()
            }
        }

        val lp = {
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(5f) }
        }

        group.addView(btnScan, lp())
        group.addView(btnAugment, lp())
        group.addView(btnItem, lp())
        group.addView(btnMic, lp())
        group.addView(btnAuto, lp())
        group.addView(btnNewbie, lp())
        group.addView(btnHudToggle, lp())
        group.addView(btnMini)
        group.addView(btnPowerOff)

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
            x = dp(10f)
            y = dp(40f)
        }
        toolbarParams = params

        var initialX = 0; var initialY = 0; var initialTouchX = 0f; var initialTouchY = 0f; var moved = false
        orb.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x; initialY = params.y; initialTouchX = event.rawX; initialTouchY = event.rawY; moved = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) moved = true
                    val maxX = (resources.displayMetrics.widthPixels - dp(50f)).coerceAtLeast(0)
                    val maxY = (resources.displayMetrics.heightPixels - dp(50f)).coerceAtLeast(0)
                    params.x = (initialX + dx).coerceIn(0, maxX)
                    params.y = (initialY + dy).coerceIn(dp(4f), maxY)
                    windowManager.updateViewLayout(rootBar, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        if (isCollapsed) setCollapsed(false) else captureAndAnalyzeScreen("NORMAL", null, silentToast = false)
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
        toolbarView?.setPadding(dp(if (collapse) 3f else 5f), dp(if (collapse) 3f else 4f), dp(if (collapse) 3f else 8f), dp(if (collapse) 3f else 4f))
    }

    private fun toggleNewbieMode() {
        isNewbieMode = !isNewbieMode
        getSharedPreferences("tft_prefs", Context.MODE_PRIVATE).edit().putBoolean("newbie_mode", isNewbieMode).apply()
        if (isNewbieMode) {
            btnNewbieView?.text = "🌱 MỚI"
            btnNewbieView?.setTextColor(Color.parseColor("#052E16"))
            btnNewbieView?.background = gradBox("#86EFAC", "#22C55E", "#DCFCE7", 99f, 1f)
            Toast.makeText(this, "🌱 Chế độ NGƯỜI MỚI: Bỏ thuật ngữ khó, chỉ từng bước dễ hiểu!", Toast.LENGTH_SHORT).show()
        } else {
            btnNewbieView?.text = "🏆 PRO"
            btnNewbieView?.setTextColor(Color.parseColor("#E2E8F0"))
            btnNewbieView?.background = gradBox("#334155", "#1E293B", "#64748B", 99f, 1f)
            Toast.makeText(this, "🏆 Chế độ PRO: Phân tích chiến thuật leo rank chuyên sâu.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleHudPanel() {
        isHudEnabled = !isHudEnabled
        getSharedPreferences("tft_prefs", Context.MODE_PRIVATE).edit().putBoolean("hud_enabled", isHudEnabled).apply()
        if (isHudEnabled) {
            btnHudToggleView?.text = "📋 BẢNG"
            btnHudToggleView?.setTextColor(Color.parseColor("#090D1A"))
            btnHudToggleView?.background = gradBox("#38BDF8", "#0EA5E9", "#BAE6FD", 99f, 1f)
            if (lastAnalysisText.isNotBlank()) {
                showStructuredHud(lastAnalysisText, lastAnalysisMode)
            } else {
                Toast.makeText(this, "📋 Đã BẬT bảng thông tin (bấm SOI để xem).", Toast.LENGTH_SHORT).show()
            }
        } else {
            removeSideHud()
        removeQuickAskPanel()
            btnHudToggleView?.text = "📋 ẨN"
            btnHudToggleView?.setTextColor(Color.parseColor("#CBD5E1"))
            btnHudToggleView?.background = gradBox("#162038", "#1E293B", "#475569", 99f, 1f)
            Toast.makeText(this, "📋 Đã ẨN bảng thông tin (chỉ nghe giọng đọc).", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startVoiceQuestion() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Chưa có quyền Micro — mở bảng Hỏi Nhanh để chọn hoặc gõ câu hỏi!", Toast.LENGTH_SHORT).show()
            showQuickAskPanel()
            return
        }
        if (isListening) {
            try { speechRecognizer?.stopListening() } catch (_: Exception) {}
            resetMicButton()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Máy chưa bật Google Giọng nói — dùng bảng Hỏi Nhanh nhé!", Toast.LENGTH_SHORT).show()
            showQuickAskPanel()
            return
        }
        stopAllAudio()
        isListening = true
        orbView?.activePulse = true
        btnMicView?.text = "🔴 NÓI..."
        btnMicView?.background = gradBox("#E11D48", "#BE123C", "#FDA4AF", 99f, 1f)

        try {
            speechRecognizer?.destroy()
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        Toast.makeText(this@ScreenCaptureService, "🎤 Đang nghe... Hãy nói câu hỏi!", Toast.LENGTH_SHORT).show()
                    }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() { resetMicButton() }
                    override fun onError(error: Int) {
                        resetMicButton()
                        Toast.makeText(this@ScreenCaptureService, "Mic không nghe rõ — mở bảng Hỏi Nhanh cho tiện!", Toast.LENGTH_SHORT).show()
                        showQuickAskPanel()
                    }
                    override fun onResults(results: Bundle?) {
                        resetMicButton()
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val question = matches?.firstOrNull()?.trim()
                        if (!question.isNullOrBlank()) {
                            Toast.makeText(this@ScreenCaptureService, "Bạn hỏi: $question", Toast.LENGTH_SHORT).show()
                            captureAndAnalyzeScreen("QA", question, silentToast = true)
                        } else {
                            showQuickAskPanel()
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            resetMicButton()
            showQuickAskPanel()
        }
    }

    private fun removeQuickAskPanel() {
        quickAskOverlayView?.let { try { windowManager.removeView(it) } catch (_: Exception) {}; quickAskOverlayView = null }
    }

    private fun showQuickAskPanel() {
        removeQuickAskPanel()
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val panelW = if (screenW > screenH) (screenW * 0.44).toInt() else (screenW * 0.88).toInt()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = gradBox("#F20B1024", "#F21E1B4B", "#38BDF8", 18f, 1.4f)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            elevation = 24f
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8f))
        }
        val title = TextView(this).apply {
            text = "💬 HỎI NHANH HLV (1 CHẠM)"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(this).apply {
            text = "✕"
            textSize = 11f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FFE4E6"))
            background = gradBox("#4C0519", "#881337", "#FB7185", 99f, 1f)
            layoutParams = LinearLayout.LayoutParams(dp(24f), dp(24f))
            setOnClickListener { removeQuickAskPanel() }
        }
        topRow.addView(title); topRow.addView(closeBtn)

        val presets = listOf(
            "Ghép đồ gì từ các mảnh đang có?" to "🛠️ Ghép đồ gì?",
            "Trong shop nên mua con tướng nào?" to "🛒 Mua con nào?",
            "Nên giữ tiền hay bấm Mua XP?" to "💰 Giữ tiền hay lên cấp?",
            "Xếp vị trí tướng trên sân thế nào?" to "♟️ Xếp bài sao?"
        )
        val gridRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, dp(6f)) }
        val gridRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, dp(8f)) }

        presets.forEachIndexed { i, (fullQ, shortLabel) ->
            val chip = TextView(this).apply {
                text = shortLabel
                textSize = 11f
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#E0F2FE"))
                background = gradBox("#0C4A6E", "#1E3A8A", "#38BDF8", 12f, 1f)
                setPadding(dp(8f), dp(7f), dp(8f), dp(7f))
                setOnClickListener {
                    removeQuickAskPanel()
                    captureAndAnalyzeScreen("QA", fullQ, silentToast = false)
                }
            }
            val lpChip = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i % 2 == 0) marginEnd = dp(6f)
            }
            if (i < 2) gridRow1.addView(chip, lpChip) else gridRow2.addView(chip, lpChip)
        }

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val edit = EditText(this).apply {
            hint = "Hoặc gõ câu hỏi bất kỳ..."
            setHintTextColor(Color.parseColor("#94A3B8"))
            setTextColor(Color.WHITE)
            textSize = 12f
            setSingleLine(true)
            background = gradBox("#090D1A", "#111827", "#64748B", 12f, 1f)
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6f) }
        }
        val sendBtn = TextView(this).apply {
            text = "Gửi"
            textSize = 11.5f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = gradBox("#EC4899", "#8B5CF6", "#F472B6", 12f, 1f)
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            setOnClickListener {
                val q = edit.text.toString().trim()
                if (q.isNotEmpty()) {
                    removeQuickAskPanel()
                    captureAndAnalyzeScreen("QA", q, silentToast = false)
                }
            }
        }
        inputRow.addView(edit); inputRow.addView(sendBtn)

        card.addView(topRow); card.addView(gridRow1); card.addView(gridRow2); card.addView(inputRow)

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        // Focusable window so soft keyboard works smoothly if user taps EditText
        val params = WindowManager.LayoutParams(
            panelW, WindowManager.LayoutParams.WRAP_CONTENT, layoutType,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER }

        quickAskOverlayView = card
        windowManager.addView(card, params)
    }

    private fun resetMicButton() {
        isListening = false
        orbView?.activePulse = false
        btnMicView?.text = "🎤 HỎI"
        btnMicView?.background = gradBox("#0369A1", "#1D4ED8", "#38BDF8", 99f, 1f)
    }

    private fun toggleAutoCoach() {
        isAutoEnabled = !isAutoEnabled
        mainHandler.removeCallbacks(autoTickRunnable)
        if (isAutoEnabled) {
            autoCountdown = AUTO_INTERVAL_SEC
            btnAutoView?.text = "${autoCountdown}s"
            btnAutoView?.setTextColor(Color.parseColor("#090D1A"))
            btnAutoView?.background = gradBox("#34D399", "#10B981", "#A7F3D0", 99f, 1f)
            Toast.makeText(this, "TFT V1.157: Tự động soi mỗi 20s!", Toast.LENGTH_SHORT).show()
            captureAndAnalyzeScreen("NORMAL", null, silentToast = true)
            mainHandler.postDelayed(autoTickRunnable, 1000L)
        } else {
            btnAutoView?.text = "20s"
            btnAutoView?.setTextColor(Color.parseColor("#CBD5E1"))
            btnAutoView?.background = gradBox("#162038", "#1E293B", "#475569", 99f, 1f)
        }
    }

    private fun stopAllAudio() {
        orbView?.activePulse = false
        try { mediaPlayer?.stop(); mediaPlayer?.release() } catch (_: Exception) {}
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
                setOnPreparedListener { it.start() }
                setOnCompletionListener {
                    orbView?.activePulse = false
                    try { it.release() } catch (_: Exception) {}
                    if (mediaPlayer === it) mediaPlayer = null
                }
                setOnErrorListener { mp, _, _ ->
                    orbView?.activePulse = false
                    try { mp.release() } catch (_: Exception) {}
                    if (mediaPlayer === mp) mediaPlayer = null
                    speakFallback(lastAnalysisText)
                    true
                }
                prepareAsync()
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

    private fun callGeminiTts(cleanText: String, apiKey: String, ttsModel: String): Pair<File?, String> {
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$ttsModel:generateContent?key=$apiKey")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                connectTimeout = 6000
                readTimeout = 12000
                doOutput = true
            }

            val body = JSONObject()
                .put("contents", JSONArray().put(
                    JSONObject().put("role", "user").put("parts", JSONArray().put(
                        JSONObject().put("text", cleanText)
                    ))
                ))
                .put("generationConfig", JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put("speechConfig", JSONObject().put(
                        "voiceConfig", JSONObject().put(
                            "prebuiltVoiceConfig", JSONObject().put("voiceName", fixedFemaleVoice)
                        )
                    ))
                )

            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                return Pair(null, "HTTP $code: ${err.take(60)}")
            }

            val respText = conn.inputStream.bufferedReader().use { it.readText() }
            val part = JSONObject(respText)
                .getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0)

            val inlineObj = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
            val base64Audio = inlineObj?.optString("data") ?: return Pair(null, "No audio")
            val outFile = File(cacheDir, "tft_v1157_kore.wav")
            outFile.writeBytes(Base64.decode(base64Audio, Base64.DEFAULT))
            Pair(outFile, "OK")
        } catch (e: Exception) {
            Pair(null, e.message ?: "Error")
        }
    }

    private fun speakWithGeminiAiVoice(textToSpeak: String, keyList: List<String>) {
        if (!isVoiceEnabled) return
        val cleanText = textToSpeak
            .replace("NHỊP ĐỘ:", "")
            .replace("ĐỘI HÌNH & ĐỒ:", "")
            .replace("MẸO XẾP BÀI:", "")
            .replace("CHỌN LÕI:", "")
            .replace("TRẢ LỜI:", "")
            .replace("GHÉP NGAY:", "")
            .replace("LẮP CHO:", "")
            .replace("MUA & XẾP:", "")
            .replace("TIỀN & CẤP:", "")
            .replace("*", "").replace("#", "").replace("\n", ". ").trim()

        voiceBadgeView?.text = "🎙️ Đang đọc giọng nữ ấm áp..."

        serviceScope.launch {
            val result = withContext(Dispatchers.IO) {
                val ttsModels = listOf(TTS_MODEL, TTS_MODEL_BACKUP)
                var best: Pair<File?, String> = Pair(null, "Error")
                outer@ for (k in keyList) {
                    for (tm in ttsModels) {
                        val r = callGeminiTts(cleanText, k, tm)
                        if (r.first != null) {
                            best = r
                            break@outer
                        }
                        best = r
                    }
                }
                best
            }
            if (result.first != null && isVoiceEnabled) {
                lastAudioFile = result.first
                voiceBadgeView?.text = "🎙️ Giọng nữ ấm áp ($fixedFemaleVoice)"
                voiceBadgeView?.setTextColor(Color.parseColor("#34D399"))
                playAudioFile(result.first!!)
            } else {
                // Smooth instant fallback to device Vietnamese voice without scary error message
                voiceBadgeView?.text = "🔊 Đang đọc giọng thiết bị"
                voiceBadgeView?.setTextColor(Color.parseColor("#7DD3FC"))
                speakFallback(cleanText)
            }
        }
    }

    private var captureW = 640
    private var captureH = 360

    private fun setupPersistentVirtualDisplay() {
        val mp = mediaProjection ?: return
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val rawW = metrics.widthPixels
        val rawH = metrics.heightPixels
        val scale = if (rawW > rawH) {
            minOf(0.45f, 720f / rawW.coerceAtLeast(1))
        } else {
            minOf(0.45f, 540f / rawW.coerceAtLeast(1))
        }
        captureW = (rawW * scale).toInt().coerceAtLeast(480)
        captureH = (rawH * scale).toInt().coerceAtLeast(320)
        val density = metrics.densityDpi

        try { imageReader?.close() } catch (_: Exception) {}
        try { virtualDisplay?.release() } catch (_: Exception) {}

        imageReader = ImageReader.newInstance(captureW, captureH, PixelFormat.RGBA_8888, 3)
        virtualDisplay = mp.createVirtualDisplay(
            "TFTV1157LiveStream",
            captureW, captureH, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null, null,
        )
    }

    private fun captureAndAnalyzeScreen(mode: String, customQuestion: String?, silentToast: Boolean) {
        if (isCapturing) return
        if (imageReader == null) setupPersistentVirtualDisplay()
        val reader = imageReader ?: return

        // Auto-clear match memory if >12 minutes have passed since last scan (new match)
        val now = System.currentTimeMillis()
        if (lastScanTimestamp > 0 && now - lastScanTimestamp > MEMORY_TIMEOUT_MS) {
            recentMemory.clear()
        }
        lastScanTimestamp = now

        isCapturing = true
        orbView?.activePulse = true
        if (!silentToast) {
            val msg = when (mode) {
                "AUGMENT" -> "🃏 Đang chấm điểm 3 Lõi..."
                "ITEM" -> "🛠️ Đang soi mảnh đồ góc trái..."
                else -> if (isNewbieMode) "🌱 Đang soi & chỉ bước đi..." else "⚡ Đang soi trận đấu..."
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        serviceScope.launch {
            val base64Img = withContext(Dispatchers.Default) {
                try {
                    var image = reader.acquireLatestImage()
                    if (image == null) {
                        Thread.sleep(130)
                        image = reader.acquireLatestImage()
                    }
                    if (image == null) {
                        // Static screen fallback: reuse cached frame if captured within last 10 seconds
                        return@withContext if (lastCapturedBase64 != null && System.currentTimeMillis() - lastCapturedTime < 10_000L) {
                            lastCapturedBase64
                        } else null
                    }
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * captureW
                    val bmp = Bitmap.createBitmap(captureW + rowPadding / pixelStride, captureH, Bitmap.Config.ARGB_8888)
                    bmp.copyPixelsFromBuffer(buffer)
                    image.close()

                    val cropped = Bitmap.createBitmap(bmp, 0, 0, captureW, captureH)
                    bmp.recycle()

                    val baos = ByteArrayOutputStream()
                    cropped.compress(Bitmap.CompressFormat.JPEG, 62, baos)
                    cropped.recycle()
                    val encoded = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                    lastCapturedBase64 = encoded
                    lastCapturedTime = System.currentTimeMillis()
                    encoded
                } catch (_: Exception) {
                    lastCapturedBase64
                }
            }

            if (base64Img != null) {
                sendToGeminiVision(base64Img, mode, customQuestion)
            } else {
                isCapturing = false
                orbView?.activePulse = false
                if (!silentToast) Toast.makeText(this@ScreenCaptureService, "Đang đợi khung hình mới, chạm nhẹ màn hình rồi bấm lại nhé!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun sendToGeminiVision(base64Img: String, mode: String, customQuestion: String?) {
        val rawKeys = getSharedPreferences("tft_prefs", Context.MODE_PRIVATE).getString("gemini_api_key", "") ?: ""
        val keyList = rawKeys.split(",", "\n", ";").map { it.trim() }.filter { it.isNotEmpty() }
        if (keyList.isEmpty()) {
            isCapturing = false
            orbView?.activePulse = false
            if (isHudEnabled) showStructuredHud("Chưa có Key 1.157. Mở app → nhấn 🔑 Key 1.157.", mode)
            return
        }
        lastAnalysisMode = mode

        val memoryBlock = if (recentMemory.isEmpty()) "" else "\nDiễn biến vòng trước: ${recentMemory.joinToString(" | ")}"
        val prompt = when (mode) {
            "ITEM" -> "Bạn là HLV ĐTCL Mùa 19 cực kỳ dễ hiểu cho người mới chơi (không dùng thuật ngữ khó, không dùng dấu * hay #). Hãy nhìn các mảnh đồ ở góc trái và đội hình trên sân, trả lời đúng 2 dòng ngắn gọn:\nGHÉP NGAY: (gọi tên 2 mảnh đồ đang có nên kéo chồng lên nhau để thành món hoàn chỉnh nào, hoặc nếu mới có 1 mảnh thì nói nên nhặt thêm mảnh gì)\nLẮP CHO: (nên lắp món đó cho con tướng nào đang đứng trên sân, và giải thích 1 câu ngắn vì sao hợp)."
            "AUGMENT" -> if (isNewbieMode) {
                "Bạn là HLV ĐTCL Mùa 19 hướng dẫn người mới chơi (không dùng thuật ngữ khó, không dùng dấu * hay #). Người chơi đang chọn 1 trong 3 Lõi Công Nghệ. Trả lời đúng 2 dòng ngắn gọn:\nCHỌN LÕI: Chốt thẳng nên bấm Lõi Trái, Giữa hay Phải (ghi rõ tên Lõi) và giải thích 1 câu thật dễ hiểu.\nĐỘI HÌNH & ĐỒ: Với lõi này nên mua những tướng nào dễ chơi nhất và ghép đồ gì."
            } else {
                "Bạn là HLV Thách Đấu ĐTCL Mùa 19 (Patch 19.1b). Người chơi đang chọn 1 trong 3 Lõi Công Nghệ trên màn hình. Hãy đọc 3 lõi và trả lời siêu ngắn bằng văn nói tiếng Việt tự nhiên (không dùng dấu * hay #):\nCHỌN LÕI: Chốt thẳng nên chọn lõi số mấy (Trái / Giữa / Phải) và tên lõi đó + lý do 1 câu.\nĐỘI HÌNH & ĐỒ: Hướng bài meta 19.1b mạnh nhất đi kèm lõi này."
            }
            "QA" -> "Bạn là HLV ĐTCL Mùa 19 nói chuyện dễ hiểu, thân thiện (không dùng dấu * hay #). Người chơi nhìn màn hình này và vừa hỏi bạn: \"$customQuestion\". Hãy trả lời thẳng vào câu hỏi của họ trong 2 đến 3 câu tiếng Việt tự nhiên:\nTRẢ LỜI: (giải đáp trực tiếp câu hỏi kèm thao tác cần làm ngay trên màn hình)."
            else -> if (isNewbieMode) {
                "Bạn là HLV ĐTCL Mùa 19 dạy người mới chưa biết gì về game. Tuyệt đối không dùng từ tiếng Anh khó như Fast 8, Slow Roll, Flex, Eco. Hãy nhìn cửa hàng, mảnh đồ góc trái và số vàng góc phải, trả lời đúng 3 dòng chỉ thẳng tay:\nMUA & XẾP: (nên mua con tướng nào ở ô số mấy trong cửa hàng để ghép 2 sao/kích hệ, con nào đặt hàng trên chịu đòn, con nào hàng dưới bắn)\nGHÉP ĐỒ: (nhìn góc trái xem có 2 mảnh nào kéo ghép được luôn không và lắp cho con nào)\nTIỀN & CẤP: (đang có bao nhiêu vàng, nên giữ tiền tích lên 50 vàng hay bấm nút Mua XP bên trái)$memoryBlock"
            } else {
                "Bạn là HLV Thách Đấu ĐTCL Mùa 19 (Patch 19.1b) nói chuyện tự nhiên như bạn bè leo rank (không dùng dấu * hay #). Trả lời đúng 3 dòng ngắn gọn:\nNHỊP ĐỘ: (nên lên cấp, giữ 50g hay xả tiền cứu máu)\nĐỘI HÌNH & ĐỒ: (bài meta 19.1b hợp nhất hoặc xoay bài cứu nguy + món đồ nên ghép ngay)\nMẸO XẾP BÀI: (1 mẹo xếp vị trí hoặc điều kiện mở khóa tướng Mùa 19)$memoryBlock"
            }
        }

        fun callVisionOnce(modelName: String, thinkingLevel: String, useKey: String, readTimeoutMs: Int): Pair<Boolean, String> {
            return try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$modelName:generateContent?key=$useKey")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    connectTimeout = 5000
                    readTimeout = readTimeoutMs
                    doOutput = true
                }
                val genCfg = JSONObject().put("maxOutputTokens", 220)
                if (thinkingLevel.isNotEmpty()) {
                    genCfg.put("thinkingConfig", JSONObject().put("thinkingLevel", thinkingLevel))
                }
                val body = JSONObject()
                    .put(
                        "contents", JSONArray().put(
                            JSONObject().put(
                                "parts", JSONArray()
                                    .put(JSONObject().put("text", prompt))
                                    .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", base64Img)))
                            )
                        )
                    )
                    .put("generationConfig", genCfg)
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val respText = stream.bufferedReader().use { it.readText() }
                if (code !in 200..299) Pair(false, "Lỗi API ($code): ${respText.take(140)}")
                else {
                    val txt = JSONObject(respText).getJSONArray("candidates").getJSONObject(0)
                        .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
                    Pair(true, txt)
                }
            } catch (e: Exception) {
                Pair(false, "Lỗi kết nối AI: ${e.message}")
            }
        }

        serviceScope.launch {
            val reply = withContext(Dispatchers.IO) {
                val startModel = visionModelIdx
                val startKey = apiKeyIdx
                visionModelIdx = (visionModelIdx + 1) % visionModels.size
                apiKeyIdx = (apiKeyIdx + 1) % keyList.size
                var lastErr = "Không thể kết nối AI"
                var successText: String? = null
                var attempts = 0
                val maxAttempts = minOf(keyList.size * visionModels.size, 4)
                outer@ for (kOff in keyList.indices) {
                    val useKey = keyList[(startKey + kOff) % keyList.size]
                    for (mOff in visionModels.indices) {
                        if (attempts >= maxAttempts) break@outer
                        attempts++
                        val (modelName, thinkLevel) = visionModels[(startModel + mOff) % visionModels.size]
                        val res = callVisionOnce(modelName, thinkLevel, useKey, 8500)
                        if (res.first) {
                            successText = res.second
                            break@outer
                        }
                        lastErr = res.second
                    }
                }
                successText ?: if (lastErr.contains("429")) {
                    "Đã chạm giới hạn cả 7 model AI miễn phí. Đợi 1 phút hoặc dán thêm Key Gmail khác vào nút 🔑 Key 1.157 nhé!"
                } else lastErr
            }
            isCapturing = false
            orbView?.activePulse = false
            lastAnalysisText = reply
            if (!reply.startsWith("Lỗi") && !reply.startsWith("Đã chạm")) {
                if (recentMemory.size >= 3) recentMemory.removeFirst()
                recentMemory.addLast(reply.take(110))
                if (isHudEnabled) showStructuredHud(reply, mode)
                speakWithGeminiAiVoice(reply, keyList)
            } else {
                showStructuredHud(reply, mode)
            }
        }
    }

    private fun makeMiniCard(label: String, text: String, accentHex: String, bgHex: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = gradBox(bgHex, "#0F172A", accentHex, 14f, 1f)
            setPadding(dp(11f), dp(8f), dp(11f), dp(8f))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7f) }
            addView(TextView(context).apply {
                this.text = label; textSize = 10f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor(accentHex))
            })
            addView(TextView(context).apply {
                this.text = text; textSize = 12f; setTextColor(Color.parseColor("#F1F5F9")); setLineSpacing(3f, 1.16f); setPadding(0, dp(3f), 0, 0)
            })
        }
    }

    private fun showStructuredHud(textContent: String, mode: String) {
        removeSideHud()
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val isLandscape = screenW > screenH
        val hudWidth = if (isLandscape) (screenW * 0.38).toInt() else (screenW * 0.86).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = gradBox("#EE090E1F", "#EE17153B", "#8B5CF6", 20f, 1.4f)
            setPadding(dp(13f), dp(11f), dp(13f), dp(11f))
            elevation = 20f
            alpha = 1f
            translationX = 0f
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6f))
        }

        val modeTitle = when (mode) {
            "ITEM" -> "🛠️ GHÉP ĐỒ NGAY"
            "AUGMENT" -> "🃏 SOI 3 LÕI"
            "QA" -> "🎤 TRẢ LỜI"
            else -> if (isNewbieMode) "🌱 HLV NGƯỜI MỚI" else "🏆 TFT V1.157 PRO"
        }

        val title = TextView(this).apply {
            text = modeTitle
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#F5C451"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnNewMatch = TextView(this).apply {
            text = "🔄"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#A7F3D0"))
            background = gradBox("#064E3B", "#065F46", "#34D399", 99f, 1f)
            layoutParams = LinearLayout.LayoutParams(dp(26f), dp(26f)).apply { marginEnd = dp(5f) }
            setOnClickListener {
                recentMemory.clear()
                Toast.makeText(this@ScreenCaptureService, "🔄 Đã xóa bộ nhớ ván cũ — sẵn sàng ván mới!", Toast.LENGTH_SHORT).show()
            }
        }



        val btnReplay = TextView(this).apply {
            text = "▶"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#7DD3FC"))
            background = gradBox("#0C4A6E", "#075985", "#38BDF8", 99f, 1f)
            layoutParams = LinearLayout.LayoutParams(dp(26f), dp(26f)).apply { marginStart = dp(5f) }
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
            layoutParams = LinearLayout.LayoutParams(dp(26f), dp(26f)).apply { marginStart = dp(5f) }
            setOnClickListener {
                stopAllAudio()
                removeSideHud()
                isHudEnabled = false
                getSharedPreferences("tft_prefs", Context.MODE_PRIVATE).edit().putBoolean("hud_enabled", false).apply()
                btnHudToggleView?.text = "📋 ẨN"
                btnHudToggleView?.setTextColor(Color.parseColor("#CBD5E1"))
                btnHudToggleView?.background = gradBox("#162038", "#1E293B", "#475569", 99f, 1f)
            }
        }

        headerRow.addView(title); headerRow.addView(btnNewMatch); headerRow.addView(btnReplay); headerRow.addView(btnClose)

        val badge = TextView(this).apply {
            text = "🎙️ Giọng nữ ấm áp ($fixedFemaleVoice)"
            textSize = 10f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 0, 0, dp(8f))
        }
        voiceBadgeView = badge

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val cardsWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val lines = textContent.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val isErr = textContent.startsWith("Lỗi") || textContent.startsWith("Đã chạm")
        if (mode == "ITEM" && !isErr) {
            val i1 = lines.find { it.startsWith("GHÉP", true) }?.substringAfter(":")?.trim() ?: lines.getOrNull(0).orEmpty()
            val i2 = lines.find { it.startsWith("LẮP", true) }?.substringAfter(":")?.trim() ?: lines.drop(1).joinToString(" ")
            if (i1.isNotEmpty()) cardsWrap.addView(makeMiniCard("🛠️ KÉO GHÉP MÓN NÀY", i1, "#FBBF24", "#271B0A"))
            if (i2.isNotEmpty()) cardsWrap.addView(makeMiniCard("🎯 LẮP CHO TƯỚNG NÀO", i2, "#38BDF8", "#10203A"))
        } else if (mode == "AUGMENT" && !isErr) {
            val c1 = lines.find { it.startsWith("CHỌN", true) }?.substringAfter(":")?.trim() ?: lines.getOrNull(0).orEmpty()
            val c2 = lines.find { it.startsWith("ĐỘI HÌNH", true) }?.substringAfter(":")?.trim() ?: lines.drop(1).joinToString(" ")
            if (c1.isNotEmpty()) cardsWrap.addView(makeMiniCard("🃏 LÕI KHUYÊN CHỌN #1", c1, "#F472B6", "#2B112B"))
            if (c2.isNotEmpty()) cardsWrap.addView(makeMiniCard("🎯 HƯỚNG BÀI ĐI KÈM", c2, "#38BDF8", "#10203A"))
        } else if (mode == "QA" && !isErr) {
            val ans = textContent.replace("TRẢ LỜI:", "").trim()
            cardsWrap.addView(makeMiniCard("🎤 HLV TRẢ LỜI", ans, "#38BDF8", "#10203A"))
        } else if (lines.size >= 2 && !isErr && isNewbieMode) {
            val n1 = lines.find { it.startsWith("MUA", true) }?.substringAfter(":")?.trim() ?: lines.getOrNull(0).orEmpty()
            val n2 = lines.find { it.startsWith("GHÉP", true) }?.substringAfter(":")?.trim() ?: lines.getOrNull(1).orEmpty()
            val n3 = lines.find { it.startsWith("TIỀN", true) }?.substringAfter(":")?.trim() ?: lines.drop(2).joinToString(" ")
            if (n1.isNotEmpty()) cardsWrap.addView(makeMiniCard("🛒 MUA TƯỚNG & XẾP SÂN", n1, "#34D399", "#0D2626"))
            if (n2.isNotEmpty()) cardsWrap.addView(makeMiniCard("🛠️ GHÉP ĐỒ NGAY", n2, "#FBBF24", "#271B0A"))
            if (n3.isNotEmpty()) cardsWrap.addView(makeMiniCard("💰 TIỀN & LÊN CẤP", n3, "#38BDF8", "#10203A"))
        } else if (lines.size >= 2 && !isErr) {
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
        container.addView(headerRow); container.addView(badge); container.addView(scroll)

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        val params = WindowManager.LayoutParams(
            hudWidth, WindowManager.LayoutParams.WRAP_CONTENT, layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL; x = dp(12f); y = 0 }

        resultOverlayView = container
        windowManager.addView(container, params)
        // Instant stable HUD display (never flickers or auto-closes)
    }

    private fun removeSideHud() {
        resultOverlayView?.let { try { windowManager.removeView(it) } catch (_: Exception) {}; resultOverlayView = null }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "TFT V1.157 Pro Coach", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder
            .setContentTitle("TFT V1.157 Pro đang chạy nổi")
            .setContentText("Hỗ trợ Soi trận, Soi 3 Lõi, Hỏi giọng nói 2 chiều & Chế độ Chỉ nghe.")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        isAutoEnabled = false
        mainHandler.removeCallbacks(autoTickRunnable)
        try { speechRecognizer?.destroy() } catch (_: Exception) {}
        stopAllAudio()
        fallbackTts?.shutdown()
        orbView?.release()
        serviceScope.cancel()
        removeSideHud()
        toolbarView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try { mediaProjection?.stop() } catch (_: Exception) {}
    }
}
