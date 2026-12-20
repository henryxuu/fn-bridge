package com.yingqiao.bridge.data.local

import com.yingqiao.bridge.domain.model.Credit
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaType
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONArray
import org.json.JSONObject

/** Per-account local catalogue. Never serialise a response, image URL or playback target. */
internal class OfflineCatalog(
    private val root: File,
    private val limit: Int = 800,
) {
    companion object {
        const val ART = "local-art:"
        const val INFO = "local-info:"
        fun scope(server: String, account: String) =
            (server.trimEnd('/') + "\u0000" + account).encodeUtf8().sha256().hex()
        private val keyPattern = Regex("[0-9a-f]{64}")
    }

    private val _revision = MutableStateFlow(0L)
    val revision = _revision.asStateFlow()
    private val art = File(root, "art")
    private fun record(guid: String) = File(root, guid.encodeUtf8().sha256().hex() + ".json")
    private fun records() = root.listFiles { f -> f.extension == "json" }.orEmpty()
    private fun image(ref: String): File? = ref.takeIf { it.startsWith(ART) }
        ?.removePrefix(ART)?.takeIf { keyPattern.matches(it) }?.let { File(art, it) }

    fun pinned(ref: String): File? = image(ref)?.takeIf { it.isFile && it.length() > 0L }

    private fun atomic(file: File, write: (File) -> Unit) {
        file.parentFile?.mkdirs()
        val temp = File.createTempFile("save-", ".tmp", file.parentFile)
        try {
            write(temp)
            check(temp.length() > 0)
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
    }

    @Synchronized fun pin(ref: String, source: File) {
        val target = image(ref) ?: return
        if (pinned(ref) != null || !source.isFile || source.length() !in 1..12L*1024*1024) return
        atomic(target) { source.copyTo(it, overwrite = true) }
        _revision.value++
    }

    private fun read(file: File): JSONObject? = runCatching { JSONObject(file.readText()) }.getOrNull()
    private fun JSONObject.strings(key: String) = optJSONArray(key)?.let { list ->
        (0 until list.length()).map { list.optString(it) }
    }.orEmpty()

    // Only the offline copy survives disk cache eviction. Use the last pinned image
    // until the replacement has been atomically published, including across restarts.
    private fun JSONObject.artwork(field: String, allowFallback: Boolean): String {
        val requested = optString(field).takeIf { image(it) != null }.orEmpty()
        if (!allowFallback || !has("${field}Fallback") || pinned(requested) != null) return requested
        return optString("${field}Fallback").takeIf { pinned(it) != null } ?: requested
    }

    private fun JSONObject.updateArtwork(field: String, key: String, old: JSONObject?) {
        val requested = key.ifBlank { old?.artwork(field, allowFallback = false).orEmpty() }
        put(field, requested)
        if (old?.optBoolean("keep") != true) return
        val previous = old.artwork(field, allowFallback = true)
        if (previous != requested && pinned(requested) == null && pinned(previous) != null) {
            put("${field}Fallback", previous)
        }
    }

    @Synchronized fun save(items: List<MediaItem>, detailed: Boolean, ref: (String) -> String) {
        fun key(path: String) = if (path.isBlank()) "" else ref(path).takeIf { image(it) != null }.orEmpty()
        for (item in items) {
            if (item.guid.isBlank() || item.title.isBlank() || item.type == MediaType.DIRECTORY) continue
            val file = record(item.guid)
            val old = read(file)
            if (!detailed && old?.optBoolean("detail") == true) continue
            val data = JSONObject().put("guid",item.guid).put("title",item.title).put("type",item.type.name)
                .put("overview",item.overview.ifBlank { old?.optString("overview").orEmpty() })
                .put("year",item.releaseDate).put("rating",item.voteAverage).put("duration",item.durationSec)
                .put("original",item.originalTitle).put("classification",item.contentRating).put("imdb",item.imdbId)
                .put("tv",item.tvTitle.ifBlank { old?.optString("tv").orEmpty() })
                .put("season",item.seasonNumber.takeIf { it > 0 } ?: old?.optInt("season") ?: 0)
                .put("episode",item.episodeNumber.takeIf { it > 0 } ?: old?.optInt("episode") ?: 0)
                .put("parent",item.parentGuid.ifBlank { old?.optString("parent").orEmpty() })
                .put("parentTitle",item.parentTitle.ifBlank { old?.optString("parentTitle").orEmpty() })
                .put("library",item.ancestorName.ifBlank { old?.optString("library").orEmpty() })
                .put("countries",JSONArray(item.countries)).put("genres",JSONArray(item.genres))
                .put("resolutions",JSONArray(item.resolutions)).put("audio",JSONArray(item.audioTypes))
                .put("detail",detailed).put("keep",old?.optBoolean("keep") == true)
            data.updateArtwork("poster", key(item.poster), old)
            data.updateArtwork("still", key(item.stillPath), old)
            val credits = JSONArray()
            item.credits.forEach {
                credits.put(JSONObject().put("name",it.name).put("role",it.role).put("photo",key(it.photo)))
            }
            // Keep attribution together with the names when refreshing partial metadata.
            val keepCredits = credits.length() == 0 && old?.has("credits") == true &&
                (!old.optBoolean("creditsFromParent") || old.optString("parent") == data.optString("parent"))
            if (keepCredits && old != null) {
                data.put("credits",old.getJSONArray("credits"))
                data.put("creditsFromParent", old.optBoolean("creditsFromParent"))
            } else {
                data.put("credits",credits)
                data.put("creditsFromParent", item.creditsFromParent)
            }
            if (item.genres.isEmpty() && old?.has("genres") == true) data.put("genres",old.getJSONArray("genres"))
            val json = data.toString()
            if (old?.toString() != json) atomic(file) { it.writeText(json) }
            else file.setLastModified(System.currentTimeMillis())
        }
        val files = records()
        if (files.size > limit) {
            var excess = files.size - limit
            for (file in files.sortedBy { it.lastModified() }) {
                if (excess <= 0) break
                if (read(file)?.optBoolean("keep") != true && file.delete()) excess--
            }
        }
        _revision.value++
    }

    @Synchronized fun keep(guid: String, value: Boolean) {
        val file = record(guid)
        val obj = read(file) ?: return
        if (obj.optBoolean("keep") != value) atomic(file) { it.writeText(obj.put("keep",value).toString()) }
    }

    @Synchronized fun prune(retained: Set<String>) {
        val valid = mutableSetOf<File>()
        records().forEach { file ->
            val obj = read(file) ?: return@forEach
            if (!obj.optBoolean("keep")) return@forEach
            val guid = obj.optString("guid")
            if (guid !in retained) keep(guid,false)
            else get(guid)?.let { movie ->
                (listOf(movie.poster,movie.stillPath) + movie.credits.map { it.photo }).mapNotNullTo(valid,::image)
            }
        }
        art.listFiles()?.filter { it.name.matches(keyPattern) && it !in valid }?.forEach { it.delete() }
    }

    @Synchronized fun get(guid: String) = read(record(guid))?.let { decode(it) }?.takeIf { it.guid == guid }
    @Synchronized fun recent() = records().sortedByDescending { it.lastModified() }.mapNotNull { file ->
        read(file)?.let { decode(it) }
    }

    /** A fallback can be displayed, but must not suppress a retry when connectivity returns. */
    @Synchronized fun requestedArtwork(guid: String) =
        read(record(guid))?.let { decode(it, allowFallback = false) }?.takeIf { it.guid == guid }

    private fun decode(j: JSONObject, allowFallback: Boolean = true): MediaItem? = runCatching {
        fun ref(s: String) = s.takeIf { image(it) != null }.orEmpty()
        val a = j.optJSONArray("credits") ?: JSONArray()
        MediaItem(guid = j.getString("guid"), title = j.getString("title"), type = MediaType.valueOf(j.getString("type")),
            originalTitle = j.optString("original"), contentRating = j.optString("classification"), imdbId = j.optString("imdb"),
            releaseDate = j.optString("year"), voteAverage = j.optString("rating"), durationSec = j.optInt("duration"),
            parentGuid = j.optString("parent"), parentTitle = j.optString("parentTitle"), ancestorName = j.optString("library"),
            tvTitle = j.optString("tv"), seasonNumber = j.optInt("season"), episodeNumber = j.optInt("episode"),
            overview = j.optString("overview"), countries = j.strings("countries"), genres = j.strings("genres"),
            resolutions = j.strings("resolutions"), audioTypes = j.strings("audio"),
            poster = j.artwork("poster", allowFallback), stillPath = j.artwork("still", allowFallback),
            creditsFromParent = j.optBoolean("creditsFromParent"),
            credits = (0 until a.length()).map { i -> a.getJSONObject(i).let {
                Credit(it.optString("name"),it.optString("role"),ref(it.optString("photo")))
            } })
    }.getOrNull()
}
