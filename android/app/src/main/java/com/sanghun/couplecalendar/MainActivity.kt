package com.sanghun.couplecalendar

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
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
import android.widget.Button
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
                var keys=['cc_sync_v1','cc_events_v1','cc_ddays_v1','cc_prefs_v1','cc_device_id_v1'];
                var vals={}; var all='';
                for (var i=0;i<keys.length;i++){ var v=localStorage.getItem(keys[i])||''; vals[keys[i]]=v; all+=v.length+':'+v+'|'; }
                var h=0; for (var j=0;j<all.length;j++){ h=((h<<5)-h+all.charCodeAt(j))|0; }
                if (window.__ccLastHash !== h) {
                  window.__ccLastHash = h;
                  window.AndroidWidget.postStorage(JSON.stringify({sync: vals['cc_sync_v1'], events: vals['cc_events_v1'], ddays: vals['cc_ddays_v1'], prefs: vals['cc_prefs_v1'], deviceId: vals['cc_device_id_v1']}));
                }
                return String(h);
              } catch(e) { return 'err'; }
            })();
        """.trimIndent()
    }

    private lateinit var webView: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pageLoaded = false
    private var pendingAdd = false
    private var pendingTab: String? = null
    private var pendingSyncPayload: String? = null
    private var pollHandler: Handler? = null
    private var settingsDialog: AlertDialog? = null
    private var dialogStatus: TextView? = null
    private var pendingTestNotif = false

    private val notifPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted && pendingTestNotif) {
                NotificationHelper.ensureChannel(this)
                NotificationHelper.showTest(this)
            }
            pendingTestNotif = false
        }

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

        webView = findViewById(R.id.web_view)

        setupWebView()
        setupBackHandling()

        // v1.3.0 — 상대방 변경 알림 채널/주기 워커/알림 권한
        NotificationHelper.ensureChannel(this)
        ChangeCheckScheduler.syncSchedule(this)
        maybeRequestNotificationPermission()

        val what = resolveOpenWhat(intent)
        if (what == "add") pendingAdd = true
        if (what == "dday") pendingTab = "dday"
        if (what == "settings") webView.post { showWidgetSettingsDialog() }
        webView.loadUrl(APP_URL)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        when (resolveOpenWhat(intent)) {
            "add" -> triggerAdd()
            "settings" -> showWidgetSettingsDialog()
            // v1.3.3 — D-Day 위젯 탭 → 앱의 D-Day 탭으로 이동
            "dday" -> openDdayTab()
        }
    }

    /** couplecal://open/dday · couplecal://open/{widgetId}/dday 또는 EXTRA_OPEN_WHAT 에서 열 대상을 읽는다. */
    private fun resolveOpenWhat(intent: Intent?): String? {
        if (intent == null) return null
        val extra = intent.getStringExtra(EXTRA_OPEN_WHAT)
        if (!extra.isNullOrBlank()) return extra
        val action = intent.action ?: ""
        val data = intent.data?.toString() ?: ""
        val raw = if (data.startsWith("couplecal://")) data else action
        if (raw.startsWith("couplecal://open/")) {
            val tail = raw.removePrefix("couplecal://open/").trim('/')
            val last = tail.split('/').filter { it.isNotBlank() }.lastOrNull() ?: ""
            if (last == "dday" || last == "add" || last == "settings" || last == "open") return last
        }
        return null
    }

    /** 웹 앱의 D-Day 탭으로 전환 (전역 switchTab 우선, 없으면 탭 버튼 클릭). */
    private fun openDdayTab() {
        if (!pageLoaded) {
            pendingTab = "dday"
            return
        }
        pendingTab = null
        val js = "(function(){try{" +
            "if(typeof switchTab==='function'){switchTab('dday');return 'fn';}" +
            "var b=document.querySelector('#tabbar .tab[data-tab=dday]');" +
            "if(b){b.click();return 'click';}return 'none';}catch(e){return 'err';}})();"
        try {
            webView.evaluateJavascript(js, null)
        } catch (_: Exception) {
        }
    }

    private fun setupBackHandling() {
        /* v1.3.1 — 뒤로가기는 웹 앱이 먼저 처리한다.
           - true: 라이트박스·시트·스와이프 카드를 닫거나 다른 탭 → 달력 탭으로 이동 (웹이 처리)
           - false: 달력 메인 루트 → 앱을 끝내지 않고 무시 (홈 버튼·최근 앱으로만 종료) */
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                try {
                    webView.evaluateJavascript(
                        "(function(){try{return window.__ccHandleBack ? window.__ccHandleBack() : false;}catch(e){return false;}})()"
                    ) { result ->
                        /* "true"면 웹이 닫기/탭 이동 처리 완료 · "false"/null이면 아무 것도 하지 않음 */
                    }
                } catch (_: Exception) {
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
        s.userAgentString = s.userAgentString + " CoupleCalendarAndroid/1.3.4"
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
                if (pendingTab != null) openDdayTab()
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
            parts.add("D-Day ${Prefs.ddays(this).size}개")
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
        dialogStatus?.text = statusLine()
    }

    /** 웹 앱 localStorage를 읽어 위젯 캐시/설정으로 전달하는 JS 브릿지. */
    inner class StorageBridge {
        /** 웹 앱 설정 화면의 '위젯 설정 열기' 버튼 → 네이티브 위젯 설정 다이얼로그. */
        @JavascriptInterface
        fun openSettings() {
            runOnUiThread { showWidgetSettingsDialog() }
        }

        @JavascriptInterface
        fun postStorage(payload: String) {
            try {
                val o = JSONObject(payload)
                val syncRaw = o.optString("sync", "")
                val eventsRaw = o.optString("events", "")
                val ddaysRaw = o.optString("ddays", "")
                val prefsRaw = o.optString("prefs", "")
                val deviceId = o.optString("deviceId", "")
                var syncChanged = false
                var webRoom = ""

                // v1.3.0 — 웹 앱의 기기 ID(cc_device_id_v1)를 보관해 알림 워커가 '내 변경'을 거를 수 있게 함
                if (deviceId.isNotBlank() && deviceId != Prefs.webDeviceId(this@MainActivity)) {
                    Prefs.setWebDeviceId(this@MainActivity, deviceId)
                }
                // 웹 설정(cc_prefs_v1.myAuthor)이 바뀌었을 때만 네이티브 '내 이름'을 따라가게 함
                if (prefsRaw.startsWith("{")) {
                    try {
                        val wa = JSONObject(prefsRaw).optString("myAuthor", "")
                        if ((wa == "sanghoon" || wa == "jaehee") && wa != Prefs.webMyAuthor(this@MainActivity)) {
                            Prefs.setWebMyAuthor(this@MainActivity, wa)
                            Prefs.setMyAuthor(this@MainActivity, wa)
                        }
                    } catch (_: Exception) {
                    }
                }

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
                // v1.3.3 — 웹 앱의 D-Day 목록(cc_ddays_v1)도 위젯 캐시에 반영
                if (ddaysRaw.startsWith("[") && webSyncMatches) {
                    val parsedDd = Models.parseLocalDdays(ddaysRaw)
                    val jsonDd = Models.toDdayCacheJson(parsedDd)
                    if (jsonDd != Prefs.ddaysJson(this@MainActivity)) {
                        Prefs.setDdaysCache(this@MainActivity, jsonDd)
                        runOnUiThread {
                            WidgetRenderer.updateAll(this@MainActivity)
                            updateStatus()
                        }
                    }
                }
                if (syncChanged) {
                    runOnUiThread { updateStatus() }
                    ChangeCheckScheduler.syncSchedule(this@MainActivity)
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

    /** Android 13+ 알림 권한을 아직 묻지 않았고 알림 스위치가 켜져 있으면 1회 요청 */
    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (!Prefs.notifyEnabled(this)) return
        if (NotificationHelper.hasPermission(this)) return
        if (Prefs.notifPermAsked(this)) return
        Prefs.setNotifPermAsked(this, true)
        try {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } catch (_: Exception) {
        }
    }

    /** 네이티브 다이얼로그에서 고른 '내 이름'을 웹 설정(cc_prefs_v1.myAuthor)에도 반영 */
    private fun applyMyAuthorToWeb(v: String) {
        if (v != "sanghoon" && v != "jaehee") return
        val quoted = JSONObject.quote(v)
        val js = "(function(){try{" +
            "if(window.__ccSetMyAuthor){return window.__ccSetMyAuthor($quoted);}" +
            "var p=JSON.parse(localStorage.getItem('cc_prefs_v1')||'{}');p.myAuthor=$quoted;" +
            "localStorage.setItem('cc_prefs_v1',JSON.stringify(p));return 'ls';}catch(e){return 'err';}})();"
        try {
            if (pageLoaded) webView.evaluateJavascript(js, null)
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

        /* v1.3.0 — 상대방 일정 변경 알림 */
        val notifyBox = CheckBox(this).apply {
            text = "상대방 일정 변경 알림 (약 15분 주기 · 무료)"
            textSize = 13f
            isChecked = Prefs.notifyEnabled(this@MainActivity)
            setPadding(0, dp(12), 0, 0)
        }
        root.addView(notifyBox)

        root.addView(label("내 이름 (내 변경 알림 제외)"))
        val myAuthorGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbMeSanghun = RadioButton(this).apply { id = View.generateViewId(); text = "상훈"; textSize = 13f }
        val rbMeJaehee = RadioButton(this).apply { id = View.generateViewId(); text = "재희"; textSize = 13f }
        val rbMeNone = RadioButton(this).apply { id = View.generateViewId(); text = "안 가림"; textSize = 13f }
        myAuthorGroup.addView(rbMeSanghun)
        myAuthorGroup.addView(rbMeJaehee)
        myAuthorGroup.addView(rbMeNone)
        when (Prefs.myAuthor(this)) {
            "jaehee" -> myAuthorGroup.check(rbMeJaehee.id)
            "none" -> myAuthorGroup.check(rbMeNone.id)
            else -> myAuthorGroup.check(rbMeSanghun.id)
        }
        root.addView(myAuthorGroup)

        val notifyBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        val testBtn = Button(this).apply {
            text = "테스트 알림 보내기"
            textSize = 12f
            isAllCaps = false
        }
        val checkBtn = Button(this).apply {
            text = "지금 확인하기"
            textSize = 12f
            isAllCaps = false
        }
        notifyBtns.addView(testBtn, LinearLayout.LayoutParams(0, -2, 1f))
        notifyBtns.addView(checkBtn, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(notifyBtns)

        testBtn.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !NotificationHelper.hasPermission(this)) {
                pendingTestNotif = true
                Prefs.setNotifPermAsked(this, true)
                try {
                    notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } catch (_: Exception) {
                }
                Toast.makeText(this, "알림 권한을 허용하면 테스트 알림을 보여드려요", Toast.LENGTH_SHORT).show()
            } else {
                NotificationHelper.ensureChannel(this)
                NotificationHelper.showTest(this)
                Toast.makeText(this, "테스트 알림을 보냈어요 · 상단 알림창을 확인해 보세요", Toast.LENGTH_SHORT).show()
            }
        }
        checkBtn.setOnClickListener {
            ChangeCheckScheduler.runNow(this)
            Toast.makeText(this, "지금 확인을 시작했어요 · 새 변경이 있으면 알려드려요", Toast.LENGTH_SHORT).show()
        }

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
                val chosenAuthor = when (myAuthorGroup.checkedRadioButtonId) {
                    rbMeJaehee.id -> "jaehee"
                    rbMeNone.id -> "none"
                    else -> "sanghoon"
                }
                Prefs.setNotifyEnabled(this, notifyBox.isChecked)
                Prefs.setMyAuthor(this, chosenAuthor)
                dialog.dismiss()
                if (applyWeb.isChecked) applyMyAuthorToWeb(chosenAuthor)
                if (applyWeb.isChecked) applySyncToWeb(parsed, room)
                ChangeCheckScheduler.syncSchedule(this)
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
                ChangeCheckScheduler.syncSchedule(this)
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
