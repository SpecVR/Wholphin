package com.github.damontecres.wholphin.home

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import com.github.damontecres.wholphin.data.ItemPlaybackDao
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.SeriesTrackChoiceType
import com.github.damontecres.wholphin.preferences.AppPreference
import com.github.damontecres.wholphin.preferences.PlayerBackend
import com.github.damontecres.wholphin.services.DeviceProfileService
import com.github.damontecres.wholphin.services.PlayerFactory
import com.github.damontecres.wholphin.services.StreamChoiceService
import com.github.damontecres.wholphin.services.UserPreferencesService
import com.github.damontecres.wholphin.services.isReleased
import com.github.damontecres.wholphin.ui.playback.TracksChangedListener
import com.github.damontecres.wholphin.ui.playback.playable
import com.github.damontecres.wholphin.util.WholphinDispatchers
import com.github.damontecres.wholphin.util.supportItemKinds
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.api.client.extensions.videosApi
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.PlaybackInfoDto
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject

/**
 * The home screen binds to this and says what's under the cursor. That title is then made ready to play ([Ready]).
 *
 * It only ever prepares: it can't start playback, change anything on the server, or tell the caller anything back.
 */
@OptIn(UnstableApi::class)
@AndroidEntryPoint
class ReadyService : Service() {
    @Inject lateinit var api: ApiClient

    @Inject lateinit var serverRepository: ServerRepository

    @Inject lateinit var userPreferencesService: UserPreferencesService

    @Inject lateinit var deviceProfileService: DeviceProfileService

    @Inject lateinit var playerFactory: PlayerFactory

    @Inject lateinit var itemPlaybackDao: ItemPlaybackDao

    @Inject lateinit var streamChoiceService: StreamChoiceService

    private val scope = CoroutineScope(SupervisorJob() + WholphinDispatchers.IO)
    private var job: Job? = null

    private val messenger =
        Messenger(
            Handler(Looper.getMainLooper()) { message ->
                when (message.what) {
                    PREPARE -> prepare(message)
                    FORGET -> forget()
                }
                true
            },
        )

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onUnbind(intent: Intent?): Boolean {
        forget()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun forget() {
        job?.cancel()
        Ready.making = null
        Ready.clear()
    }

    private fun prepare(message: Message) {
        val data: Bundle = message.data
        val itemId = data.getString("itemId")?.toUUIDOrNull() ?: return
        val userId = data.getString("userId")?.toUUIDOrNull()
        val serverId = data.getString("serverId")?.toUUIDOrNull()
        val positionMs = data.getLong("position", 0L).coerceAtLeast(0L)
        if (Ready.has(itemId, positionMs)) return
        forget()
        job =
            scope.launch {
                try {
                    makeReady(itemId, positionMs, userId, serverId)
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    Timber.w(ex, "Could not make %s ready", itemId)
                }
            }.also { Ready.making = itemId to it }
    }

    private suspend fun makeReady(
        itemId: UUID,
        positionMs: Long,
        userId: UUID?,
        serverId: UUID?,
    ) {
        val start = System.currentTimeMillis()
        if (serverRepository.currentUser?.id == null || (userId != null && serverRepository.currentUser?.id != userId)) {
            if (serverRepository.tryChangeUser(serverId, userId) == null) return
        }
        val preferences = userPreferencesService.getCurrent()
        val playbackPrefs = preferences.appPreferences.playbackPreferences
        if (playbackPrefs.playerBackend != PlayerBackend.EXO_PLAYER && playbackPrefs.playerBackend != PlayerBackend.UNRECOGNIZED) return
        if (isWatching()) return

        // From here to the server's answer this mirrors PlaybackViewModel.play, so the same tracks are chosen
        val item = api.userLibraryApi.getItem(itemId).content
        if (!item.type.playable || item.type !in supportItemKinds || item.type == BaseItemKind.TV_CHANNEL) return
        val itemPlayback =
            serverRepository.currentUser?.let { user -> itemPlaybackDao.getItem(user, item.id)?.takeIf { it.sourceId != null } }
        val source = streamChoiceService.chooseSource(item, itemPlayback) ?: return
        val audio =
            streamChoiceService.chooseAudioStream(
                source = source,
                item = item,
                itemPlayback = itemPlayback,
                stc = streamChoiceService.getSeriesTrackChoices(item, SeriesTrackChoiceType.AUDIO),
                prefs = preferences,
            )
        val subtitle =
            streamChoiceService.chooseSubtitleStream(
                item = item,
                source = source,
                audioStream = audio?.stream,
                itemPlayback = itemPlayback,
                stc = streamChoiceService.getSeriesTrackChoices(item, SeriesTrackChoiceType.SUBTITLE),
                prefs = preferences,
            )
        val choice =
            Ready.Choice(
                sourceId = source.id,
                audioIndex = audio?.stream?.index,
                subtitleIndex = subtitle?.stream?.index,
                maxBitrate = playbackPrefs.maxBitrate.takeIf { it > 0 } ?: AppPreference.DEFAULT_BITRATE,
            )
        val info =
            api.mediaInfoApi
                .getPostedPlaybackInfo(
                    itemId,
                    PlaybackInfoDto(
                        startTimeTicks = null,
                        deviceProfile =
                            deviceProfileService.getOrCreateDeviceProfile(
                                preferences.appPreferences,
                                serverRepository.currentServer?.serverVersion,
                            ),
                        maxAudioChannels = null,
                        audioStreamIndex = choice.audioIndex,
                        subtitleStreamIndex = choice.subtitleIndex,
                        mediaSourceId = choice.sourceId,
                        alwaysBurnInSubtitleWhenTranscoding = false,
                        maxStreamingBitrate = choice.maxBitrate.toInt(),
                        enableDirectPlay = true,
                        enableDirectStream = true,
                        allowVideoStreamCopy = true,
                        allowAudioStreamCopy = true,
                        enableTranscoding = true,
                        autoOpenLiveStream = true,
                    ),
                ).content
        val playing = info.mediaSources.firstOrNull() ?: return
        // Converting would keep the server busy for something nobody has asked to watch yet
        if (info.errorCode != null || !playing.supportsDirectPlay || playing.isRemote) return
        val url =
            api.videosApi.getVideoStreamUrl(
                itemId = itemId,
                mediaSourceId = playing.id,
                liveStreamId = playing.liveStreamId,
                static = true,
                tag = playing.eTag,
                playSessionId = info.playSessionId,
            )
        val asked = currentCoroutineContext().job
        // Not cancelled half way: a player nobody holds would never be released
        withContext(NonCancellable + WholphinDispatchers.Main) {
            if (!asked.isActive || isWatching()) return@withContext
            val creation = playerFactory.createVideoPlayer(PlayerBackend.EXO_PLAYER, preferences.appPreferences)
            val player = creation.player
            if (!asked.isActive) {
                player.release()
                return@withContext
            }
            player.playWhenReady = false
            player.addListener(
                TracksChangedListener(
                    player = player,
                    audioIndex = choice.audioIndex,
                    subtitleIndex = choice.subtitleIndex,
                    source = playing,
                    onFailure = { forget() }, // it can't be played as it is: let playback deal with that when asked
                ),
            )
            player.setMediaItem(
                MediaItem.Builder().setMediaId(itemId.toString()).setUri(url).build(),
                if (positionMs > 0) positionMs else C.TIME_UNSET,
            )
            player.prepare()
            Ready.put(Ready.Film(item, positionMs, choice, info, url, creation, System.currentTimeMillis()))
        }
        Timber.i("%s asked for and loading after %s ms", itemId, System.currentTimeMillis() - start)
    }

    /** Something is being watched: leave it alone. */
    private suspend fun isWatching() =
        withContext(WholphinDispatchers.Main) { playerFactory.currentPlayer?.isReleased == false }

    companion object {
        const val PREPARE = 1
        const val FORGET = 2
    }
}
