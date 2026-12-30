package com.github.damontecres.wholphin.home

import androidx.annotation.MainThread
import androidx.media3.common.Player
import com.github.damontecres.wholphin.services.PlayerCreation
import com.github.damontecres.wholphin.services.isReleased
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import timber.log.Timber
import java.util.UUID
import kotlin.math.abs

/**
 * One film or episode the home screen thinks is about to be played, made ready ahead of time by [ReadyService]: the item,
 * the server's answer about how to play it, and a player already holding it at the right place, tracks chosen, paused.
 *
 * Playback asks here first and does its usual work for anything that isn't here, so nothing depends on it.
 */
object Ready {
    /** What the server's answer was for. It's only used again for exactly the same question. */
    data class Choice(
        val sourceId: String?,
        val audioIndex: Int?,
        val subtitleIndex: Int?,
        val maxBitrate: Long,
    )

    class Film(
        val item: BaseItemDto,
        val positionMs: Long,
        val choice: Choice,
        val info: PlaybackInfoResponse,
        val url: String,
        val creation: PlayerCreation,
        val madeAt: Long,
    )

    /** The server forgets play sessions, and someone may have watched on in another room. */
    const val KEEP_MS = 3 * 60 * 1000L

    @Volatile
    private var film: Film? = null

    // Set when playback has taken the player: it's theirs to release from then on
    @Volatile
    private var taken = false

    fun isFresh(
        madeAt: Long,
        now: Long,
    ) = now - madeAt in 0..KEEP_MS

    private fun current(itemId: UUID) = film?.takeIf { it.item.id == itemId && isFresh(it.madeAt, System.currentTimeMillis()) }

    fun has(
        itemId: UUID,
        positionMs: Long,
    ) = !taken && current(itemId)?.let { abs(it.positionMs - positionMs) < 1000 } == true

    fun item(itemId: UUID): BaseItemDto? = current(itemId)?.item

    fun info(
        itemId: UUID,
        choice: Choice,
    ): PlaybackInfoResponse? = current(itemId)?.takeIf { it.choice == choice }?.info

    /** What's being made ready at the moment. */
    @Volatile
    var making: Pair<UUID, Job>? = null

    /** Playback is starting. If this is the title being made ready, it's quickest to let that finish; anything else is stopped. */
    suspend fun settle(itemId: UUID) {
        val (id, job) = making ?: return
        if (id == itemId) withTimeoutOrNull(1500) { job.join() }
        job.cancelAndJoin()
    }

    /** Hand over the player. It can only be taken once. */
    @MainThread
    fun takePlayer(itemId: UUID): PlayerCreation? {
        val ready = current(itemId) ?: return null
        if (taken || ready.creation.player.isReleased) return null
        taken = true
        Timber.i("Using the player made ready for %s", itemId)
        return ready.creation
    }

    /** Is this player already loaded with that, at that place, tracks chosen? Then it must not be loaded again. */
    @MainThread
    fun holds(
        player: Player,
        url: String,
        positionMs: Long,
    ): Boolean {
        val ready = film ?: return false
        return ready.creation.player === player &&
            ready.url == url &&
            abs(ready.positionMs - positionMs) < 1000 &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING) &&
            !player.currentTracks.isEmpty &&
            player.playerError == null
    }

    @MainThread
    fun put(new: Film) {
        clear()
        film = new
        taken = false
    }

    /** Forget it and release its player, unless playback has it: then it's no longer ours to touch. */
    @MainThread
    fun clear() {
        if (taken) return
        val old = film
        film = null
        if (old != null && !old.creation.player.isReleased) old.creation.player.release()
    }

    /** Playback has released this player. The server's answer went with it, so next time everything is asked again. */
    @MainThread
    fun finished(player: Player) {
        if (film?.creation?.player === player) {
            film = null
            taken = false
        }
    }

    /** Called once the picture is on screen, so the window can stay hidden until then. */
    @Volatile
    var onPicture: (() -> Unit)? = null
}
