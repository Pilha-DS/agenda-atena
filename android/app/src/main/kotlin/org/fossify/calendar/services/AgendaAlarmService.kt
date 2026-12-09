package org.fossify.calendar.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import org.fossify.calendar.R
import org.fossify.calendar.activities.MainActivity
import org.fossify.calendar.extensions.config
import org.fossify.calendar.extensions.eventsDB
import org.fossify.calendar.helpers.AGENDA_ALARM_CHANNEL_ID
import org.fossify.calendar.helpers.AGENDA_ALARM_NOTIFICATION_ID
import org.fossify.calendar.helpers.AGENDA_ALARM_SNOOZE
import org.fossify.calendar.helpers.AGENDA_ALARM_STOP
import org.fossify.calendar.helpers.AgendaAlarms
import org.fossify.calendar.helpers.AgendaNotification
import org.fossify.calendar.helpers.EVENT_ID
import org.fossify.calendar.helpers.EVENT_OCCURRENCE_TS
import org.fossify.calendar.helpers.Formatter
import org.fossify.commons.extensions.notificationManager
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isOreoPlus
import org.joda.time.DateTime

/**
 * The ringing of an event alarm.
 *
 * A notification sound plays once; a clock keeps ringing. This service owns a
 * looping [MediaPlayer] on the alarm stream plus the vibration, and runs in the
 * foreground so the ringing survives the phone being idle. It stops on the
 * notification button, on opening the app, or after [MAX_RING_MS] as a safety
 * net for a phone left alone.
 */
class AgendaAlarmService : Service() {

    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private val handler = Handler(Looper.getMainLooper())
    private val stopRinging = Runnable { stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(TAG, "onStartCommand action=${intent?.action} startId=$startId hasExtras=${intent?.extras != null}")
        if (intent?.action == AGENDA_ALARM_STOP) {
            Log.i(TAG, "stop action received, stopping")
            stopSelf()
            return START_NOT_STICKY
        }

        val eventId = intent?.getLongExtra(EVENT_ID, -1L) ?: -1L
        val occurrenceStart = intent?.getLongExtra(EVENT_OCCURRENCE_TS, -1L) ?: -1L
        if (eventId == -1L || occurrenceStart == -1L) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == AGENDA_ALARM_SNOOZE) {
            // Snooze is one of the ringing notification's own buttons, so the
            // user never sees a second notification for the same event.
            val minutes = config.snoozeTime
            Log.i(TAG, "snooze action for event $eventId ($minutes min)")
            AgendaAlarms.snooze(this, eventId, occurrenceStart, minutes)
            stopSelf()
            return START_NOT_STICKY
        }

        // Creating the channel before startForeground is mandatory on Android 8+.
        if (isOreoPlus()) {
            notificationManager.createNotificationChannel(channel(this))
        }

        // Nothing up to startForeground may touch the database: this callback
        // runs on the main thread and Room throws there instead of blocking the
        // UI, which used to kill the service before the alarm rang at all. The
        // event title is filled in right after, in the background.
        val notification = buildNotification(this, eventId, null, null, occurrenceStart)
        runCatching { startForeground(AGENDA_ALARM_NOTIFICATION_ID, notification) }
            .onSuccess { Log.i(TAG, "foreground started") }
            .onFailure {
                Log.w(TAG, "startForeground failed, ringing anyway", it)
                // Notification permission denied: still ring, the user asked for
                // the alarm and the sound is the point.
            }

        startRinging()
        handler.removeCallbacks(stopRinging)
        handler.postDelayed(stopRinging, MAX_RING_MS)
        enrichNotification(eventId, occurrenceStart)
        // An already armed (or already posted) Fossify reminder for the same
        // event would stack a second notification with its own sound on top of
        // the ringing; the alarm owns the event now.
        cancelReminderNotification(eventId)
        return START_NOT_STICKY
    }

    private fun cancelReminderNotification(eventId: Long) {
        runCatching {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(eventId.toInt())
        }.onFailure { Log.w(TAG, "could not drop the reminder notification", it) }
    }

    /** Replaces the generic label with the event title and location. */
    private fun enrichNotification(eventId: Long, occurrenceStart: Long) {
        val service = this
        ensureBackgroundThread {
            val event = service.eventsDB.getEventOrTaskWithId(eventId) ?: return@ensureBackgroundThread
            val enriched = buildNotification(
                service,
                eventId,
                event.title.ifBlank { null },
                event.location.ifBlank { null },
                occurrenceStart
            )
            runCatching {
                service.notificationManager.notify(AGENDA_ALARM_NOTIFICATION_ID, enriched)
            }.onFailure { Log.w(TAG, "could not update the alarm notification", it) }
        }
    }

    override fun onDestroy() {
        Log.i(TAG, "onDestroy")
        handler.removeCallbacksAndMessages(null)
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { vibrator?.cancel() }
        vibrator = null
        runCatching { notificationManager.cancel(AGENDA_ALARM_NOTIFICATION_ID) }
        super.onDestroy()
    }

    private fun startRinging() {
        if (player == null) {
            player = runCatching { createPlayer(this) }
                .onFailure { Log.w(TAG, "no alarm sound available", it) }
                .getOrNull()
                ?.also { mp ->
                    runCatching { mp.start() }
                        .onFailure { Log.w(TAG, "could not start the alarm sound", it) }
                }
        }

        vibrator = vibrator ?: vibratorOf(this)
        runCatching {
            vibrator?.vibrate(VibrationEffect.createWaveform(VIBRATION_PATTERN, 0))
        }.onFailure { Log.w(TAG, "could not vibrate", it) }
    }

    companion object {
        private const val TAG = "AgendaAlarm"

        /** One alarm at a time: a second event replaces the label and keeps ringing. */
        private const val MAX_RING_MS = 10L * 60L * 1000L

        /** A clock-alarm rhythm: wait, buzz, pause, buzz. */
        private val VIBRATION_PATTERN = longArrayOf(0L, 800L, 600L, 800L, 1_400L)

        fun ringIntent(context: Context, eventId: Long, occurrenceStart: Long) =
            Intent(context, AgendaAlarmService::class.java).apply {
                putExtra(EVENT_ID, eventId)
                putExtra(EVENT_OCCURRENCE_TS, occurrenceStart)
            }

        /** Starts the ringing, falling back to a notification if the service is refused. */
        fun start(context: Context, eventId: Long, occurrenceStart: Long) {
            val intent = ringIntent(context, eventId, occurrenceStart)
            Log.i(TAG, "starting ring service for event $eventId")
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(context, intent)
            }.onFailure {
                Log.w(TAG, "startForegroundService refused, posting a notification instead", it)
                postFallbackNotification(context, eventId)
            }
        }

        /**
         * Background foreground-service starts can be refused on some ROMs. The
         * alarm still deserves to be seen, so at least the notification is posted.
         */
        fun postFallbackNotification(context: Context, eventId: Long) {
            ensureBackgroundThread {
                val event = context.eventsDB.getEventOrTaskWithId(eventId) ?: return@ensureBackgroundThread
                AgendaNotification.showEventSoon(context, event, context.config.agendaNotifyLead)
            }
        }

        private fun createPlayer(context: Context): MediaPlayer {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            return MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(context, uri)
                isLooping = true
                prepare()
            }
        }

        private fun vibratorOf(context: Context): Vibrator? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }

        private fun channel(context: Context) = NotificationChannel(
            AGENDA_ALARM_CHANNEL_ID,
            context.getString(R.string.agenda_alarm_channel),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            setShowBadge(true)
            // The service plays and vibrates; the channel must stay silent or
            // the sound would double at every re-post.
            setSound(null, null)
            enableVibration(false)
            setBypassDnd(true)
        }

        private fun buildNotification(
            context: Context,
            eventId: Long,
            title: String?,
            location: String?,
            occurrenceStart: Long
        ): Notification {
            val eventTitle = title.orEmpty().ifBlank { context.getString(R.string.app_name) }
            val whenLabel = Formatter.getTime(context, DateTime(occurrenceStart * 1000L))
            val body = buildString {
                append(whenLabel)
                location?.takeIf { it.isNotBlank() }?.let { append('\n').append(it) }
            }

            return NotificationCompat.Builder(context, AGENDA_ALARM_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_clock_outline_vector)
                .setContentTitle(context.getString(R.string.agenda_alarm_title, eventTitle))
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setAutoCancel(false)
                .setContentIntent(openAppIntent(context))
                // No deleteIntent on purpose: some ROMs drop the heads-up (and
                // the notification with it) on their own moments after it is
                // posted, and a deleteIntent would read that as "the user
                // dismissed the alarm" and stop the ringing. Only the buttons
                // below, a touch in the app, or the time cap stop it.
                // Snooze and stop live here so the alarm is one notification
                // instead of two competing ones.
                .addAction(
                    org.fossify.commons.R.drawable.ic_snooze_vector,
                    context.getString(org.fossify.commons.R.string.snooze),
                    snoozeIntent(context, eventId, occurrenceStart)
                )
                .addAction(0, context.getString(R.string.agenda_alarm_stop), stopIntent(context))
                .build()
        }

        private fun snoozeIntent(context: Context, eventId: Long, occurrenceStart: Long): PendingIntent {
            val intent = Intent(context, AgendaAlarmService::class.java).apply {
                action = AGENDA_ALARM_SNOOZE
                putExtra(EVENT_ID, eventId)
                putExtra(EVENT_OCCURRENCE_TS, occurrenceStart)
            }
            return PendingIntent.getService(
                context,
                AGENDA_ALARM_NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun openAppIntent(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            return PendingIntent.getActivity(
                context,
                AGENDA_ALARM_NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun stopIntent(context: Context): PendingIntent {
            val intent = Intent(context, AgendaAlarmService::class.java).apply {
                action = AGENDA_ALARM_STOP
            }
            return PendingIntent.getService(
                context,
                AGENDA_ALARM_NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
