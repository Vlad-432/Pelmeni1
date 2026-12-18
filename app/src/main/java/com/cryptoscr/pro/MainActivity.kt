package com.cryptoscr.pro

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient

class MainActivity : Activity() {
    private lateinit var web: WebView
    private var pending = false
    private val asked = mutableSetOf<String>()

    // Кнопка управления анализом поверх вашей страницы (index.html менять не нужно)
    private val panel = """
(function(){
 if(document.getElementById('csr-btn')||!window.Native)return;
 var b=document.createElement('button');b.id='csr-btn';
 b.style.cssText='position:fixed;right:12px;bottom:90px;z-index:2147483647;padding:12px 16px;border:0;border-radius:24px;background:#222;color:#fff;font:15px sans-serif;opacity:.92';
 var on=false;
 b.onclick=function(){on?Native.stop():Native.start()};
 document.body.appendChild(b);
 setInterval(function(){try{var s=JSON.parse(Native.state());on=s.running;b.textContent=on?'■ Анализ':'▶ Анализ'}catch(e){}},1000);
})();
"""

    @Suppress("DEPRECATION")
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowUniversalAccessFromFileURLs = true
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                view?.evaluateJavascript(panel, null)
            }
        }
        web.addJavascriptInterface(Bridge(), "Native")
        web.loadUrl(BuildConfig.UI_URL.ifEmpty { "file:///android_asset/index.html" })
    }

    // После возврата из системных настроек/диалога идём к следующему шагу сами.
    override fun onResume() {
        super.onResume()
        if (pending) step()
    }

    @Suppress("DEPRECATION")
    private fun step() {
        if (!Settings.canDrawOverlays(this)) {
            if (asked.add("overlay")) {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            } else pending = false
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            asked.add("notif")
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            return
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName) && asked.add("battery")) {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
            return
        }
        pending = false
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), 100)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 100 && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, CaptureService::class.java)
                .putExtra("code", resultCode)
                .putExtra("data", data)
            startForegroundService(i)
        }
    }

    inner class Bridge {
        @JavascriptInterface
        fun start() {
            runOnUiThread { pending = true; step() }
        }

        @JavascriptInterface
        fun stop() {
            stopService(Intent(this@MainActivity, CaptureService::class.java))
        }

        @JavascriptInterface
        fun state(): String = State.json()
    }
}
