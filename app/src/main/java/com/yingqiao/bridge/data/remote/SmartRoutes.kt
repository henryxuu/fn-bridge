package com.yingqiao.bridge.data.remote

import android.content.Context
import com.yingqiao.bridge.data.download.Segment
import com.yingqiao.bridge.domain.model.StreamFileInfo
import com.yingqiao.bridge.domain.model.StreamInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.Network
import android.util.Log
import com.yingqiao.bridge.domain.model.AccountConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress

internal enum class LinkKind(val label: String) {
    LOCAL("局域网直连"), DIRECT("远程直连"), RELAY("FN Connect 中继"), OFFLINE("离线模式")
}

internal enum class RouteIssue(val label: String) {
    LOOKUP("暂时无法获取直连地址"), IDENTITY("服务器身份未确认"), ACCOUNT("直连账号未通过验证"),
    CERTIFICATE("直连证书校验未通过"), UNAVAILABLE("直连服务暂不可用"),
    NO_ADDRESS("当前网络无可用直连地址"), RETRY("直连中断，稍后自动重试")
}

internal object RoutePolicy {
    fun preflight(expected: String, result: HttpOutcome): RouteIssue? {
        if (result.certificateFailure) return RouteIssue.CERTIFICATE
        if (!result.isSuccessful) return RouteIssue.UNAVAILABLE
        val actual = ApiEnvelope.from(result).takeIf { it.success }?.obj()?.optString("server_guid")
        return if (verified(expected, actual)) null else RouteIssue.IDENTITY
    }

    fun shouldProbe(isRelay: Boolean, busy: Boolean, sinceCheckMs: Long, starting: Boolean) =
        isRelay && !busy && sinceCheckMs >= if (starting) 30_000L else 300_000L

    fun localLiteral(host: String): Boolean {
        val parts = host.split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return false }
        return parts.size == 4 && (parts[0] == 10 || parts[0] == 172 && parts[1] in 16..31 ||
            parts[0] == 192 && parts[1] == 168)
    }

    fun verified(expected: String, actual: String?) = expected.isNotBlank() &&
        !expected.equals("null", true) && expected != "0" && expected == actual?.trim()

    fun candidates(raw: List<FnConnectCandidate>, onLink: (String) -> Boolean): List<String> =
        raw.mapNotNull { candidate ->
            val u = candidate.baseUrl.toHttpUrlOrNull() ?: return@mapNotNull null
            if (candidate.isRelay || !u.isHttps || u.username.isNotEmpty() || u.password.isNotEmpty() ||
                u.encodedPath != "/" || u.query != null || u.fragment != null ||
                u.host.endsWith(".fnos.net") || u.host == "localhost" || u.host.endsWith(".localhost") ||
                u.host.contains(':') || '.' !in u.host) return@mapNotNull null
            val local = localLiteral(u.host)
            if (local && !onLink(u.host)) return@mapNotNull null
            if (!local && u.host.all { it.isDigit() || it == '.' }) return@mapNotNull null
            u.toString().trimEnd('/') to local
        }.distinct().sortedByDescending { it.second }.take(6).map { it.first }
}

/** Login stays on the original origin. Only verified media endpoints live in this process. */
internal class SmartRoutes(private val http: FntvHttp) {
    private class Session(val owner: AccountConfig, val base: FntvApi, val id: String?)
    private class Choice(
        val base: FntvApi, val media: FntvApi, val network: Network,
        val localClient: okhttp3.OkHttpClient? = null,
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var manager: ConnectivityManager
    private var session: Session? = null
    @Volatile private var work: Job? = null
    private var generation = 0L
    private var network: Network? = null
    @Volatile private var choice: Choice? = null
    val status = MutableStateFlow(LinkKind.OFFLINE)
    val checking = MutableStateFlow(false)
    val issue = MutableStateFlow<RouteIssue?>(null)
    private var lastCheck = 0L

    @Synchronized private fun checkWhenDue(starting: Boolean) {
        if (RoutePolicy.shouldProbe(status.value == LinkKind.RELAY, work?.isActive == true,
                android.os.SystemClock.elapsedRealtime() - lastCheck, starting)) refresh()
    }

    /** Coalesce duplicate playback/download requests. An unreachable route service must not block playback. */
    suspend fun prepareForMedia(waitMs: Long = 0L) {
        checkWhenDue(starting = true)
        if (checking.value && waitMs > 0) withTimeoutOrNull(waitMs) { work?.join() }
    }

    private var onNetwork: (Boolean) -> Unit = {}

    fun watch(context: Context, notify: (Boolean) -> Unit) {
        onNetwork = notify
        manager = context.getSystemService(ConnectivityManager::class.java)
        network = manager.activeNetwork
        notify(network != null)
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = changed(network)
            override fun onLost(network: Network) {
                synchronized(this@SmartRoutes) {
                    if (network == this@SmartRoutes.network) changed(null)
                }
            }
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (network == manager.activeNetwork && status.value == LinkKind.RELAY && work?.isActive != true)
                    changed(network, true)
            }
        })
    }

    @Synchronized private fun changed(next: Network?, force: Boolean = false) {
        if (!force && next == network) return
        val different = next != network
        network = next
        refresh()
        if (different) onNetwork(next != null)
    }

    @Synchronized fun bind(owner: AccountConfig, base: FntvApi, last: String) {
        session = Session(owner, base, NasSignIn.fnId(last) ?: NasSignIn.fnId(owner.domain))
        refresh()
    }

    @Synchronized fun clear() {
        session = null
        refresh()
    }

    private fun choiceFor(base: FntvApi): Choice? =
        choice?.takeIf { it.base === base && it.network == manager.activeNetwork }

    // A network-scoped hostname must never escape into an ordinary URL consumer. Login, metadata,
    // HLS and direct-play fallback keep the original origin when only the media ranges are mapped.
    fun preferred(base: FntvApi): FntvApi =
        choiceFor(base)?.takeIf { it.localClient == null }?.media ?: base

    fun mediaSegment(base: FntvApi, file: StreamFileInfo): Segment {
        checkWhenDue(starting = false)
        val route = choiceFor(base)
        val selected = route?.media ?: base
        val stream = selected.makeStreamTarget(file.guid, StreamInfo(fileStream = file), listOf(file), true)
        val label = if (route == null && base.normalizedBaseUrl.toHttpUrlOrNull()?.host?.endsWith(".fnos.net") == true)
            LinkKind.RELAY.label else status.value.label
        return Segment(stream.url, stream.headers, label, route?.localClient,
            if (route == null) null else ({ failed(selected) }))
    }

    @Synchronized fun failed(api: FntvApi) {
        if (choice?.media !== api) return
        choice = null
        status.value = LinkKind.RELAY
        refresh(delayMs = 60000)
    }

    private fun local(host: String, net: Network): Boolean {
        if (!RoutePolicy.localLiteral(host)) return false
        val address = InetAddress.getByName(host)
        return manager.getLinkProperties(net)?.routes?.any {
            !it.hasGateway() && it.destination.prefixLength > 0 && it.matches(address)
        } == true
    }

    private fun canUseLan(ticket: Long, host: String, net: Network): Boolean {
        val caps = manager.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            net == manager.activeNetwork && local(host, net) &&
            synchronized(this) { generation == ticket && network == net && session != null }
    }

    @Synchronized fun refresh(delayMs: Long = 0) {
        val ticket = ++generation
        work?.cancel()
        checking.value = false
        issue.value = if (delayMs > 0) RouteIssue.RETRY else null
        lastCheck = android.os.SystemClock.elapsedRealtime()
        choice = null
        val s = session
        val net = network
        status.value = when {
            net == null || s == null -> LinkKind.OFFLINE
            s.owner.isFnConnect -> LinkKind.RELAY
            local(s.owner.domain.toHttpUrlOrNull()?.host.orEmpty(), net) -> LinkKind.LOCAL
            else -> LinkKind.DIRECT
        }
        if (s == null || net == null || !s.owner.isFnConnect) return
        if (s.id == null || s.owner.serverGuid.isBlank() || s.owner.profileGuid.isBlank()) {
            issue.value = RouteIssue.IDENTITY
            return
        }
        checking.value = delayMs == 0L
        work = scope.launch {
            delay(delayMs)
            var problem: RouteIssue? = RouteIssue.LOOKUP
            try {
                val data = http.fetchFnConnectRoutes(s.id, false) ?: return@launch
                ensureActive()
                val all = FntvHttp.parseFnConnectCandidates(s.id, data)
                val declared = data.optJSONArray("fn") ?: return@launch
                if ((0 until declared.length()).none {
                        NasSignIn.relay(declared.optString(it))?.base == s.base.normalizedBaseUrl
                    }) return@launch
                problem = RouteIssue.NO_ADDRESS
                val urls = RoutePolicy.candidates(all) { local(it, net) }
                Log.i("BridgeRoute", "HTTPS candidates=${urls.size}, onLink=${urls.count { local(it.toHttpUrlOrNull()!!.host, net) }}")
                candidates@ for (url in urls) {
                    ensureActive()
                    if (net != manager.activeNetwork) return@launch
                    val host = url.toHttpUrlOrNull()!!.host
                    val onLink = local(host, net)
                    val named = if (!onLink) null else LanMediaLink.create(
                        s.base.normalizedBaseUrl, s.id, data, url, net.socketFactory,
                    ) { canUseLan(ticket, host, net) }
                    // Try FN ID with this exact LAN address first. A certificate valid for the
                    // IP itself remains usable on systems configured with their own private CA.
                    val options = if (named != null) listOf(named, null) else listOf(null)
                    for (link in options) {
                        ensureActive()
                        if (net != manager.activeNetwork) return@launch
                        val origin = link?.base ?: url
                        val isolated = FntvHttp(link)
                        // No cookies, credentials, redirects or external resolution for the named link.
                        val probe = isolated.call(origin, "/v/api/v1/sys/config", "GET", token = "",
                            allowApiRedirect = false, timeoutSeconds = 2)
                        val failure = RoutePolicy.preflight(s.owner.serverGuid, probe)
                        if (failure != null) {
                            if (problem !in listOf(RouteIssue.IDENTITY, RouteIssue.ACCOUNT) &&
                                (problem != RouteIssue.CERTIFICATE || failure == RouteIssue.IDENTITY)) problem = failure
                            if (failure == RouteIssue.IDENTITY) continue@candidates
                            continue
                        }
                        ensureActive()
                        if (net != manager.activeNetwork) return@launch
                        val media = FntvApi(if (link == null) http else isolated, origin, s.owner.token)
                        val profile = media.getUserInfo(2).takeIf { it.success }?.obj()?.optString("guid")
                        if (!RoutePolicy.verified(s.owner.profileGuid, profile)) {
                            problem = RouteIssue.ACCOUNT
                            continue@candidates
                        }
                        ensureActive()
                        synchronized(this@SmartRoutes) {
                            if (generation == ticket && manager.activeNetwork == net) {
                                problem = null
                                choice = Choice(s.base, media, net, if (link == null) null else isolated.client(false))
                                status.value = if (onLink) LinkKind.LOCAL else LinkKind.DIRECT
                                if (link != null) Log.i("BridgeRoute", "verified FN ID over local HTTPS")
                            }
                        }
                        break@candidates
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Keep the already authenticated session. */ }
            finally {
                synchronized(this@SmartRoutes) {
                    if (generation == ticket) {
                        checking.value = false
                        issue.value = problem
                        Log.i("BridgeRoute", "media=${status.value} issue=$problem")
                    }
                }
            }
        }
    }
}
