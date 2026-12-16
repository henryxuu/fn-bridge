package com.yingqiao.bridge.data.local

import com.yingqiao.bridge.domain.model.AccountConfig
import org.json.JSONObject

/** Link cache keys only after both IDs are available from an authenticated server.
 * Never use the saved namespace as a network address or a login credential.
 */
internal object CacheIdentity {
    fun bind(account: AccountConfig, serverId: String, userId: String,
             read: (String) -> String?, write: (String, String) -> Unit): AccountConfig {
        val ids = listOf(serverId.trim(), userId.trim())
        if (ids.any { it.isBlank() || it.equals("null", true) || it == "0" }) return account
        val owner = OfflineCatalog.scope(ids[0], ids[1])
        val key = "cache.owner.$owner"
        val claim = "cache.claim." + OfflineCatalog.scope(account.domain, account.account)
        val previous = read(claim)
        val saved = read(key)?.let { runCatching { JSONObject(it) }.getOrNull() }
        // Preserve the first verified endpoint's pre-1.0.8 files in place.
        val collision = previous != null && previous != owner
        val server = saved?.optString("server")?.takeIf { it.isNotBlank() }
            ?: if (collision) "profile:$owner" else account.domain
        val user = saved?.optString("user") ?: if (collision) owner else account.account
        if (previous == null) write(claim, owner)
        if (saved == null) write(key, JSONObject().put("server", server).put("user", user).toString())
        return account.copy(cacheServer = server, cacheUser = user, serverGuid = ids[0], profileGuid = ids[1])
    }
}
