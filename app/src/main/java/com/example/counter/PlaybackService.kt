package com.example.counter

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaSessionService() {
    companion object {
        const val SET_SLEEP_TIMER = "podcasts.SET_SLEEP_TIMER"
        const val STOP_PLAYBACK = "podcasts.STOP_PLAYBACK"
        const val SLEEP_MINUTES = "sleep_minutes"
        const val SLEEP_DEADLINE = "sleep_deadline"
    }

    private var session: MediaSession? = null
    private lateinit var history: PlaybackHistory
    private val saveTick = object : Runnable {
        override fun run() {
            session?.player?.let { if (it.isPlaying) savePosition(it) }
            handler.postDelayed(this, 5000)
        }
    }

    private fun savePosition(player: Player) {
        player.currentMediaItem?.let {
            history.save(it, player.currentPosition,
                player.playbackState == Player.STATE_ENDED ||
                    (player.duration > 0 && player.currentPosition >= player.duration),
                duration = player.duration)
        }
    }
    private val handler = Handler(Looper.getMainLooper())
    private var sleepDeadline = 0L
    private val sleepTick = object : Runnable {
        override fun run() {
            val remaining = sleepDeadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) {
                session?.player?.pause()
                setSleepTimer(0)
            } else {
                handler.postDelayed(this, minOf(remaining, 1000L))
            }
        }
    }

    private fun setSleepTimer(minutes: Int) {
        handler.removeCallbacks(sleepTick)
        sleepDeadline = if (minutes == 0) 0L
            else SystemClock.elapsedRealtime() + minutes * 60_000L
        session?.setSessionExtras(Bundle().apply {
            putLong(SLEEP_DEADLINE, sleepDeadline)
        })
        if (minutes > 0) handler.post(sleepTick)
    }

    override fun onCreate() {
        super.onCreate()
        history = PlaybackHistory(this)
        val player = ExoPlayer.Builder(this).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                true,
            )
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_LOCAL)
            addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
                        events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                        savePosition(player)
                    }
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (oldPosition.mediaItem?.mediaId != newPosition.mediaItem?.mediaId) {
                        oldPosition.mediaItem?.let {
                            history.save(it, oldPosition.positionMs,
                                reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
                        }
                    }
                    savePosition(this@apply)
                }

                override fun onTimelineChanged(
                    timeline: androidx.media3.common.Timeline, reason: Int,
                ) {
                    if (mediaItemCount == 0) setSleepTimer(0)
                }
            })
        }
        history.lastItem()?.let {
            player.setMediaItem(it, history.position(it.mediaId))
        }
        handler.postDelayed(saveTick, 5000)
        val intent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(intent)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    val result = super.onConnect(session, controller)
                    if (controller.packageName != packageName) return result
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(
                            result.availableSessionCommands.buildUpon()
                                .add(SessionCommand(SET_SLEEP_TIMER, Bundle.EMPTY))
                                .add(SessionCommand(STOP_PLAYBACK, Bundle.EMPTY))
                                .build(),
                        ).build()
                }

                override fun onSetMediaItems(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: List<MediaItem>,
                    startIndex: Int,
                    startPositionMs: Long,
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    savePosition(session.player)
                    val index = if (startIndex == C.INDEX_UNSET) 0 else startIndex
                    val item = mediaItems.getOrNull(index)
                    val position = if (startPositionMs == C.TIME_UNSET && item != null) {
                        history.position(item.mediaId)
                    } else startPositionMs
                    return Futures.immediateFuture(
                        MediaSession.MediaItemsWithStartPosition(mediaItems, index, position))
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    if (controller.packageName != packageName) {
                        return Futures.immediateFuture(
                            SessionResult(SessionError.ERROR_NOT_SUPPORTED))
                    }
                    if (customCommand.customAction == STOP_PLAYBACK) {
                        savePosition(session.player)
                        session.player.stop()
                        session.player.clearMediaItems()
                        setSleepTimer(0)
                        history.clearCurrent()
                        return Futures.immediateFuture(
                            SessionResult(SessionResult.RESULT_SUCCESS))
                    }
                    if (customCommand.customAction != SET_SLEEP_TIMER) {
                        return Futures.immediateFuture(
                            SessionResult(SessionError.ERROR_NOT_SUPPORTED))
                    }
                    val minutes = args.getInt(SLEEP_MINUTES, -1)
                    if (minutes !in 0..1440 || session.player.mediaItemCount == 0) {
                        return Futures.immediateFuture(
                            SessionResult(SessionError.ERROR_BAD_VALUE))
                    }
                    setSleepTimer(minutes)
                    return Futures.immediateFuture(
                        SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }).build()
    }

    override fun onGetSession(info: MediaSession.ControllerInfo): MediaSession? =
        session

    override fun onDestroy() {
        handler.removeCallbacks(sleepTick)
        handler.removeCallbacks(saveTick)
        session?.run {
            savePosition(player)
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
