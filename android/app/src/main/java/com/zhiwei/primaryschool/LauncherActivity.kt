package com.zhiwei.primaryschool

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ResolveInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONObject
import kotlin.math.roundToInt

class LauncherActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var grid: RecyclerView
    private lateinit var barBal: TextView
    private lateinit var barTime: TextView
    private lateinit var btnPlay: Button
    private lateinit var adapter: AppAdapter
    private var usingCacheFallback = false
    private val askedPerms = mutableSetOf<String>()
    private var leftForSettings = false
    private var permSnooze = false
    private var permAskShown = false
    private val uiTick = Handler(Looper.getMainLooper())
    private val uiLoop = object : Runnable {
        override fun run() {
            if (Prefs.isPlayFlag() && Prefs.playRemainingMs() <= 0L) {
                Prefs.endPlay()
                refreshUi()
                return
            }
            val play = Prefs.isPlayActive()
            updateBar()
            if (!play && grid.visibility == View.VISIBLE) refreshUi()
            if (play) uiTick.postDelayed(this, 500)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        KeepAliveService.start(this)
        Watch.log(this, "Launcher onCreate owner=${Kiosk.isOwner(this)}")
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        setContentView(R.layout.activity_launcher)

        barBal = findViewById(R.id.barBal)
        barTime = findViewById(R.id.barTime)
        btnPlay = findViewById(R.id.btnPlay)
        web = findViewById(R.id.web)
        grid = findViewById(R.id.grid)

        adapter = AppAdapter { launchApp(it) }
        grid.layoutManager = GridLayoutManager(this, 4)
        grid.adapter = adapter

        btnPlay.setOnClickListener {
            if (Prefs.isPlayActive()) Kiosk.goSystemHome(this)
            else tryPlay()
        }
        findViewById<View>(R.id.btnLog).setOnClickListener { showPlayLog() }
        findViewById<View>(R.id.btnParent).setOnClickListener { parentGate() }

        val st = web.settings
        st.javaScriptEnabled = true
        st.domStorageEnabled = true
        st.databaseEnabled = true
        st.javaScriptCanOpenWindowsAutomatically = false
        st.mediaPlaybackRequiresUserGesture = false
        st.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        st.userAgentString = st.userAgentString + " PrimarySchoolTablet/1"
        st.useWideViewPort = true
        st.loadWithOverviewMode = true
        st.setSupportZoom(false)
        st.builtInZoomControls = false
        st.displayZoomControls = false
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(JsBridge(), "PrimarySchool")
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                return false
            }

            override fun onReceivedError(
                v: WebView,
                req: WebResourceRequest,
                error: WebResourceError
            ) {
                if (!req.isForMainFrame || usingCacheFallback) return
                usingCacheFallback = true
                v.settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                v.loadUrl(req.url.toString())
            }

            override fun onPageFinished(v: WebView, url: String) {
                v.evaluateJavascript(
                    "window.PlayWallet&&PlayWallet.remember&&PlayWallet.remember(" + Prefs.playStartsJson() + ")",
                    null
                )
                v.evaluateJavascript(
                    "window.PlayWallet?PlayWallet.get():null"
                ) { raw ->
                    val n = raw?.trim('"')?.toDoubleOrNull()
                    if (n != null) {
                        Prefs.setBalance(n)
                        updateBar()
                    }
                }
            }
        }
        loadStudy()
        Kiosk.setupOwner(this)
        refreshUi()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == Perms.REQ_NOTIFY) stepPerms()
    }

    private fun isOnline(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun loadStudy() {
        usingCacheFallback = !isOnline()
        web.settings.cacheMode = if (usingCacheFallback)
            WebSettings.LOAD_CACHE_ELSE_NETWORK
        else {
            web.clearCache(true)
            WebSettings.LOAD_NO_CACHE
        }
        web.loadUrl(Prefs.studyUrl())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("expired", false)) Prefs.endPlay()
        KeepAliveService.start(this)
        refreshUi()
        if (intent.getBooleanExtra("testPlay", false) && Prefs.isPlayActive()) {
            uiTick.postDelayed({ Kiosk.goSystemHome(this) }, 250L)
        }
    }

    override fun onResume() {
        super.onResume()
        if (Prefs.isPlayFlag() && Prefs.playRemainingMs() <= 0L) Prefs.endPlay()
        KeepAliveService.start(this)
        refreshUi()
        uiTick.removeCallbacks(uiLoop)
        uiTick.post(uiLoop)
        if (!Kiosk.isOwner(this) && Prefs.holdKiosk()) {
            if (leftForSettings) {
                leftForSettings = false
                stepPerms()
            }
            return
        }
        maybeAskPerms()
    }

    override fun onStop() {
        if (!Kiosk.isOwner(this) && Prefs.holdKiosk()) leftForSettings = true
        super.onStop()
    }

    override fun onPause() {
        uiTick.removeCallbacks(uiLoop)
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (Prefs.isPlayActive()) {
            Kiosk.goSystemHome(this)
            return
        }
        if (web.canGoBack()) {
            web.goBack()
            return
        }
    }

    private fun refreshUi() {
        val play = Prefs.isPlayActive()
        web.visibility = if (play) View.GONE else View.VISIBLE
        grid.visibility = if (play) View.VISIBLE else View.GONE
        if (play) {
            adapter.submit(launchables())
            KeepAliveService.start(this)
            uiTick.removeCallbacks(uiLoop)
            uiTick.post(uiLoop)
        }
        Kiosk.setPlayMode(this, play)
        updateBar()
    }

    private fun updateBar() {
        val b = Prefs.balance()
        barBal.text = "积分 ${trim(b)}"
        val play = Prefs.isPlayActive()
        btnPlay.isEnabled = play || b + 1e-9 >= Prefs.POINT_COST
        btnPlay.text = if (play) "去平板桌面" else "玩 10 分钟"
        if (play) {
            val ms = Prefs.playRemainingMs()
            barTime.text = "剩余 ${fmt(ms)}"
            barTime.visibility = View.VISIBLE
        } else {
            barTime.visibility = View.GONE
        }
    }

    private fun maybeAskPerms() {
        if (permSnooze || permAskShown || Prefs.isPlayActive()) return
        if (Kiosk.isOwner(this)) return
        val miss = Perms.missingKinds(this)
        if (miss.isEmpty()) return
        permAskShown = true
        val lines = miss.joinToString("\n") { "· " + Perms.label(it) }
        AlertDialog.Builder(this)
            .setTitle("还有设置未打开")
            .setMessage("没开的话，后台容易被杀、到点可能拉不回来：\n\n$lines\n\n现在去设置？")
            .setPositiveButton("去设置") { _, _ ->
                permAskShown = false
                explainPerms()
            }
            .setNegativeButton("稍后") { _, _ ->
                permAskShown = false
                permSnooze = true
            }
            .setOnCancelListener {
                permAskShown = false
                permSnooze = true
            }
            .show()
    }

    private fun explainPerms() {
        // With Device Owner, permissions are granted automatically; never unlock from here.
        if (Kiosk.isOwner(this)) {
            Kiosk.grantPerms(this)
            return
        }
        askedPerms.clear()
        leftForSettings = false
        Prefs.setHoldKiosk(true)
        Kiosk.allowSettings(this)
        try {
            stopLockTask()
        } catch (_: Exception) {
        }
        AlertDialog.Builder(this)
            .setTitle("打开计时权限")
            .setMessage("游戏上显示倒计时、到点拉回练习，需要系统授权。每一项都会先在这里问你，再进设置。")
            .setPositiveButton("开始") { _, _ -> stepPerms() }
            .setNegativeButton("稍后") { _, _ -> finishPerms() }
            .show()
    }

    private fun finishPerms() {
        Prefs.setHoldKiosk(false)
        leftForSettings = false
        Kiosk.setPlayMode(this, Prefs.isPlayActive())
    }

    private fun stepPerms() {
        val kind = Perms.nextMissing(this, askedPerms)
        if (kind == null) {
            finishPerms()
            if (Perms.nextMissing(this) == null) {
                Toast.makeText(this, "权限已就绪", Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (kind == "notify") {
            askedPerms.add(kind)
            Perms.open(this, kind)
            return
        }
        val btn = if (kind == "oem") "去应用信息" else "去打开"
        AlertDialog.Builder(this)
            .setTitle(Perms.label(kind))
            .setMessage(Perms.hint(kind))
            .setPositiveButton(btn) { _, _ -> openSettings(kind) }
            .setNegativeButton("跳过") { _, _ ->
                askedPerms.add(kind)
                if (kind == "oem") Prefs.setSawOem()
                stepPerms()
            }
            .show()
    }

    private fun openSettings(kind: String) {
        Prefs.setHoldKiosk(true)
        Kiosk.allowSettings(this)
        try {
            stopLockTask()
        } catch (_: Exception) {
        }
        uiTick.postDelayed({ Perms.open(this, kind) }, 400)
    }

    private fun tryPlay() {
        if (Prefs.isPlayActive()) return
        if (!Perms.readyForPlay(this) && !Kiosk.isOwner(this)) {
            Toast.makeText(this, "先打开通知权限", Toast.LENGTH_LONG).show()
            explainPerms()
            return
        }
        web.evaluateJavascript("window.PlayWallet&&PlayWallet.tryPlay()") { raw ->
            runOnUiThread {
                if (raw == "true") Prefs.logPlayStart()
                else Toast.makeText(this, "满 ${Prefs.POINT_COST.toInt()} 分才能玩", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showPlayLog() {
        val times = Prefs.playStartTimes()
        if (times.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("使用记录")
                .setMessage("还没有花积分玩过")
                .setPositiveButton("关闭", null)
                .show()
            return
        }
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA)
        val text = times.asReversed().joinToString("\n") { fmt.format(java.util.Date(it)) }
        AlertDialog.Builder(this)
            .setTitle("使用记录")
            .setMessage(text)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun launchApp(info: ResolveInfo) {
        val name = info.activityInfo
        startActivity(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(name.packageName, name.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun launchables(): List<ResolveInfo> {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val homes = Kiosk.homePackages(this)
        return pm.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName != packageName }
            .filter { it.activityInfo.packageName !in homes }
            .filter { it.activityInfo.packageName !in Kiosk.SETTINGS_PKGS }
            .sortedBy { it.loadLabel(pm).toString() }
    }

    private fun parentGate() {
        if (!Prefs.hasPin()) {
            askPin("设置家长密码（至少 4 位）", set = true) { parentMenu() }
            return
        }
        askPin("输入家长密码") { parentMenu() }
    }

    private fun askPin(title: String, set: Boolean = false, ok: () -> Unit) {
        if (!set) {
            val wait = Prefs.pinLockedRemainingMs()
            if (wait > 0L) {
                Toast.makeText(this, "密码错太多次，${(wait / 60000) + 1} 分钟后再试", Toast.LENGTH_LONG).show()
                return
            }
        }
        val box = EditText(this).apply {
            inputType =
                android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "密码"
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                val pin = box.text.toString().trim()
                if (set) {
                    if (pin.length < 4) {
                        Toast.makeText(this, "至少 4 位", Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    Prefs.setPin(pin)
                    ok()
                } else if (Prefs.checkPin(pin)) {
                    Prefs.notePinResult(true)
                    ok()
                } else {
                    Prefs.notePinResult(false)
                    Toast.makeText(this, "密码不对", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun parentMenu() {
        val owner = Kiosk.isOwner(this)
        val unlocked = Prefs.isParentUnlocked()
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (owner) {
            if (unlocked) {
                val min = (Prefs.parentUnlockRemainingMs() / 60000) + 1
                actions += "立即重新锁定（还剩约 $min 分钟）" to {
                    Kiosk.parentRelock(this)
                    refreshUi()
                    Toast.makeText(this, "已重新锁定", Toast.LENGTH_SHORT).show()
                }
            } else {
                actions += "家长解锁 15 分钟" to {
                    Kiosk.parentUnlock(this)
                    refreshUi()
                    Toast.makeText(this, "已解锁 15 分钟，关屏或到时间自动重新锁定", Toast.LENGTH_LONG).show()
                    Kiosk.goSystemHome(this)
                }
            }
            actions += "打开系统设置" to {
                if (!Prefs.isParentUnlocked()) Kiosk.parentUnlock(this)
                startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
            }
        } else {
            actions += "打开计时权限" to { explainPerms() }
            actions += "打开系统设置" to {
                startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
            }
        }
        actions += "赠送 40 分" to {
            Prefs.setBalance(Prefs.balance() + Prefs.POINT_COST)
            web.evaluateJavascript(
                "window.PlayWallet&&PlayWallet.add(${Prefs.POINT_COST})",
                null
            )
            updateBar()
        }
        actions += "改练习网址" to { editUrl() }
        actions += "更换家长密码" to { askPin("新的家长密码", set = true) {} }
        actions += "结束当前自由时间" to {
            Prefs.endPlay()
            KeepAliveService.start(this)
            refreshUi()
        }
        actions += "诊断信息" to {
            AlertDialog.Builder(this)
                .setTitle("诊断")
                .setMessage(Watch.dump(this))
                .setPositiveButton("关闭", null)
                .show()
        }
        if (owner) {
            actions += "取消设备所有者（彻底解除锁定）" to {
                AlertDialog.Builder(this)
                    .setTitle("取消设备所有者？")
                    .setMessage("取消后将永久解除锁定，恢复普通应用模式；要再锁定需要用电脑重新设置。")
                    .setPositiveButton("确定取消") { _, _ ->
                        Kiosk.clearOwner(this)
                        Toast.makeText(this, "已取消设备所有者", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("再想想", null)
                    .show()
            }
        }
        AlertDialog.Builder(this)
            .setTitle("家长")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun editUrl() {
        val box = EditText(this).apply {
            setText(Prefs.studyUrl())
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        AlertDialog.Builder(this)
            .setTitle("练习网址")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val u = box.text.toString().trim()
                if (u.startsWith("http")) {
                    Prefs.setStudyUrl(u)
                    web.loadUrl(u)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    inner class JsBridge {
        @JavascriptInterface
        fun onWallet(json: String) {
            try {
                val n = JSONObject(json).optDouble("balance", Prefs.balance())
                runOnUiThread {
                    Prefs.setBalance(n)
                    updateBar()
                }
            } catch (_: Exception) {
            }
        }

        @JavascriptInterface
        fun playStarts(): String = Prefs.playStartsJson()

        @JavascriptInterface
        fun logPlay(at: String?) {
            Prefs.logPlayStart(at?.toLongOrNull() ?: System.currentTimeMillis())
        }

        @JavascriptInterface
        fun hasParentPin(): Boolean = Prefs.hasPin()

        @JavascriptInterface
        fun checkParentPin(pin: String?): String {
            if (!Prefs.hasPin()) return "no_pin"
            val wait = Prefs.pinLockedRemainingMs()
            if (wait > 0L) return "locked:" + ((wait / 60000) + 1)
            val ok = Prefs.checkPin((pin ?: "").trim())
            Prefs.notePinResult(ok)
            return if (ok) "ok" else "wrong"
        }

        @JavascriptInterface
        fun startPlay() {
            runOnUiThread {
                if (!Perms.readyForPlay(this@LauncherActivity) && !Kiosk.isOwner(this@LauncherActivity)) {
                    web.evaluateJavascript(
                        "window.PlayWallet&&PlayWallet.add(${Prefs.POINT_COST})",
                        null
                    )
                    Toast.makeText(this@LauncherActivity, "先打开通知权限", Toast.LENGTH_LONG).show()
                    explainPerms()
                    return@runOnUiThread
                }
                if (!Prefs.isPlayActive()) Prefs.startPlay()
                KeepAliveService.start(this@LauncherActivity)
                refreshUi()
                Toast.makeText(
                    this@LauncherActivity,
                    "可以玩 10 分钟了，到点会自动回到练习",
                    Toast.LENGTH_SHORT
                ).show()
                uiTick.postDelayed({ Kiosk.goSystemHome(this@LauncherActivity) }, 250L)
            }
        }
    }

    private class AppAdapter(
        val onClick: (ResolveInfo) -> Unit
    ) : RecyclerView.Adapter<AppAdapter.H>() {
        private var items: List<ResolveInfo> = emptyList()

        fun submit(list: List<ResolveInfo>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): H {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_app, parent, false)
            return H(v)
        }

        override fun onBindViewHolder(holder: H, position: Int) {
            val info = items[position]
            val pm = holder.itemView.context.packageManager
            holder.icon.setImageDrawable(info.loadIcon(pm))
            holder.label.text = info.loadLabel(pm)
            holder.itemView.setOnClickListener { onClick(info) }
        }

        override fun getItemCount() = items.size

        class H(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.icon)
            val label: TextView = v.findViewById(R.id.label)
        }
    }

    companion object {
        fun trim(n: Double): String {
            val s = ((n * 4).roundToInt() / 4.0).toString()
            return s.replace(Regex("\\.0$"), "")
        }

        fun fmt(ms: Long): String {
            val sec = (ms / 1000).coerceAtLeast(0)
            return "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
        }
    }
}