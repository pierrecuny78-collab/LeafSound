package com.leafvibe.leafsound

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import org.json.JSONObject
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Audio engine independent from the Activity. MediaSessionService supplies Android's
 * media notification, lock-screen controls and compatible Bluetooth media buttons.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val player = ExoPlayer.Builder(this).build().apply {
            // ExoPlayer requests and manages Android audio focus for navigation prompts,
            // phone calls and other audio applications.
            setAudioAttributes(audioAttributes, true)
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_LOCAL)
        }

        val nextPlaylistCommand = SessionCommand(ACTION_NEXT_PLAYLIST, Bundle.EMPTY)
        val shuffleCommand = SessionCommand(ACTION_TOGGLE_SHUFFLE, Bundle.EMPTY)
        val callback = object : MediaSession.Callback {
            override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                val defaults = if (controller.isTrusted) MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                    else MediaSession.ConnectionResult.DEFAULT_UNTRUSTED_SESSION_COMMANDS
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                    .setAvailableSessionCommands(defaults.buildUpon()
                        .add(nextPlaylistCommand).add(shuffleCommand).build())
                    .build()
            }

            override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
                customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                when (customCommand.customAction) {
                    ACTION_NEXT_PLAYLIST -> playNextPlaylist(player)
                    ACTION_TOGGLE_SHUFFLE -> {
                        player.shuffleModeEnabled = !player.shuffleModeEnabled
                        updateNotificationButtons(player)
                    }
                    else -> return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
        }

        val sessionActivity = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivity)
            .setCallback(callback)
            .setCustomLayout(buildNotificationButtons(player))
            .build()
    }

    private fun buildNotificationButtons(player: ExoPlayer): List<CommandButton> {
        val nextPlaylist = SessionCommand(ACTION_NEXT_PLAYLIST, Bundle.EMPTY)
        val shuffle = SessionCommand(ACTION_TOGGLE_SHUFFLE, Bundle.EMPTY)
        return listOf(
            CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                .setDisplayName("Playlist suivante")
                .setCustomIconResId(R.drawable.ic_category)
                .setSessionCommand(nextPlaylist).build(),
            CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                .setDisplayName(if (player.shuffleModeEnabled) "Aléatoire activé" else "Activer aléatoire")
                .setCustomIconResId(R.drawable.ic_category)
                .setSessionCommand(shuffle).build()
        )
    }

    private fun updateNotificationButtons(player: ExoPlayer) {
        mediaSession?.setCustomLayout(buildNotificationButtons(player))
    }

    private fun playNextPlaylist(player: ExoPlayer) {
        val prefs = getSharedPreferences("leafsound_library", MODE_PRIVATE)
        val playlists = runCatching { JSONObject(prefs.getString("playlists", "{}") ?: "{}") }.getOrNull() ?: return
        val names = mutableListOf<String>()
        val iterator = playlists.keys()
        while (iterator.hasNext()) names.add(iterator.next())
        if (names.isEmpty()) return
        val active = prefs.getString("active_playlist", "").orEmpty()
        val nextName = names[(names.indexOf(active) + 1).mod(names.size)]
        val values = playlists.optJSONArray(nextName) ?: return

        val uriToName = linkedMapOf<String, String>()
        val uriArray = org.json.JSONArray(prefs.getString("uris", "[]") ?: "[]")
        val titleArray = org.json.JSONArray(prefs.getString("names", "[]") ?: "[]")
        for (i in 0 until uriArray.length()) uriToName[uriArray.optString(i)] = titleArray.optString(i, "Audio")

        val showPlaylist = prefs.getBoolean("notification_show_playlist", true)
        val items = mutableListOf<MediaItem>()
        for (i in 0 until values.length()) {
            val uri = values.optString(i)
            val title = uriToName[uri] ?: continue
            val artist = if (showPlaylist) "LeafSound · Playlist · $nextName" else "LeafSound"
            items.add(MediaItem.Builder().setUri(uri).setMediaMetadata(
                MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(nextName).build()
            ).build())
        }
        if (items.isEmpty()) return
        prefs.edit().putString("active_playlist", nextName).apply()
        player.setMediaItems(items, 0, 0L)
        player.prepare()
        player.play()
        updateNotificationButtons(player)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    // Removing only the Activity from Recents must not terminate an active listening session.
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (mediaSession?.player?.isPlaying == true) return
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        private const val ACTION_NEXT_PLAYLIST = "com.leafvibe.leafsound.NEXT_PLAYLIST"
        private const val ACTION_TOGGLE_SHUFFLE = "com.leafvibe.leafsound.TOGGLE_SHUFFLE"
    }
}
