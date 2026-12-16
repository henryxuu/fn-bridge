package com.yingqiao.bridge.data.remote

import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Use the verified login hostname for TLS and a single on-link address for the socket.
 * The mapping belongs to one Wi-Fi network, one server and one dedicated connection pool. */
internal class LanMediaLink private constructor(
    private val origin: HttpUrl,
    internal val address: InetAddress,
    private val sockets: SocketFactory,
    private val current: () -> Boolean,
) : Dns {
    val base = origin.toString().removeSuffix("/")

    companion object {
        private val range = Regex("/v/api/v1/media/range/[A-Za-z0-9_-]+")
        fun create(login: String, fnId: String, routes: JSONObject, candidate: String,
                   sockets: SocketFactory, current: () -> Boolean): LanMediaLink? {
            val relay = NasSignIn.relay(login) ?: return null
            val id = NasSignIn.fnId(fnId) ?: return null
            if (relay.origin.host != id.lowercase() + ".fnos.net") return null
            val declared = routes.optJSONArray("fn") ?: return null
            if ((0 until declared.length()).none { NasSignIn.relay(declared.optString(it))?.base == relay.base })
                return null
            val lan = candidate.toHttpUrlOrNull() ?: return null
            val port = routes.optJSONObject("port")?.optInt("httpsPort", 5667) ?: 5667
            if (!lan.isHttps || lan.port != port || !RoutePolicy.localLiteral(lan.host) ||
                lan.encodedPath != "/" || lan.query != null || lan.fragment != null ||
                lan.username.isNotEmpty() || lan.password.isNotEmpty()) return null
            val addresses = routes.optJSONArray("ipv4") ?: return null
            if ((0 until addresses.length()).none { addresses.optString(it).trim() == lan.host }) return null
            if (!current()) return null
            val address = InetAddress.getByAddress(lan.host.split('.').map { it.toInt().toByte() }.toByteArray())
            return LanMediaLink(relay.origin.newBuilder().port(port).build(), address, sockets, current)
        }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname != origin.host || !current()) throw UnknownHostException("局域网线路已变更")
        return listOf(address)
    }

    internal fun allows(request: Request): Boolean {
        val u = request.url
        if (request.method != "GET" || !u.isHttps || u.host != origin.host || u.port != origin.port ||
            u.username.isNotEmpty() || u.password.isNotEmpty() || u.query != null || u.fragment != null ||
            request.header("Host") != null || !current()) return false
        return when (u.encodedPath) {
            "/v/api/v1/sys/config" -> request.header("Authorization") == null && request.header("Cookie") == null
            "/v/api/v1/user/info" -> true
            else -> range.matches(u.encodedPath) && request.header("Range") != null
        }
    }

    fun bind(builder: OkHttpClient.Builder) {
        builder.dns(this).socketFactory(sockets).proxy(Proxy.NO_PROXY)
            .cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                if (!allows(chain.request())) throw IOException("局域网请求已失效")
                chain.proceed(chain.request())
            }
            .addNetworkInterceptor { chain ->
                val connection = chain.connection() ?: throw IOException("局域网连接不可用")
                if (connection.handshake() == null || connection.socket().inetAddress != address ||
                    connection.socket().port != origin.port || !current()) {
                    throw IOException("局域网目标已变更")
                }
                chain.proceed(chain.request())
            }
    }
}
