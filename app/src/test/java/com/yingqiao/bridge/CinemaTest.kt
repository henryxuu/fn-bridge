package com.yingqiao.bridge

import androidx.compose.ui.unit.dp
import com.yingqiao.bridge.data.remote.StreamTarget
import com.yingqiao.bridge.data.repository.PlaybackPlan
import com.yingqiao.bridge.domain.model.PlayInfo
import com.yingqiao.bridge.domain.model.StreamInfo
import com.yingqiao.bridge.domain.model.CinemaLayout
import com.yingqiao.bridge.domain.model.CinemaLight
import com.yingqiao.bridge.domain.model.CinemaRoom
import com.yingqiao.bridge.domain.model.CinemaSeat
import com.yingqiao.bridge.domain.model.CinemaSettings
import com.yingqiao.bridge.domain.model.Episode
import com.yingqiao.bridge.domain.model.MediaSourceOption
import com.yingqiao.bridge.domain.model.VideoFormat
import com.yingqiao.bridge.ui.player.CinemaPose
import com.yingqiao.bridge.ui.player.CinemaDock
import com.yingqiao.bridge.ui.player.CinemaFinish
import com.yingqiao.bridge.ui.player.CinemaGeometry
import com.yingqiao.bridge.ui.player.CinemaPart
import com.yingqiao.bridge.ui.player.MorePage
import com.yingqiao.bridge.ui.player.PlayerPanel
import com.yingqiao.bridge.ui.player.PlayerPhase
import com.yingqiao.bridge.ui.player.PlayerToolbarLayout
import com.yingqiao.bridge.ui.player.PlayerUiState
import com.yingqiao.bridge.ui.player.cinemaBackTarget
import com.yingqiao.bridge.ui.player.mesh
import com.yingqiao.bridge.ui.player.placement
import com.yingqiao.bridge.ui.player.reflectedLight
import com.yingqiao.bridge.ui.player.stageSurface
import com.yingqiao.bridge.ui.player.stereo2d3d.ScreenLight
import com.yingqiao.bridge.ui.player.visible
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import org.junit.Assert.*
import org.junit.Test

class CinemaTest {
    private val defaults = CinemaSettings()
    private val ratios = listOf(9f/16f, 4f/3f, 16f/9f, 2.39f)
    private fun allLayouts() = sequence {
        for (seat in CinemaSeat.entries) for (curved in listOf(false, true))
            for (width in 80..120 step 5) for (elevation in -3..15 step 3) for (aspect in ratios)
                yield(defaults.copy(seat = seat, widthPercent = width, curved = curved, elevation = elevation).layout(aspect))
    }

    @Test fun startsInDarkCinemaAtMiddleSeat() {
        assertEquals(CinemaRoom.DARK, defaults.room)
        assertEquals(CinemaSeat.MIDDLE, defaults.seat)
        assertEquals(CinemaLight.SOFT, defaults.light)
        assertTrue(defaults.layout(2.39f).center in 0f..0.55f)
        val widths = CinemaSeat.entries.map { defaults.copy(seat = it).layout(2.39f).let { l -> l.width / l.distance } }
        assertTrue(widths.zipWithNext().all { (front, back) -> front > back })
    }

    private fun localPlan(format: VideoFormat) = PlaybackPlan(
        itemGuid = "offline-1", playInfo = PlayInfo("offline-1"), videoTracks = emptyList(),
        audioTracks = emptyList(), subtitleTracks = emptyList(), streamInfo = StreamInfo(),
        target = StreamTarget("file:///movie.mkv", emptyMap(), false, 0, "movie.mkv"),
        episodes = emptyList(), currentIndex = 0, format = format, sourceIndex = 0, title = "movie",
        subtitle = "", startPositionSec = 1511, durationSec = 9800, skipStartSec = null, skipEndSec = null,
    )

    @Test fun entranceAndReturnPreservePlaybackState() {
        for (playing in listOf(true, false)) {
            val movie = PlayerUiState(plan = localPlan(VideoFormat.MONO_2D), videoWidth = 3840, videoHeight = 2160,
                playing = playing, phase = if (playing) PlayerPhase.PLAYING else PlayerPhase.PAUSED,
                selectedAudioGuid = "audio-1", selectedSubtitleGuid = "caption-1", backendGeneration = 7)
            val cinema = movie.withCinemaMode(true)
            assertFalse(movie.shouldUseStage)
            assertTrue(cinema.shouldUseStage)
            assertSame(movie.plan, cinema.plan)
            val back = cinema.copy(panel = PlayerPanel.CINEMA).withCinemaMode(false)
            assertEquals(movie, back)
            val hall = cinema.copy(cinema = defaults.copy(room = CinemaRoom.PRIVATE, curved = true, seat = CinemaSeat.FRONT))
            assertEquals(movie.stageSurface(false), hall.stageSurface(false))
            assertEquals(hall.cinema, hall.withCinemaMode(false).cinema)
        }
    }

    @Test fun multipleMovieFilesNeverCreateAnEpisodeButton() {
        val single = localPlan(VideoFormat.MONO_2D)
        val versions = listOf(MediaSourceOption(0, "a", label = "A"), MediaSourceOption(1, "b", label = "B"))
        val online = single.copy(target = single.target.copy(url = "https://nas.example/movie.mkv"))
        for (width in listOf(480.dp, 739.dp, 740.dp, 840.dp)) {
            for (plan in listOf(single, online, online.copy(sourceOptions = versions))) {
                val state = PlayerUiState(plan = plan, cinemaMode = true)
                val layout = PlayerToolbarLayout(width, state)
                assertFalse(layout.episodesOnBar)
                assertFalse(layout.episodesInMore)
                assertEquals(plan.sourceOptions.size == 2, layout.sourcesInMore)
            }
        }
    }

    @Test fun episodesHaveOneEntryAfterTheListLoadsIncludingOffline() {
        val local = localPlan(VideoFormat.MONO_2D)
        val online = local.copy(target = local.target.copy(url = "https://nas.example/episode.mkv"))
        val episodes = listOf(Episode("a", "第一集"), Episode("b", "第二集"))
        for (plan in listOf(local, online)) for (count in 0..2) {
            val state = PlayerUiState(plan = plan.copy(episodes = episodes.take(count)), cinemaMode = true)
            val wide = PlayerToolbarLayout(740.dp, state)
            val compact = PlayerToolbarLayout(739.dp, state)
            assertEquals(count > 1, wide.episodesOnBar)
            assertFalse(wide.episodesInMore)
            assertFalse(compact.episodesOnBar)
            assertEquals(count > 1, compact.episodesInMore)
            assertFalse(compact.sourcesInMore)
        }
    }

    @Test fun backFromEveryMorePageReturnsToMoreThenControls() {
        for (page in MorePage.entries) {
            assertEquals(PlayerPanel.SETTINGS, cinemaBackTarget(PlayerPanel.SETTINGS, page))
        }
        for (panel in PlayerPanel.entries) {
            assertEquals(PlayerPanel.CONTROLS, cinemaBackTarget(panel, null))
        }
    }

    @Test fun onlyTransientElevationIsResetBetweenVisits() {
        val prefs = defaults.copy(room = CinemaRoom.PRIVATE, seat = CinemaSeat.BACK,
            widthPercent = 115, curved = true, light = CinemaLight.NORMAL)
        val window = PlayerUiState(plan = localPlan(VideoFormat.MONO_2D), cinema = prefs.copy(elevation = -3))
        val first = window.withCinemaMode(true)
        assertEquals(prefs, first.cinema)
        val adjusted = first.copy(cinema = prefs.copy(elevation = 12), panel = PlayerPanel.CINEMA)
        assertSame(adjusted, adjusted.withCinemaMode(true))
        val returned = adjusted.withCinemaMode(false)
        assertEquals(PlayerPanel.CONTROLS, returned.panel)
        assertEquals(prefs, returned.cinema)
        assertEquals(prefs, returned.withCinemaMode(true).cinema)
        assertSame(first.plan, returned.plan)
    }

    @Test fun nativeDomeDoesNotEnterAnAuditoriumAndManualFlatOverrideCanReturnToWindow() {
        for (format in listOf(VideoFormat.VR180_3D, VideoFormat.VR360_2D)) {
            val dome = PlayerUiState(plan = localPlan(format))
            assertTrue(dome.shouldUseStage)
            assertSame(dome, dome.withCinemaMode(true))
            val flat = dome.copy(formatSelection = VideoFormat.MONO_2D)
            assertFalse(flat.shouldUseStage)
            assertTrue(flat.withCinemaMode(true).shouldUseStage)
            assertFalse(flat.withCinemaMode(true).withCinemaMode(false).shouldUseStage)
        }
    }

    @Test fun realAspectAndBoundedPreferences() {
        for (aspect in ratios) {
            val l = defaults.copy(widthPercent = 120).layout(aspect)
            assertEquals(aspect, l.width / l.height, .0001f)
            assertTrue(l.width <= 14.401f && l.height <= 8.101f)
        }
        assertEquals(120, defaults.copy(widthPercent = 10000).bounded().widthPercent)
        assertEquals(-3, defaults.copy(elevation = -999).bounded().elevation)
        for (bad in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY))
            assertEquals(defaults.layout(16f/9f), defaults.layout(bad))
    }

    @Test fun captionsFollowThePictureWhileTheDockRemainsInReach() {
        assertEquals(1512, allLayouts().count())
        val eye = CinemaPose(0f, 1.12f, 0f, .2f)
        val dock = CinemaDock.place(eye, false)
        for (l in allLayouts()) {
            val bottom = l.bottom / l.distance
            val top = (l.bottom + l.height) / l.distance
            val caption = l.captionOffset(0f) / CinemaLayout.CAPTION_DISTANCE
            assertTrue(caption > bottom && caption < top)
            assertTrue(l.captionOffset(1f) / CinemaLayout.CAPTION_DISTANCE < top)
            assertEquals(0f, dock.pitch, 0f)
            assertTrue(l.distance > CinemaDock.RADIUS)
            assertTrue(CinemaLayout.CAPTION_DISTANCE > CinemaDock.RADIUS)
            assertFalse(CinemaDock.outOfReach(eye, dock))
        }
    }

    @Test fun headPitchAndRollDoNotTiltTheScreenOrAlterSeatedHeight() {
        val deg = (Math.PI / 180).toFloat()
        for (degrees in listOf(-170, -90, -20, 0, 21, 90, 175)) {
            for (tilt in listOf(-45, -15, 0, 18, 60)) for (roll in listOf(-25, 0, 30)) {
                val q = CinemaPose(0f, 1.12f, 0f, degrees*deg, tilt*deg).orientation()
                val c = kotlin.math.cos(roll * deg / 2)
                val s = kotlin.math.sin(roll * deg / 2)
                val sample = CinemaPose.fromHead(1f, 1.12f, -2f, q[0]*c + q[1]*s, q[1]*c - q[0]*s,
                    q[2]*c + q[3]*s, q[3]*c - q[2]*s, null)!!
                assertEquals(degrees * deg, sample.level.yaw, .0001f)
                assertEquals(0f, sample.level.pitch, 0f)
                assertEquals(1.12f, sample.level.y, 0f)
                assertEquals(0f, sample.level.orientation()[2], 0f)
                assertEquals(0f, defaults.layout(16f/9).center, 0f)
            }
        }
    }

    @Test fun rejectInvalidSamplesAndAvoidVerticalHeadingFlip() {
        assertNull(CinemaPose.fromHead(0f,0f,0f,0f,0f,0f,1f,null))
        assertNull(CinemaPose.fromHead(0f,1f,0f,Float.NaN,0f,0f,1f,null))
        assertNull(CinemaPose.fromHead(0f,1f,0f,0f,0f,0f,0f,null))
        val pose = CinemaPose.fromHead(0f,1f,0f,.707106f,0f,0f,.707106f,1.4f)!!
        assertEquals(1.4f, pose.level.yaw, .001f)
        assertTrue(pose.level.near(pose.copy(yaw=1.41f)))
        assertFalse(pose.level.near(pose.copy(yaw=1.9f)))
    }

    @Test fun fixedRemoteLeavesTheMiddleFreeAndNeverFlipsAcrossYawWrap() {
        val deg = Math.PI / 180.0
        for (yaw in listOf(-3.12f, 0f, 2f, 3.13f)) {
            val eye = CinemaPose(0f, 1.12f, 0f, yaw)
            for (left in listOf(false, true)) {
                val dock = CinemaDock.place(eye, left)
                val side = if (left) 1f else -1f
                assertEquals(side * 27.5, (dock.yaw - yaw) / deg, .0001)
                // Include the observed ~0.8 mm/dp and larger simulated scales.
                for (dpMetres in listOf(.00070f, .00080f, .00096f)) {
                    val half = atan2(CinemaDock.widthDp(dpMetres) * dpMetres / 2, CinemaDock.distance(dpMetres))
                    val captionEdge = atan2(CinemaDock.CAPTION_WIDTH_DP * dpMetres / 2, CinemaLayout.CAPTION_DISTANCE)
                    assertTrue(abs(dock.yaw - yaw) - half >= captionEdge + deg - 1e-5)
                    assertTrue(abs(dock.yaw - yaw) + half <= 36 * deg + 1e-5)
                }
                assertEquals(dock, CinemaDock.summon(eye, eye, left))
                assertEquals(dock, CinemaDock.summon(eye, dock.copy(yaw = dock.yaw + 6.283185f), left))
                assertFalse(CinemaDock.outOfReach(eye, dock))
            }
        }
    }

    @Test fun cinemaWidthUsesPhysicalScaleAndFallsBackToAnOperableCompactBar() {
        assertTrue(CinemaDock.widthDp(.00052f) >= 740)
        assertTrue(CinemaDock.widthDp(.00080f) in 480..739)
        assertTrue(CinemaDock.widthDp(.00096f) in 480..739)
        for (invalid in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals(480, CinemaDock.widthDp(invalid))
        }
    }

    @Test fun lookingAwayCanRecallTheControlsWithoutMovingTheScreen() {
        val front = CinemaPose(0f, 1.2f, 0f, 0f)
        val away = front.copy(yaw = 1.7f)
        assertTrue(CinemaDock.outOfReach(away, CinemaDock.place(front, true)))
        assertEquals(away, CinemaDock.summon(front, away, false))
        assertEquals(CinemaDock.place(front, false), CinemaDock.summon(front, front, false))
        assertEquals(0f, front.pitch, 0f)
        val moved = front.copy(x = .82f)
        assertEquals(CinemaDock.place(moved, false), CinemaDock.summon(front, moved, false))
        val towardsLeft = front.copy(yaw = .65f)
        assertEquals(CinemaDock.place(front, true), CinemaDock.summon(front, towardsLeft, false))
    }

    @Test fun seatCrestsStayOutsideTheProjectedPicture() {
        for (part in listOf(CinemaPart.FRONT_ROW, CinemaPart.BACK_ROW)) {
            val crest = part.mesh().vertices.filter { it.v == 1f }
            for (l in allLayouts()) {
                val pos = l.placement(part)
                for (v in crest) {
                    val d = -(pos.z + v.z)
                    if (abs(v.x / d) <= l.screenX(1f) / (l.distance - l.rise)) {
                        assertTrue(atan2(pos.y + v.y, d) < l.lowerAngle)
                    }
                }
            }
        }
    }

    @Test fun curvedScreenHasFullUvSymmetricArcAndFrontWinding() {
        val g = CinemaGeometry.screen()
        val row = g.vertices.filter { it.v == 0f }
        assertEquals(0f, row.first().u, 0f)
        assertEquals(1f, row.last().u, 0f)
        assertEquals(0f, row[row.size / 2].z, 0f)
        assertEquals(row.first().z, row.last().z, .00001f)
        assertTrue(row.first().z > 0f && row.zipWithNext().all { it.first.x < it.second.x })
        assertEquals(1f, row.zipWithNext().sumOf { (a,b) -> hypot(b.x-a.x, b.z-a.z).toDouble() }.toFloat(), .0001f)
        for ((a,b,c) in g.indices.chunked(3)) {
            val p = g.vertices[a]; val q = g.vertices[b]; val r = g.vertices[c]
            assertTrue((q.x-p.x)*(r.y-p.y) - (q.y-p.y)*(r.x-p.x) > 0f)
        }
    }

    @Test fun onlyLightPoolsAppearInDarkMode() {
        assertTrue(CinemaPart.entries.none { it.visible(CinemaRoom.DARK, false) })
        assertEquals(2, CinemaPart.entries.count { it.visible(CinemaRoom.DARK, true) })
        assertEquals(4, CinemaPart.entries.count { it.visible(CinemaRoom.PRIVATE, false) })
        val geometry = CinemaPart.entries.map { it.mesh() }
        assertTrue(geometry.sumOf { it.indices.size / 3 } < 15000)
        for (m in geometry) {
            assertTrue(m.vertices.size < 65536)
            assertTrue(m.indices.all { it in m.vertices.indices })
        }
    }

    @Test fun zeroLightAtBlackAndNoResidualLightWhenDisabled() {
        val black = ScreenLight()
        val amber = ScreenLight(.96f, .55f, .1f)
        assertEquals(black, reflectedLight(black, black, 1f, 1f))
        assertEquals(black, reflectedLight(amber, amber, 0f, 1f))
        val soft = reflectedLight(amber, black, .55f, 1f)
        assertTrue(soft.r > soft.g && soft.g > soft.b)
        assertTrue(reflectedLight(amber, black, 1f, 1f).peak > soft.peak)
        val pool = CinemaFinish.FALLOFF
        val pixels = pool.pixels()
        assertTrue(pixels[0] == 0xff000000.toInt())
        assertTrue(pixels[(pool.height / 2) * pool.width + pool.width / 2] and 255 > 250)
    }
}
