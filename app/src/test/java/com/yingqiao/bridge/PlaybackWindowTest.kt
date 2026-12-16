package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.Segment
import com.yingqiao.bridge.data.download.TransferGate
import com.yingqiao.bridge.data.remote.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean

class PlaybackWindowTest {
    @get:Rule val temp = TemporaryFolder()
    private val bytes = ByteArray(123457) { ((it * 53 + it / 103) % 239).toByte() }
    private val requests = CopyOnWriteArrayList<Pair<Int,Int>>()
    private val relay = Segment("https://relay.example/play", emptyMap(), "relay")
    private fun response(req: Request, code: Int, payload: ByteArray, range: String, tag: String): Response =
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("test")
            .header("Content-Range", range).header("ETag",tag).body(payload.toResponseBody()).build()

    private fun wrap(prefix: () -> SavedPrefix? = { null }, route: () -> Segment = { relay },
                     space: () -> Long = { 4_000_000_000L }, ahead: Long = 8192, chunk: Long = 2048,
                     gate: TransferGate = TransferGate(),
                     intercept: (Request,Int,Int) -> Response? = {_,_,_->null}): PlaybackWindow {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val (first,last) = req.header("Range")!!.substringAfter('=').split('-').map { it.toInt() }
            requests.add(first to last)
            intercept(req, first, last) ?: response(req,206,bytes.copyOfRange(first,last+1),
                "bytes $first-$last/${bytes.size}","\"v1\"")
        }.build()
        return PlaybackWindow(temp.root, bytes.size.toLong(), 1800, client, route, prefix, space, ahead, chunk, gate)
    }

    private fun verify(w: PlaybackWindow, p: Int, count: Int) {
        val result = ByteArray(count)
        var i = 0
        while (i < count) {
            val n = w.readAt((p+i).toLong(), result, i, minOf(657,count-i))
            assertTrue(n > 0)
            i += n
        }
        assertArrayEquals(bytes.copyOfRange(p,p+count),result)
    }

    @Test(timeout=5000) fun lostNetworkCanReadPrefixThenContinueAtExactBoundary() {
        val gate = TransferGate()
        gate.networkChanged(false)
        val part = temp.newFile()
        part.writeBytes(bytes.copyOfRange(0,5120))
        wrap(prefix = { SavedPrefix(part,5120,"\"v1\"") }, gate = gate).use { w ->
            verify(w,0,5120)
            assertTrue(requests.isEmpty())
            assertFalse(w.info().needsNetwork)
            assertEquals(0L,w.info().receivedBps)
            gate.networkChanged(true)
            verify(w,5120,4000)
            assertEquals(5120,requests.first().first)
        }
    }

    @Test(timeout=5000) fun networkChangeReopensSameRangeWithoutMarkingDirectRouteBad() {
        val gate = TransferGate()
        val switched = AtomicBoolean()
        val failed = AtomicBoolean()
        val direct = Segment("https://direct.example/play",emptyMap(),"direct"){ failed.set(true) }
        wrap(route={ if (switched.get()) relay else direct },gate=gate) { req,_,_ ->
            if (switched.compareAndSet(false,true)) {
                gate.networkChanged(true)
                throw IOException("old network gone")
            }
            check(req.url.host == "relay.example")
            null
        }.use { w -> verify(w,0,4000) }
        assertEquals(requests[0],requests[1])
        assertFalse(failed.get())
    }

    @Test(timeout=5000) fun capWrapsSeeksAndReclaims() {
        wrap().use { w ->
            verify(w,0,29003)
            assertTrue(w.info().limit <= 8192*4/3)
            verify(w,87000,2007)
            verify(w,13,60000)
            verify(w,bytes.size-42,42)
            assertEquals(-1,w.readAt(bytes.size.toLong(),ByteArray(1),0,1))
            assertTrue(temp.root.listFiles()!!.isEmpty())
        }
        assertTrue(temp.root.listFiles()!!.isEmpty())
        assertEquals(384 * PlaybackWindow.MIB,PlaybackWindow.lookAhead(84_000_000_000L,4500))
        assertEquals(90_000_000L,PlaybackWindow.lookAhead(7_200_000_000L,7200))
    }

    @Test(timeout=5000) fun servesAheadDuringStallAndReusesBackSeek() {
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        wrap { _, first, _ ->
            if (first == 4096) { reached.countDown();release.await(3,TimeUnit.SECONDS) }
            null
        }.use { w ->
            verify(w,0,1)
            assertTrue(reached.await(1,TimeUnit.SECONDS))
            verify(w,1,4095)
            verify(w,1024,2000)
            assertEquals(3,requests.size)
            release.countDown()
            verify(w,4096,500)
        }
    }

    @Test(timeout=5000) fun seeksDiscardStaleResponseAndCancelWorkOnClose() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val w = wrap { _, first, _ ->
            if (first == 2048) { started.countDown();release.await(1,TimeUnit.SECONDS) }
            null
        }
        w.use {
            verify(it,0,1)
            assertTrue(started.await(1,TimeUnit.SECONDS))
            val waiter = kotlin.concurrent.thread { Thread.sleep(50); release.countDown() }
            verify(it,90100,1200)
            waiter.join()
        }
        assertThrows(IOException::class.java) { w.readAt(0,ByteArray(1),0,1) }
    }

    @Test(timeout=5000) fun readsVerifiedPrefixThenUsesOnlyMissingBytes() {
        val part = temp.newFile("offline.part")
        part.writeBytes(bytes.copyOfRange(0,8000))
        wrap(prefix = { SavedPrefix(part, 5500,"\"v1\"") }) { req,_,_ ->
            if (req.header("If-Range") != "\"v1\"") throw IOException("no validator")
            null
        }.use { verify(it,0,16000) }
        assertEquals(5500, requests.first().first)
        assertArrayEquals(bytes.copyOfRange(0,8000), part.readBytes())
    }

    @Test(timeout=5000) fun recoverOnSameByteAfterDropAndReturnToRelay() {
        val direct = AtomicBoolean(true)
        val count = AtomicInteger(0)
        val local = Segment("https://lan.example/file",emptyMap(),"local") { direct.set(false) }
        wrap(route = { if (direct.get()) local else relay }) { req,first,_ ->
            if (first == 2048 && count.getAndIncrement() == 0)
                throw IOException("link lost")
            if (first == 2048 && req.url.host != "relay.example") throw IOException("wrong route")
            null
        }.use { verify(it,0,23000) }
        assertEquals(listOf(0,2048,2048),requests.take(3).map { it.first })
        assertFalse(direct.get())
    }

    @Test(timeout=5000) fun rejectChangedIdentityAndBadOffsets() {
        for (wrongTag in listOf(false,true)) {
            requests.clear()
            wrap { req,first,last ->
                if (first == 0) null else response(req,206,bytes.copyOfRange(first,last+1),
                    "bytes ${if (wrongTag) first else first+1}-$last/${bytes.size}",
                    if (wrongTag) "\"v2\"" else "\"v1\"")
            }.use { w ->
                verify(w,0,2048)
                assertThrows(IOException::class.java) { w.readAt(2048,ByteArray(1),0,1) }
                assertEquals(2, requests.size)
            }
        }
    }

    @Test(timeout=5000) fun bypassInsufficientSpaceAndRangeIgnoringServer() {
        assertThrows(BypassWindow::class.java) { wrap(space = { 123L }) }
        assertTrue(requests.isEmpty())
        wrap { req,_,_ -> response(req,200,bytes,"","") }.use { w ->
            assertThrows(BypassWindow::class.java) { w.readAt(0,ByteArray(1),0,1) }
        }
    }

    @Test fun routeDiagnosticAndCooldown() {
        assertTrue(isCertificateFailure(javax.net.ssl.SSLHandshakeException("failure").apply {
            initCause(java.security.cert.CertificateException("untrusted"))
        }))
        assertFalse(isCertificateFailure(java.net.SocketTimeoutException()))
        assertEquals(RouteIssue.CERTIFICATE, RoutePolicy.preflight("id",HttpOutcome(certificateFailure = true)))
        assertEquals(RouteIssue.UNAVAILABLE, RoutePolicy.preflight("id",HttpOutcome(httpCode = 302)))
        val valid = HttpOutcome(httpCode=200, body="""{"code":0,"data":{"server_guid":"id"}}""")
        assertEquals(RouteIssue.IDENTITY, RoutePolicy.preflight("different",valid))
        assertNull(RoutePolicy.preflight("id",valid))
        assertFalse(RoutePolicy.shouldProbe(true,true,500000,true))
        assertFalse(RoutePolicy.shouldProbe(false,false,500000,true))
        assertFalse(RoutePolicy.shouldProbe(true,false,20000,true))
        assertTrue(RoutePolicy.shouldProbe(true,false,30000,true))
        assertFalse(RoutePolicy.shouldProbe(true,false,30000,false))
        assertTrue(RoutePolicy.shouldProbe(true,false,300000,false))
    }
    @Test(timeout=11000) fun networkMayRecoverBeforeBufferedBytesRunOut() {
        val drops = AtomicInteger()
        val restored = CountDownLatch(1)
        wrap { _,first,_ ->
            if (first == 2048) {
                if (drops.incrementAndGet() <= 5) throw IOException("connection lost")
                restored.countDown()
            }
            null
        }.use { w ->
            verify(w,0,1)
            assertTrue(restored.await(9,TimeUnit.SECONDS))
            verify(w,1,7000)
        }
    }

    @Test(timeout=4000) fun lowSpaceWhileWatchingSwitchesOffWindow() {
        val space = java.util.concurrent.atomic.AtomicLong(4_000_000_000L)
        wrap(space = { space.get() }) { _,_,_ -> space.set(2000); null }.use { w ->
            verify(w,0,2048)
            assertThrows(BypassWindow::class.java) { w.readAt(2048,ByteArray(1),0,1) }
        }
    }
}
