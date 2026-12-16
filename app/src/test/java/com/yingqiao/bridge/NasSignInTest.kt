package com.yingqiao.bridge

import com.yingqiao.bridge.data.remote.NasSignIn
import com.yingqiao.bridge.data.remote.NasSignIn.Result.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class NasSignInTest {
    private val nas = requireNotNull(NasSignIn.from("example01"))
    private val callback = "https://example01.fnos.net/v/oauth/result"

    @Test fun fnIdAndBrowserLinksHaveIdenticalHttpsDestination() {
        for (value in listOf("example01", "5ddd.com/example01", "https://5ddd.com/example01/v",
            "example01.fnos.net", "https://example01.fnos.net/login?redirect=foo")) {
            assertEquals("https://example01.fnos.net", NasSignIn.from(value)?.base)
        }
    }

    @Test fun partialIdAndLocalAddressesAreNotConnectIds() {
        for (input in listOf("", "localhost", "abc", "10.0.0.1", "a.b.fnos.net", "5ddd.com/signin",
            "example01.fnos.net.example.org", "https://u:p@example01.fnos.net")) {
            assertNull(NasSignIn.fnId(input))
        }
    }

    @Test fun customHttpsUsesExactPort() {
        val local = requireNotNull(NasSignIn.from("https://nas.example.org:5667"))
        assertTrue(local.owns("https://nas.example.org:5667/signin"))
        assertFalse(local.owns("https://nas.example.org/signin"))
        assertNull(NasSignIn.from("http://nas.example.org:5666"))
        assertNull(NasSignIn.from("https://u:p@nas.example.org"))
        assertNull(NasSignIn.from("https://nas.example.org/?code=a"))
    }

    @Test fun appIdCannotOverrideRedirectOrNonce() {
        val url = nas.authorize("media&state=other", "random").toHttpUrl()
        assertEquals("/signin", url.encodedPath)
        assertEquals(callback, url.queryParameter("redirect_uri"))
        assertEquals("media&state=other", url.queryParameter("client_id"))
        assertEquals(listOf("random"), url.queryParameterValues("state"))
    }

    @Test fun originBoundCallback() {
        val r = nas.result("$callback?state=nonce&code=one%2Btwo", "nonce")
        assertEquals("one+two", (r as Approved).code)
    }

    @Test fun refuseHttpAndUnrelatedHosts() {
        for (host in listOf("http://example01.fnos.net", "https://another.fnos.net",
            "https://example01.fnos.net:5667", "https://example01.fnos.net.example.org",
            "https://user@example01.fnos.net", "javascript:void(0)", "file:///tmp")) {
            assertSame(Denied, nas.result("$host/v/oauth/result?code=x&state=n", "n"))
        }
    }

    @Test fun otherPagesCannotTriggerExchange() {
        assertSame(Page, nas.result(nas.base + "/login?next=/v/oauth/result&code=x&state=n", "n"))
        assertSame(Page, nas.result(nas.base + "/otp", "n"))
        assertSame(Page, nas.result("$callback?code=legacy", "n"))
    }

    @Test fun cancelledOrStaleOrAmbiguousAuthorizationFailsClosed() {
        for (query in listOf("state=stale&code=x","state=n&error=denied","state=n&code=x&code=y",
            "state=n&state=n&code=z","state=n&code=","state=n")) {
            assertSame(Denied, nas.result("$callback?$query", "n"))
        }
    }

    @Test fun onlySecureOfficialRelayOrigins() {
        assertEquals("https://example02.fnos.net", NasSignIn.relay("example02.fnos.net:443")?.base)
        for (raw in listOf("http://example02.fnos.net", "https://example02.fnos.net:5667",
            "user@ex.fnos.net", "fakefnos.net", "ex.fnos.net.example.org",
            "https://ex.fnos.net/path", "ex.fnos.net?redirect=other","192.168.0.1")) {
            assertNull(raw, NasSignIn.relay(raw))
        }
    }

    @Test fun errorsDistinguishGatewayAndAuthorizationWithoutLeakingQueries() {
        val notices = listOf("https://5ddd.com/example01", "https://other.fnos.net",
            "https://nas.example.org", "http://example01.fnos.net", callback).map {
            nas.denial("$it?error=private_value")
        }
        assertEquals(5, notices.distinct().size)
        assertTrue(notices.none { "private_value" in it || "example01" in it })
    }
}
