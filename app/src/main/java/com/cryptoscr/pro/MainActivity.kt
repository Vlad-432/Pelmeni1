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

    // Панель поверх вашей страницы (index.html менять не нужно): ▶ запускает анализ экрана,
    // за значок ⋮⋮ её можно перетащить. __csr получает свечи с экрана и считает сигнал
    // ТЕМ ЖЕ calculateSignal, что и сам скринер: вид анализа берётся из «Настроек графика».
    private val panel = """
(function(){
 if(document.getElementById('csr')||!window.Native)return;
 var PK='csr_pos';
 var st=document.createElement('style');
 st.textContent='#csr{position:fixed;z-index:2147483647;left:8px;bottom:8px;display:flex;align-items:center;background:#222;color:#fff;border-radius:22px;font:14px sans-serif;box-shadow:0 2px 8px #000a}#csr span,#csr button{padding:10px 12px;border:0;background:none;color:#fff;font:inherit}#csr-h{opacity:.5;touch-action:none}';
 document.head.appendChild(st);
 var bar=document.createElement('div');bar.id='csr';
 bar.innerHTML='<span id="csr-h">&#8942;&#8942;</span><button id="csr-go">&#9654; Анализ</button>';
 document.body.appendChild(bar);
 var q=function(i){return document.getElementById(i)};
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
 window.__csr=function(arr,n){
  try{
   var c=arr.map(function(a){return{time:0,open:a[0],high:a[1],low:a[2],close:a[3],volume:0}});
   // calculateSignal требует 100 свечей: если на экране меньше, историю слева продолжаем зеркально (тот же тренд)
   while(c.length<100){
    var p0=c[0].open,k=Math.min(c.length,100-c.length),add=[];
    for(var j=1;j<=k;j++){var s0=c[j-1];add.unshift({time:0,open:2*p0-s0.close,high:2*p0-s0.low,low:2*p0-s0.high,close:2*p0-s0.open,volume:0})}
    c=add.concat(c);
   }
   var r=calculateSignal(c);
   var names=getActiveStrategies().map(function(id){return(STRATEGIES[id]||STRATEGIES.combined).label.replace(/ \(.*\)/,'')});
   Native.onResult(JSON.stringify({signal:r.signal,score:r.score,min:Math.round(r.duration/60000),names:names.join(' + '),n:n}));
  }catch(e){Native.onResult(JSON.stringify({err:String(e)}))}
 };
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
        Hub.web = web
        // чтобы расчёт не замирал, когда вы смотрите брокера
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        web.loadUrl(BuildConfig.UI_URL.ifEmpty { "file:///android_asset/index.html" })
    }

    override fun onDestroy() {
        if (Hub.web === web) Hub.web = null
        super.onDestroy()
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
        fun onResult(json: String) {
            try {
                val o = org.json.JSONObject(json)
                val ov = Hub.overlay
                if (o.has("err")) {
                    ov?.setStatus("!", "Ошибка расчёта:\n" + o.getString("err"))
                    return
                }
                val sig = o.getString("signal")
                val score = o.getInt("score")
                val min = o.getInt("min")
                val arrow = when (sig) { "BUY" -> "▲"; "SELL" -> "▼"; else -> "•" }
                val pct = if (sig == "SELL") 100 - score else score
                State.signal = sig
                State.conf = pct
                State.exp = min
                val short = arrow
                val long = "Вижу график · свечей ${o.getInt("n")}\n$sig $pct%"
                ov?.setStatus(short, long)
            } catch (_: Exception) {
            }
        }

        @JavascriptInterface
        fun state(): String = State.json()
    }
}
