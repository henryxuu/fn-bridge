package com.yingqiao.bridge.data.repository

import android.util.Log
import com.yingqiao.bridge.data.local.ConfigStore
import com.yingqiao.bridge.data.local.OfflineCatalog
import com.yingqiao.bridge.platform.AppGraph
import com.yingqiao.bridge.data.local.PosterDiskCache
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.data.remote.FntvHttp
import com.yingqiao.bridge.data.remote.NasSignIn
import com.yingqiao.bridge.domain.model.AccountConfig
import com.yingqiao.bridge.domain.model.LoginHistoryItem
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okio.ByteString.Companion.encodeUtf8

class AuthRepositoryImpl internal constructor(
    private val configStore: ConfigStore,
    private val http: FntvHttp,
    private val posterCache: PosterDiskCache,
) : AuthRepository {
    private val _account = MutableStateFlow<AccountConfig?>(null)
    val account: StateFlow<AccountConfig?> = _account.asStateFlow()

    @Volatile
    private var cachedApi: FntvApi? = null

    @Volatile
    internal var posters: PosterLoader? = null
        private set

    fun currentAccount(): AccountConfig? = _account.value
    fun currentApi(): FntvApi? = cachedApi
    internal val routes = com.yingqiao.bridge.data.remote.SmartRoutes(http)
    fun isCurrentHostTrusted(): Boolean = false

    fun restoreLocal(): Boolean {
        val stored = configStore.loadAccount()?.takeIf { it.token.isNotBlank() } ?: return false
        setAccount(stored, buildApi(stored))
        return true
    }

    @Volatile var unreachable = false
        private set

    override suspend fun restore(): AccountConfig? {
        unreachable = false
        val stored = configStore.loadAccount() ?: return null
        if (stored.token.isBlank()) return null
        val api = buildApi(stored)
        val response = try {
            api.getUserInfo(3)
        } catch (error: Throwable) {
            unreachable = true
            // Keep the user signed in when the NAS is temporarily unreachable;
            // individual feeds will surface their own retry state.
            setAccount(stored, api)
            return stored
        }
        if (response.tokenInvalid) {
            routes.clear()
            configStore.clearAccount()
            posters = null
            _account.value = null
            cachedApi = null
            return null
        }
        if (!response.success) {
            unreachable = true
            setAccount(stored, api)
            return stored
        }
        val sysConfig = runCatching { api.getSysConfig(3) }.getOrNull()
        val serverName = sysConfig?.optString("server_name").orEmpty()
        val enriched = configStore.identify(stored.copy(serverName = serverName.ifBlank { stored.serverName }),
            sysConfig?.optString("server_guid").orEmpty(), response.obj()?.optString("guid").orEmpty())
        configStore.saveAccount(enriched)
        setAccount(enriched, api)
        return enriched
    }

    /** A background reachability check must never sign the owner out or replace
     * the API instance held by an in-progress range download. */
    internal suspend fun verifyForReturn(): Boolean {
        val owner = currentAccount() ?: return false
        val api = currentApi() ?: return false
        if (configStore.offlineMode || !api.normalizedBaseUrl.startsWith("https://", true)) return false
        val response = api.getUserInfo(3)
        if (!response.success || response.tokenInvalid) return false
        val profile = response.obj()?.optString("guid").orEmpty()
        val config = api.getSysConfig(3)
        val server = config?.optString("server_guid").orEmpty()
        if (!matchesSession(owner, server, profile)) return false
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (api !== currentApi() || currentAccount() !== owner || configStore.offlineMode || !AppGraph.canConnect()) return false
        val verified = configStore.identify(owner, server, profile)
        if (verified.cacheServer != owner.cacheServer || verified.cacheUser != owner.cacheUser) return false
        unreachable = false
        routes.bind(verified, api, configStore.getLastBaseUrl())
        _account.value = verified
        return true
    }

    override suspend fun login(
        server: String,
        username: String,
        password: String,
        accessCode: String,
        useHttps: Boolean,
        trustAll: Boolean,
    ): AccountConfig {
        val rawServer = server.trim()
        if (rawServer.isBlank()) throw AuthException("请输入服务器地址或 FN ID")
        if (username.isBlank()) throw AuthException("请输入用户名")
        if (password.isBlank()) throw AuthException("请输入密码")

        if (isFnId(rawServer)) throw AuthException("请使用飞牛安全登录完成双重验证")
        val candidateUrl = normalizeServer(rawServer, useHttps)
        if (isFnConnectHost(candidateUrl)) throw AuthException("请填写 FN ID 并使用飞牛安全登录")
        var baseUrl = candidateUrl
        var accessCookie = ""
        if (accessCode.isNotBlank()) {
            val verification = http.verifyAccessCode(candidateUrl, accessCode, trustAll)
            if (!verification.success) {
                throw AuthException(verification.error ?: "访问码验证失败")
            }
            if (candidateUrl.startsWith("https://", true) && !verification.baseUrl.startsWith("https://", true))
                throw AuthException("服务器尝试切换到不安全的 HTTP，已取消登录")
            baseUrl = verification.baseUrl
            accessCookie = verification.cookie
        }

        val anonymousApi = FntvApi(
            http = http,
            baseUrl = baseUrl,
            token = "",
            accessCookie = accessCookie,
            isFnConnect = false,
            trustAll = trustAll,
        )
        val result = anonymousApi.login(username, password)
        if (!result.success) {
            throw AuthException(result.error.ifBlank { "登录失败，请检查服务器地址和账号密码" })
        }

        val resolvedBase = result.baseUrl.ifBlank { baseUrl }.trimEnd('/')
        val authenticatedApi = FntvApi(
            http = http,
            baseUrl = resolvedBase,
            token = result.token,
            accessCookie = accessCookie,
            isFnConnect = false,
            trustAll = trustAll,
        )
        val sysConfig = runCatching { authenticatedApi.getSysConfig() }.getOrNull()
        val serverName = sysConfig?.optString("server_name").orEmpty()
        val profile = runCatching { authenticatedApi.getUserInfo(3).takeIf { it.success }?.obj() }.getOrNull()
        val account = configStore.identify(AccountConfig(
            account = username,
            domain = resolvedBase,
            token = result.token,
            accessCode = "",
            accessCookie = accessCookie,
            useHttps = resolvedBase.startsWith("https://"),
            isFnConnect = false,
            displayName = username,
            serverName = serverName.ifBlank { result.serverName },
        ), sysConfig?.optString("server_guid").orEmpty(), profile?.optString("guid").orEmpty())

        val historyDomain = rawServer
        configStore.saveAccount(account)
        configStore.addHistory(
            LoginHistoryItem(
                domain = historyDomain,
                account = username,
                password = "",
                accessCode = "",
                useHttps = useHttps,
            ),
        )
        configStore.setLastBaseUrl(historyDomain)
        setAccount(account, authenticatedApi)
        return account
    }

    override suspend fun logout() {
        routes.clear()
        runCatching { cachedApi?.logout() }
        posters = null
        _account.value = null
        cachedApi = null
        configStore.clearAccount()
    }

    override fun history(): List<LoginHistoryItem> = configStore.loadHistory()

    override fun deleteHistory(domain: String, account: String) = configStore.deleteHistory(domain, account)

    override fun clearHistory() = configStore.clearHistory()

    override fun trustHost(host: String) = Unit

    /**
     * Adopts a session completed by the FN Connect WebView activity. The
     * activity runs in the same process, so updating the flow here makes the
     * spatial window switch to the library as soon as it resumes.
     */
    fun adoptExternalAccount(
        account: AccountConfig,
        preferredHistoryDomain: String = "",
    ) {

        configStore.saveAccount(account)
        val historyDomain = preferredHistoryDomain.trim().ifBlank {
            if (account.isFnConnect) {
                extractFnId(account.domain) ?: extractFnIdFromRelayHost(account.domain) ?: account.domain
            } else {
                account.domain
            }
        }
        configStore.addHistory(
            LoginHistoryItem(
                domain = historyDomain,
                account = account.account,
                password = "",
                accessCode = "",
                useHttps = account.useHttps,
            ),
        )
        configStore.setLastBaseUrl(historyDomain)
        setAccount(account, buildApi(account))
    }

    private fun buildApi(account: AccountConfig): FntvApi {
        return FntvApi(
            http = http,
            baseUrl = account.domain,
            token = account.token,
            accessCookie = account.accessCookie,
            isFnConnect = account.isFnConnect,
            trustAll = false,
        )
    }

    private fun setAccount(account: AccountConfig, api: FntvApi) {
        val namespace = listOf(account.domain, account.account, account.token)
            .joinToString("\u0000").encodeUtf8().sha256().hex()
        val key = OfflineCatalog.scope(account.cacheServer, account.cacheUser)
        val catalog = OfflineCatalog(AppGraph.appContext.filesDir.resolve("catalog/$key"))
        posters = PosterLoader(posterCache, namespace, key, catalog, api::fetchPoster, api::homeBackdrop)
        cachedApi = api
        routes.bind(account, api, configStore.getLastBaseUrl())
        _account.value = account
    }

    companion object {
        internal fun matchesSession(owner: AccountConfig, server: String, profile: String): Boolean =
            listOf(server, profile).all { it.isNotBlank() && it != "0" && !it.equals("null", true) } &&
                (owner.serverGuid.isBlank() || owner.serverGuid == server) &&
                (owner.profileGuid.isBlank() || owner.profileGuid == profile)

        private const val TAG = "AuthRepository"

        private val FN_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,30}$")
        fun extractFnId(value: String): String? = NasSignIn.fnId(value)

        fun isFnId(value: String): Boolean = extractFnId(value) != null

        fun isFnConnectHost(url: String): Boolean {
            val host = runCatching { java.net.URI(url).host }.getOrNull().orEmpty().lowercase()
            return host == "5ddd.com" || host.endsWith(".5ddd.com") || host.endsWith(".fnos.net")
        }

        fun extractFnIdFromRelayHost(url: String): String? {
            val host = runCatching { java.net.URI(url).host }.getOrNull().orEmpty()
            if (host.endsWith(".fnos.net", ignoreCase = true)) {
                val sub = host.substringBefore(".fnos.net").trim()
                if (FN_ID_REGEX.matches(sub)) return sub
            }
            return extractFnId(url)
        }

        /**
         * Resolves the effective API base URL after FN Connect navigation:
         * - When still on `5ddd.com` (relay mode), preserves `https://5ddd.com/<fnId>`.
         * - When redirected directly to the NAS origin (P2P/LAN/DDNS), uses that origin.
         */
        fun resolveFnConnectBaseUrl(pageUrl: String, fnConnectUrl: String): String {
            val entryClean = fnConnectUrl.trimEnd('/')
            val page = runCatching { java.net.URI(pageUrl) }.getOrNull() ?: return entryClean
            val entry = runCatching { java.net.URI(entryClean) }.getOrNull() ?: return entryClean
            val pageHost = page.host ?: return entryClean
            val entryHost = entry.host ?: return entryClean
            if (pageHost.equals(entryHost, ignoreCase = true) || pageHost.endsWith(".5ddd.com", ignoreCase = true)) {
                val scheme = page.scheme ?: "https"
                val portPart = if (page.port > 0 && page.port != 80 && page.port != 443) ":${page.port}" else ""
                val entryPath = entry.rawPath?.trimEnd('/').orEmpty()
                return "$scheme://$pageHost$portPart$entryPath"
            }
            val scheme = page.scheme ?: "https"
            val portPart = if (page.port > 0 && page.port != 80 && page.port != 443) ":${page.port}" else ""
            return "$scheme://$pageHost$portPart"
        }

        /**
         * Preserves the `/<fnId>` path suffix from [fnConnectBaseUrl] when applying a
         * verified gateway origin from `/access_code_verify`.
         */
        fun applyVerifiedOriginToFnConnectBaseUrl(fnConnectBaseUrl: String, verifiedOrigin: String): String {
            val base = runCatching { java.net.URI(fnConnectBaseUrl) }.getOrNull() ?: return verifiedOrigin.trimEnd('/')
            val verified = runCatching { java.net.URI(verifiedOrigin) }.getOrNull() ?: return fnConnectBaseUrl.trimEnd('/')
            val verifiedHost = verified.host ?: return fnConnectBaseUrl.trimEnd('/')
            val scheme = verified.scheme ?: base.scheme ?: "https"
            val portPart = if (verified.port > 0 && verified.port != 80 && verified.port != 443) ":${verified.port}" else ""
            val verifiedPath = verified.rawPath?.trimEnd('/').orEmpty().let { if (it == "/") "" else it }
            if (verifiedPath.isNotEmpty()) {
                return "$scheme://$verifiedHost$portPart$verifiedPath"
            }
            val basePath = base.rawPath?.trimEnd('/').orEmpty().let { if (it == "/") "" else it }
            return "$scheme://$verifiedHost$portPart$basePath"
        }

        fun normalizeServer(value: String, useHttps: Boolean): String {
            val trimmed = value.trim().trimEnd('/')
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
            val scheme = if (useHttps) "https" else "http"
            return "$scheme://$trimmed"
        }
    }
}
