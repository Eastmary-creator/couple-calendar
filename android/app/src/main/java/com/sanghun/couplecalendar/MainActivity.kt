package com.sanghun.couplecalendar

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        const val APP_URL = "https://eastmary-creator.github.io/couple-calendar/"
        const val APP_HOST = "eastmary-creator.github.io"
        const val EXTRA_OPEN_WHAT = "open_what"
        private const val POLL_MS = 3000L

        private val POLL_JS = """
            (function(){
              try {
                var keys=['cc_sync_v1','cc_events_v1','cc_ddays_v1','cc_prefs_v1'];
                var vals={}; var all='';
                for (var i=0;i<keys.length;i++){ var v=localStorage.getItem(keys[i])||''; vals[keys[i]]=v; all+=v.length+':'+v+'|'; }
                var h=0; for (var j=0;j<all.length;j++){ h=((h<<5)-h+all.charCodeAt(j))|0; }
                if (window.__ccLastHash !== h) {
                  window.__ccLastHash = h;
                  window.AndroidWidget.postStorage(JSON.stringify({sync: vals['cc_sync_v1'], events: vals['cc_events_v1'], ddays: vals['cc_ddays_v1'], prefs: vals['cc_prefs_v1']}));
                }
                return String(h);
              } catch(e) { return 'err'; }
            })();
        """.trimIndent()
    }

    private lateinit var webView: WebView
    private lateinit var statusText: TextView
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pageLoaded = false
    private var pendingAdd = false
    private var pendingSyncPayload: String? = null
    private var pollHandler: Handler? = null
    private var settingsDialog: AlertDialog? = null
    private var dialogStatus: TextView? = null

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val cb = fileCallback
            fileCallback = null
            if (cb == null) return@registerForActivityResult
            val data = result.data
            val uris: Array<Uri>? = when {
                result.resultCode != Activity.RESULT_OK || data == null -> null
                data.clipData != null -> {
                    val clip = data.clipData!!
                    Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
                }
                data.data != null -> arrayOf(data.data!!)
                else -> null
            }
            cb.onReceiveValue(uris)
        }

    private val pollRunnable = object : Runnable {
        override fun run() {
            pollStorage()
            pollHandler?.postDelayed(this, POLL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.top_status)
        webView = findViewById(R.id.web_view)

        findViewById<TextView>(R.id.btn_widget_settings).setOnClickListener { showWidgetSettingsDialog() }
        findViewById<TextView>(R.id.btn_reload_web).setOnClickListener { webView.reload() }

        setupWebView()
        setupBackHandling()

        val what = intent?.getStringExtra(EXTRA_OPEN_WHAT)
        if (what == "add") pendingAdd = true
        if (what == "settings") webView.post { showWidgetSettingsDialog() }
        webView.loadUrl(APP_URL)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        when (intent.getStringExtra(EXTRA_OPEN_WHAT)) {
            "add" -> triggerAdd()
            "settings" -> showWidgetSettingsDialog()
        }
    }

    private fun setupBackHandling() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val s = webView.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.cacheMode = WebSettings.LOAD_DEFAULT
        s.mediaPlaybackRequiresUserGesture = false
        s.setSupportZoom(false)
        s.builtInZoomControls = false
        s.displayZoomControls = false
        s.userAgentString = s.userAgentString + " CoupleCalendarAndroid/1.0"
        webView.overScrollMode = View.OVER_SCROLL_NEVER
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        webView.setBackgroundColor(if (dark) Color.parseColor("#17171D") else Color.WHITE)
        webView.addJavascriptInterface(StorageBridge(), "AndroidWidget")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url ?: return false
                val host = uri.host ?: ""
                if (uri.scheme == "https" && (host == APP_HOST || host.endsWith(".github.io"))) return false
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (_: Exception) {
                }
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                pageLoaded = true
                val pend = pendingSyncPayload
                if (pend != null) {
                    pendingSyncPayload = null
                    evalSyncPayload(pend)
                    return
                }
                pollStorage()
                if (pendingAdd) {
                    pendingAdd = false
                    triggerAdd()
                }
                updateStatus()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    Toast.makeText(
                        this@MainActivity,
                        "페이지를 불러오지 못했어요 · " + (error.description ?: ""),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    val intent = params.createIntent()
                    fileChooserLauncher.launch(Intent.createChooser(intent, "사진 선택"))
                    true
                } catch (e: Exception) {
                    fileCallback = null
                    callback.onReceiveValue(null)
                    false
                }
            }
        }
    }

    private fun triggerAdd() {
        if (!pageLoaded) {
            pendingAdd = true
            return
        }
        val js = "(function(){try{var f=document.getElementById('fab');" +
            "if(f&&!f.classList.contains('hidden')){f.click();return 'ok';}return 'hidden';}" +
            "catch(e){return 'err';}})();"
        webView.evaluateJavascript(js, null)
    }

    private fun pollStorage() {
        if (!::webView.isInitialized) return
        try {
            webView.evaluateJavascript(POLL_JS, null)
        } catch (_: Exception) {
        }
    }

    override fun onResume() {
        super.onResume()
        pollHandler = Handler(Looper.getMainLooper())
        pollHandler?.postDelayed(pollRunnable, POLL_MS)
        updateStatus()
    }

    override fun onPause() {
        pollHandler?.removeCallbacksAndMessages(null)
        pollHandler = null
        super.onPause()
    }

    override fun onDestroy() {
        pollHandler?.removeCallbacksAndMessages(null)
        try {
            webView.removeJavascriptInterface("AndroidWidget")
            webView.destroy()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun formatTime(ms: Long): String =
        SimpleDateFormat("M/d HH:mm", Locale.KOREA).format(Date(ms))

    private fun statusLine(): String {
        val parts = ArrayList<String>()
        if (Prefs.isConfigured(this)) {
            parts.add("방 " + Prefs.roomCode(this))
            parts.add("일정 ${Prefs.events(this).size}개")
            val ls = Prefs.lastSync(this)
            parts.add(if (ls > 0) "동기화 " + formatTime(ls) else "동기화 전")
        } else {
            parts.add("위젯 설정 필요")
        }
        val err = Prefs.lastError(this)
        if (err.isNotBlank()) parts.add("⚠ " + err)
        return parts.joinToString(" · ")
    }

    private fun updateStatus() {
        statusText.text = statusLine()
        dialogStatus?.text = statusLine()
    }

    /** 웹 앱 localStorage를 읽어 위젯 캐시/설정으로 전달하는 JS 브릿지. */
    inner class StorageBridge {
        @JavascriptInterface
        fun postStorage(payload: String) {
            try {
                val o = JSONObject(payload)
                val syncRaw = o.optString("sync", "")
                val eventsRaw = o.optString("events", "")
                var syncChanged = false
                var webRoom = ""
                if (syncRaw.startsWith("{")) {
                    val s = JSONObject(syncRaw)
                    webRoom = s.optString("roomCode", "")
                    val cfg = s.optJSONObject("config")
                    val apiKey = cfg?.optString("apiKey", "") ?: ""
                    val projectId = cfg?.optString("projectId", "") ?: ""
                    if (apiKey.isNotBlank() && projectId.isNotBlank() && webRoom.isNotBlank()) {
                        if (Prefs.apiKey(this@MainActivity) != apiKey ||
                            Prefs.projectId(this@MainActivity) != projectId ||
                            Prefs.roomCode(this@MainActivity) != webRoom
                        ) {
                            Prefs.setConfig(this@MainActivity, cfg.toString(), apiKey, projectId, webRoom)
                            syncChanged = true
                        }
                    }
                }
                // 웹 앱이 같은 방으로 동기화 중일 때만 웹 데이터를 위젯 캐시로 반영
                val webSyncMatches = webRoom.isNotBlank() && Prefs.isConfigured(this@MainActivity) &&
                    Prefs.roomCode(this@MainActivity) == webRoom
                if (eventsRaw.startsWith("[") && webSyncMatches) {
                    val parsed = Models.parseLocalEvents(eventsRaw)
                    val json = Models.toCacheJson(parsed)
                    if (json != Prefs.eventsJson(this@MainActivity)) {
                        Prefs.setEventsCache(this@MainActivity, json)
                        runOnUiThread {
                            WidgetRenderer.updateAll(this@MainActivity)
                            updateStatus()
                        }
                    }
                }
                if (syncChanged) {
                    runOnUiThread { updateStatus() }
                    WidgetSync.syncAsyncAndUpdate(this@MainActivity) {
                        runOnUiThread { updateStatus() }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun applySyncToWeb(cfg: JSONObject, room: String) {
        try {
            val payload = JSONObject().apply {
                put("config", cfg)
                put("roomCode", room)
            }.toString()
            if (!pageLoaded) {
                pendingSyncPayload = payload
                return
            }
            evalSyncPayload(payload)
        } catch (_: Exception) {
        }
    }

    private fun evalSyncPayload(payload: String) {
        try {
            val quoted = JSONObject.quote(payload)
            val js = "(function(){try{localStorage.setItem('cc_sync_v1', $quoted); location.reload(); return 'ok';}catch(e){return 'err';}})();"
            webView.evaluateJavascript(js, null)
        } catch (_: Exception) {
        }
    }

    private fun parseFirebaseConfig(text: String): JSONObject? {
        var s = text.trim()
        if (s.isEmpty()) return null
        val m = Regex("\\{[\\s\\S]*\\}").find(s)
        if (m != null) s = m.value
        try {
            val o = JSONObject(s)
            if (o.optString("apiKey").isNotBlank() && o.optString("projectId").isNotBlank()) return o
        } catch (_: Exception) {
        }
        try {
            // JS 객체 리터럴(작은따옴표, 따옴표 없는 키, 주석, 마지막 쉼표) 완화 파싱
            var t = s
                .replace(Regex("//[^\\n]*"), "")
                .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
                .replace('\'', '"')
                .replace(Regex("([{,]\\s*)([A-Za-z_][A-Za-z0-9_]*)\\s*:"), "$1\"$2\":")
                .replace(Regex(",\\s*([}\\]])"), "$1")
            val o = JSONObject(t)
            if (o.optString("apiKey").isNotBlank() && o.optString("projectId").isNotBlank()) return o
        } catch (_: Exception) {
        }
        return null
    }

    private fun showWidgetSettingsDialog() {
        if (settingsDialog?.isShowing == true) {
            updateStatus()
            return
        }
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        val subColor = if ((resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        ) Color.parseColor("#9A9AA8") else Color.parseColor("#8B8F9B")

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(6))
        }
        scroll.addView(root)

        val statusView = TextView(this).apply {
            textSize = 12f
            setTextColor(subColor)
        }
        dialogStatus = statusView
        root.addView(statusView, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        fun label(text: String): TextView = TextView(this).apply {
            this.text = text
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(10), 0, dp(4))
        }

        root.addView(label("Firebase 설정 (firebaseConfig JSON)"))
        val cfgEdit = EditText(this).apply {
            setText(Prefs.configJson(this@MainActivity))
            hint = "firebaseConfig JSON을 그대로 붙여넣으세요"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 4
            maxLines = 8
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setHorizontallyScrolling(false)
        }
        root.addView(cfgEdit, LinearLayout.LayoutParams(-1, -2))

        root.addView(label("커플 방 코드"))
        val roomEdit = EditText(this).apply {
            setText(Prefs.roomCode(this@MainActivity))
            hint = "예: cc-k7m2p9qa"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = true
        }
        root.addView(roomEdit, LinearLayout.LayoutParams(-1, -2))

        root.addView(label("위젯 테마"))
        val themeGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbAuto = RadioButton(this).apply { id = View.generateViewId(); text = "자동"; textSize = 13f }
        val rbLight = RadioButton(this).apply { id = View.generateViewId(); text = "라이트"; textSize = 13f }
        val rbDark = RadioButton(this).apply { id = View.generateViewId(); text = "다크"; textSize = 13f }
        themeGroup.addView(rbAuto)
        themeGroup.addView(rbLight)
        themeGroup.addView(rbDark)
        when (Prefs.theme(this)) {
            "light" -> themeGroup.check(rbLight.id)
            "dark" -> themeGroup.check(rbDark.id)
            else -> themeGroup.check(rbAuto.id)
        }
        root.addView(themeGroup)

        root.addView(label("위젯 하루 최대 줄 수"))
        val lanesGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val curLanes = Prefs.maxLanes(this)
        for (n in intArrayOf(4, 5, 6, 7)) {
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = n.toString()
                textSize = 13f
                tag = n
            }
            lanesGroup.addView(rb)
            if (n == curLanes) lanesGroup.check(rb.id)
        }
        if (lanesGroup.checkedRadioButtonId == -1) {
            val first = lanesGroup.getChildAt(2) as RadioButton
            lanesGroup.check(first.id)
        }
        root.addView(lanesGroup)

        val applyWeb = CheckBox(this).apply {
            text = "웹 앱에도 같은 동기화 설정 적용 (권장)"
            textSize = 13f
            isChecked = true
            setPadding(0, dp(12), 0, 0)
        }
        root.addView(applyWeb)

        val note = TextView(this).apply {
            text = "설정은 이 기기에만 저장돼요. APK나 GitHub 저장소에는 비밀값이 들어가지 않아요."
            textSize = 11f
            setTextColor(subColor)
            setPadding(0, dp(6), 0, dp(4))
        }
        root.addView(note)

        val dialog = AlertDialog.Builder(this)
            .setTitle("위젯 설정")
            .setView(scroll)
            .setPositiveButton("저장 · 새로고침", null)
            .setNegativeButton("닫기", null)
            .setNeutralButton("설정 지우기", null)
            .create()

        dialog.setOnDismissListener {
            settingsDialog = null
            dialogStatus = null
        }
        dialog.setOnShowListener {
            updateStatus()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val parsed = parseFirebaseConfig(cfgEdit.text.toString())
                if (parsed == null) {
                    Toast.makeText(
                        this, "firebaseConfig JSON을 읽지 못했어요. 그대로 붙여넣어 주세요.", Toast.LENGTH_LONG
                    ).show()
                    return@setOnClickListener
                }
                val room = roomEdit.text.toString().trim()
                if (!Regex("^[A-Za-z0-9_-]{4,40}$").matches(room)) {
                    Toast.makeText(
                        this, "방 코드는 영문·숫자·-·_ 조합 4~40자여야 해요.", Toast.LENGTH_LONG
                    ).show()
                    return@setOnClickListener
                }
                Prefs.setConfig(
                    this, parsed.toString(),
                    parsed.optString("apiKey"), parsed.optString("projectId"), room
                )
                Prefs.setTheme(
                    this, when (themeGroup.checkedRadioButtonId) {
                        rbLight.id -> "light"
                        rbDark.id -> "dark"
                        else -> "auto"
                    }
                )
                val chosenLanes =
                    (lanesGroup.findViewById<RadioButton>(lanesGroup.checkedRadioButtonId)?.tag as? Int) ?: 6
                Prefs.setMaxLanes(this, chosenLanes)
                dialog.dismiss()
                if (applyWeb.isChecked) applySyncToWeb(parsed, room)
                updateStatus()
                WidgetRenderer.updateAll(this)
                Toast.makeText(this, "저장했어요 · Firestore에서 불러오는 중…", Toast.LENGTH_SHORT).show()
                WidgetSync.syncAsyncAndUpdate(this) { res ->
                    val msg = res.fold(
                        { n -> "동기화 완료 · 일정 ${n}개" },
                        { e -> "동기화 실패: ${e.message}" }
                    )
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    updateStatus()
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                Prefs.clearConfig(this)
                dialog.dismiss()
                updateStatus()
                WidgetRenderer.updateAll(this)
                Toast.makeText(this, "위젯 설정을 지웠어요", Toast.LENGTH_SHORT).show()
            }
        }
        settingsDialog = dialog
        dialog.show()
    }
}
