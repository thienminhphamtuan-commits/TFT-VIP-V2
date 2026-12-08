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
import android.media.ImageReader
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
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class ScreenCaptureService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "cam_nang_tft_live"
        private const val NOTIF_ID = 1919
        private const val AUTO_INTERVAL_MS = 25000L
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private var toolbarView: View? = null
    private var resultOverlayView: View? = null
    private var btnAutoView: TextView? = null
    private var btnVoiceView: TextView? = null

    private var isCapturing = false
    private var isAutoEnabled = false
    private var isVoiceEnabled = true
    private var lastAnalysisText = ""

    private val autoScanRunnable = object : Runnable {
        override fun run() {
            if (!isAutoEnabled) return
            if (!isCapturing) captureAndAnalyzeScreen(silentToast = true)
            mainHandler.postDelayed(this, AUTO_INTERVAL_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale("vi", "VN"))
            ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            tts?.setSpeechRate(1.12f)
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
            tts = TextToSpeech(this, this)
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpm.getMediaProjection(resultCode, resultData)
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopSelf()
                }
            }, mainHandler)
            windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            showFloatingToolbar()
        } else {
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun roundedBg(fillHex: String, strokeHex: String, radiusDp: Float = 24f): GradientDrawable {
        val density = resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(Color.parseColor(fillHex))
            setStroke((1.5f * density).toInt(), Color.parseColor(strokeHex))
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingToolbar() {
        if (toolbarView != null) return

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg("#E60B1020", "#F5C451", 28f)
            setPadding(14, 10, 14, 10)
        }

        val dragHandle = TextView(this).apply {
            text = "⋮⋮"
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(8, 6, 10, 6)
        }

        val btnScan = TextView(this).apply {
            text = "⚡ Soi"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#090D1A"))
            background = roundedBg("#F5C451", "#FDE047", 18f)
            setPadding(20, 10, 20, 10)
            setOnClickListener { captureAndAnalyzeScreen(silentToast = false) }
        }

        val btnAuto = TextView(this).apply {
            text = "🔄 Auto"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#E2E8F0"))
            background = roundedBg("#1E293B", "#475569", 18f)
            setPadding(18, 10, 18, 10)
            setOnClickListener { toggleAutoCoach() }
        }
        btnAutoView = btnAuto

        val btnVoice = TextView(this).apply {
            text = "🔊"
            textSize = 13f
            setTextColor(Color.parseColor("#34D399"))
            background = roundedBg("#064E3B", "#34D399", 18f)
            setPadding(16, 10, 16, 10)
            setOnClickListener { toggleVoice() }
        }
        btnVoiceView = btnVoice

        val marginLp = {
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = 8 }
        }

        bar.addView(dragHandle)
        bar.addView(btnScan, marginLp())
        bar.addView(btnAuto, marginLp())
        bar.addView(btnVoice, marginLp())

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
            x = 24
            y = 110
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        dragHandle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(bar, params)
                    true
                }
                else -> false
            }
        }

        toolbarView = bar
        windowManager.addView(bar, params)
    }

    private fun toggleAutoCoach() {
        isAutoEnabled = !isAutoEnabled
        mainHandler.removeCallbacks(autoScanRunnable)
        if (isAutoEnabled) {
            btnAutoView?.text = "🔄 Bật"
            btnAutoView?.setTextColor(Color.parseColor("#090D1A"))
            btnAutoView?.background = roundedBg("#34D399", "#6EE7B7", 18f)
            Toast.makeText(this, "Đã bật tự động soi mỗi 25 giây!", Toast.LENGTH_SHORT).show()
            mainHandler.post(autoScanRunnable)
        } else {
            btnAutoView?.text = "🔄 Auto"
            btnAutoView?.setTextColor(Color.parseColor("#E2E8F0"))
            btnAutoView?.background = roundedBg("#1E293B", "#475569", 18f)
            Toast.makeText(this, "Đã tắt chế độ tự động soi.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleVoice() {
        isVoiceEnabled = !isVoiceEnabled
        if (isVoiceEnabled) {
            btnVoiceView?.text = "🔊"
            btnVoiceView?.setTextColor(Color.parseColor("#34D399"))
            btnVoiceView?.background = roundedBg("#064E3B", "#34D399", 18f)
            Toast.makeText(this, "Đã bật đọc giọng nói tiếng Việt", Toast.LENGTH_SHORT).show()
        } else {
            tts?.stop()
            btnVoiceView?.text = "🔇"
            btnVoiceView?.setTextColor(Color.parseColor("#FDA4AF"))
            btnVoiceView?.background = roundedBg("#4C0519", "#FB7185", 18f)
            Toast.makeText(this, "Đã tắt giọng nói", Toast.LENGTH_SHORT).show()
        }
    }

    private fun speakVietnamese(rawText: String) {
        if (!isVoiceEnabled || !ttsReady) return
        val clean = rawText
            .replace("*", "")
            .replace("#", "")
            .replace("•", ",")
            .replace("\n", ". ")
            .trim()
        tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "tft_coach_voice")
    }

    private fun captureAndAnalyzeScreen(silentToast: Boolean) {
        if (isCapturing) return
        val mp = mediaProjection ?: return
        isCapturing = true
        if (!silentToast) {
            Toast.makeText(this, "📸 Đang soi bàn đấu ĐTCL...", Toast.LENGTH_SHORT).show()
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
            "CamNangTFTCapture",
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
                    if (!silentToast) Toast.makeText(this, "Chưa bắt được khung hình, hãy bấm lại!", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                isCapturing = false
                if (!silentToast) Toast.makeText(this, "Lỗi chụp màn hình: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }, 280)
    }

    private fun sendToGeminiVision(base64Img: String) {
        val apiKey = getSharedPreferences("tft_prefs", Context.MODE_PRIVATE).getString("gemini_api_key", "") ?: ""
        if (apiKey.isBlank()) {
            isCapturing = false
            showSideHud("Chưa có Gemini API Key. Hãy mở app Cẩm Nang ĐTCL → nhấn 🔑 API Key để dán mã.")
            return
        }

        serviceScope.launch {
            val reply = withContext(Dispatchers.IO) {
                try {
                    val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent?key=$apiKey")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        setRequestProperty("Content-Type", "application/json")
                        connectTimeout = 20000
                        readTimeout = 30000
                        doOutput = true
                    }

                    val prompt = "Bạn là HLV Thách Đấu ĐTCL Mùa 19 (Patch 19.1b). Nhìn ảnh màn hình trận đấu này và nói thật ngắn gọn bằng tiếng Việt tự nhiên (tối đa 4 câu ngắn, không dùng ký hiệu * hay # để đọc giọng nói mượt): 1) Nên roll, giữ tiền hay lên cấp? 2) Nên xoay bài meta 19.1b nào? 3) Ghép đồ nào ngay? 4) Một mẹo xếp bài hoặc mở khóa tướng."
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
            showSideHud(reply)
            if (!reply.startsWith("Lỗi")) {
                speakVietnamese(reply)
            }
        }
    }

    private fun showSideHud(textContent: String) {
        removeSideHud()

        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val isLandscape = screenW > screenH
        val hudWidth = if (isLandscape) (screenW * 0.36).toInt() else (screenW * 0.82).toInt()
        val hudMaxScrollH = if (isLandscape) (screenH * 0.52).toInt() else (screenH * 0.35).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#D90B1020", "#38BDF8", 18f)
            setPadding(24, 18, 24, 18)
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 10)
        }

        val title = TextView(this).apply {
            text = "⚡ HLV ĐTCL 19.1b"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#F5C451"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnReplay = TextView(this).apply {
            text = "🔊 Đọc lại"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(12, 6, 12, 6)
            setOnClickListener { speakVietnamese(lastAnalysisText) }
        }

        val btnClose = TextView(this).apply {
            text = "✕"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FDA4AF"))
            setPadding(14, 4, 6, 4)
            setOnClickListener {
                tts?.stop()
                removeSideHud()
            }
        }

        headerRow.addView(title)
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
            setLineSpacing(4f, 1.18f)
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
            x = 18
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
            val ch = NotificationChannel(CHANNEL_ID, "Soi Trận ĐTCL Trực Tiếp", NotificationManager.IMPORTANCE_LOW)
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
            .setContentTitle("HLV ĐTCL Giọng Nói đang chạy nổi")
            .setContentText("Bấm ⚡ Soi hoặc 🔄 Auto trên màn hình game để AI đọc chiến thuật.")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        isAutoEnabled = false
        mainHandler.removeCallbacks(autoScanRunnable)
        tts?.stop()
        tts?.shutdown()
        serviceScope.cancel()
        removeSideHud()
        toolbarView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
    }
}
