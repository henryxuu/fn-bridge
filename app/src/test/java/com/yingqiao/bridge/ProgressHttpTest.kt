package com.yingqiao.bridge

import java.net.ServerSocket
import java.net.SocketException
import kotlin.concurrent.thread
import com.yingqiao.bridge.data.download.DownloadEntry
import com.yingqiao.bridge.data.progress.Bookmark
import com.yingqiao.bridge.data.progress.ProgressBook
import com.yingqiao.bridge.data.progress.ProgressKey
import com.yingqiao.bridge.data.progress.ProgressSync
import com.yingqiao.bridge.data.progress.SessionProgress
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.data.remote.FntvHttp
import com.yingqiao.bridge.domain.model.AccountConfig
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Real HTTP transport against a local fixture. No private media, external server or real session. */
class ProgressHttpTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun cacheProgressUsesOnlyHistoryAndReadsBackTheSavedPosition() = runBlocking {
        val calls = CopyOnWriteArrayList<Pair<String, JSONObject>>()
        val time = AtomicInteger(3600)
        val server = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", 0)) }
        val info = "/v/api/v1/play/info"
        val record = "/v/api/v1/play/record"
        val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                val client = try { server.accept() } catch (_: SocketException) { break }
                client.use { socket ->
                    socket.soTimeout = 3000
                    val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    val path = input.readLine().split(" ")[1]
                    var length = 0
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toInt()
                    }
                    val body = JSONObject(String(CharArray(length) { input.read().toChar() }))
                    calls.add(path to body)
                    if (path == record) time.set(body.getInt("ts"))
                    val data = JSONObject().put("guid", "film").put("media_guid", "cut")
                        .put("duration", 7200).put("ts", time.get()).put("audio_guid", "original")
                    val bytes = JSONObject().put("code", 0).put("data", data).toString().toByteArray()
                    val header = "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: ${bytes.size}\r\n\r\n"
                    socket.getOutputStream().apply { write(header.toByteArray()); write(bytes); flush() }
                }
            }
        }
        try {
            val owner = AccountConfig("viewer", "http://127.0.0.1:" + server.localPort, "fixture",
                serverGuid = "server", profileGuid = "profile")
            val api = FntvApi(FntvHttp(), owner.domain, owner.token)
            val key = ProgressKey(DownloadEntry.idOf(owner.domain, owner.account, "film", "cut"), "film", "cut")
            val initial = Bookmark(key, 1200, 7200)
            var connected = true
            val service = SessionProgress(owner, api) { connected }
            val sync = ProgressSync(ProgressBook(tmp.root), { true }) { _, _ -> }
            assertEquals(3600, sync.reconcile(initial, service).seconds)
            connected = false
            sync.remember(key, 5400, 7200, false)
            sync.reconcile(initial, service)
            assertEquals(listOf(info), calls.map { it.first })
            connected = true
            sync.reconcile(initial, service)
            assertEquals(listOf(info, info, record, info), calls.map { it.first })
            assertFalse(calls.first().second.has("media_guid"))
            val payload = calls[2].second
            assertEquals("film", payload.getString("item_guid"))
            assertEquals("cut", payload.getString("media_guid"))
            assertEquals("original", payload.getString("audio_guid"))
            assertFalse(payload.has("play_link"))
            assertEquals(5400, time.get())
            assertEquals(5400, sync.book.get(key)?.base)
            assertTrue(sync.book.pending.value.isEmpty())
            val other = SessionProgress(owner.copy(token = "another"), api) { true }
            assertFalse(other.active(key))
        } finally {
            server.close()
            worker.join(3000)
        }
    }
}
