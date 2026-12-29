package com.music.bitchord.ui.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.music.bitchord.R
import com.music.bitchord.data.canvas.CanvasArtwork
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Renders a selected-lyrics lyrics video in the background.
 *
 * A long pick is minutes of encoding; nobody should have
 * to watch a progress screen for it, and playback must not stop for it. So
 * the sheet hands the job here and closes: a foreground service (the honest
 * arrangement for work out of sight) renders with the same exporter the
 * selected-lines share uses, shows progress with a Cancel action, and when
 * the video is ready posts a notification whose Share action sends it
 * directly. One render at a time — a second request is refused in the sheet.
 *
 * The job itself (request, clip, look) is handed over in memory: none of it
 * is parcelable, and if the process dies mid-render the render dies with it
 * rather than resuming half an encode. The finished file lives in the share
 * cache folder until the next render replaces it.
 */
internal class LyricsShareRenderService : Service() {

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var job: Job? = null
    private var lastPercent = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                job?.cancel()
                finish()
                return START_NOT_STICKY
            }
            ACTION_SAVE -> {
                val done = completed
                if (done != null) {
                    scope.launch {
                        val saved = saveVideoToGallery(this@LyricsShareRenderService, done.file, done.title)
                        notifyDone(done, saved = saved)
                        stopSelf()
                    }
                } else {
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_SILENT -> {
                // The user chose the silent video from the no-audio
                // notification: render again, silent allowed this time.
                val pending = pendingJob
                if (pending != null && job?.isActive != true) {
                    startRender(pending, allowSilent = true)
                } else {
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_CLOSE -> {
                pendingJob = null
                manager().cancel(NOTIFICATION_ID)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val pending = pendingJob
        if (pending == null || job?.isActive == true) {
            stopSelf()
            return START_NOT_STICKY
        }
        startRender(pending, allowSilent = false)
        return START_NOT_STICKY
    }

    private fun startRender(pending: RenderJob, allowSilent: Boolean) {
        running = true
        lastPercent = -1
        promote(pending.request.song.title, 0)
        job = scope.launch {
            try {
                val overlay = lyricsCardPainter(
                    this@LyricsShareRenderService, pending.request,
                    story = pending.story, showLogo = pending.showLogo, transparent = true,
                )
                val result = exportLyricsVideo(
                    this@LyricsShareRenderService, pending.request, pending.clip, overlay,
                    portrait = pending.story, allowSilent = allowSilent,
                    quality = pending.quality,
                ) { percent ->
                    if (percent != lastPercent) {
                        lastPercent = percent
                        manager().notify(
                            NOTIFICATION_ID,
                            progressNotification(pending.request.song.title, percent),
                        )
                    }
                }
                when (result) {
                    is LyricsVideoExport.Done -> {
                        val done = Completed(result.file, pending.request.song.title)
                        completed = done
                        pendingJob = null
                        val saved = pending.saveWhenDone &&
                            saveVideoToGallery(this@LyricsShareRenderService, done.file, done.title)
                        notifyDone(done, saved = saved)
                    }
                    LyricsVideoExport.AudioUnavailable -> notifyNoAudio(pending.request.song.title)
                    LyricsVideoExport.Failed -> {
                        pendingJob = null
                        notifyFailed(pending.request.song.title)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                pendingJob = null
                notifyFailed(pending.request.song.title)
            } finally {
                running = false
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }
    }

    private fun finish() {
        running = false
        pendingJob = null
        manager().cancel(NOTIFICATION_ID)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }

    private fun manager(): NotificationManager =
        getSystemService(NotificationManager::class.java)

    private fun createChannel() {
        manager().createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.lyrics_share_render_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
    }

    private fun promote(title: String, percent: Int) {
        val notification = progressNotification(title, percent)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this, requestCode,
            Intent(this, LyricsShareRenderService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun progressNotification(title: String, percent: Int): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(getString(R.string.lyrics_share_render_rendering, title))
            .setContentText(getString(R.string.lyrics_share_render_progress, percent))
            .setProgress(100, percent, percent <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .addAction(0, getString(R.string.lyrics_share_close), serviceIntent(ACTION_CANCEL, 1))
            .build()

    private fun notifyDone(done: Completed, saved: Boolean) {
        val share = shareVideoIntent(this, done.file)
        val chooser = share?.let {
            Intent.createChooser(it, getString(R.string.share_your_lyrics))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(
                getString(
                    if (saved) R.string.lyrics_share_render_saved else R.string.lyrics_share_render_ready,
                    done.title,
                ),
            )
            .setContentText(getString(R.string.lyrics_share_render_ready_text))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
        if (chooser != null) {
            val sharePending = PendingIntent.getActivity(
                this, 2, chooser,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.setContentIntent(sharePending)
            builder.addAction(0, getString(R.string.share), sharePending)
        }
        if (!saved) {
            builder.addAction(0, getString(R.string.save), serviceIntent(ACTION_SAVE, 3))
        }
        manager().notify(NOTIFICATION_ID, builder.build())
    }

    private fun notifyNoAudio(title: String) {
        // Exactly the two choices the sheet offers, moved to where the user
        // is now: share the silent video, or close the whole thing.
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(getString(R.string.lyrics_share_no_audio_title))
            .setContentText(getString(R.string.lyrics_share_no_audio))
            .setAutoCancel(false)
            .addAction(0, getString(R.string.lyrics_share_silent_anyway), serviceIntent(ACTION_SILENT, 4))
            .addAction(0, getString(R.string.lyrics_share_close), serviceIntent(ACTION_CLOSE, 5))
            .build()
        manager().notify(NOTIFICATION_ID, notification)
    }

    private fun notifyFailed(title: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(getString(R.string.lyrics_share_render_failed, title))
            .setAutoCancel(true)
            .build()
        manager().notify(NOTIFICATION_ID, notification)
    }

    internal class RenderJob(
        val request: LyricsShareRequest,
        val clip: CanvasArtwork?,
        val story: Boolean,
        val showLogo: Boolean,
        val quality: ShareVideoQuality,
        /** What the reader tapped: save to gallery, or share when ready. */
        val saveWhenDone: Boolean,
    )

    private class Completed(val file: File, val title: String)

    companion object {
        private const val CHANNEL_ID = "lyrics_share_render"
        private const val NOTIFICATION_ID = 4711
        private const val LYRICS_SHARE_FILE_NAME = "lyrics-selected-lyrics.mp4"
        private const val ACTION_CANCEL = "com.music.bitchord.LYRICS_SHARE_CANCEL"
        private const val ACTION_SAVE = "com.music.bitchord.LYRICS_SHARE_SAVE"
        private const val ACTION_SILENT = "com.music.bitchord.LYRICS_SHARE_SILENT"
        private const val ACTION_CLOSE = "com.music.bitchord.LYRICS_SHARE_CLOSE"

        @Volatile
        var running: Boolean = false
            private set

        @Volatile
        private var pendingJob: RenderJob? = null

        @Volatile
        private var completed: Completed? = null

        /** Hands [job] to the service; false when a render is already running. */
        fun start(context: Context, job: RenderJob): Boolean {
            if (running) return false
            pendingJob = job
            completed = null
            ContextCompat.startForegroundService(
                context, Intent(context, LyricsShareRenderService::class.java),
            )
            return true
        }
    }
}
