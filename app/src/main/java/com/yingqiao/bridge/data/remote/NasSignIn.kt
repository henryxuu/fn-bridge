package com.yingqiao.bridge.data.remote

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One login is pinned to the specific NAS, including its HTTPS port. */
internal class NasSignIn private constructor(val origin: HttpUrl) {
    val base = origin.toString().removeSuffix("/")
    val media = "$base/v/"
    private val callback = "$base/v/oauth/result"

    fun owns(url: String): Boolean {
        val u = url.toHttpUrlOrNull() ?: return false
        return u.isHttps && u.host == origin.host && u.port == origin.port &&
            u.encodedUsername.isEmpty() && u.encodedPassword.isEmpty()
    }

    fun denial(url: String): String {
        val u = url.toHttpUrlOrNull() ?: return "飞牛页面请求了不支持的链接，已停止跳转"
        return when {
            !u.isHttps -> "服务器要求跳转到 HTTP，已阻止不安全连接"
            !owns(url) && u.host in setOf("5ddd.com", "www.5ddd.com") -> "中继要求返回 FN Connect 入口，请检查 FN ID 或远程访问状态"
            !owns(url) && u.host.endsWith(".fnos.net") -> "飞牛返回了未核实的其他中继，已停止跳转"
            !owns(url) -> "连接目标与选定的 NAS 不一致，已停止跳转"
            "error" in u.queryParameterNames -> "飞牛未批准本次授权，请返回后重试"
            else -> "授权回调与本次登录不匹配，请重新登录"
        }
    }

    fun authorize(appId: String, nonce: String): String {
        require(appId.isNotBlank() && nonce.isNotBlank())
        return origin.newBuilder().addPathSegment("signin")
            .addQueryParameter("client_id", appId)
            .addQueryParameter("redirect_uri", callback)
            .addQueryParameter("state", nonce).build().toString()
    }

    // Older servers may omit state. In that case only the official web client
    // can complete the flow. Never exchange an unbound callback ourselves.
    fun result(url: String, nonce: String): Result {
        if (!owns(url)) return Result.Denied
        val parsed = url.toHttpUrlOrNull() ?: return Result.Denied
        if (parsed.encodedPath != "/v/oauth/result") return Result.Page
        if ("error" in parsed.queryParameterNames) return Result.Denied
        val states = parsed.queryParameterValues("state")
        if (states.isEmpty()) return Result.Page
        if (nonce.isBlank() || states.singleOrNull() != nonce) return Result.Denied
        val code = parsed.queryParameterValues("code").singleOrNull()
        if (code.isNullOrBlank()) return Result.Denied
        return Result.Approved(code)
    }

    sealed interface Result {
        data object Denied : Result
        data object Page : Result
        class Approved(val code: String) : Result
    }

    companion object {
        private val idPattern = Regex("[A-Za-z0-9_-]{6,30}")
        fun fnId(value: String): String? {
            val input = value.trim()
            val id = if (idPattern.matches(input)) input else {
                val u = (if ("://" in input) input else "https://$input").toHttpUrlOrNull() ?: return null
                if (u.username.isNotEmpty() || u.password.isNotEmpty() || u.port != HttpUrl.defaultPort(u.scheme)) return null
                when {
                    u.host == "5ddd.com" || u.host == "www.5ddd.com" -> u.pathSegments.firstOrNull()
                    u.host.endsWith(".fnos.net") -> u.host.removeSuffix(".fnos.net")
                    else -> null
                } ?: return null
            }
            return id.takeIf { idPattern.matches(it) && it.lowercase() !in setOf("localhost", "signin", "login") }
        }

        /** Only for entries obtained over TLS from the official FN Connect routing service. */
        fun relay(value: String): NasSignIn? {
            val input = value.trim()
            val url = (if ("://" in input) input else "https://$input").toHttpUrlOrNull() ?: return null
            if (!url.isHttps || !url.host.endsWith(".fnos.net") || url.port != 443 ||
                url.encodedPath != "/" || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.query != null || url.fragment != null) return null
            return NasSignIn(url)
        }

        fun from(value: String): NasSignIn? {
            val id = fnId(value)
            val address = if (id == null) value.trim() else "https://$id.fnos.net"
            val u = address.toHttpUrlOrNull() ?: return null
            if (!u.isHttps || u.encodedPath != "/" || u.query != null || u.fragment != null ||
                u.username.isNotEmpty() || u.password.isNotEmpty() ||
                u.host == "5ddd.com" || u.host.endsWith(".5ddd.com")) return null
            return NasSignIn(u)
        }
    }
}
