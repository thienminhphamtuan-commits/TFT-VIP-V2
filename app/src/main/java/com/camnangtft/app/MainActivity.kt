package com.camnangtft.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var mediaProjectionManager: MediaProjectionManager
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var lastBackPressTime = 0L

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            Toast.makeText(this, "Đã bật HLV Pro TFT V1.157! Mở game để dùng ngay.", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, "Bạn đã hủy cấp quyền quay màn hình.", Toast.LENGTH_SHORT).show()
        }
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val data = result.data!!
            val uris = mutableListOf<Uri>()
            data.data?.let { uris.add(it) }
            data.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) {
                    clip.getItemAt(i).uri?.let { uris.add(it) }
                }
            }
            callback.onReceiveValue(if (uris.isNotEmpty()) uris.toTypedArray() else null)
        } else {
            callback.onReceiveValue(null)
        }
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun getApiKey(): String {
            return getSharedPreferences("tft_prefs", Context.MODE_PRIVATE)
                .getString("gemini_api_key", "") ?: ""
        }

        @JavascriptInterface
        fun saveApiKey(key: String) {
            val clean = key.trim()
            getSharedPreferences("tft_prefs", Context.MODE_PRIVATE)
                .edit().putString("gemini_api_key", clean).apply()
        }
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()

    private fun pillGradient(startHex: String, endHex: String, strokeHex: String, radiusDp: Float = 99f): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(Color.parseColor(startHex), Color.parseColor(endHex))
        ).apply {
            cornerRadius = radiusDp * resources.displayMetrics.density
            setStroke(dp(1.2f), Color.parseColor(strokeHex))
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        mediaProjectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        val permsToAsk = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permsToAsk.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            permsToAsk.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (permsToAsk.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, permsToAsk.toTypedArray(), 102)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F4F6FF"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#FFFFFF"), Color.parseColor("#EEF2FF"))
            )
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            elevation = 8f
        }

        val brandTag = TextView(this).apply {
            text = "TFT V1.157"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#7C3AED"))
            setPadding(0, 0, dp(10f), 0)
        }

        val btnStartOverlay = TextView(this).apply {
            text = "🎥 Bật HLV Pro"
            textSize = 12f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = pillGradient("#EC4899", "#8B5CF6", "#F472B6")
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            elevation = 5f
            setOnClickListener { startOverlayFlow() }
        }

        val btnApiKey = TextView(this).apply {
            text = "🔑 Key"
            textSize = 12f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0369A1"))
            background = pillGradient("#E0F2FE", "#BAE6FD", "#38BDF8")
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            setOnClickListener { showApiKeyDialog() }
        }

        val btnStopOverlay = TextView(this).apply {
            text = "⏹ Tắt"
            textSize = 12f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#BE123C"))
            background = pillGradient("#FFE4E6", "#FECDD3", "#FB7185")
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            setOnClickListener {
                stopService(Intent(this@MainActivity, ScreenCaptureService::class.java))
                Toast.makeText(this@MainActivity, "Đã tắt HLV nổi TFT V1.157.", Toast.LENGTH_SHORT).show()
            }
        }

        val lpStart = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) }
        val lpBtn = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8f) }

        topBar.addView(brandTag)
        topBar.addView(btnStartOverlay, lpStart)
        topBar.addView(btnApiKey, lpBtn)
        topBar.addView(btnStopOverlay)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            overScrollMode = View.OVER_SCROLL_NEVER
            setBackgroundColor(Color.parseColor("#F4F6FF"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = true
            settings.allowFileAccess = true
            @Suppress("DEPRECATION")
            settings.allowUniversalAccessFromFileURLs = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
            webViewClient = WebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback
                    return try {
                        val pickIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "image/*"
                        }
                        fileChooserLauncher.launch(Intent.createChooser(pickIntent, "Chọn ảnh trận đấu ĐTCL"))
                        true
                    } catch (_: Exception) {
                        this@MainActivity.filePathCallback = null
                        false
                    }
                }
            }
            loadUrl("file:///android_asset/cam_nang_tft.html")
        }

        root.addView(topBar)
        root.addView(webView)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    val now = System.currentTimeMillis()
                    if (now - lastBackPressTime < 2000L) {
                        finish()
                    } else {
                        lastBackPressTime = now
                        Toast.makeText(this@MainActivity, "Bấm quay lại lần nữa để thoát TFT V1.157", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })
    }

    private fun startOverlayFlow() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Vui lòng cấp quyền 'Hiển thị trên ứng dụng khác' rồi bấm lại!", Toast.LENGTH_LONG).show()
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivity(intent)
            return
        }
        val prefs = getSharedPreferences("tft_prefs", Context.MODE_PRIVATE)
        if (prefs.getString("gemini_api_key", "").isNullOrBlank()) {
            Toast.makeText(this, "Hãy nhập Gemini API Key trước để bật HLV giọng nói!", Toast.LENGTH_LONG).show()
            showApiKeyDialog()
            return
        }
        screenCaptureLauncher.launch(mediaProjectionManager.createScreenCaptureIntent())
    }

    private fun showApiKeyDialog() {
        val prefs = getSharedPreferences("tft_prefs", Context.MODE_PRIVATE)
        val input = EditText(this).apply {
            hint = "Dán Gemini API Key (AIza...)"
            setText(prefs.getString("gemini_api_key", ""))
            setPadding(36, 26, 36, 26)
        }
        AlertDialog.Builder(this)
            .setTitle("TFT V1.157 • Cài Gemini API Key")
            .setMessage("Lấy miễn phí tại aistudio.google.com/api-keys. Key tự đồng bộ cả HLV nổi lẫn tab Phân tích ảnh.")
            .setView(input)
            .setPositiveButton("Lưu") { _, _ ->
                val clean = input.text.toString().trim()
                prefs.edit().putString("gemini_api_key", clean).apply()
                val escaped = clean.replace("\\", "\\\\").replace("'", "\\'")
                webView.evaluateJavascript("if(window.syncKeyFromAndroid){window.syncKeyFromAndroid('$escaped');}", null)
                Toast.makeText(this, "Đã lưu & đồng bộ Gemini API Key!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }
}
