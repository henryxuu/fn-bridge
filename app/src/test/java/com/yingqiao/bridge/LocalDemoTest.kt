package com.yingqiao.bridge

import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.domain.usecase.SubtitleParser
import com.yingqiao.bridge.ui.login.LoginUiState
import com.yingqiao.bridge.ui.login.hasDemoPair
import com.yingqiao.bridge.ui.login.isLocalDemo
import com.yingqiao.bridge.ui.player.surroundPathVerified
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class LocalDemoTest {
    private val credentials = LoginUiState(username = "demo", password = "demo")

    @Test fun localCredentialsSelectOnlyTheBundledMovie() {
        assertTrue(credentials.isLocalDemo)
        assertTrue(credentials.copy(server = " demo ").isLocalDemo)
        assertFalse(credentials.copy(password = "Demo").isLocalDemo)
        assertFalse(credentials.copy(username = "user").isLocalDemo)
        assertFalse(credentials.copy(accessCode = "code").isLocalDemo)
        for (address in listOf("https://example.org", "192.168.0.1", "abc12345")) {
            val existing = credentials.copy(server = address)
            assertTrue(existing.hasDemoPair)
            assertFalse(existing.isLocalDemo)
        }
    }

    @Test fun planNeedsNoNetworkOrPrivateLibrary() {
        val demo = LocalDemo()
        val plan = demo.plan(null, null, true)
        assertSame(demo, plan.demo)
        assertTrue(plan.isOffline)
        assertEquals("asset:///showcase/halo.mp4", plan.target.url)
        assertTrue(plan.target.headers.isEmpty())
        assertNull(plan.fallbackTarget)
        assertFalse(plan.isTranscoding)
        assertFalse(plan.canStep(1))
        assertEquals(listOf(2, 1), plan.audioTracks.map { it.channels })
        assertEquals(plan.audioTracks.first().guid, plan.selectedAudioGuid)
        assertEquals(plan.subtitleTracks.single().guid, plan.selectedSubtitleGuid)
        val changed = demo.plan(plan.audioTracks.last().guid, null, false)
        assertEquals(plan.audioTracks.last().guid, changed.selectedAudioGuid)
        assertEquals("", changed.selectedSubtitleGuid)
    }

    @Test fun existingAccountStillUsesOnlyPackagedMedia() {
        val librarySession = LocalDemo(fromLibrary = true)
        val guest = LocalDemo()
        librarySession.rememberPosition(61)
        val plan = librarySession.plan(null, null, true)
        assertTrue(plan.isOffline)
        assertTrue(plan.target.headers.isEmpty())
        assertEquals(guest.plan(null, null, true).target.url, plan.target.url)
        assertEquals(0, guest.positionSec)
        assertEquals(61, plan.startPositionSec)
    }

    @Test fun resumeIsScopedToOneVisit() {
        val demo = LocalDemo()
        demo.rememberPosition(61)
        assertEquals(61, demo.plan(null, null, true).startPositionSec)
        assertEquals(0, LocalDemo().positionSec)
        demo.rememberPosition(179)
        assertEquals(0, demo.positionSec)
        demo.rememberPosition(-1)
        assertEquals(0, demo.positionSec)
    }

    @Test fun onlyTheOriginalDemoIsBundledAndItsChoicesStayInOneVisit() {
        val bundled = File("src/main/assets/showcase").walkTopDown()
            .filter { it.isFile }.map { it.relativeTo(File("src/main/assets")).invariantSeparatorsPath }.toSet()
        assertEquals(setOf(LocalDemo.VIDEO, LocalDemo.SUBTITLES), bundled)
        for (fromLibrary in listOf(false, true)) {
            val demo = LocalDemo(fromLibrary)
            demo.rememberPosition(61, "halo-mono", captions = false)
            val resumed = demo.plan(null, null, true)
            assertEquals(61, resumed.startPositionSec)
            assertEquals("halo-mono", resumed.selectedAudioGuid)
            assertEquals("", resumed.selectedSubtitleGuid)
            assertFalse(resumed.surroundPathVerified())
            val fresh = LocalDemo(fromLibrary).plan(null, null, true)
            assertEquals(0, fresh.startPositionSec)
            assertEquals("halo-stereo", fresh.selectedAudioGuid)
            assertEquals("halo-zh", fresh.selectedSubtitleGuid)
        }
    }

    @Test fun offlineReviewCheckpointUsesRealSidecar() {
        val assets = File("src/main/assets")
        assertTrue(File(assets, LocalDemo.VIDEO).length() > 0)
        val cues = SubtitleParser.parse(File(assets, LocalDemo.SUBTITLES).readBytes())
        assertEquals(36, cues.size)
        assertTrue(SubtitleParser.cueAt(cues, 61000L).contains("05 / 12"))
        assertTrue(cues.last().endMs <= LocalDemo.DURATION * 1000L)
    }
}
