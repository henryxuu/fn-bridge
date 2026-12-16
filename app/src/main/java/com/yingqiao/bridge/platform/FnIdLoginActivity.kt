package com.yingqiao.bridge.platform

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Typeface
import androidx.compose.ui.graphics.toArgb
import com.yingqiao.bridge.ui.theme.BrowsePalette
import android.net.http.SslError
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.*
import android.graphics.drawable.GradientDrawable
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.data.remote.FntvHttp
import com.yingqiao.bridge.data.remote.NasSignIn
import com.yingqiao.bridge.domain.model.AccountConfig
import kotlinx.coroutines.*
import java.util.UUID

/** fnOS owns the password, OTP and consent screens. No DOM access or JS bridge. */
class FnIdLoginActivity : Activity() {
    private lateinit var target: NasSignIn
    private lateinit var entry: String
    private lateinit var web: WebView
    private lateinit var status: TextView
    private lateinit var retry: TextView
    private lateinit var titleView: TextView
    private val remote get() = NasSignIn.fnId(entry) != null
    private val scope = MainScope()
    private val cookies get() = CookieManager.getInstance()
    private var checkOnly = false
    private fun report(stage: String) {
        if (AppGraph.debugBuild) android.util.Log.i("FnSignIn", stage)
    }
    private var nonce = ""
    private var serverName = ""
    private var serverId = ""
    private var verifying = false
    private var ended = false
    private var timer: Job? = null
    private var polling: Job? = null
    private val http = FntvHttp()
    // Theme the native host only. Authentication content remains under fnOS control.
    private val palette by lazy { BrowsePalette(AppGraph.lightBrowser.value) }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun label(value: String) = TextView(this).apply {
        text = value
        textSize = 16f
        setTextColor(palette.textPrimary.toArgb())
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(8), dp(14), dp(8))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.init(applicationContext)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        checkOnly = AppGraph.debugBuild && intent.getBooleanExtra(EXTRA_CHECK, false)
        entry = intent.getStringExtra(EXTRA_SERVER).orEmpty()
        if (checkOnly && entry.isBlank()) {
            showCheckForm()
        } else {
            startWebLogin()
        }
    }

    private lateinit var waiting: LinearLayout
    private lateinit var spinner: ProgressBar
    private lateinit var heading: TextView

    private fun rounded(fill: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(fill)
        setStroke(dp(1).coerceAtLeast(1), palette.border.toArgb())
    }

    private fun showCard(content: View, width: Int, height: Int) {
        val frame = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                if (palette.light) intArrayOf(0xffeaecf1.toInt(), 0xffdfe2e8.toInt())
                else intArrayOf(0xff20242b.toInt(), 0xff101115.toInt(), 0xff16171b.toInt()))
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        val card = FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)
        frame.addView(content, card)
        frame.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val w = minOf(dp(width), (r-l-dp(40)).coerceAtLeast(1))
            val h = minOf(dp(height), (b-t-dp(40)).coerceAtLeast(1))
            if (card.width != w || card.height != h) {
                card.width = w
                card.height = h
                content.layoutParams = card
            }
        }
        setContentView(frame)
    }

    private fun showCheckForm() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(16), dp(28), dp(16))
            background = rounded(palette.surfaceElevated.toArgb(), 32)
        }
        panel.addView(label("FN Bridge").apply { textSize = 14f; setTextColor(palette.textSecondary.toArgb()) })
        panel.addView(label("验证 FN Connect").apply { textSize = 26f; setTypeface(typeface, Typeface.BOLD) })
        panel.addView(label("仅验证连接，保留当前账号和片库").apply { setTextColor(palette.textSecondary.toArgb()) })
        panel.addView(View(this), -1, dp(14))
        val input = EditText(this).apply {
            hint = "输入 FN ID"
            setTextColor(palette.textPrimary.toArgb())
            background = rounded(palette.surfaceControl.toArgb(), 18)
            setPadding(dp(20), 0, dp(20), 0)
            textSize = 18f
            setHintTextColor(palette.textSecondary.toArgb())
            setSingleLine()
            isSaveEnabled = false
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        panel.addView(input, -1, dp(60))
        panel.addView(View(this), -1, dp(16))
        panel.addView(label("继续到飞牛登录").apply {
            background = rounded(palette.brandBlue.toArgb(), 28)
            setTextColor(palette.onAccent.toArgb())
            setOnClickListener {
                val id = NasSignIn.fnId(input.text.toString())
                if (id == null) {
                    input.error = "请输入有效的 FN ID"
                } else {
                    getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                        ?.hideSoftInputFromWindow(input.windowToken, 0)
                    entry = id
                    intent.putExtra(EXTRA_SERVER, id)
                    startWebLogin()
                }
            }
        }, -1, dp(54))
        panel.addView(label("返回").apply { setOnClickListener { finish() } }, -1, dp(54))
        val scroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            addView(panel)
        }
        showCard(scroll, 480, 390)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun startWebLogin() {
        target = NasSignIn.from(entry) ?: return finish()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(palette.surfaceElevated.toArgb(), 30)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        bar.addView(label("返回").apply { background = rounded(palette.surfaceControl.toArgb(), 28); setOnClickListener { finish() } }, -2, dp(54))
        titleView = label(target.base).apply { maxLines = 2; textSize = 14f }
        bar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        retry = label("重试").apply {
            background = rounded(palette.surfaceControl.toArgb(), 28)
            setOnClickListener { if (!verifying) recreate() }
        }
        bar.addView(retry, -2, dp(54))
        root.addView(bar, -1, -2)
        web = WebView(this).apply {
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                allowFileAccess = false
                allowContentAccess = false
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                cacheMode = WebSettings.LOAD_NO_CACHE
            }
            webViewClient = LoginClient()
        }
        val body = FrameLayout(this).apply {
            background = rounded(palette.surfaceControl.toArgb(), 20)
            clipToOutline = true
        }
        waiting = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        spinner = ProgressBar(this).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(palette.brandBlue.toArgb())
        }
        heading = label(if (checkOnly) "验证 FN Connect" else "连接飞牛影视").apply {
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
        }
        waiting.addView(spinner, dp(38), dp(38))
        waiting.addView(heading)
        body.addView(waiting, -1, -1)
        web.visibility = View.INVISIBLE
        body.addView(web, -1, -1)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(14) })
        status = label("正在连接飞牛…").apply { textSize = 15f; setTextColor(palette.textSecondary.toArgb()) }
        root.addView(status, -1, -2)
        showCard(root, 680, 780)
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(web, false)
        // This app uses WebView only for NAS login. Never reuse a trusted browser session.
        WebStorage.getInstance().deleteAllData()
        cookies.removeAllCookies {
            if (!isFinishing && !isDestroyed) openSignIn()
        }
    }

    private fun openSignIn() {
        timer = scope.launch {
            delay(12000)
            if (!ended && !verifying) status.text = "连接较慢，请核对 FN ID 或点重试"
        }
        scope.launch {
            val fnId = NasSignIn.fnId(entry)
            if (fnId != null) {
                val relays = http.signInRelays(fnId)
                ensureActive()
                val candidates = relays.ifEmpty { listOf(target) }
                val available = candidates.map { relay -> async { http.reachableRelay(relay) } }.awaitAll()
                val selected = available.indexOfFirst { it }.coerceAtLeast(0)
                report("routing: count=${relays.size}, reachable=${available.any { it }}, changed=${target.base != candidates[selected].base}")
                target = candidates[selected]
                titleView.text = target.base
                cookies.setCookie(target.base, "mode=relay; Path=/; Secure; SameSite=Lax")
                cookies.flush()
            }
            val configResponse = http.call(
                baseUrl = target.base, path = "/v/api/v1/sys/config", method = "GET", token = "",
                isFnConnect = remote, allowApiRedirect = false, timeoutSeconds = 8,
            )
            report("config HTTP ${configResponse.httpCode}")
            val config = com.yingqiao.bridge.data.remote.ApiEnvelope.from(configResponse)
                .takeIf { it.success }?.obj()
            ensureActive()
            timer?.cancel()
            val id = config?.optJSONObject("nas_oauth")?.optString("app_id").orEmpty().trim()
            serverId = config?.optString("server_guid").orEmpty()
            serverName = config?.optString("server_name").orEmpty()
            // Use only the application ID, never an origin supplied in the config payload.
            if (id.isNotEmpty() && id != "null") {
                report("signin")
                nonce = UUID.randomUUID().toString()
                status.text = "请登录 NAS，按提示输入动态码并确认授权"
                web.loadUrl(target.authorize(id, nonce))
            } else {
                report("media_entry")
                // The device access-code gate may hide the public configuration.
                status.text = "请在飞牛影视中选择 NAS 账号登录，按提示完成双重验证"
                web.loadUrl(target.media)
            }
            polling = scope.launch poll@{
                repeat(600) {
                    delay(1000)
                    if (ended || verifying) return@poll
                    val url = web.url ?: return@repeat
                    if (!target.owns(url)) return@repeat
                    if (handleNavigation(url)) return@poll
                    // Non-state callbacks stay in the official media page. Accept only
                    // its media cookie, never the NAS password, OTP or desktop session.
                    val mediaToken = mediaCookie()
                    if (!mediaToken.isNullOrBlank()) {
                        verify(mediaToken, null)
                        return@poll
                    }
                }
                fail("本次授权已超时，请重试")
            }
        }
    }

    private fun mediaCookie(): String? = cookies.getCookie(target.media + "api/v1/user/info")
        .orEmpty().split(';').map { it.trim() }
        .firstOrNull { it.substringBefore('=').equals("Trim-MC-token", true) }
        ?.substringAfter('=', "")?.trim()

    private fun handleNavigation(url: String): Boolean {
        if (ended || verifying) return true
        return when (val result = target.result(url, nonce)) {
            NasSignIn.Result.Denied -> {
                fail(target.denial(url))
                true
            }
            NasSignIn.Result.Page -> false
            is NasSignIn.Result.Approved -> {
                verify(null, result.code)
                true
            }
        }
    }

    private inner class LoginClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            request.isForMainFrame && handleNavigation(request.url.toString())

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (handleNavigation(url)) return
            timer?.cancel()
            timer = scope.launch {
                delay(25000)
                if (!ended && !verifying) fail("飞牛页面连接超时，请检查网络后重试")
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (ended || verifying || !target.owns(url)) return
            timer?.cancel()
            waiting.visibility = View.GONE
            web.visibility = View.VISIBLE
            report("page_ready")
            handleNavigation(url)
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            fail("证书验证失败，请检查服务器证书和设备时间")
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame || verifying || ended) return
            fail(when (error.errorCode) {
                ERROR_HOST_LOOKUP -> "无法解析服务器，请检查 FN ID 和网络"
                ERROR_FAILED_SSL_HANDSHAKE -> "HTTPS 连接失败，请核对证书与设备时间"
                ERROR_TIMEOUT -> "服务器连接超时，请重试"
                else -> "无法打开飞牛登录页，请核对网络与地址"
            })
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (request.isForMainFrame && !verifying && !ended) {
                fail("飞牛登录页返回 HTTP ${response.statusCode}，请核对地址后重试")
            }
        }
    }

    private fun verify(mediaToken: String?, code: String?) {
        if (ended || verifying) return
        report(if (code == null) "verify_media" else "verify_callback")
        verifying = true
        timer?.cancel()
        waiting.visibility = View.VISIBLE
        web.visibility = View.INVISIBLE
        heading.text = "正在验证授权"
        retry.visibility = View.INVISIBLE
        status.text = "正在验证飞牛影视会话…"
        web.stopLoading()
        scope.launch {
            try {
                val token = mediaToken ?: FntvApi(http, target.base, isFnConnect = remote).auth(requireNotNull(code))
                ensureActive()
                if (token.isNullOrBlank()) return@launch fail("飞牛影视未接受本次授权，请重试")
                // Verify in a fresh HTTP session, independent of browser cookies.
                val info = FntvApi(FntvHttp(), target.base, token, isFnConnect = remote).getUserInfo()
                ensureActive()
                val user = info.takeIf { it.success }?.obj()
                if (user == null) return@launch fail("影视会话未通过验证，请检查账号的影视权限")
                val accountName = user.optString("username").ifBlank { user.optString("nickname") }
                    .ifBlank { "NAS 用户" }
                val id = NasSignIn.fnId(entry)
                if (ended || isFinishing || isDestroyed) return@launch
                if (checkOnly) {
                    ended = true
                    web.visibility = View.GONE
                    cookies.removeAllCookies(null)
                    WebStorage.getInstance().deleteAllData()
                    heading.text = "连接验证通过"
                    spinner.visibility = View.GONE
                    status.text = "当前账号保持不变，可返回片库"
                    report("verified_check_only")
                    return@launch
                }
                AppGraph.authRepository.adoptExternalAccount(
                    account = AppGraph.configStore.identify(AccountConfig(
                        account = accountName, domain = target.base, token = token,
                        useHttps = true, isFnConnect = id != null,
                        displayName = user.optString("nickname").ifBlank { accountName },
                        serverName = serverName.ifBlank { target.origin.host },
                    ), serverId, user.optString("guid")),
                    preferredHistoryDomain = id ?: target.base,
                )
                ended = true
                report("verified")
                setResult(RESULT_OK)
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail("暂时无法验证飞牛影视会话，请重试")
            }
        }
    }

    private fun fail(message: String) {
        if (ended || isFinishing || isDestroyed) return
        ended = true
        verifying = false
        timer?.cancel()
        polling?.cancel()
        web.stopLoading()
        web.visibility = View.GONE
        waiting.visibility = View.VISIBLE
        heading.text = "暂时无法连接"
        spinner.visibility = View.GONE
        retry.visibility = View.VISIBLE
        status.text = message
        report("stopped: $message")
    }

    override fun onDestroy() {
        scope.cancel()
        if (::web.isInitialized) {
            web.stopLoading()
            (web.parent as? android.view.ViewGroup)?.removeView(web)
            web.destroy()
            cookies.removeAllCookies(null)
            WebStorage.getInstance().deleteAllData()
        }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_SERVER = "server"
        private const val EXTRA_CHECK = "check"
        fun checkIntent(context: Context) =
            Intent(context, FnIdLoginActivity::class.java).putExtra(EXTRA_CHECK, true)
                .addFlags(if (context is Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK)

        fun intent(context: Context, server: String) =
            Intent(context, FnIdLoginActivity::class.java).putExtra(EXTRA_SERVER, server)
    }
}
