package org.siloserver.silo.android.ui.screens.livetv

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Intent
import android.os.Looper
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommands
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.siloserver.silo.android.MainActivity
import org.siloserver.silo.android.R
import org.siloserver.silo.common.R as CommonR

/** Only an already playing, explicitly selected phone channel can own this service. */
@UnstableApi
class PhoneLiveService : MediaSessionService() {
    private val audio by inject<PhoneLiveAudio>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observing: Job? = null
    private var current: PhoneAudioSession? = null
    private var lastStartId = 0

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).setNotificationId(NOTIFICATION_ID).build(),
        )
        setListener(object : Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                current?.let(audio::serviceFailed)
            }
        })
    }

    // Active controls reach the session by token or its unique URI. Media3 asks
    // here as a fallback for a stale media button, which must never be redirected.
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        super.onStartCommand(intent, flags, startId)
        if (observing?.isActive != true) {
            observing = scope.launch {
                audio.active.collectLatest { owner ->
                    if (owner == null) {
                        stopSelf(lastStartId)
                        this@launch.cancel()
                    } else {
                        publish(owner)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun publish(owner: PhoneAudioSession) {
        // Bring the existing task forward. All authentication, profile selection
        // and reattachment still go through the app's normal navigation.
        val launch = Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(this, owner.id.hashCode(), launch, PendingIntent.FLAG_IMMUTABLE)
        val stop = CommandButton.Builder(CommandButton.ICON_STOP)
            .setPlayerCommand(Player.COMMAND_STOP)
            .setDisplayName(getString(R.string.phone_live_audio_stop))
            .setSlots(CommandButton.SLOT_FORWARD, CommandButton.SLOT_OVERFLOW)
            .build()
        // Only the bundled Silora mark, never a provider logo or network fetch.
        val mark = "${ContentResolver.SCHEME_ANDROID_RESOURCE}://$packageName/${R.mipmap.ic_launcher_foreground}".toUri()
        fun label(title: Int) = MediaMetadata.Builder()
            .setTitle(getString(title))
            .setArtist(getString(CommonR.string.silora_app_name))
            .setArtworkUri(mark)
            .setIsPlayable(true)
            .build()
        val controls = LiveControls(audio, owner, label(R.string.phone_live_title),
            label(R.string.phone_live_schedule_catch_up))
        val session = MediaSession.Builder(this, controls)
            .setId(owner.id)
            .setSessionActivity(open)
            .setCallback(controls)
            .setMediaButtonPreferences(listOf(stop))
            .setPeriodicPositionUpdateEnabled(false)
            .build()
        try {
            current = owner
            addSession(session)
            audio.bind(owner) { current === owner && isPlaybackOngoing }
            owner.state.collect { controls.refresh() }
        } finally {
            current = null
            if (isSessionAdded(session)) removeSession(session)
            session.release()
            controls.release()
            open.cancel()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        audio.active.value?.let(audio::stop)
        stopSelf()
    }

    override fun onDestroy() {
        val interrupted = current
        clearListener()
        scope.cancel()
        interrupted?.let(audio::serviceFailed)
        // A long pause in the foreground can leave a detached media notification.
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        super.onDestroy()
    }

    private companion object {
        // Library and Cast playback use 1001 and 1002 in this process.
        const val NOTIFICATION_ID = 1003
    }
}

// The only commands issued to the real tune are play, pause and stop. No source
// URI, channel name, provider artwork, playlist or program text can cross the process boundary.
@UnstableApi
private class LiveControls(
    private val audio: PhoneLiveAudio,
    private val owner: PhoneAudioSession,
    private val live: MediaMetadata,
    private val replay: MediaMetadata,
) : SimpleBasePlayer(Looper.getMainLooper()), MediaSession.Callback {
    private val commands = Player.Commands.Builder().addAll(
        Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP, Player.COMMAND_RELEASE,
        Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
    ).build()

    override fun onConnectAsync(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): ListenableFuture<MediaSession.ConnectionResult> {
        val trusted = session.isMediaNotificationController(controller) || controller.isTrusted
        val result = if (trusted && audio.active.value === owner) {
            MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(SessionCommands.EMPTY)
                .setAvailablePlayerCommands(commands)
                .build()
        } else MediaSession.ConnectionResult.reject()
        return Futures.immediateFuture(result)
    }

    fun refresh() = invalidateState()

    override fun getState(): State {
        val state = owner.state.value
        val metadata = if (state.replay) replay else live
        val item = MediaItemData.Builder(owner.id)
            .setMediaItem(MediaItem.Builder().setMediaId(owner.id).setMediaMetadata(metadata).build())
            .setMediaMetadata(metadata)
            .build()
        return State.Builder()
            .setAvailableCommands(commands)
            .setPlaylist(listOf(item))
            .setCurrentMediaItemIndex(0)
            .setPlaybackState(if (state.buffering) Player.STATE_BUFFERING else Player.STATE_READY)
            .setIsLoading(state.buffering)
            .setPlayWhenReady(state.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        audio.setPlaying(owner, playWhenReady)
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        audio.stop(owner)
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()
}
