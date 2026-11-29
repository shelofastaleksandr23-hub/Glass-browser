package com.glassbrowser

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.content.Context
import android.graphics.Color
import android.print.PrintManager
import android.provider.Settings
import android.speech.RecognizerIntent
import android.view.MotionEvent
import android.webkit.WebResourceResponse
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.io.ByteArrayInputStream
import java.util.concurrent.Executors
import kotlin.math.abs
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlin.math.min

class Tab(val incognito: Boolean) {
    var web: WebView? = null
    var title: String = ""
    var url: String = ""
    var isHome: Boolean = true
    var loading: Boolean = false
    var desktop: Boolean = false
    var pinned: Boolean = false
}

class MainActivity : AppCompatActivity() {

    private lateinit var store: Store
    private lateinit var glass: GlassSnowView
    private lateinit var mainColumn: View
    private lateinit var urlInput: EditText
    private lateinit var btnReload: TextView
    private lateinit var tabsCount: TextView
    private lateinit var progress: ProgressBar
    private lateinit var webHolder: FrameLayout
    private lateinit var startPage: View
    private lateinit var startSearch: EditText
    private lateinit var fullscreen: FrameLayout

    private val tabs = mutableListOf<Tab>()
    private var current: Tab? = null

    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingDownload: Array<String?>? = null
    private var mobileUa: String? = null

    private lateinit var refresh: SwipeRefreshLayout
    private lateinit var snowOverlay: GlassSnowView
    private lateinit var findBar: View
    private lateinit var findInput: EditText
    private lateinit var findCount: TextView
    private lateinit var lockCover: View
    private var unlocked = false
    private var authenticating = false
    private var edgeX = -1f
    private var edgeY = 0f
    private val bgExec = Executors.newSingleThreadExecutor()

    @Volatile
    private var proxyPending = false

    private val fileChooser =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val uris: Array<Uri>? = if (res.resultCode == RESULT_OK) {
                WebChromeClient.FileChooserParams.parseResult(res.resultCode, res.data)
            } else {
                null
            }
            fileCallback?.onReceiveValue(uris)
            fileCallback = null
        }

    private val storagePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val p = pendingDownload
            pendingDownload = null
            if (granted && p != null && p[0] != null) {
                startDownload(p[0]!!, p[1], p[2], p[3])
            } else if (!granted) {
                toast("Нужно разрешение на запись файлов")
            }
        }

    private val scanQr = registerForActivityResult(ScanContract()) { res ->
        val text = res.contents
        if (!text.isNullOrBlank()) go(text)
    }

    private val voiceSearch =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val text = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (res.resultCode == RESULT_OK && !text.isNullOrBlank()) go(text)
        }

    private val pickWallpaper =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) setWallpaperFrom(uri)
        }

    // ------------------------------------------------------------------
    // Жизненный цикл
    // ------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store = Store(this)

        glass = findViewById(R.id.bgView)
        mainColumn = findViewById(R.id.mainColumn)
        urlInput = findViewById(R.id.urlInput)
        btnReload = findViewById(R.id.btnReload)
        tabsCount = findViewById(R.id.tabsCount)
        progress = findViewById(R.id.progress)
        webHolder = findViewById(R.id.webHolder)
        startPage = findViewById(R.id.startPage)
        startSearch = findViewById(R.id.startSearch)
        fullscreen = findViewById(R.id.fullscreen)

        refresh = findViewById(R.id.refresh)
        snowOverlay = findViewById(R.id.snowOverlay)
        findBar = findViewById(R.id.findBar)
        findInput = findViewById(R.id.findInput)
        findCount = findViewById(R.id.findCount)
        lockCover = findViewById(R.id.lockCover)
        snowOverlay.overlayMode = true
        applyVisualSettings()
        loadWallpaper()
        AdBlock.resetCounter(store.blockedCount)
        setupFindBar()
        setupRefresh()
        setupStartPage()
        setupButtons()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    customView != null -> hideCustomView()
                    urlInput.hasFocus() || startSearch.hasFocus() -> hideKeyboard()
                    goBack() -> Unit
                    tabs.size > 1 -> current?.let { closeTab(it) }
                    else -> finish()
                }
            }
        })

        startupExtras()
        restoreTabs()
        val link = intent?.data
        if (link != null) {
            openTab(false, link.toString())
        } else if (tabs.isEmpty()) {
            openTab(false)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val link = intent.data
        if (link != null) openTab(false, link.toString())
    }

    override fun onPause() {
        super.onPause()
        current?.web?.onPause()
        CookieManager.getInstance().flush()
        store.blockedCount = AdBlock.blocked
        saveTabs()
    }

    override fun onResume() {
        super.onResume()
        val t = current
        if (t != null && !t.isHome) t.web?.onResume()
    }

    override fun onDestroy() {
        for (t in tabs) {
            t.web?.let {
                (it.parent as? ViewGroup)?.removeView(it)
                it.destroy()
            }
            t.web = null
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Интерфейс
    // ------------------------------------------------------------------

    private fun setupButtons() {
        urlInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                go(urlInput.text.toString())
                true
            } else {
                false
            }
        }

        btnReload.setOnClickListener {
            val t = current ?: return@setOnClickListener
            if (t.isHome) return@setOnClickListener
            if (t.loading) {
                t.web?.stopLoading()
                t.loading = false
                refreshUi()
            } else {
                t.web?.reload()
            }
        }

        findViewById<View>(R.id.btnBack).setOnClickListener { goBack() }

        findViewById<View>(R.id.btnForward).setOnClickListener {
            val t = current ?: return@setOnClickListener
            val w = t.web
            if (!t.isHome && w != null && w.canGoForward()) w.goForward()
        }

        findViewById<View>(R.id.btnHome).setOnClickListener {
            val t = current ?: return@setOnClickListener
            t.isHome = true
            show(t)
        }

        findViewById<View>(R.id.btnTabs).setOnClickListener { showTabs() }
        findViewById<View>(R.id.btnMenu).setOnClickListener { showMenu() }
    }

    private fun setupStartPage() {
        startSearch.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                go(startSearch.text.toString())
                startSearch.setText("")
                true
            } else {
                false
            }
        }

        val grid = findViewById<GridLayout>(R.id.quickGrid)
        grid.removeAllViews()
        val links = listOf(
            "Google" to "https://www.google.com",
            "YouTube" to "https://www.youtube.com",
            "Wikipedia" to "https://ru.wikipedia.org",
            "GitHub" to "https://github.com",
            "Яндекс" to "https://yandex.ru",
            "DuckDuckGo" to "https://duckduckgo.com"
        )
        for ((name, url) in links + store.customLinks().map { it.title to it.url }) {
            val chip = TextView(this)
            chip.text = name
            chip.gravity = Gravity.CENTER
            chip.textSize = 14f
            chip.setTextColor(ContextCompat.getColor(this, R.color.text_main))
            chip.background = ContextCompat.getDrawable(this, R.drawable.glass_chip)
            val lp = GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED, 1f),
                GridLayout.spec(GridLayout.UNDEFINED, 1f)
            )
            lp.width = 0
            lp.height = dp(72)
            lp.setMargins(dp(5), dp(5), dp(5), dp(5))
            chip.layoutParams = lp
            chip.setOnClickListener { go(url) }
            chip.setOnLongClickListener {
                if (store.customLinks().any { it.url == url }) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Убрать «$name» со стартовой?")
                        .setPositiveButton("Убрать") { _, _ ->
                            store.removeCustomLink(url)
                            setupStartPage()
                        }
                        .setNegativeButton("Отмена", null)
                        .show()
                    true
                } else {
                    false
                }
            }
            grid.addView(chip)
        }
    }

    private fun refreshUi() {
        val t = current ?: return
        tabsCount.text = tabs.size.toString()
        if (!urlInput.hasFocus()) urlInput.setText(if (t.isHome) "" else t.url)
        val busy = t.loading && !t.isHome
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        btnReload.text = if (busy) "✕" else "⟳"
    }

    // ------------------------------------------------------------------
    // Вкладки
    // ------------------------------------------------------------------

    private fun openTab(incognito: Boolean, url: String? = null, popup: Boolean = false): Tab {
        val t = Tab(incognito)
        if (popup) {
            t.isHome = false
            t.web = createWebView(t)
        } else if (!url.isNullOrBlank()) {
            t.isHome = false
            t.url = url
            t.title = url
        }
        tabs.add(t)
        show(t)
        return t
    }

    private fun show(tab: Tab) {
        urlInput.clearFocus()
        if (current !== tab) current?.web?.onPause()
        current = tab

        if (!tab.isHome && tab.web == null && !proxyPending) {
            val w = createWebView(tab)
            tab.web = w
            w.loadUrl(tab.url)
        }

        webHolder.removeAllViews()
        val w = tab.web
        if (!tab.isHome && w != null) {
            webHolder.addView(w)
            w.onResume()
            webHolder.visibility = View.VISIBLE
            startPage.visibility = View.GONE
            glass.animating = false
            updateOverlay(true)
        } else {
            webHolder.visibility = View.GONE
            startPage.visibility = View.VISIBLE
            glass.animating = true
            updateOverlay(false)
        }
        refreshUi()
    }

    private fun closeTab(tab: Tab) {
        val idx = tabs.indexOf(tab)
        tabs.remove(tab)
        tab.web?.let {
            it.stopLoading()
            if (tab.incognito) {
                it.clearHistory()
                it.clearCache(true)
            }
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        tab.web = null

        if (tabs.isEmpty()) {
            current = null
            openTab(false)
            return
        }
        if (current === tab) {
            current = null
            show(tabs[min(idx, tabs.size - 1)])
        } else {
            refreshUi()
        }
    }

    private fun showTabs() {
        val list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        list.setPadding(dp(16), dp(8), dp(16), 0)
        val scroll = ScrollView(this)
        scroll.addView(list)

        var dialog: androidx.appcompat.app.AlertDialog? = null

        fun rebuild() {
            list.removeAllViews()
            for (t in tabs.sortedByDescending { it.pinned }) {
                val row = LinearLayout(this)
                row.orientation = LinearLayout.HORIZONTAL
                row.gravity = Gravity.CENTER_VERTICAL
                row.background = ContextCompat.getDrawable(
                    this,
                    if (t === current) R.drawable.glass_chip_active else R.drawable.glass_chip
                )
                row.setPadding(dp(14), dp(10), dp(6), dp(10))
                val rowLp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                rowLp.bottomMargin = dp(8)
                row.layoutParams = rowLp
                row.setOnLongClickListener {
                    t.pinned = !t.pinned
                    rebuild()
                    true
                }
                row.setOnClickListener {
                    show(t)
                    dialog?.dismiss()
                }

                val name = when {
                    t.title.isNotBlank() -> t.title
                    t.isHome -> "Новая вкладка"
                    else -> t.url
                }
                val label = TextView(this)
                label.text = (if (t.pinned) "📌 " else "") + (if (t.incognito) "🕶 " else "") + name
                label.setTextColor(ContextCompat.getColor(this, R.color.text_main))
                label.textSize = 15f
                label.maxLines = 1
                label.ellipsize = android.text.TextUtils.TruncateAt.END
                label.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

                val close = TextView(this)
                close.text = "✕"
                close.textSize = 18f
                close.setTextColor(ContextCompat.getColor(this, R.color.text_dim))
                close.setPadding(dp(14), dp(6), dp(14), dp(6))
                close.setOnClickListener {
                    closeTab(t)
                    rebuild()
                }

                row.addView(label)
                row.addView(close)
                list.addView(row)
            }
        }
        rebuild()

        dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Вкладки (удержание — закрепить)")
            .setView(scroll)
            .setPositiveButton("+ Вкладка") { _, _ -> openTab(false) }
            .setNeutralButton("+ Инкогнито") { _, _ -> openTab(true) }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    // ------------------------------------------------------------------
    // Навигация
    // ------------------------------------------------------------------

    private fun go(input: String) {
        val text = input.trim()
        if (text.isEmpty()) return
        val tab = current ?: return
        hideKeyboard()

        val url = resolveInput(text)
        tab.isHome = false
        tab.url = url
        if (tab.web == null) tab.web = createWebView(tab)
        show(tab)
        tab.web?.loadUrl(url)
    }

    private fun resolveInput(t: String): String {
        if (t.startsWith("http://") || t.startsWith("https://") ||
            t.startsWith("file://") || t.startsWith("about:")
        ) return t
        if (LOCAL_RE.matches(t)) return "http://$t"
        if (!t.contains(' ') && t.contains('.')) return "https://$t"
        return Store.ENGINES[store.engine].second + Uri.encode(t)
    }

    private fun goBack(): Boolean {
        val t = current ?: return false
        val w = t.web
        return when {
            t.isHome && w != null && w.url != null -> {
                t.isHome = false
                show(t)
                true
            }
            !t.isHome && w != null && w.canGoBack() -> {
                w.goBack()
                true
            }
            else -> false
        }
    }

    // ------------------------------------------------------------------
    // WebView
    // ------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(tab: Tab): WebView {
        val wv = WebView(this)
        wv.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )

        val s = wv.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.loadWithOverviewMode = true
        s.useWideViewPort = true
        s.setSupportZoom(true)
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.setSupportMultipleWindows(true)
        s.mediaPlaybackRequiresUserGesture = true
        s.cacheMode = if (tab.incognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
        if (mobileUa == null) {
            mobileUa = s.userAgentString.replace("; wv", "").replace(" Version/4.0", "")
        }
        s.userAgentString = if (tab.desktop) DESKTOP_UA else mobileUa
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, !tab.incognito)
        applyDarkMode(s)

        wv.setFindListener { active, total, done ->
            if (done && tab === current) {
                findCount.text = if (total == 0) "0" else "${active + 1}/$total"
            }
        }

        wv.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            startDownload(url, userAgent, contentDisposition, mimeType)
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (store.adblock && AdBlock.shouldBlock(request.url.host)) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                return when (u.scheme) {
                    "http", "https", "about", "file", "data", "blob", "javascript" -> false
                    "intent" -> {
                        openIntentUrl(u.toString())
                        true
                    }
                    else -> {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, u))
                        } catch (_: Exception) {
                            toast("Нет приложения для этой ссылки")
                        }
                        true
                    }
                }
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                tab.loading = true
                if (tab === current) {
                    progress.progress = 0
                    progress.visibility = View.VISIBLE
                    btnReload.text = "✕"
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                tab.loading = false
                val title = view.title.orEmpty()
                if (title.isNotBlank()) tab.title = title
                if (tab === current) {
                    progress.visibility = View.GONE
                    btnReload.text = "⟳"
                }
                val u = url ?: return
                if (!tab.incognito && title != ERROR_TITLE &&
                    (u.startsWith("http://") || u.startsWith("https://"))
                ) {
                    store.addHistory(Entry(title.ifBlank { u }, u, System.currentTimeMillis()))
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                if (url != null) tab.url = url
                if (tab === current && !urlInput.hasFocus()) urlInput.setText(tab.url)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                if (request.isForMainFrame) {
                    val failing = request.url.toString()
                    val reason = error.description?.toString().orEmpty()
                    view.loadDataWithBaseURL(
                        failing, errorHtml(reason, failing), "text/html", "utf-8", failing
                    )
                }
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                view.loadDataWithBaseURL(
                    error.url,
                    errorHtml("Проблема с сертификатом безопасности сайта", error.url.orEmpty()),
                    "text/html", "utf-8", error.url
                )
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                tab.web = null
                tab.loading = false
                if (tab === current) show(tab)
                return true
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (tab === current) {
                    progress.progress = newProgress
                    progress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                }
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                if (!title.isNullOrBlank()) tab.title = title
            }

            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message
            ): Boolean {
                if (!isUserGesture && store.popupBlock) return false
                val newTab = openTab(tab.incognito, null, popup = true)
                val transport = resultMsg.obj as WebView.WebViewTransport
                transport.webView = newTab.web
                resultMsg.sendToTarget()
                return true
            }

            override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
                if (customView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                customView = view
                customCallback = callback
                fullscreen.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                fullscreen.visibility = View.VISIBLE
                mainColumn.visibility = View.GONE
                applyFullscreen(true)
            }

            override fun onHideCustomView() {
                hideCustomView()
            }

            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: WebChromeClient.FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = filePathCallback
                return try {
                    fileChooser.launch(fileChooserParams.createIntent())
                    true
                } catch (_: Exception) {
                    fileCallback = null
                    false
                }
            }
        }

        return wv
    }

    private fun hideCustomView() {
        val v = customView ?: return
        fullscreen.removeView(v)
        fullscreen.visibility = View.GONE
        mainColumn.visibility = View.VISIBLE
        customCallback?.onCustomViewHidden()
        customView = null
        customCallback = null
        applyFullscreen(false)
    }

    private fun applyFullscreen(on: Boolean) {
        val c = WindowCompat.getInsetsController(window, window.decorView)
        if (on) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun openIntentUrl(uri: String) {
        try {
            val i = Intent.parseUri(uri, Intent.URI_INTENT_SCHEME)
            i.addCategory(Intent.CATEGORY_BROWSABLE)
            i.component = null
            i.selector = null
            startActivity(i)
        } catch (_: Exception) {
            toast("Нет приложения для этой ссылки")
        }
    }

    // ------------------------------------------------------------------
    // Загрузки
    // ------------------------------------------------------------------

    private fun startDownload(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?) {
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            toast("Такие загрузки пока не поддерживаются")
            return
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownload = arrayOf(url, userAgent, contentDisposition, mimeType)
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        try {
            val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val req = DownloadManager.Request(Uri.parse(url))
            if (!mimeType.isNullOrBlank()) req.setMimeType(mimeType)
            CookieManager.getInstance().getCookie(url)?.let { req.addRequestHeader("Cookie", it) }
            if (!userAgent.isNullOrBlank()) req.addRequestHeader("User-Agent", userAgent)
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            toast("Загрузка: $name")
        } catch (_: Exception) {
            toast("Не удалось начать загрузку")
        }
    }

    // ------------------------------------------------------------------
    // Меню, закладки, история
    // ------------------------------------------------------------------

    private fun showBookmarks() {
        showEntries("Закладки (удержание — удалить)", store.bookmarks(), { store.removeBookmark(it.url) }, null)
    }

    private fun showHistory() {
        showEntries("История (удержание — удалить)", store.history(), { store.removeHistory(it.url) }) {
            store.clearHistory()
            toast("История очищена")
        }
    }

    private fun showEntries(
        title: String,
        items: List<Entry>,
        onDelete: (Entry) -> Unit,
        onClear: (() -> Unit)?
    ) {
        if (items.isEmpty()) {
            toast("Пока пусто")
            return
        }
        val labels = items.map { it.title.ifBlank { it.url } + "\n" + it.url }.toTypedArray()
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setItems(labels) { _, i -> go(items[i].url) }
            .setNegativeButton("Закрыть", null)
        if (onClear != null) builder.setNeutralButton("Очистить") { _, _ -> onClear() }
        val d = builder.create()
        d.setOnShowListener {
            d.listView.setOnItemLongClickListener { _, _, pos, _ ->
                onDelete(items[pos])
                d.dismiss()
                toast("Удалено")
                true
            }
        }
        d.show()
    }

    private fun pickEngine() {
        val names = Store.ENGINES.map { it.first }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Поисковик")
            .setSingleChoiceItems(names, store.engine) { d, i ->
                store.engine = i
                d.dismiss()
            }
            .show()
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Очистить данные?")
            .setMessage("История, кеш и куки будут удалены.")
            .setPositiveButton("Очистить") { _, _ ->
                store.clearHistory()
                for (t in tabs) t.web?.clearCache(true)
                WebStorage.getInstance().deleteAllData()
                CookieManager.getInstance().removeAllCookies(null)
                toast("Готово")
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun toggleDesktop(tab: Tab) {
        tab.desktop = !tab.desktop
        val w = tab.web ?: return
        w.settings.userAgentString = if (tab.desktop) DESKTOP_UA else mobileUa
        w.reload()
    }

    private fun shareUrl(url: String) {
        val i = Intent(Intent.ACTION_SEND)
        i.type = "text/plain"
        i.putExtra(Intent.EXTRA_TEXT, url)
        startActivity(Intent.createChooser(i, "Поделиться"))
    }

    // ------------------------------------------------------------------
    // Обои
    // ------------------------------------------------------------------

    private fun loadWallpaper() {
        val f = File(filesDir, WALLPAPER_FILE)
        if (f.exists()) glass.wallpaper = BitmapFactory.decodeFile(f.path)
    }

    private fun setWallpaperFrom(uri: Uri) {
        try {
            val bounds = BitmapFactory.Options()
            bounds.inJustDecodeBounds = true
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }

            var sample = 1
            while (bounds.outWidth / sample > MAX_WALLPAPER_SIDE || bounds.outHeight / sample > MAX_WALLPAPER_SIDE) {
                sample *= 2
            }
            val opts = BitmapFactory.Options()
            opts.inSampleSize = sample
            val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: throw IllegalStateException("decode failed")

            File(filesDir, WALLPAPER_FILE).outputStream().use {
                bmp.compress(Bitmap.CompressFormat.JPEG, 90, it)
            }
            glass.wallpaper = bmp
            store.bgMode = 2
            applyVisualSettings()
            toast("Обои установлены")
        } catch (_: Exception) {
            toast("Не удалось загрузить картинку")
        }
    }

    // ------------------------------------------------------------------
    // Сохранение вкладок
    // ------------------------------------------------------------------

    private fun saveTabs() {
        val normal = tabs.filter { !it.incognito }
        val urls = normal.map { if (it.isHome) "" else it.url }
        val idx = normal.indexOf(current).coerceAtLeast(0)
        store.saveTabs(urls, idx)
        store.savePinned(normal.map { it.pinned })
    }

    private fun restoreTabs() {
        val saved = store.savedTabs()
        if (saved.isEmpty()) return
        val pins = store.savedPinned()
        for ((i, u) in saved.withIndex()) {
            val t = Tab(false)
            t.pinned = pins.getOrNull(i) ?: false
            if (u.isNotBlank()) {
                t.isHome = false
                t.url = u
                t.title = u
            }
            tabs.add(t)
        }
        show(tabs[store.savedTabIndex().coerceIn(0, tabs.size - 1)])
    }

    // ------------------------------------------------------------------
    // ------------------------------------------------------------------
    // Оформление, снег, тёмные сайты, обновление свайпом
    // ------------------------------------------------------------------

    private fun applyVisualSettings() {
        glass.bgMode = store.bgMode
        glass.snowEnabled = store.snow
        glass.snowLevel = store.snowLevel
        snowOverlay.snowEnabled = store.snow
        snowOverlay.snowLevel = store.snowLevel
        updateOverlay(current?.let { !it.isHome } ?: false)
    }

    private fun updateOverlay(onPage: Boolean) {
        val on = onPage && store.snow && store.snowOverPages
        snowOverlay.visibility = if (on) View.VISIBLE else View.GONE
        snowOverlay.animating = on
        refresh.isEnabled = onPage
    }

    private fun applyDarkMode(s: WebSettings) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, store.darkWeb)
        }
    }

    private fun setupRefresh() {
        refresh.setColorSchemeColors(Color.parseColor("#B26BFF"))
        refresh.setProgressBackgroundColorSchemeColor(Color.BLACK)
        refresh.setOnChildScrollUpCallback { _, _ -> (current?.web?.scrollY ?: 0) > 0 }
        refresh.setOnRefreshListener {
            val t = current
            if (t == null || t.isHome) {
                refresh.isRefreshing = false
            } else {
                t.web?.reload()
                refresh.postDelayed({ refresh.isRefreshing = false }, 800)
            }
        }
    }

    // ------------------------------------------------------------------
    // Поиск по странице
    // ------------------------------------------------------------------

    private fun setupFindBar() {
        findInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                val q = e?.toString().orEmpty()
                val w = current?.web ?: return
                if (q.isEmpty()) {
                    w.clearMatches()
                    findCount.text = ""
                } else {
                    w.findAllAsync(q)
                }
            }
        })
        findInput.setOnEditorActionListener { _, _, _ ->
            current?.web?.findNext(true)
            true
        }
        findViewById<View>(R.id.findNext).setOnClickListener { current?.web?.findNext(true) }
        findViewById<View>(R.id.findPrev).setOnClickListener { current?.web?.findNext(false) }
        findViewById<View>(R.id.findClose).setOnClickListener { closeFind() }
    }

    private fun showFind() {
        val t = current
        if (t == null || t.isHome) {
            toast("Сначала открой страницу")
            return
        }
        findBar.visibility = View.VISIBLE
        findInput.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(findInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun closeFind() {
        findBar.visibility = View.GONE
        current?.web?.clearMatches()
        findInput.setText("")
        findCount.text = ""
        hideKeyboard()
    }

    // ------------------------------------------------------------------
    // Жесты от края экрана: назад и вперёд
    // ------------------------------------------------------------------

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val t = current
        if (t != null && !t.isHome && customView == null) {
            val edge = dp(24)
            val width = resources.displayMetrics.widthPixels
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    edgeX = if (ev.rawX < edge || ev.rawX > width - edge) ev.rawX else -1f
                    edgeY = ev.rawY
                }
                MotionEvent.ACTION_UP -> {
                    if (edgeX >= 0f) {
                        val dx = ev.rawX - edgeX
                        val dy = ev.rawY - edgeY
                        if (abs(dx) > dp(90) && abs(dx) > abs(dy) * 1.5f) {
                            if (edgeX < edge && dx > 0) {
                                goBack()
                            } else if (edgeX > width - edge && dx < 0) {
                                t.web?.let { if (it.canGoForward()) it.goForward() }
                            }
                        }
                    }
                    edgeX = -1f
                }
                MotionEvent.ACTION_CANCEL -> edgeX = -1f
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    // ------------------------------------------------------------------
    // Блокировка отпечатком и запуск прокси
    // ------------------------------------------------------------------

    private fun startupExtras() {
        findViewById<View>(R.id.lockRetry).setOnClickListener { if (!authenticating) lockApp() }
        if (store.biometricLock) lockApp() else unlocked = true
        if (store.proxyEnabled && store.activeServer.isNotEmpty()) {
            proxyPending = true
            startProxy(store.activeServer) {
                proxyPending = false
                current?.let { show(it) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (store.biometricLock && !unlocked && !authenticating) lockApp()
    }

    override fun onStop() {
        super.onStop()
        if (store.biometricLock) {
            unlocked = false
            lockCover.visibility = View.VISIBLE
        }
    }

    private fun lockApp() {
        lockCover.visibility = View.VISIBLE
        val can = BiometricManager.from(this)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
        if (can != BiometricManager.BIOMETRIC_SUCCESS) {
            unlocked = true
            lockCover.visibility = View.GONE
            toast("Блокировка не работает: на устройстве не настроен отпечаток или лицо")
            return
        }
        authenticating = true
        val prompt = BiometricPrompt(
            this, ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    authenticating = false
                    unlocked = true
                    lockCover.visibility = View.GONE
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    authenticating = false
                }
            }
        )
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("Glass Browser")
                .setSubtitle("Подтверди, что это ты")
                .setNegativeButtonText("Отмена")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                .build()
        )
    }

    // ------------------------------------------------------------------
    // Режим чтения, PDF, голос, QR
    // ------------------------------------------------------------------

    private fun readerMode() {
        val w = current?.web ?: return
        val js = """(function(){
var a=document.querySelector('article')||document.querySelector('main')||document.body;
var t=document.title,h='';
[].slice.call(a.querySelectorAll('h1,h2,h3,p,li,blockquote,img')).forEach(function(e){
 if(e.tagName==='IMG'){ if(e.src&&e.naturalWidth>150) h+='<img src="'+e.src+'">'; }
 else{ var x=e.innerText.trim(); if(x.length>0) h+='<'+e.tagName+'>'+x.replace(/</g,'&lt;')+'</'+e.tagName+'>'; }
});
document.open();
document.write('<html><head><meta name="viewport" content="width=device-width,initial-scale=1"><style>body{background:#000;color:#e6e6e6;font:19px/1.7 serif;max-width:680px;margin:0 auto;padding:20px}h1,h2,h3{color:#fff;font-family:sans-serif}img{max-width:100%;border-radius:12px}</style></head><body><h1>'+t.replace(/</g,'&lt;')+'</h1>'+h+'</body></html>');
document.close();
})();"""
        w.evaluateJavascript(js, null)
    }

    private fun savePdf() {
        val w = current?.web ?: return
        val pm = getSystemService(Context.PRINT_SERVICE) as PrintManager
        val name = current?.title?.ifBlank { "page" } ?: "page"
        pm.print(name, w.createPrintDocumentAdapter(name), null)
    }

    private fun startVoice() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Говорите")
        try {
            voiceSearch.launch(i)
        } catch (_: Exception) {
            toast("Голосовой ввод недоступен на этом устройстве")
        }
    }

    private fun startQr() {
        scanQr.launch(
            ScanOptions().setPrompt("Наведи на QR-код").setBeepEnabled(false).setOrientationLocked(false)
        )
    }

    // ------------------------------------------------------------------
    // Встроенный прокси (ядро Xray)
    // ------------------------------------------------------------------

    private fun startProxy(link: String, done: (String?) -> Unit) {
        bgExec.execute {
            val err = ProxyEngine.start(applicationContext, link)
            if (err != null) {
                runOnUiThread {
                    store.proxyEnabled = false
                    toast("Прокси: $err")
                    done(err)
                }
                return@execute
            }
            runOnUiThread {
                if (!ProxyEngine.webViewProxySupported()) {
                    bgExec.execute { ProxyEngine.stop() }
                    store.proxyEnabled = false
                    toast("Этот WebView не поддерживает прокси. Обнови Android System WebView.")
                    done("unsupported")
                } else {
                    ProxyEngine.applyToWebView(true) {
                        runOnUiThread {
                            store.proxyEnabled = true
                            done(null)
                        }
                    }
                }
            }
        }
    }

    private fun stopProxy(done: () -> Unit) {
        store.proxyEnabled = false
        ProxyEngine.applyToWebView(false) {
            bgExec.execute {
                ProxyEngine.stop()
                runOnUiThread { done() }
            }
        }
    }

    private fun toggleProxy() {
        if (store.proxyEnabled || ProxyEngine.running) {
            stopProxy {
                toast("Прокси выключен")
                current?.web?.reload()
                showProxy()
            }
            return
        }
        val servers = store.servers()
        if (servers.isEmpty()) {
            toast("Сначала добавь сервер или подписку")
            return
        }
        var link = store.activeServer
        if (servers.none { it.url == link }) link = servers[0].url
        store.activeServer = link
        toast("Подключаюсь…")
        startProxy(link) { err ->
            if (err == null) {
                toast("Прокси включён")
                current?.web?.reload()
            }
            showProxy()
        }
    }

    private fun selectServer(e: Entry) {
        store.activeServer = e.url
        if (store.proxyEnabled || ProxyEngine.running) {
            toast("Переключаюсь на ${e.title}…")
            startProxy(e.url) { err ->
                if (err == null) current?.web?.reload()
                showProxy()
            }
        } else {
            showProxy()
        }
    }

    private fun showProxy() {
        val servers = store.servers()
        val on = store.proxyEnabled && ProxyEngine.running
        val labels = mutableListOf<String>()
        labels.add(if (on) "⏻ Прокси включён — выключить" else "⏻ Прокси выключен — включить")
        labels.add("＋ Добавить сервер или подписку…")
        labels.add("📋 Вставить из буфера обмена")
        labels.add("↻ Обновить подписки")
        labels.add("⚡ Проверить задержку серверов")
        for (e in servers) labels.add((if (e.url == store.activeServer) "✓ " else "    ") + e.title)

        val d = MaterialAlertDialogBuilder(this)
            .setTitle("VPN / Прокси (только браузер)")
            .setItems(labels.toTypedArray()) { _, i ->
                when (i) {
                    0 -> toggleProxy()
                    1 -> showAddServer(null)
                    2 -> {
                        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                        if (text.isBlank()) toast("Буфер обмена пуст") else importText(text)
                    }
                    3 -> refreshSubscriptions()
                    4 -> pingAll()
                    else -> selectServer(servers[i - 5])
                }
            }
            .setNegativeButton("Закрыть", null)
            .create()
        d.setOnShowListener {
            d.listView.setOnItemLongClickListener { _, _, pos, _ ->
                if (pos >= 5) {
                    val e = servers[pos - 5]
                    val rest = servers.filter { it.url != e.url }
                    store.saveServers(rest)
                    if (store.activeServer == e.url) store.activeServer = rest.firstOrNull()?.url ?: ""
                    d.dismiss()
                    toast("Сервер удалён")
                    showProxy()
                    true
                } else {
                    false
                }
            }
        }
        d.show()
        if (servers.isNotEmpty()) toast("Удержание на сервере — удалить")
    }

    private fun showAddServer(prefill: String?) {
        val input = EditText(this)
        input.hint = "vless://…  vmess://…  trojan://…  ss://…  или https://… (подписка)"
        input.setTextColor(ContextCompat.getColor(this, R.color.text_main))
        input.setHintTextColor(ContextCompat.getColor(this, R.color.text_dim))
        input.minLines = 3
        input.gravity = Gravity.TOP
        if (prefill != null) input.setText(prefill)
        val box = FrameLayout(this)
        box.setPadding(dp(20), dp(8), dp(20), 0)
        box.addView(input)
        MaterialAlertDialogBuilder(this)
            .setTitle("Добавить сервер")
            .setView(box)
            .setPositiveButton("Добавить") { _, _ -> importText(input.text.toString()) }
            .setNegativeButton("Отмена") { _, _ -> showProxy() }
            .show()
    }

    /** Принимает ссылки серверов (по одной в строке) или адрес подписки. */
    private fun importText(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        if ((text.startsWith("http://") || text.startsWith("https://")) && !text.contains('\n')) {
            val subs = store.subscriptions()
            if (subs.none { it.url == text }) {
                val host = try { Uri.parse(text).host ?: text } catch (_: Exception) { text }
                subs.add(Entry(host, text, System.currentTimeMillis()))
                store.saveSubscriptions(subs)
            }
            toast("Загружаю подписку…")
            bgExec.execute {
                var err: String? = null
                val list = try {
                    ProxyEngine.fetchSubscription(applicationContext, text)
                } catch (e: Exception) {
                    err = e.message ?: "неизвестная ошибка"
                    null
                }
                runOnUiThread {
                    if (list == null) {
                        store.saveSubscriptions(store.subscriptions().filter { it.url != text })
                        MaterialAlertDialogBuilder(this)
                            .setTitle("Не удалось загрузить подписку")
                            .setMessage(err)
                            .setPositiveButton("Ок") { _, _ -> showProxy() }
                            .show()
                    } else {
                        toast("Добавлено серверов: ${mergeServers(list)}")
                        showProxy()
                    }
                }
            }
        } else {
            val list = ProxyEngine.parseList(text)
            toast(if (list.isEmpty()) "Не нашёл ссылок серверов" else "Добавлено серверов: ${mergeServers(list)}")
            showProxy()
        }
    }

    /** Добавляет новые серверы и возвращает, сколько реально добавлено. */
    private fun mergeServers(incoming: List<Entry>): Int {
        val all = store.servers()
        var added = 0
        for (e in incoming) {
            if (all.none { it.url == e.url }) {
                all.add(e)
                added++
            }
        }
        store.saveServers(all)
        if (store.activeServer.isEmpty() && all.isNotEmpty()) store.activeServer = all[0].url
        return added
    }

    private fun refreshSubscriptions() {
        val subs = store.subscriptions()
        if (subs.isEmpty()) {
            toast("Подписок нет. Добавь адрес подписки")
            return
        }
        toast("Обновляю подписки…")
        bgExec.execute {
            var added = 0
            var failed = 0
            var lastErr = ""
            val fetched = mutableListOf<Entry>()
            for (sub in subs) {
                try {
                    fetched.addAll(ProxyEngine.fetchSubscription(applicationContext, sub.url))
                } catch (e: Exception) {
                    failed++
                    lastErr = e.message ?: ""
                }
            }
            runOnUiThread {
                added = mergeServers(fetched)
                toast("Новых серверов: $added" + if (failed > 0) ", ошибок: $failed" else "")
                if (failed > 0 && lastErr.isNotEmpty()) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Не все подписки обновились")
                        .setMessage(lastErr)
                        .setPositiveButton("Ок") { _, _ -> showProxy() }
                        .show()
                } else {
                    showProxy()
                }
            }
        }
    }

    private fun pingAll() {
        val servers = store.servers()
        if (servers.isEmpty()) {
            toast("Серверов нет")
            return
        }
        toast("Проверяю задержку…")
        bgExec.execute {
            val lines = servers.map { e ->
                val ms = ProxyEngine.ping(applicationContext, e.url)
                e.title + "  —  " + (if (ms >= 0) "$ms мс" else "нет ответа")
            }
            runOnUiThread {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Задержка")
                    .setItems(lines.toTypedArray(), null)
                    .setPositiveButton("Ок") { _, _ -> showProxy() }
                    .show()
            }
        }
    }

    // ------------------------------------------------------------------
    // Меню и настройки
    // ------------------------------------------------------------------

    private fun showMenu() {
        val tab = current ?: return
        val onPage = !tab.isHome && tab.url.startsWith("http")
        val bookmarked = onPage && store.isBookmarked(tab.url)

        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        fun add(label: String, action: () -> Unit) {
            labels.add(label)
            actions.add(action)
        }

        add("Новая вкладка") { openTab(false) }
        add("Вкладка инкогнито") { openTab(true) }
        if (onPage) {
            if (bookmarked) {
                add("Убрать из закладок") {
                    store.removeBookmark(tab.url)
                    toast("Убрано из закладок")
                }
            } else {
                add("В закладки") {
                    store.addBookmark(Entry(tab.title.ifBlank { tab.url }, tab.url, System.currentTimeMillis()))
                    toast("Добавлено в закладки")
                }
            }
            add("Найти на странице") { showFind() }
            add("Режим чтения") { readerMode() }
            add("Сохранить как PDF") { savePdf() }
            add("Поделиться ссылкой") { shareUrl(tab.url) }
            add(if (tab.desktop) "Мобильная версия" else "Версия для ПК") { toggleDesktop(tab) }
            add("Добавить на стартовую") {
                store.addCustomLink(Entry(tab.title.ifBlank { tab.url }, tab.url, System.currentTimeMillis()))
                setupStartPage()
                toast("Ссылка добавлена на стартовую")
            }
        }
        add("Закладки") { showBookmarks() }
        add("История") { showHistory() }
        add("Загрузки") { showDownloads() }
        add("Сканер QR-кодов") { startQr() }
        add("Голосовой поиск") { startVoice() }
        add(if (store.proxyEnabled && ProxyEngine.running) "VPN / Прокси: включён" else "VPN / Прокси") { showProxy() }
        add("Настройки") { showSettings() }

        MaterialAlertDialogBuilder(this)
            .setItems(labels.toTypedArray()) { _, i -> actions[i]() }
            .show()
    }

    private fun showSettings() {
        val snowNames = listOf("мало", "средне", "много")
        val bgNames = listOf("стекло и снег на чёрном", "чисто чёрный", "своя картинка")
        fun onOff(b: Boolean) = if (b) "вкл" else "выкл"

        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        fun add(label: String, action: () -> Unit) {
            labels.add(label)
            actions.add(action)
        }

        add("Блокировщик рекламы: ${onOff(store.adblock)} (заблокировано: ${AdBlock.blocked})") {
            store.adblock = !store.adblock
            showSettings()
        }
        add("Блокировать всплывающие окна: ${onOff(store.popupBlock)}") {
            store.popupBlock = !store.popupBlock
            showSettings()
        }
        add("Тёмная тема сайтов: ${onOff(store.darkWeb)}") {
            store.darkWeb = !store.darkWeb
            for (t in tabs) {
                t.web?.let {
                    applyDarkMode(it.settings)
                    it.reload()
                }
            }
            showSettings()
        }
        add("Блокировка отпечатком: ${onOff(store.biometricLock)}") {
            store.biometricLock = !store.biometricLock
            if (store.biometricLock) unlocked = true
            showSettings()
        }
        add("Снег: ${onOff(store.snow)}") {
            store.snow = !store.snow
            applyVisualSettings()
            showSettings()
        }
        add("Снег поверх страниц: ${onOff(store.snowOverPages)}") {
            store.snowOverPages = !store.snowOverPages
            applyVisualSettings()
            showSettings()
        }
        add("Количество снега: ${snowNames[store.snowLevel]}") {
            store.snowLevel = (store.snowLevel + 1) % 3
            applyVisualSettings()
            showSettings()
        }
        add("Фон: ${bgNames[store.bgMode]}") { pickBackground() }
        add("Свои обои…") { pickWallpaper.launch("image/*") }
        if (glass.wallpaper != null) {
            add("Сбросить обои") {
                File(filesDir, WALLPAPER_FILE).delete()
                glass.wallpaper = null
                if (store.bgMode == 2) store.bgMode = 0
                applyVisualSettings()
                showSettings()
            }
        }
        add("Поисковик: ${Store.ENGINES[store.engine].first}") { pickEngine() }
        add("Сделать браузером по умолчанию") { openDefaultBrowserSettings() }
        add("Очистить данные…") { confirmClear() }

        MaterialAlertDialogBuilder(this)
            .setTitle("Настройки")
            .setItems(labels.toTypedArray()) { _, i -> actions[i]() }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun pickBackground() {
        val names = arrayOf("Стекло и снег на чёрном", "Чисто чёрный", "Своя картинка")
        MaterialAlertDialogBuilder(this)
            .setTitle("Фон")
            .setSingleChoiceItems(names, store.bgMode) { d, i ->
                d.dismiss()
                if (i == 2 && glass.wallpaper == null) {
                    pickWallpaper.launch("image/*")
                } else {
                    store.bgMode = i
                    applyVisualSettings()
                }
            }
            .show()
    }

    private fun openDefaultBrowserSettings() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: Exception) {
                toast("Открой Настройки → Приложения → Приложения по умолчанию")
            }
        }
    }

    // ------------------------------------------------------------------
    // Менеджер загрузок
    // ------------------------------------------------------------------

    private class DlItem(val id: Long, val label: String, val ok: Boolean, val mime: String?)

    private fun showDownloads() {
        val dm = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
        val items = mutableListOf<DlItem>()
        try {
            dm.query(DownloadManager.Query()).use { c ->
                val iId = c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
                val iTitle = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
                val iStatus = c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                val iMime = c.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE)
                val iDone = c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val iTotal = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                while (c.moveToNext() && items.size < 60) {
                    val status = c.getInt(iStatus)
                    val done = c.getLong(iDone)
                    val total = c.getLong(iTotal)
                    val mark = when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> "✓"
                        DownloadManager.STATUS_FAILED -> "✕"
                        else -> "⏳ " + (if (total > 0) "${done * 100 / total}%" else "…")
                    }
                    val title = c.getString(iTitle) ?: "файл"
                    items.add(
                        DlItem(
                            c.getLong(iId), "$mark  $title",
                            status == DownloadManager.STATUS_SUCCESSFUL, c.getString(iMime)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        if (items.isEmpty()) {
            toast("Загрузок пока нет")
            return
        }
        val d = MaterialAlertDialogBuilder(this)
            .setTitle("Загрузки (удержание — удалить)")
            .setItems(items.map { it.label }.toTypedArray()) { _, i ->
                val item = items[i]
                if (item.ok) openDownloaded(dm, item.id, item.mime)
            }
            .setNegativeButton("Закрыть", null)
            .create()
        d.setOnShowListener {
            d.listView.setOnItemLongClickListener { _, _, pos, _ ->
                dm.remove(items[pos].id)
                d.dismiss()
                toast("Удалено")
                true
            }
        }
        d.show()
    }

    private fun openDownloaded(dm: DownloadManager, id: Long, mime: String?) {
        val uri = dm.getUriForDownloadedFile(id)
        if (uri == null) {
            toast("Файл не найден")
            return
        }
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime ?: "*/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (_: Exception) {
            toast("Нет приложения для этого файла")
        }
    }

    //__NEW__

    // Вспомогательное
    // ------------------------------------------------------------------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(mainColumn.windowToken, 0)
        urlInput.clearFocus()
        startSearch.clearFocus()
    }

    private fun errorHtml(reason: String, url: String): String {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        return """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>$ERROR_TITLE</title>
<style>
body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;
background:radial-gradient(circle at 30% 20%,#2a1260,#07040f 70%);font-family:sans-serif;color:#f3ecff;text-align:center}
.card{margin:24px;padding:28px 24px;max-width:420px;border-radius:24px;background:rgba(255,255,255,.08);
border:1px solid rgba(255,255,255,.25);box-shadow:0 0 40px rgba(178,107,255,.35)}
h1{font-weight:300;font-size:22px;margin:0 0 10px}
p{color:#c9b8ee;font-size:14px;word-break:break-all;margin:6px 0}
.s{font-size:44px;text-shadow:0 0 18px #b26bff}
</style></head><body><div class="card"><div class="s">❄</div>
<h1>$ERROR_TITLE</h1><p>${esc(reason)}</p><p>${esc(url)}</p></div></body></html>"""
    }

    companion object {
        private const val ERROR_TITLE = "Не удалось открыть страницу"
        private const val WALLPAPER_FILE = "wallpaper.jpg"
        private const val MAX_WALLPAPER_SIDE = 1920
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/124.0.0.0 Safari/537.36"
        private val LOCAL_RE = Regex("^(localhost|\\d{1,3}(\\.\\d{1,3}){3})(:\\d+)?(/.*)?$")
    }
}
