package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.*
import com.yingqiao.bridge.data.remote.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

class LanMediaLinkTest {
    @get:Rule val tmp = TemporaryFolder()
    private val domain = "movie123.fnos.net"
    private val service = "https://$domain"
    private val lan = "https://192.168.1.2:5667"
    private val payload = JSONObject("""{"fn":["movie123.fnos.net"],"ipv4":["192.168.1.2"],"port":{"httpsPort":5667}}""")
    private fun link(id: String = "movie123", url: String = lan, login: String = service,
                     active: () -> Boolean = { true }) =
        LanMediaLink.create(login,id,payload,url,SocketFactory.getDefault(),active)

    @Test fun keepsTlsHostnameButOnlyResolvesConfirmedAddress() {
        val link = checkNotNull(link())
        assertEquals("$service:5667", link.base)
        assertEquals("192.168.1.2",link.lookup(domain).single().hostAddress)
        assertThrows(UnknownHostException::class.java) { link.lookup("other.fnos.net") }
        val local = FntvHttp(link).client(false)
        val general = FntvHttp().client(false)
        assertSame(link,local.dns)
        assertSame(Dns.SYSTEM,general.dns)
        assertNotSame(local.connectionPool,general.connectionPool)
        assertSame(Proxy.NO_PROXY,local.proxy)
        assertSame(CookieJar.NO_COOKIES,local.cookieJar)
        assertEquals(general.hostnameVerifier,local.hostnameVerifier)
        assertFalse(local.followRedirects || local.followSslRedirects)
    }

    @Test fun rejectsDifferentAccountRouteAndUndeclaredTargets() {
        assertNull(link(id="other123"))
        assertNull(link(login="https://attacker.example"))
        assertNull(link(login="https://other123.fnos.net",id="other123"))
        assertNull(link { false })
        for (url in listOf("http://192.168.1.2:5667","https://192.168.1.3:5667","https://192.168.1.2:5678",
            "$lan/other","$lan?x=1","$lan#fragment","https://user@192.168.1.2:5667","https://127.0.0.1:5667")) {
            assertNull(url,link(url=url))
        }
        payload.remove("ipv4")
        assertNull(link())
    }

    @Test fun noDnsFallbackWhenNetworkOrAccountChanges() {
        var available = true
        val link = checkNotNull(link { available })
        val request = Request.Builder().url("${link.base}/v/api/v1/sys/config").build()
        assertTrue(link.allows(request))
        available = false
        assertFalse(link.allows(request))
        assertThrows(UnknownHostException::class.java) { link.lookup(domain) }
    }

    @Test fun anonymousPreflightAndEndpointScope() {
        val link = checkNotNull(link())
        val req = Request.Builder().url("${link.base}/v/api/v1/sys/config").build()
        assertFalse(link.allows(req.newBuilder().header("Authorization","not-a-token").build()))
        assertFalse(link.allows(req.newBuilder().header("Cookie","x=y").build()))
        assertFalse(link.allows(req.newBuilder().header("Host","other").build()))
        assertFalse(link.allows(req.newBuilder().url("$service/v/api/v1/user/info").build()))
        assertFalse(link.allows(req.newBuilder().url("${link.base}/v/api/v1/user/logout").build()))
        val range = req.newBuilder().url("${link.base}/v/api/v1/media/range/file-1").build()
        assertFalse(link.allows(range))
        assertTrue(link.allows(range.newBuilder().header("Range","bytes=1-4").build()))
        assertFalse(link.allows(range.newBuilder().header("Range","bytes=1-4").head().build()))
    }

    private fun resume(mismatch: Boolean) = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val size = 131072
        val original = ByteArray(size) { (it % 131).toByte() }
        val entry = DownloadEntry("movie","guid",0,"name","movie.mkv",size+4L,size.toLong(),DownloadStatus.QUEUED,0,sourceId="file")
        store.partFor(entry).writeBytes(original)
        val payload = original.copyOfRange(65536,size) + "tail".toByteArray()
        if (mismatch) payload[150]++
        val seen = AtomicInteger()
        val route = OkHttpClient.Builder().addInterceptor { chain ->
            if (chain.request().header("Range") == "bytes=65536-131075") seen.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(206).message("ok").header("Content-Range","bytes 65536-131075/131076")
                .body(payload.toResponseBody()).build()
        }.build()
        val unused = OkHttpClient.Builder().addInterceptor { error("unexpected fallback") }.build()
        val manager = DownloadManager(store,unused)
        manager.enqueue(entry,{}) {
            TransferTarget(it,"",emptyMap()) { Segment("$service:5667/v/api/v1/media/range/file",emptyMap(),"lan",route) }
        }
        val result = withTimeout(5000) { manager.entries.first { list ->
            list.single().status in listOf(DownloadStatus.DONE,DownloadStatus.FAILED) }.single() }
        assertEquals(1,seen.get())
        if (mismatch) {
            assertEquals(DownloadStatus.FAILED,result.status)
            assertArrayEquals(original, store.partFor(entry).readBytes())
        } else {
            assertEquals(DownloadStatus.DONE,result.status)
            assertArrayEquals(original + "tail".toByteArray(),store.fileFor(entry).readBytes())
        }
    }

    @Test fun exactOverlapNotWrittenTwice() { resume(false) }
    @Test fun mismatchDoesNotChangePriorBytes() { resume(true) }

    @Test fun measuresFastRangesWithoutResettingTheClock() {
        val meter = SpeedWindow()
        val baseline = 3_200_000_000L
        meter.reset(0L,baseline)
        val reports = (1L..6L).map { i -> meter.reportDue(i*250_000_000L,baseline+i*8_000_000L) }
        assertEquals(listOf(false,false,true,false,false,true), reports)
        assertEquals(32_000_000.0,meter.speed,0.01)
        meter.reset(2_000_000_000L,baseline+48_000_000L)
        assertEquals(0.0,meter.speed,0.0)
        assertFalse(meter.reportDue(2_200_000_000L,baseline+49_000_000L))
    }

    @Test(timeout=5000) fun playbackUsesOnlyTheSelectedClient() {
        val data = ByteArray(4096) { (it % 227).toByte() }
        val bound = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(206).message("ok").header("Content-Range","bytes 0-4095/4096")
                .body(data.toResponseBody()).build()
        }.build()
        val fallback = OkHttpClient.Builder().addInterceptor { error("unexpected fallback") }.build()
        PlaybackWindow(tmp.root,4096,90,fallback,
            route={ Segment("$service:5667/v/api/v1/media/range/file",emptyMap(),"lan",bound) },
            space={ 4000000000L }).use { w ->
            val result = ByteArray(4096)
            assertEquals(4096,w.readAt(0,result,0,4096))
            assertArrayEquals(data,result)
        }
    }
}
