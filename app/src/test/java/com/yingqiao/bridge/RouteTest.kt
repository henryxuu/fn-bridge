package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.*
import com.yingqiao.bridge.data.remote.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RouteTest {
    @get:Rule val tmp = TemporaryFolder()
    @Test fun filterAndOrder() {
        val payload = JSONObject("""{"ipv4":["10.1.2.3","192.168.3.4"],"port":{"httpsPort":8443},
            "fn":["sample.fnos.net"],"ddns":["https://media.example","http://plain.example"]}""")
        val endpoints = FntvHttp.parseFnConnectCandidates("sample", payload)
        assertEquals(listOf("https://10.1.2.3:8443", "https://media.example"),
            RoutePolicy.candidates(endpoints.reversed()) { it == "10.1.2.3" })
        assertEquals(listOf("https://media.example"), RoutePolicy.candidates(endpoints) { false })
    }

    @Test fun relayWhenCertificateCandidatesMissing() {
        val candidates = listOf("http://10.1.2.3:5666", "https://localhost", "https://127.0.0.1",
            "https://169.254.1.2", "https://other.fnos.net", "https://user@server.example",
            "https://server.example/other", "https://[::1]", "https://server.example?key=1")
            .map { FnConnectCandidate(it, false, 100) }
        assertTrue(RoutePolicy.candidates(candidates) { true }.isEmpty())
    }

    @Test fun exactGuidOnly() {
        assertFalse(RoutePolicy.verified("", ""))
        assertFalse(RoutePolicy.verified("null", "null"))
        assertFalse(RoutePolicy.verified("nas-1", "nas-2"))
        assertFalse(RoutePolicy.verified("nas-1", null))
        assertTrue(RoutePolicy.verified("nas-1", "nas-1"))
    }

    @Test fun speedUsesDeltaSinceResumeAndResetsOnChange() {
        val meter = SpeedWindow()
        meter.reset(0, 5_000_000_000)
        meter.sample(2_000_000_000L, 5_001_000_000)
        assertEquals(500000.0, meter.speed, 0.01)
        val desc = TransferRate("movie","relay",meter.speed,9_000_000_000).description()
        assertTrue(desc.contains("500 KB/s") && desc.contains("5 小时"))
        meter.reset(3_000_000_000L, 5_001_000_000)
        assertEquals(0.0, meter.speed, 0.01)
    }

    @Test fun handoverPreservesRangeAndNeverFollowsRedirect() {
        val store = DownloadStore(tmp.newFolder())
        val item = DownloadEntry("id","movie",0,"m","m.mkv",6,0,DownloadStatus.QUEUED,0,sourceId = "source")
        store.partFor(item).writeText("ab")
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        var direct = true
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            seen.add("${req.url.host} ${req.header("Range")} ${req.header("X-Line")}")
            val res = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("mock")
            when (seen.size) {
                1 -> res.code(206).header("Content-Range","bytes 0-3/6").body("abcd".toResponseBody())
                2 -> res.code(302).header("Location","http://not-allowed.example/").body("".toResponseBody())
                else -> res.code(206).header("Content-Range","bytes 0-5/6").body("abcdef".toResponseBody())
            }.build()
        }.build()
        val manager = DownloadManager(store, client)
        manager.enqueue(item, {}) {
            TransferTarget(it, "", emptyMap()) {
                if (direct) Segment("https://lan.example/file",mapOf("X-Line" to "a"),"local") { direct = false }
                else Segment("https://relay.example/file",mapOf("X-Line" to "b"),"relay")
            }
        }
        runBlocking { withTimeout(5000) { manager.entries.first { it.firstOrNull()?.status == DownloadStatus.DONE } } }
        // Check the retained bytes at startup and again on handover, not between consecutive ranges.
        assertEquals(listOf("lan.example bytes=0-5 a","lan.example bytes=4-5 a","relay.example bytes=0-5 b"), seen)
        assertEquals("abcdef", store.fileFor(item).readText())
    }
}
