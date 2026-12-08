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
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var mediaProjectionManager: MediaProjectionManager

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
            Toast.makeText(this, "Đã bật HLV nổi TFT V1.157! Mở game để dùng ngay.", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, "Bạn đã hủy cấp quyền quay màn hình.", Toast.LENGTH_SHORT).show()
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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#070B16"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Luxury Gaming Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#0E162B"), Color.parseColor("#161B38"))
            )
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            elevation = 10f
        }

        val brandTag = TextView(this).apply {
            text = "⚡ TFT V1.157"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FEF08A"))
            setPadding(0, 0, dp(10f), 0)
        }

        val btnStartOverlay = TextView(this).apply {
            text = "🎥 Bật HLV Nổi"
            textSize = 12f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#090D1A"))
            background = pillGradient("#F5C451", "#F59E0B", "#FEF08A")
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            elevation = 6f
            setOnClickListener { startOverlayFlow() }
        }

        val btnApiKey = TextView(this).apply {
            text = "🔑 Key"
            textSize = 12f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#E0F2FE"))
            background = pillGradient("#1E293B", "#1E3A5F", "#38BDF8")
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            setOnClickListener { showApiKeyDialog() }
        }

        val btnStopOverlay = TextView(this).apply {
            text = "⏹ Tắt"
            textSize = 12f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FFE4E6"))
            background = pillGradient("#3F1D2B", "#4C1D35", "#FB7185")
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
            setBackgroundColor(Color.parseColor("#090D1A"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            loadUrl("file:///android_asset/cam_nang_tft.html")
        }

        root.addView(topBar)
        root.addView(webView)
        setContentView(root)
    }

    private fun startOverlayFlow() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Vui lòng cấp quyền 'Hiển thị trên ứng dụng khác' rồi bấm lại!", Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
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
            .setMessage("Lấy miễn phí tại aistudio.google.com/api-keys. Key chỉ lưu cục bộ trên máy bạn.")
            .setView(input)
            .setPositiveButton("Lưu") { _, _ ->
                prefs.edit().putString("gemini_api_key", input.text.toString().trim()).apply()
                Toast.makeText(this, "Đã lưu Gemini API Key!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }
}
