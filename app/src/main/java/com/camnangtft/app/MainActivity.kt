package com.camnangtft.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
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

    private fun pillGradient(startHex: String, endHex: String, strokeHex: String, radiusDp: Float = 99f, strokeDp: Float = 1.2f): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(Color.parseColor(startHex), Color.parseColor(endHex))
        ).apply {
            cornerRadius = radiusDp * resources.displayMetrics.density
            setStroke(dp(strokeDp), Color.parseColor(strokeHex))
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
                intArrayOf(Color.parseColor("#0F172A"), Color.parseColor("#1E1B4B"))
            )
            setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
            elevation = 10f
        }

        val brandTag = TextView(this).apply {
            text = "V1.157"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FDE047"))
            setPadding(dp(2f), 0, dp(8f), 0)
        }

        val btnStartOverlay = TextView(this).apply {
            text = "🎥 Bật HLV"
            textSize = 12f
            gravity = Gravity.CENTER
            maxLines = 1
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = pillGradient("#EC4899", "#8B5CF6", "#F472B6")
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            elevation = 4f
            setOnClickListener { startOverlayFlow() }
        }

        val btnApiKey = TextView(this).apply {
            text = "🔑 Key 1.157"
            textSize = 12f
            gravity = Gravity.CENTER
            maxLines = 1
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#E0F2FE"))
            background = pillGradient("#0369A1", "#1D4ED8", "#38BDF8")
            setPadding(dp(11f), dp(8f), dp(11f), dp(8f))
            setOnClickListener { showApiKeyDialog() }
        }

        val btnStopOverlay = TextView(this).apply {
            text = "⏻ Tắt HLV"
            textSize = 12f
            gravity = Gravity.CENTER
            maxLines = 1
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = pillGradient("#E11D48", "#9F1239", "#FDA4AF")
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            elevation = 4f
            setOnClickListener {
                stopService(Intent(this@MainActivity, ScreenCaptureService::class.java))
                Toast.makeText(this@MainActivity, "⏻ Đã tắt hoàn toàn HLV nổi TFT V1.157.", Toast.LENGTH_SHORT).show()
            }
        }

        val lpStart = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6f) }
        val lpKey = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) }
        val lpStop = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        topBar.addView(brandTag)
        topBar.addView(btnStartOverlay, lpStart)
        topBar.addView(btnApiKey, lpKey)
        topBar.addView(btnStopOverlay, lpStop)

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
            Toast.makeText(this, "Hãy nhập Key 1.157 trước để bật HLV giọng nói!", Toast.LENGTH_LONG).show()
            showApiKeyDialog()
            return
        }
        screenCaptureLauncher.launch(mediaProjectionManager.createScreenCaptureIntent())
    }

    private fun countKeys(raw: String): Int {
        return raw.split(",", "\n", ";").map { it.trim() }.count { it.isNotEmpty() }
    }

    private fun showApiKeyDialog() {
        val prefs = getSharedPreferences("tft_prefs", Context.MODE_PRIVATE)
        val savedRaw = prefs.getString("gemini_api_key", "") ?: ""

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pillGradient("#0F172A", "#1E1B4B", "#8B5CF6", 22f, 1.5f)
            setPadding(dp(18f), dp(18f), dp(18f), dp(16f))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "🔑 Cài Đặt Key 1.157"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FDE047"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val keyBadge = TextView(this).apply {
            val n = countKeys(savedRaw)
            text = if (n > 0) "Đang lưu: $n Key" else "Chưa có Key"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(if (n > 0) "#6EE7B7" else "#FDA4AF"))
            background = pillGradient("#1E293B", "#0F172A", if (n > 0) "#10B981" else "#FB7185", 99f, 1f)
            setPadding(dp(9f), dp(4f), dp(9f), dp(4f))
        }
        header.addView(title)
        header.addView(keyBadge)

        val desc = TextView(this).apply {
            text = "Dán 1 hoặc nhiều Key (cách nhau dấu phẩy hoặc xuống dòng) để tự xoay vòng 7 model AI miễn phí, không lo lỗi 429."
            textSize = 12f
            setTextColor(Color.parseColor("#CBD5E1"))
            setLineSpacing(3f, 1.15f)
            setPadding(0, dp(8f), 0, dp(10f))
        }

        val input = EditText(this).apply {
            hint = "Dán AIzaSy... vào đây (có thể dán nhiều dòng)"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 13f
            minLines = 3
            maxLines = 5
            gravity = Gravity.TOP or Gravity.START
            background = pillGradient("#090D1A", "#111827", "#38BDF8", 14f, 1.2f)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            setText(savedRaw)
        }

        val toolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10f), 0, dp(14f))
        }
        val btnPaste = TextView(this).apply {
            text = "📋 Dán nhanh"
            textSize = 11.5f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#E0F2FE"))
            background = pillGradient("#0C4A6E", "#075985", "#38BDF8", 12f, 1f)
            setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clipTxt = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
                if (!clipTxt.isNullOrEmpty()) {
                    val cur = input.text.toString().trim()
                    val next = if (cur.isEmpty()) clipTxt else if (cur.contains(clipTxt)) cur else "$cur\n$clipTxt"
                    input.setText(next)
                    keyBadge.text = "Đang nhập: ${countKeys(next)} Key"
                    Toast.makeText(this@MainActivity, "Đã dán Key từ bộ nhớ tạm!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "Bộ nhớ tạm đang trống!", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val btnGetKey = TextView(this).apply {
            text = "🌐 Lấy Key"
            textSize = 11.5f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FCE7F3"))
            background = pillGradient("#701A75", "#86198F", "#E879F9", 12f, 1f)
            setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/api-keys")))
            }
        }
        val btnClear = TextView(this).apply {
            text = "🗑️ Xóa"
            textSize = 11.5f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FFE4E6"))
            background = pillGradient("#4C0519", "#881337", "#FB7185", 12f, 1f)
            setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
            setOnClickListener {
                input.setText("")
                keyBadge.text = "Chưa có Key"
            }
        }
        val lpTool = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6f) }
        toolsRow.addView(btnPaste, lpTool)
        toolsRow.addView(btnGetKey, lpTool)
        toolsRow.addView(btnClear, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f))

        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val dialog = AlertDialog.Builder(this).setView(card).create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val btnCancel = TextView(this).apply {
            text = "Đóng"
            textSize = 13f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#CBD5E1"))
            background = pillGradient("#1E293B", "#334155", "#475569", 99f, 1f)
            setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
            setOnClickListener { dialog.dismiss() }
        }
        val btnSave = TextView(this).apply {
            text = "💾 Lưu & Đồng bộ"
            textSize = 13f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = pillGradient("#EC4899", "#8B5CF6", "#F472B6", 99f, 1f)
            setPadding(dp(20f), dp(10f), dp(20f), dp(10f))
            setOnClickListener {
                val clean = input.text.toString().trim()
                prefs.edit().putString("gemini_api_key", clean).apply()
                val firstKey = clean.split(",", "\n", ";").map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: ""
                val escaped = firstKey.replace("\\", "\\\\").replace("'", "\\'")
                webView.evaluateJavascript("if(window.syncKeyFromAndroid){window.syncKeyFromAndroid('$escaped');}", null)
                val cnt = countKeys(clean)
                Toast.makeText(this@MainActivity, "✅ Đã lưu $cnt Key 1.157!", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        actionsRow.addView(btnCancel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10f) })
        actionsRow.addView(btnSave)

        card.addView(header)
        card.addView(desc)
        card.addView(input)
        card.addView(toolsRow)
        card.addView(actionsRow)

        dialog.show()
    }
}
