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

    // Панель управления поверх вашей страницы (index.html менять не нужно):
    // двигается за значок ⋮⋮, ⚙ открывает выбор вида анализа и таймфрейма
    private val panel = """
(function(){
 if(document.getElementById('csr')||!window.Native)return;
 var K='csr_cfg',PK='csr_pos',cfg={mode:'combo',tf:1};
 try{cfg=JSON.parse(localStorage.getItem(K))||cfg}catch(e){}
 function push(){Native.setConfig(cfg.mode,cfg.tf);localStorage.setItem(K,JSON.stringify(cfg))}
 push();
 var st=document.createElement('style');
 st.textContent='#csr{position:fixed;z-index:2147483647;left:8px;bottom:8px;display:flex;align-items:center;background:#222;color:#fff;border-radius:22px;font:14px sans-serif;box-shadow:0 2px 8px #000a}#csr span,#csr button{padding:10px 12px;border:0;background:none;color:#fff;font:inherit}#csr-h{opacity:.5;touch-action:none}#csr-s{position:fixed;z-index:2147483647;left:0;right:0;bottom:0;background:#1b1b1b;color:#eee;padding:16px;border-radius:16px 16px 0 0;font:14px sans-serif;display:none}#csr-s select{width:100%;padding:10px;margin:8px 0 2px;background:#333;color:#fff;border:0;border-radius:8px;font:inherit}#csr-s small{display:block;color:#999;margin-bottom:12px;line-height:1.4}#csr-s button{width:100%;padding:12px;border:0;border-radius:10px;background:#e8a93a;color:#111;font:bold 15px sans-serif}';
 document.head.appendChild(st);
 var bar=document.createElement('div');bar.id='csr';
 bar.innerHTML='<span id="csr-h">&#8942;&#8942;</span><button id="csr-go">&#9654; Анализ</button><button id="csr-set">&#9881;</button>';
 var sh=document.createElement('div');sh.id='csr-s';
 sh.innerHTML='<b>Анализ по экрану</b>'
  +'<select id="csr-m"><option value="combo">Комбинированная</option><option value="trend">Тренд</option><option value="rsi">RSI</option><option value="macd">MACD</option><option value="bb">Боллинджер</option><option value="stoch">Стохастик</option></select>'
  +'<small>Как считается сигнал. «Комбинированная» усредняет все остальные виды. Расчёт идёт по картинке графика, поэтому приблизительный.</small>'
  +'<select id="csr-t"><option value="1">Свеча 1 мин</option><option value="2">Свеча 2 мин</option><option value="3">Свеча 3 мин</option><option value="5">Свеча 5 мин</option><option value="10">Свеча 10 мин</option><option value="15">Свеча 15 мин</option><option value="30">Свеча 30 мин</option><option value="60">Свеча 1 час</option></select>'
  +'<small>Поставьте тот же таймфрейм, что открыт у брокера. Время ставки = 1-3 свечи: чем сильнее сигнал, тем короче.</small>'
  +'<button id="csr-ok">Готово</button>';
 document.body.appendChild(bar);document.body.appendChild(sh);
 var q=function(i){return document.getElementById(i)};
 q('csr-m').value=cfg.mode;q('csr-t').value=String(cfg.tf);
 q('csr-m').onchange=function(){cfg.mode=this.value;push()};
 q('csr-t').onchange=function(){cfg.tf=parseInt(this.value);push()};
 q('csr-set').onclick=function(){sh.style.display='block'};
 q('csr-ok').onclick=function(){sh.style.display='none'};
 var on=false;
 q('csr-go').onclick=function(){on?Native.stop():Native.start()};
 try{var p=JSON.parse(localStorage.getItem(PK));if(p){bar.style.left=p.l+'px';bar.style.top=p.t+'px';bar.style.bottom='auto'}}catch(e){}
 var h=q('csr-h');
 h.addEventListener('touchmove',function(e){
  var t=e.touches[0];
  var l=Math.max(0,Math.min(innerWidth-bar.offsetWidth,t.clientX-20));
  var tp=Math.max(0,Math.min(innerHeight-bar.offsetHeight,t.clientY-bar.offsetHeight/2));
  bar.style.left=l+'px';bar.style.top=tp+'px';bar.style.bottom='auto';e.preventDefault()},{passive:false});
 h.addEventListener('touchend',function(){localStorage.setItem(PK,JSON.stringify({l:parseInt(bar.style.left),t:parseInt(bar.style.top)}))});
 setInterval(function(){try{var s=JSON.parse(Native.state());on=s.running;q('csr-go').textContent=on?'\u25A0 Анализ':'\u25B6 Анализ'}catch(e){}},1000);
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
        fun setConfig(mode: String, tf: Int) {
            State.mode = mode
            State.tf = tf
        }

        @JavascriptInterface
        fun state(): String = State.json()
    }
}
