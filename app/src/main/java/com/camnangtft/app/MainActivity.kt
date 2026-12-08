package com.camnangtft.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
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
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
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
            Toast.makeText(this, "Đã bật nút nổi ⚡ Soi TFT! Mở game ĐTCL để dùng ngay.", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, "Bạn đã hủy cấp quyền quay màn hình.", Toast.LENGTH_SHORT).show()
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
            setBackgroundColor(Color.parseColor("#090D1A"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#11182B"))
            setPadding(16, 12, 16, 12)
        }

        val btnStartOverlay = Button(this).apply {
            text = "🎥 Bật Nút Nổi Soi ĐTCL"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.parseColor("#090D1A"))
            setBackgroundColor(Color.parseColor("#F5C451"))
            setPadding(22, 8, 22, 8)
            setOnClickListener { startOverlayFlow() }
        }

        val btnStopOverlay = Button(this).apply {
            text = "⏹ Tắt"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#334155"))
            setPadding(18, 8, 18, 8)
            setOnClickListener {
                stopService(Intent(this@MainActivity, ScreenCaptureService::class.java))
                Toast.makeText(this@MainActivity, "Đã tắt nút nổi Soi TFT.", Toast.LENGTH_SHORT).show()
            }
        }

        val btnApiKey = Button(this).apply {
            text = "🔑 API Key"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.parseColor("#FEF08A"))
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(18, 8, 18, 8)
            setOnClickListener { showApiKeyDialog() }
        }

        val lpSpace = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = 10
        }
        val lpWrap = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = 10
        }
        topBar.addView(btnStartOverlay, lpSpace)
        topBar.addView(btnApiKey, lpWrap)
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
            Toast.makeText(this, "Mẹo: Bạn hãy nhập Gemini API Key trước để AI tự đọc màn hình!", Toast.LENGTH_LONG).show()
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
            setPadding(32, 24, 32, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("Cài Đặt Gemini API Key")
            .setMessage("Lấy miễn phí tại aistudio.google.com/api-keys. Key được lưu cục bộ trên máy của bạn.")
            .setView(input)
            .setPositiveButton("Lưu") { _, _ ->
                prefs.edit().putString("gemini_api_key", input.text.toString().trim()).apply()
                Toast.makeText(this, "Đã lưu Gemini API Key!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }
}
