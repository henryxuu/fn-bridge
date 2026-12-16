package com.yingqiao.bridge

import com.yingqiao.bridge.ui.home.HomeAccount
import com.yingqiao.bridge.ui.home.connectionInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountDetailsTest {
    private fun details(domain: String) = HomeAccount(serverHost = domain).connectionInfo()

    @Test fun directServerRetainsPortWithoutPrivateFields() {
        val info = details("http://someone:secret@192.0.2.2:8005/v/media?q=test#fragment")
        assertEquals("192.0.2.2:8005", info.address)
        assertEquals("HTTP", info.protocol)
        assertNull(info.fnId)
    }

    @Test fun supportsFnConnectRelayAndDomain() {
        assertEquals("Sample_7", details("https://5ddd.com/Sample_7/v?route=1").fnId)
        assertEquals("test-id", details("https://TEST-ID.fnos.net:5666/").fnId)
        assertNull(details("https://5ddd.com/signin").fnId)
        assertNull(details("https://5ddd.com.invalid/Sample_7").fnId)
    }

    @Test fun rejectsUnexpectedOrigins() {
        for (raw in listOf("", "not a url", "file:///private/secret", "ftp://my.site/a", "http://nas:70000")) {
            assertEquals("", details(raw).address)
        }
    }

    @Test fun ipv6AndSchemelessHost() {
        assertEquals("[2001:db8::1]:5666", details("https://[2001:db8::1]:5666/").address)
        assertEquals("nas.local:8005", details("nas.local:8005").address)
    }
}
