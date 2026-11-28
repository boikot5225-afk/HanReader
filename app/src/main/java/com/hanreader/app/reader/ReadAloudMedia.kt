package com.hanreader.app.reader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import com.hanreader.app.R

/**
 * What lets reading aloud live outside the screen: audio focus (a call or another player pauses it),
 * headphones unplugged, the lock screen and headset buttons (a media session), a notification with
 * the controls and a foreground service that keeps the app running while the screen is off.
 */
internal class ReadAloudMedia(context: Context, private val reader: ReadAloud) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)
    private var hasFocus = false
    /** Paused for a moment (a call, a navigator's prompt): play again when it is over. */
    private var resumeOnGain = false
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(ATTRIBUTES)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ change -> onFocusChange(change) }, main)
        .build()
    private val session = MediaSession(app, "AmautaReadAloud").apply {
        setCallback(object : MediaSession.Callback() {
            override fun onPlay() = reader.resume()
            override fun onPause() = reader.pause()
            override fun onSkipToNext() = reader.next()
            override fun onSkipToPrevious() = reader.previous()
            override fun onStop() = reader.stop()
        }, main)
    }
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && reader.playing) reader.pause()
        }
    }
    private var noisyRegistered = false
    private val wakeLock = app.getSystemService(PowerManager::class.java)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "amauta:read-aloud")?.apply { setReferenceCounted(false) }
    private var serviceStarted = false
    private var released = false

    fun requestFocus(): Boolean {
        if (hasFocus) return true
        hasFocus = runCatching { audio?.requestAudioFocus(focusRequest) }.getOrNull()
            .let { it == null || it == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }
        return hasFocus
    }

    /** The reader paused (by hand or for good): a regained focus must not start it again. */
    fun paused() { resumeOnGain = false }

    private fun onFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                if (reader.playing) reader.pause()
                resumeOnGain = false
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                if (reader.playing) { reader.pause(); resumeOnGain = true }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                if (resumeOnGain && reader.active) { resumeOnGain = false; reader.resume() }
            }
        }
    }

    /** Shows the reader's state on the lock screen and in the notification. */
    fun update() {
        if (released) return
        if (!reader.active) {
            resumeOnGain = false
            if (hasFocus) { runCatching { audio?.abandonAudioFocusRequest(focusRequest) }; hasFocus = false }
            session.isActive = false
            setNoisy(false)
            if (wakeLock?.isHeld == true) wakeLock.release()
            if (serviceStarted) {
                serviceStarted = false
                if (current === this) current = null
                runCatching { app.stopService(Intent(app, ReadAloudService::class.java)) }
            }
            return
        }
        current = this
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP)
            .setState(if (reader.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
            .build())
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, reader.current?.text ?: reader.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, reader.title)
            .build())
        session.isActive = true
        setNoisy(reader.playing)
        // While reading, the screen may go off: keep the processor awake for the next sentence.
        if (reader.playing) wakeLock?.acquire(30 * 60_000L) else if (wakeLock?.isHeld == true) wakeLock.release()
        if (!serviceStarted) {
            serviceStarted = runCatching {
                app.startForegroundService(Intent(app, ReadAloudService::class.java))
            }.isSuccess
        } else if (Build.VERSION.SDK_INT < 33 ||
            app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            // Without the permission the system media controls still follow the session.
            runCatching { app.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification()) }
        }
    }

    private fun setNoisy(on: Boolean) {
        if (on == noisyRegistered) return
        noisyRegistered = on
        runCatching {
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) app.registerReceiver(noisy, filter, Context.RECEIVER_NOT_EXPORTED)
            else if (on) app.registerReceiver(noisy, filter)
            else app.unregisterReceiver(noisy)
        }
    }

    fun notification(): Notification {
        channel(app)
        fun action(icon: Int, title: String, command: String) = Notification.Action.Builder(
            Icon.createWithResource(app, icon), title, ReadAloudService.command(app, command)).build()
        val open = app.packageManager.getLaunchIntentForPackage(app.packageName)?.let {
            PendingIntent.getActivity(app, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_read_aloud)
            .setContentTitle(reader.title.ifEmpty { "Чтение вслух" })
            .setContentText(reader.current?.text.orEmpty())
            .setContentIntent(open)
            .setOngoing(reader.playing)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(action(android.R.drawable.ic_media_previous, "Предыдущее", ReadAloudService.PREVIOUS))
            .addAction(if (reader.playing) action(android.R.drawable.ic_media_pause, "Пауза", ReadAloudService.TOGGLE)
                else action(android.R.drawable.ic_media_play, "Читать", ReadAloudService.TOGGLE))
            .addAction(action(android.R.drawable.ic_media_next, "Следующее", ReadAloudService.NEXT))
            .addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "Остановить", ReadAloudService.STOP))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    fun handle(command: String?) {
        when (command) {
            ReadAloudService.TOGGLE -> reader.toggle()
            ReadAloudService.NEXT -> reader.next()
            ReadAloudService.PREVIOUS -> reader.previous()
            ReadAloudService.STOP -> reader.stop()
        }
    }

    val readerActive: Boolean get() = reader.active

    fun release() {
        update()
        released = true
        session.release()
    }

    companion object {
        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        const val CHANNEL = "read_aloud"
        const val NOTIFICATION_ID = 4107
        /** The reader on the screen, for the service and the notification's buttons. */
        var current: ReadAloudMedia? = null

        fun channel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL) == null) manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Чтение вслух", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        }
    }
}

/** Keeps reading aloud going with the screen off or another app in front; shows its controls. */
class ReadAloudService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val media = ReadAloudMedia.current
        // A started foreground service must show its notification, even if reading has just stopped.
        val notification = media?.notification() ?: run {
            ReadAloudMedia.channel(this)
            Notification.Builder(this, ReadAloudMedia.CHANNEL).setSmallIcon(R.drawable.ic_read_aloud)
                .setContentTitle("Чтение вслух").build()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            startForeground(ReadAloudMedia.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(ReadAloudMedia.NOTIFICATION_ID, notification)
        media?.handle(intent?.action)
        if (media == null || !media.readerActive) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        ReadAloudMedia.current?.handle(STOP)
        stopSelf()
    }

    companion object {
        const val TOGGLE = "com.hanreader.app.readaloud.TOGGLE"
        const val NEXT = "com.hanreader.app.readaloud.NEXT"
        const val PREVIOUS = "com.hanreader.app.readaloud.PREVIOUS"
        const val STOP = "com.hanreader.app.readaloud.STOP"

        internal fun command(context: Context, action: String): PendingIntent = PendingIntent.getService(
            context, action.hashCode(), Intent(context, ReadAloudService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
