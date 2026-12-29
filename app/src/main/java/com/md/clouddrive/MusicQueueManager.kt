package com.md.clouddrive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Offline Playlist & Music Queue Manager (v11.0):
 * - Plays folder audio queues using Media3 ExoPlayer (local cache or live Telegram stream)
 * - Supports Shuffle, Repeat All / Repeat One / Off, Next / Prev
 * - Android MediaSession + lock-screen Notification.MediaStyle with Bluetooth/headset controls
 */
object MusicQueueManager {

    const val REPEAT_OFF = 0
    const val REPEAT_ALL = 1
    const val REPEAT_ONE = 2

    private const val NOTIF_ID = 4201
    private const val CH_ID = "telecloud_music"
    private const val ACT_PREV = "com.md.clouddrive.MUSIC_PREV"
    private const val ACT_TOGGLE = "com.md.clouddrive.MUSIC_TOGGLE"
    private const val ACT_NEXT = "com.md.clouddrive.MUSIC_NEXT"
    private const val ACT_STOP = "com.md.clouddrive.MUSIC_STOP"

    data class Track(
        val chatId: Long,
        val messageId: Long,
        val fileId: Int,
        val fileSize: Long,
        val title: String,
        val localPath: String?
    )

    data class State(
        val active: Boolean,
        val playing: Boolean,
        val trackTitle: String,
        val trackIndex: Int,
        val queueSize: Int,
        val shuffle: Boolean,
        val repeatMode: Int
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(State) -> Unit>()

    private var appCtx: Context? = null
    private var player: ExoPlayer? = null
    private var session: MediaSession? = null
    private var receiverRegistered = false

    private var queue: List<Track> = emptyList()
    private var currentIdx = -1
    var shuffle = false
        private set
    var repeatMode = REPEAT_ALL
        private set

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACT_PREV -> prev()
                ACT_TOGGLE -> togglePlayPause()
                ACT_NEXT -> next()
                ACT_STOP -> stop()
            }
        }
    }

    fun addListener(l: (State) -> Unit) {
        listeners.addIfAbsent(l)
        l(currentState())
    }

    fun removeListener(l: (State) -> Unit) {
        listeners.remove(l)
    }

    fun currentState(): State {
        val t = queue.getOrNull(currentIdx)
        return State(
            active = t != null && player != null,
            playing = player?.isPlaying == true,
            trackTitle = t?.title ?: "",
            trackIndex = currentIdx,
            queueSize = queue.size,
            shuffle = shuffle,
            repeatMode = repeatMode
        )
    }

    private fun notifyListeners() {
        val st = currentState()
        mainHandler.post {
            for (l in listeners) try { l(st) } catch (_: Exception) {}
        }
    }

    fun playQueue(ctx: Context, tracks: List<Track>, startIndex: Int) {
        if (tracks.isEmpty()) return
        appCtx = ctx.applicationContext
        ensurePlayerAndSession(ctx.applicationContext)
        queue = tracks
        playAt(startIndex.coerceIn(0, tracks.lastIndex))
    }

    private fun ensurePlayerAndSession(ctx: Context) {
        if (player == null) {
            player = ExoPlayer.Builder(ctx).build().apply {
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        updateSessionAndNotification()
                        notifyListeners()
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_ENDED) {
                            when (repeatMode) {
                                REPEAT_ONE -> playAt(currentIdx)
                                REPEAT_ALL -> next()
                                else -> if (currentIdx + 1 < queue.size) next() else notifyListeners()
                            }
                        }
                    }
                })
            }
        }
        if (session == null) {
            session = MediaSession(ctx, "TeleCloudMusic").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPlay() { player?.play() }
                    override fun onPause() { player?.pause() }
                    override fun onSkipToNext() { next() }
                    override fun onSkipToPrevious() { prev() }
                    override fun onStop() { stop() }
                })
                isActive = true
            }
        }
        if (!receiverRegistered) {
            receiverRegistered = true
            val f = IntentFilter().apply {
                addAction(ACT_PREV); addAction(ACT_TOGGLE); addAction(ACT_NEXT); addAction(ACT_STOP)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(actionReceiver, f, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                ctx.registerReceiver(actionReceiver, f)
            }
        }
    }

    fun playAt(index: Int) {
        val ctx = appCtx ?: return
        val p = player ?: return
        if (queue.isEmpty()) return
        currentIdx = index.coerceIn(0, queue.lastIndex)
        val t = queue[currentIdx]

        mainHandler.post {
            try {
                if (!t.localPath.isNullOrEmpty() && File(t.localPath).exists()) {
                    p.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(t.localPath))))
                } else {
                    val factory = TdLibDataSource.Factory()
                    val src = ProgressiveMediaSource.Factory(factory)
                        .createMediaSource(MediaItem.fromUri(TdLibDataSource.buildUri(t.fileId, t.fileSize, t.chatId, t.messageId)))
                    p.setMediaSource(src)
                }
                p.prepare()
                p.play()
                updateSessionAndNotification()
                notifyListeners()
            } catch (_: Exception) {}
        }
    }

    fun togglePlayPause() {
        val p = player ?: return
        mainHandler.post {
            if (p.isPlaying) p.pause() else p.play()
            updateSessionAndNotification()
            notifyListeners()
        }
    }

    fun next() {
        if (queue.isEmpty()) return
        val nextIdx = if (shuffle && queue.size > 1) {
            var r = (queue.indices).random()
            if (r == currentIdx) r = (currentIdx + 1) % queue.size
            r
        } else {
            (currentIdx + 1) % queue.size
        }
        playAt(nextIdx)
    }

    fun prev() {
        if (queue.isEmpty()) return
        val prevIdx = if (currentIdx - 1 < 0) queue.lastIndex else currentIdx - 1
        playAt(prevIdx)
    }

    fun toggleShuffle() {
        shuffle = !shuffle
        notifyListeners()
    }

    fun cycleRepeat() {
        repeatMode = (repeatMode + 1) % 3
        notifyListeners()
    }

    fun stop() {
        mainHandler.post {
            try { player?.stop(); player?.release() } catch (_: Exception) {}
            player = null
            try { session?.isActive = false; session?.release() } catch (_: Exception) {}
            session = null
            currentIdx = -1
            queue = emptyList()
            appCtx?.let {
                try { it.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID) } catch (_: Exception) {}
            }
            notifyListeners()
        }
    }

    private fun updateSessionAndNotification() {
        val ctx = appCtx ?: return
        val t = queue.getOrNull(currentIdx) ?: return
        val playing = player?.isPlaying == true

        session?.apply {
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, t.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "TeleCloud Music (${currentIdx + 1}/${queue.size})")
                    .build()
            )
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP
                    )
                    .setState(
                        if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                        player?.currentPosition ?: 0L,
                        1f
                    )
                    .build()
            )
        }

        try {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    NotificationChannel(CH_ID, "TeleCloud Music", NotificationManager.IMPORTANCE_LOW)
                )
            }
            fun pi(act: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
                ctx, code, Intent(act).setPackage(ctx.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            @Suppress("DEPRECATION")
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, CH_ID)
            else Notification.Builder(ctx)

            b.setSmallIcon(R.drawable.ic_audio)
                .setContentTitle(t.title)
                .setContentText("Track ${currentIdx + 1} of ${queue.size}")
                .setOngoing(playing)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(Notification.Action.Builder(R.drawable.ic_back, "Prev", pi(ACT_PREV, 1)).build())
                .addAction(
                    Notification.Action.Builder(
                        if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                        if (playing) "Pause" else "Play",
                        pi(ACT_TOGGLE, 2)
                    ).build()
                )
                .addAction(Notification.Action.Builder(R.drawable.ic_forward, "Next", pi(ACT_NEXT, 3)).build())
                .addAction(Notification.Action.Builder(R.drawable.ic_close, "Stop", pi(ACT_STOP, 4)).build())

            session?.sessionToken?.let { tok ->
                b.setStyle(
                    Notification.MediaStyle()
                        .setMediaSession(tok)
                        .setShowActionsInCompactView(0, 1, 2)
                )
            }
            nm.notify(NOTIF_ID, b.build())
        } catch (_: Exception) {}
    }

    fun tracksFromMediaItems(chatId: Long, items: List<Media.Item>): List<Track> =
        items.filter { it.isAudio }.map { item ->
            Track(
                chatId = chatId,
                messageId = item.messageId,
                fileId = item.mainFile()?.id ?: 0,
                fileSize = item.sizeBytes(),
                title = item.fileName().ifBlank { "Audio #${item.messageId}" },
                localPath = item.mainFile()?.local?.path
            )
        }
}
