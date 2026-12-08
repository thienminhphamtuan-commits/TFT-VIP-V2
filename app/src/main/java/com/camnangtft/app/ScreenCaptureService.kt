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
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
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

class ScreenCaptureService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "cam_nang_tft_live"
        private const val NOTIF_ID = 1919
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var bubbleView: View? = null
    private var resultOverlayView: View? = null
    private var isCapturing = false

    override fun onBind(intent: Intent?): IBinder? = null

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
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpm.getMediaProjection(resultCode, resultData)
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopSelf()
                }
            }, Handler(Looper.getMainLooper()))
            windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            showFloatingBubble()
        } else {
            stopSelf()
        }

        return START_NOT_STICKY
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingBubble() {
        if (bubbleView != null) return

        val bubble = TextView(this).apply {
            text = "⚡ Soi TFT"
            textSize = 13f
            setTextColor(Color.parseColor("#090D1A"))
            setBackgroundColor(Color.parseColor("#F5C451"))
            setPadding(28, 18, 28, 18)
        }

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
            y = 220
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        bubble.setOnTouchListener { _, event ->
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
                    windowManager.updateViewLayout(bubble, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) captureAndAnalyzeScreen()
                    true
                }
                else -> false
            }
        }

        bubbleView = bubble
        windowManager.addView(bubble, params)
    }

    private fun captureAndAnalyzeScreen() {
        if (isCapturing) return
        val mp = mediaProjection ?: return
        isCapturing = true
        Toast.makeText(this, "📸 Đang chụp màn hình ĐTCL & phân tích...", Toast.LENGTH_SHORT).show()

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

        Handler(Looper.getMainLooper()).postDelayed({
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
                    cropped.compress(Bitmap.CompressFormat.JPEG, 78, baos)
                    cropped.recycle()
                    val base64Img = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)

                    virtualDisplay?.release()
                    imageReader?.close()
                    sendToGeminiVision(base64Img)
                } else {
                    isCapturing = false
                    Toast.makeText(this, "Chưa bắt được khung hình, hãy bấm lại!", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                isCapturing = false
                Toast.makeText(this, "Lỗi chụp màn hình: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }, 300)
    }

    private fun sendToGeminiVision(base64Img: String) {
        val apiKey = getSharedPreferences("tft_prefs", Context.MODE_PRIVATE).getString("gemini_api_key", "") ?: ""
        if (apiKey.isBlank()) {
            isCapturing = false
            showResultPopup("Chưa có Gemini API Key. Hãy mở ứng dụng Cẩm Nang ĐTCL → nhấn nút 🔑 API Key để cài đặt.")
            return
        }

        serviceScope.launch {
            val reply = withContext(Dispatchers.IO) {
                try {
                    val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        setRequestProperty("Content-Type", "application/json")
                        connectTimeout = 20000
                        readTimeout = 30000
                        doOutput = true
                    }

                    val prompt = "Bạn là HLV Thách Đấu ĐTCL Mùa 19 (Patch 19.1b). Nhìn ảnh màn hình trận đấu này và trả lời SIÊU NGẮN GỌN (tối đa 5 gạch đầu dòng) bằng tiếng Việt: 1) Nên roll hay lên cấp? 2) Nên xoay bài meta 19.1b nào? 3) Đồ nên ghép ngay? 4) Mẹo xếp bài/mở khóa tướng?"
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
            showResultPopup(reply)
        }
    }

    private fun showResultPopup(textContent: String) {
        removeResultPopup()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#EE0B1020"))
            setPadding(32, 26, 32, 26)
        }

        val header = TextView(this).apply {
            text = "⚡ Phân Tích Nhanh ĐTCL Mùa 19"
            textSize = 15f
            setTextColor(Color.parseColor("#F5C451"))
            setPadding(0, 0, 0, 12)
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                520
            )
        }

        val body = TextView(this).apply {
            text = textContent
            textSize = 13f
            setTextColor(Color.parseColor("#E2E8F0"))
            setLineSpacing(4f, 1.15f)
        }
        scroll.addView(body)

        val btnClose = Button(this).apply {
            text = "Đóng (Quay lại game)"
            isAllCaps = false
            setTextColor(Color.parseColor("#090D1A"))
            setBackgroundColor(Color.parseColor("#38BDF8"))
            setOnClickListener { removeResultPopup() }
        }

        container.addView(header)
        container.addView(scroll)
        container.addView(btnClose)

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.88).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        resultOverlayView = container
        windowManager.addView(container, params)
    }

    private fun removeResultPopup() {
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
            .setContentTitle("Cẩm Nang ĐTCL đang chạy nổi")
            .setContentText("Chạm nút ⚡ Soi TFT trên màn hình game để phân tích ngay.")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        removeResultPopup()
        bubbleView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
    }
}
