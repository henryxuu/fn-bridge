package com.yingqiao.bridge.data.local

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.yingqiao.bridge.domain.model.AccountConfig
import com.yingqiao.bridge.domain.model.LoginHistoryItem
import com.yingqiao.bridge.domain.model.SubtitleSettings
import com.yingqiao.bridge.domain.model.CinemaLight
import com.yingqiao.bridge.domain.model.CinemaRoom
import com.yingqiao.bridge.domain.model.CinemaSeat
import com.yingqiao.bridge.domain.model.CinemaSettings
import com.yingqiao.bridge.domain.model.VrHudPosition
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists the active account and login history.
 *
 * Persist session tokens only with a working Android Keystore. History never includes secrets.
 */
class ConfigStore(context: Context) {
    private val appContext = context.applicationContext
    private var secure = true
    private val prefs: SharedPreferences = createSecurePreferences()
    init {
        // Retire secrets left by previous versions, while keeping the encrypted active session.
        appContext.getSharedPreferences(FALLBACK_PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_ACCOUNT).remove(KEY_HISTORY).remove(KEY_TRUSTED).apply()
        if (prefs.contains(KEY_HISTORY)) writeHistory(loadHistory())
        prefs.edit().remove(KEY_TRUSTED).apply()
    }

    private fun createSecurePreferences(): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                appContext,
                SECURE_PREFS,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (error: Throwable) {
            secure = false
            Log.e(TAG, "Keystore unavailable; session remains in memory", error)
            appContext.getSharedPreferences(FALLBACK_PREFS, Context.MODE_PRIVATE)
        }
    }

    fun loadAccount(): AccountConfig? {
        if (!secure) return null
        val raw = prefs.getString(KEY_ACCOUNT, null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            AccountConfig(
                account = json.optString("account"),
                domain = json.optString("domain"),
                token = json.optString("token"),
                accessCode = json.optString("accessCode"),
                accessCookie = json.optString("accessCookie"),
                useHttps = json.optBoolean("useHttps"),
                isFnConnect = json.optBoolean("isFnConnect"),
                displayName = json.optString("displayName"),
                serverName = json.optString("serverName"),
                cacheServer = json.optString("cacheServer").ifBlank { json.optString("domain") },
                cacheUser = json.optString("cacheUser").ifBlank { json.optString("account") },
            )
        }.getOrNull()?.takeIf { it.domain.isNotBlank() }
    }

    /** Resolve only after this endpoint has authenticated. This map never supplies a request URL. */
    @Synchronized
    fun identify(account: AccountConfig, serverId: String, userId: String): AccountConfig {
        if (!secure) return account
        return CacheIdentity.bind(account, serverId, userId, { prefs.getString(it, null) }) { id, value ->
            prefs.edit().putString(id, value).apply()
        }
    }

    fun saveAccount(account: AccountConfig) {
        if (!secure) return
        val json = JSONObject()
            .put("account", account.account)
            .put("domain", account.domain)
            .put("token", account.token)
            .put("accessCode", account.accessCode)
            .put("accessCookie", account.accessCookie)
            .put("useHttps", account.useHttps)
            .put("isFnConnect", account.isFnConnect)
            .put("displayName", account.displayName)
            .put("serverName", account.serverName)
            .put("cacheServer", account.cacheServer)
            .put("cacheUser", account.cacheUser)
        prefs.edit().putString(KEY_ACCOUNT, json.toString()).apply()
    }

    var lightBrowser: Boolean
        get() = prefs.getBoolean("light_browser", true)
        set(value) { prefs.edit().putBoolean("light_browser", value).apply() }

    var offlineMode: Boolean
        get() = secure && prefs.getBoolean("offline_only", false)
        set(value) { if (secure) prefs.edit().putBoolean("offline_only", value).apply() }

    fun clearAccount() {
        prefs.edit().remove(KEY_ACCOUNT).remove("offline_only").apply()
    }

    fun loadHistory(): List<LoginHistoryItem> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val json = array.optJSONObject(index) ?: continue
                    add(
                        LoginHistoryItem(
                            domain = json.optString("domain"),
                            account = json.optString("account"),
                            password = "",
                            accessCode = "",
                            useHttps = json.optBoolean("useHttps"),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun addHistory(item: LoginHistoryItem) {
        val current = loadHistory().filterNot { it.domain == item.domain && it.account == item.account }
        writeHistory((listOf(item) + current).take(HISTORY_LIMIT))
    }

    fun deleteHistory(domain: String, account: String) {
        val updated = loadHistory().filterNot { it.domain == domain && it.account == account }
        writeHistory(updated)
        if (domain == getLastBaseUrl()) setLastBaseUrl(updated.firstOrNull()?.domain.orEmpty())
    }

    fun clearHistory() {
        writeHistory(emptyList())
        setLastBaseUrl("")
    }

    private fun writeHistory(items: List<LoginHistoryItem>) {
        val array = JSONArray()
        items.forEach { entry ->
            array.put(
                JSONObject()
                    .put("domain", entry.domain)
                    .put("account", entry.account)
                    .put("useHttps", entry.useHttps),
            )
        }
        prefs.edit().putString(KEY_HISTORY, array.toString()).apply()
    }

    // ---- Playback preferences (not credentials) --------------------------

    fun getPlayerVolume(): Float =
        prefs.getFloat(KEY_VOLUME, 0.7f).coerceIn(0f, 1f)

    fun setPlayerVolume(value: Float) {
        prefs.edit().putFloat(KEY_VOLUME, value.coerceIn(0f, 1f)).apply()
    }

    fun getPlayerBrightness(): Float =
        prefs.getFloat(KEY_BRIGHTNESS, 1.0f).coerceIn(0.25f, 1.60f)

    fun setPlayerBrightness(value: Float) {
        prefs.edit().putFloat(KEY_BRIGHTNESS, value.coerceIn(0.25f, 1.60f)).apply()
    }

    fun getAmbientLightEnabled(): Boolean = prefs.getBoolean(KEY_AMBIENT_LIGHT, true)

    fun setAmbientLightEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AMBIENT_LIGHT, enabled).apply()
    }

    fun getHdrBrightness(): Float =
        prefs.getFloat(KEY_HDR_BRIGHTNESS, 0.5f).coerceIn(0f, 1f)

    fun setHdrBrightness(value: Float) {
        prefs.edit().putFloat(KEY_HDR_BRIGHTNESS, value.coerceIn(0f, 1f)).apply()
    }

    fun getVideoSaturation(): Float =
        prefs.getFloat(KEY_VIDEO_SATURATION, 0.5f).coerceIn(0f, 1f)

    fun setVideoSaturation(value: Float) {
        prefs.edit().putFloat(KEY_VIDEO_SATURATION, value.coerceIn(0f, 1f)).apply()
    }

    fun getVideoContrast(): Float =
        prefs.getFloat(KEY_VIDEO_CONTRAST, 0.5f).coerceIn(0f, 1f)

    fun setVideoContrast(value: Float) {
        prefs.edit().putFloat(KEY_VIDEO_CONTRAST, value.coerceIn(0f, 1f)).apply()
    }

    fun getHighNitsClip(): Int =
        prefs.getInt(KEY_HIGH_NITS_CLIP, 0).coerceIn(0, 3)

    fun setHighNitsClip(value: Int) {
        prefs.edit().putInt(KEY_HIGH_NITS_CLIP, value.coerceIn(0, 3)).apply()
    }

    fun getSubtitleSettings() = SubtitleSettings(
        heightPercent = prefs.getInt(KEY_SUBTITLE_HEIGHT, SubtitleSettings.DEFAULT_HEIGHT),
        delayMs = prefs.getInt(KEY_SUBTITLE_DELAY_MS, 0),
        fontSizePercent = prefs.getInt(KEY_SUBTITLE_FONT_SIZE, SubtitleSettings.DEFAULT_FONT_SIZE),
    ).bounded()

    fun setSubtitleSettings(settings: SubtitleSettings) {
        prefs.edit()
            .putInt(KEY_SUBTITLE_HEIGHT, settings.heightPercent)
            .putInt(KEY_SUBTITLE_DELAY_MS, settings.delayMs)
            .putInt(KEY_SUBTITLE_FONT_SIZE, settings.fontSizePercent)
            .apply()
    }

    fun getSubtitle3DDistance(): Float =
        prefs.getFloat(KEY_SUBTITLE_3D_DISTANCE, 0.5f).coerceIn(0f, 1f)

    fun setSubtitle3DDistance(value: Float) {
        prefs.edit().putFloat(KEY_SUBTITLE_3D_DISTANCE, value.coerceIn(0f, 1f)).apply()
    }

    // Separate from legacy screen scale, window lighting, and VR position. Never store eye pose.
    fun getCinemaSettings(): CinemaSettings = CinemaSettings(
        room = CinemaRoom.entries.firstOrNull { it.name == prefs.getString("hall_v2_room", null) } ?: CinemaRoom.DARK,
        seat = CinemaSeat.entries.firstOrNull { it.name == prefs.getString("hall_v2_seat", null) } ?: CinemaSeat.MIDDLE,
        light = CinemaLight.entries.firstOrNull { it.name == prefs.getString("hall_v2_light", null) } ?: CinemaLight.SOFT,
        curved = prefs.getBoolean("hall_v2_curved", false),
        widthPercent = prefs.getInt("hall_v2_width", 100),
    ).bounded()

    fun setCinemaSettings(value: CinemaSettings) {
        prefs.edit()
            .putString("hall_v2_room", value.room.name)
            .putString("hall_v2_seat", value.seat.name)
            .putString("hall_v2_light", value.light.name)
            .putBoolean("hall_v2_curved", value.curved)
            .putInt("hall_v2_width", value.widthPercent)
            .apply()
    }

    fun getVrFov(): Float =
        prefs.getFloat(KEY_VR_FOV_V2, 180f).coerceIn(90f, 180f)

    fun setVrFov(value: Float) {
        prefs.edit().putFloat(KEY_VR_FOV_V2, value.coerceIn(90f, 180f)).apply()
    }

    fun getVrScreenDistance(): Float =
        prefs.getFloat(KEY_VR_SCREEN_DISTANCE, 20f).coerceIn(5f, 30f)

    fun setVrScreenDistance(value: Float) {
        prefs.edit().putFloat(KEY_VR_SCREEN_DISTANCE, value.coerceIn(5f, 30f)).apply()
    }

    fun getVrHudPosition(): VrHudPosition {
        val home = VrHudPosition.Home
        val position = if (prefs.contains(KEY_VR_HUD_POSITION_Z)) {
            VrHudPosition(
                prefs.getFloat(KEY_VR_HUD_POSITION_X, home.x),
                prefs.getFloat(KEY_VR_HUD_POSITION_Y, home.y),
                prefs.getFloat(KEY_VR_HUD_POSITION_Z, home.z),
            )
        } else {
            VrHudPosition.fromLegacy(
                prefs.getFloat(KEY_VR_HUD_X, 0f),
                prefs.getFloat(KEY_VR_HUD_OFFSET, 0f),
            )
        }
        return position.takeIf { it.isFinite } ?: home
    }

    fun setVrHudPosition(position: VrHudPosition) {
        if (!position.isFinite) return
        prefs.edit()
            .putFloat(KEY_VR_HUD_POSITION_X, position.x)
            .putFloat(KEY_VR_HUD_POSITION_Y, position.y)
            .putFloat(KEY_VR_HUD_POSITION_Z, position.z)
            .apply()
    }

    fun getAutoSkip(): Boolean = prefs.getBoolean(KEY_AUTO_SKIP, true)

    fun setAutoSkip(value: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_SKIP, value).apply()
    }

    fun getForceHevcToH264(): Boolean = prefs.getBoolean(KEY_FORCE_HEVC_H264, false)

    fun setForceHevcToH264(value: Boolean) {
        prefs.edit().putBoolean(KEY_FORCE_HEVC_H264, value).apply()
    }

    fun getForceSdr(): Boolean = prefs.getBoolean(KEY_FORCE_SDR, true)

    fun setForceSdr(value: Boolean) {
        prefs.edit().putBoolean(KEY_FORCE_SDR, value).apply()
    }

    fun getDecoderMode(): String = prefs.getString(KEY_DECODER_MODE, "HARDWARE") ?: "HARDWARE"

    fun setDecoderMode(value: String) {
        prefs.edit().putString(KEY_DECODER_MODE, value).apply()
    }

    fun getShowVideoDetails(): Boolean = prefs.getBoolean(KEY_SHOW_VIDEO_DETAILS, false)

    fun setShowVideoDetails(value: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_VIDEO_DETAILS, value).apply()
    }

    fun getDolbyVision(): Boolean = prefs.getBoolean(KEY_DOLBY_VISION, false)

    fun setDolbyVision(value: Boolean) {
        prefs.edit().putBoolean(KEY_DOLBY_VISION, value).apply()
    }

    fun getPreferredFormat(): String = prefs.getString(KEY_FORMAT, "AUTO") ?: "AUTO"

    fun setPreferredFormat(value: String) {
        prefs.edit().putString(KEY_FORMAT, value).apply()
    }

    fun getDepthModel(): String? = prefs.getString(KEY_DEPTH_MODEL, null)

    fun setDepthModel(value: String) {
        prefs.edit().putString(KEY_DEPTH_MODEL, value).apply()
    }

    fun getStereo3DLevel(): String = prefs.getString(KEY_STEREO_3D_LEVEL, "STANDARD") ?: "STANDARD"

    fun setStereo3DLevel(value: String) {
        prefs.edit().putString(KEY_STEREO_3D_LEVEL, value).apply()
    }

    fun getSuperResolutionMode(): String = prefs.getString(KEY_SUPER_RES_MODE, "OFF") ?: "OFF"

    fun setSuperResolutionMode(value: String) {
        prefs.edit().putString(KEY_SUPER_RES_MODE, value).apply()
    }

    fun getUseNasLocal(): Boolean = prefs.getBoolean(KEY_NAS_LOCAL, false)

    fun setUseNasLocal(value: Boolean) {
        prefs.edit().putBoolean(KEY_NAS_LOCAL, value).apply()
    }

    fun getLastBaseUrl(): String = prefs.getString(KEY_LAST_BASE, "") ?: ""

    fun setLastBaseUrl(value: String) {
        prefs.edit().putString(KEY_LAST_BASE, value).apply()
    }

    fun getTrustedHosts(): Set<String> {
        val raw = prefs.getString(KEY_TRUSTED, "") ?: ""
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    fun trustHost(host: String) {
        val updated = getTrustedHosts() + host
        prefs.edit().putString(KEY_TRUSTED, updated.joinToString(",")).apply()
    }

    companion object {
        private const val TAG = "ConfigStore"
        private const val SECURE_PREFS = "fntv_secure_config"
        private const val FALLBACK_PREFS = "fntv_private_config"
        private const val HISTORY_LIMIT = 12
        private const val KEY_ACCOUNT = "account_v1"
        private const val KEY_HISTORY = "login_history_v1"
        private const val KEY_VOLUME = "player_volume"
        private const val KEY_BRIGHTNESS = "player_brightness"
        private const val KEY_AMBIENT_LIGHT = "player_ambient_light"
        private const val KEY_HDR_BRIGHTNESS = "player_hdr_brightness"
        private const val KEY_VIDEO_SATURATION = "player_video_saturation"
        private const val KEY_VIDEO_CONTRAST = "player_video_contrast"
        private const val KEY_HIGH_NITS_CLIP = "player_high_nits_clip"
        private const val KEY_SUBTITLE_3D_DISTANCE = "player_subtitle_3d_distance"
        private const val KEY_SUBTITLE_HEIGHT = "player_subtitle_height_percent"
        private const val KEY_SUBTITLE_DELAY_MS = "player_subtitle_delay_ms"
        private const val KEY_SUBTITLE_FONT_SIZE = "player_subtitle_font_size_percent"
        private const val KEY_VR_FOV = "player_vr_fov"
        private const val KEY_VR_FOV_V2 = "player_vr_fov_v2"
        private const val KEY_VR_SCREEN_DISTANCE = "player_vr_screen_distance"
        private const val KEY_VR_HUD_OFFSET = "player_vr_hud_offset"
        private const val KEY_VR_HUD_X = "player_vr_hud_x"
        private const val KEY_VR_HUD_POSITION_X = "player_vr_hud_position_x"
        private const val KEY_VR_HUD_POSITION_Y = "player_vr_hud_position_y"
        private const val KEY_VR_HUD_POSITION_Z = "player_vr_hud_position_z"
        private const val KEY_AUTO_SKIP = "player_auto_skip"
        private const val KEY_FORCE_HEVC_H264 = "player_force_hevc_h264"
        private const val KEY_FORCE_SDR = "player_force_sdr"
        private const val KEY_DECODER_MODE = "player_decoder_mode"
        private const val KEY_SHOW_VIDEO_DETAILS = "player_show_video_details"
        private const val KEY_DOLBY_VISION = "player_dolby_vision"
        private const val KEY_FORMAT = "player_format"
        private const val KEY_STEREO_3D_LEVEL = "player_stereo_3d_level"
        private const val KEY_DEPTH_MODEL = "player_depth_model"
        private const val KEY_SUPER_RES_MODE = "player_super_res_mode"
        private const val KEY_NAS_LOCAL = "player_nas_local"
        private const val KEY_LAST_BASE = "last_base_url"
        private const val KEY_TRUSTED = "trusted_hosts"
    }
}
