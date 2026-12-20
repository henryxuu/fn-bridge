package com.yingqiao.bridge

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yingqiao.bridge.data.remote.FntvHttp
import com.yingqiao.bridge.data.remote.FntvOkHttpDataSource
import com.yingqiao.bridge.data.remote.LocalPlaybackProxy
import com.yingqiao.bridge.data.remote.StreamRoute
import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.domain.model.CloudStorageInfo
import com.yingqiao.bridge.ui.player.transportLabel
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real range reads against the bundled sample. A retired loopback URL always answers 404. */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class PlaybackRouteTest {
    private val media = PlaybackTestMedia(InstrumentationRegistry.getInstrumentation().targetContext, LocalDemo())
    private val proxy = LocalPlaybackProxy(FntvHttp())
    private val relay = media.target("sample.mp4").copy(cloudType = CloudStorageInfo.TYPE_STRM)
    private val missingUrl = proxy.register(relay).also(proxy::unregister)
    private val direct = relay.copy(isCloudDirect = true)

    @After fun close() {
        proxy.stop()
        proxy.sharedRelayClient().connectionPool.evictAll()
        media.close()
    }

    @Test fun progressivePlaybackReportsOnlyThePathThatReturnsVideoBytes() {
        for (primary in listOf(direct, direct.copy(url = missingUrl))) {
            val factory = FntvOkHttpDataSource.Factory(proxy.sharedRelayClient(), primary, relay)
            val route = factory.sessionState.route.opened
            val source = factory.createDataSource()
            try {
                source.open(DataSpec.Builder().setUri(primary.url).setLength(16).build())
                assertNull(route.value)
                assertTrue(source.read(ByteArray(16), 0, 16) > 0)
                val expected = if (primary == direct) R.string.player_transport_strm_direct
                    else R.string.player_transport_strm_proxy
                assertEquals(expected, transportLabel(primary, route.value))
            } finally {
                source.close()
            }
        }
    }

    @Test fun rejectedFallbackDoesNotClaimAWorkingRelay() {
        val primary = direct.copy(url = missingUrl)
        val factory = FntvOkHttpDataSource.Factory(proxy.sharedRelayClient(), primary, relay.copy(url = missingUrl))
        val source = factory.createDataSource()
        try {
            val failure = runCatching { source.open(DataSpec.Builder().setUri(primary.url).build()) }.exceptionOrNull()
            assertEquals(404, (failure as HttpDataSource.InvalidResponseCodeException).responseCode)
            assertTrue(factory.sessionState.preferFallback.get())
            assertNull(factory.sessionState.route.opened.value)
            assertEquals(R.string.player_info_decoder_unknown, transportLabel(primary, null))
        } finally {
            source.close()
        }
    }

    @Test fun proxyOnlyReportsTheRelayAfterSuccessfulGetAndForThatSession() {
        val primary = direct.copy(url = missingUrl, cloudType = CloudStorageInfo.TYPE_BAIDU)
        val url = proxy.register(primary, relay.copy(cloudType = primary.cloudType))
        val opened = checkNotNull(proxy.openedRoute(url))
        val request = Request.Builder().url(url).header("Range", "bytes=0-15")
        proxy.sharedRelayClient().newCall(request.head().build()).execute().use {
            assertEquals(206, it.code)
        }
        assertNull(opened.value)
        proxy.sharedRelayClient().newCall(request.get().build()).execute().use {
            assertEquals(206, it.code)
            assertEquals(16, checkNotNull(it.body).bytes().size)
        }
        assertEquals(StreamRoute.Path.FALLBACK, opened.value)
        assertEquals(R.string.player_transport_cloud_proxy, transportLabel(primary, opened.value))
        proxy.unregister(url)
        assertNull(proxy.openedRoute(url))
        val next = proxy.register(direct, relay)
        assertNull(checkNotNull(proxy.openedRoute(next)).value)
    }
}
