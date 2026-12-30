package com.github.damontecres.wholphin.home

import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import com.github.damontecres.wholphin.services.PlayerCreation
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ReadyTest {
    private val id = UUID.randomUUID()
    private var last: ExoPlayer? = null
    private val choice = Ready.Choice("source", 1, 2, 1000L)

    private fun player(
        state: Int = Player.STATE_READY,
        noTracks: Boolean = false,
    ) =
        mockk<ExoPlayer>(relaxed = true) {
            every { isReleased } returns false
            every { playbackState } returns state
            every { playerError } returns null
            every { currentTracks } returns mockk<Tracks> { every { isEmpty } returns noTracks }
        }

    private fun film(
        player: ExoPlayer,
        madeAt: Long = System.currentTimeMillis(),
    ) = Ready.Film(
        item = mockk<BaseItemDto> { every { id } returns this@ReadyTest.id },
        positionMs = 60_000,
        choice = choice,
        info = mockk<PlaybackInfoResponse>(),
        url = "http://server/film",
        creation = PlayerCreation(player),
        madeAt = madeAt,
    ).also { last = player }

    @After
    fun tearDown() {
        last?.let { Ready.finished(it) }
        Ready.clear()
    }

    @Test
    fun `the player is handed over once`() {
        val p = player()
        Ready.put(film(p))
        assertEquals(p, Ready.takePlayer(id)?.player)
        assertNull(Ready.takePlayer(id))
        Ready.clear()
        verify(exactly = 0) { p.release() } // it belongs to playback now
        assertTrue(Ready.holds(p, "http://server/film", 60_000))
        Ready.finished(p)
        assertNull(Ready.item(id))
        assertNull(Ready.info(id, choice))
    }

    @Test
    fun `playback waits for the title being made ready, and stops any other`() =
        runBlocking {
            val same = launch { delay(50) }
            Ready.making = id to same
            Ready.settle(id)
            assertFalse(same.isCancelled)
            val other = launch { delay(60_000) }
            Ready.making = UUID.randomUUID() to other
            Ready.settle(id)
            assertTrue(other.isCancelled)
            Ready.making = null
        }

    @Test
    fun `a film nobody played is released`() {
        val p = player()
        Ready.put(film(p))
        Ready.put(film(player()))
        verify { p.release() }
    }

    @Test
    fun `another film gets nothing`() {
        Ready.put(film(player()))
        val other = UUID.randomUUID()
        assertNull(Ready.item(other))
        assertNull(Ready.takePlayer(other))
        assertFalse(Ready.has(other, 60_000))
    }

    @Test
    fun `the server's answer is only for the same question`() {
        Ready.put(film(player()))
        assertNotNull(Ready.info(id, choice))
        assertNull(Ready.info(id, choice.copy(audioIndex = 3)))
        assertNull(Ready.info(id, choice.copy(subtitleIndex = null)))
    }

    @Test
    fun `it's only already loaded at the same place, and once it's ready`() {
        val p = player()
        Ready.put(film(p))
        assertTrue(Ready.holds(p, "http://server/film", 60_400))
        assertFalse(Ready.holds(p, "http://server/film", 0))
        assertFalse(Ready.holds(p, "http://server/other", 60_000))
        val slow = player(Player.STATE_BUFFERING, noTracks = true)
        Ready.put(film(slow))
        assertFalse(Ready.holds(slow, "http://server/film", 60_000))
    }

    @Test
    fun `it goes stale`() {
        Ready.put(film(player(), madeAt = System.currentTimeMillis() - Ready.KEEP_MS - 1))
        assertNull(Ready.item(id))
        assertNull(Ready.takePlayer(id))
    }
}
