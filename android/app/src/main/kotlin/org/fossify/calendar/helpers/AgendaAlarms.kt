package org.fossify.calendar.helpers

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.fossify.calendar.extensions.config
import org.fossify.calendar.extensions.eventsHelper
import org.fossify.calendar.extensions.setExactAlarm
import org.fossify.calendar.models.Event
import org.fossify.calendar.receivers.AgendaAlarmReceiver
import org.fossify.commons.helpers.YEAR_SECONDS

/**
 * The clock-style alarm for events.
 *
 * A Fossify reminder is a one-shot notification. This is different on purpose:
 * an exact alarm fires the configured lead time before the event starts and the
 * ringing keeps going until someone turns it off, like the phone's clock app.
 *
 * The alarm carries the event id and the occurrence start, never a cached
 * copy: when it fires the receiver reads the event again, so an event that was
 * deleted, moved or edited on another device never rings the wrong thing.
 */
object AgendaAlarms {

    const val ACTION_RING = "org.fossify.calendar.action.AGENDA_ALARM_RING"
    const val ACTION_STOP = "org.fossify.calendar.action.AGENDA_ALARM_STOP"

    /**
     * Every lead this event rings at, one per notification reminder.
     *
     * "2 minutos antes" and "1 minuto antes" on the same event mean two
     * alarms: the ringing starts at 2 minutes and rings again at 1 minute,
     * exactly like two entries in the clock app. Each reminder is its own
     * alarm instead of only the earliest one, which is what made a second
     * reminder silently never ring.
     *
     * Descending order, so the first ring is the earliest. An event without
     * any reminder falls back to the configured lead.
     */
    fun leadsSeconds(context: Context, event: Event): List<Long> {
        val reminders = event.getReminders()
            .filter { it.type == REMINDER_NOTIFICATION }
            .map { it.minutes }
        return leadsOfMinutes(reminders, context.config.agendaNotifyLead)
    }

    /**
     * The pure half of [leadsSeconds], so the rule can be tested without a
     * Context: one lead per distinct reminder minute, earliest first, and the
     * configured lead when the event has no notification reminder.
     */
    internal fun leadsOfMinutes(reminderMinutes: List<Int>, fallbackMinutes: Int): List<Long> {
        val leads = reminderMinutes
            .map { it.toLong() * SECONDS_PER_MINUTE }
            .distinct()
            .sortedDescending()
        return leads.ifEmpty { listOf(fallbackMinutes.toLong() * SECONDS_PER_MINUTE) }
    }

    /**
     * True when the clock-style alarm owns this event's reminders, so the
     * ordinary Fossify reminder notification must not be posted on top of it.
     *
     * Two notifications for the same event, posted at the same second, was
     * what made the ringing look broken: the reminder notification arrives with
     * its own sound and a snooze button, right after the alarm started.
     */
    fun covers(context: Context, event: Event): Boolean {
        val config = context.config
        return config.agendaNotifyEnabled &&
            config.agendaNotifyRemind &&
            !event.getIsAllDay() &&
            !event.isTask()
    }

    /**
     * Re-arms a ringing alarm after the user pressed snooze, so the ringing
     * comes back in [minutes] minutes for the same occurrence.
     */
    fun snooze(context: Context, eventId: Long, occurrenceStart: Long, minutes: Int) {
        val ringAt = System.currentTimeMillis() + minutes * SECONDS_PER_MINUTE * 1000L
        context.setExactAlarm(ringAt, snoozeIntent(context, eventId, occurrenceStart))
    }

    /**
     * Schedules one alarm per reminder for the next occurrence of an event.
     * Cheap to call more than once: the same event and lead always use the
     * same request code, so a reschedule replaces the previous alarm instead
     * of duplicating it.
     */
    fun scheduleFromEvent(context: Context, event: Event) {
        val config = context.config
        if (!config.agendaNotifyEnabled || !config.agendaNotifyRemind) {
            return
        }
        val id = event.id ?: return
        if (event.getIsAllDay() || event.isTask()) {
            return
        }
        if (event.repetitionExceptions.contains(Formatter.getTodayCode())) {
            return
        }

        val now = getNowSeconds()
        val candidates = ArrayList<Event>()
        context.eventsHelper.getEvents(now, now + YEAR_SECONDS, id, false) { it ->
            candidates.addAll(it.filter { candidate -> !candidate.isTaskCompleted() })
        }
        val next = candidates.minByOrNull { it.getEventStartTS() } ?: return
        schedule(context, next)
    }

    /** Schedules every reminder of one occurrence already resolved by the caller. */
    fun schedule(context: Context, occurrence: Event) {
        leadsSeconds(context, occurrence).forEach { schedule(context, occurrence, it) }
    }

    /** Schedules a single reminder occurrence. */
    fun schedule(context: Context, occurrence: Event, leadSeconds: Long) {
        val id = occurrence.id ?: return
        val eventStart = occurrence.getEventStartTS()
        val ringAt = (eventStart - leadSeconds) * 1000L
        if (eventStart <= getNowSeconds() || ringAt <= System.currentTimeMillis()) {
            return
        }

        context.setExactAlarm(ringAt, ringIntent(context, id, eventStart, leadSeconds))
    }

    /** Cancels every reminder armed for this occurrence of the event. */
    fun cancel(context: Context, event: Event, eventStart: Long) {
        val id = event.id ?: return
        leadsSeconds(context, event).forEach { lead ->
            ringIntent(context, id, eventStart, lead).cancel()
        }
    }

    /**
     * Distinct from [org.fossify.calendar.receivers.NotificationReceiver]'s
     * request code, so the alarm and the reminder of the same event never
     * overwrite each other. The occurrence start is part of the code, so a
     * repeated event can ring more than once on the same day, and the lead is
     * part of it too, so each reminder of the event gets an alarm of its own.
     */
    private fun ringIntent(
        context: Context,
        eventId: Long,
        eventStart: Long,
        leadSeconds: Long
    ): PendingIntent {
        val intent = Intent(context, AgendaAlarmReceiver::class.java).apply {
            action = ACTION_RING
            putExtra(EVENT_ID, eventId)
            putExtra(EVENT_OCCURRENCE_TS, eventStart)
            putExtra(EVENT_LEAD_SECONDS, leadSeconds)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode(eventId, eventStart, leadSeconds),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun requestCode(eventId: Long, eventStart: Long, leadSeconds: Long): Int =
        (REQUEST_CODE_BASE +
            (eventId * 31 + eventStart / 3600 + leadSeconds / SECONDS_PER_MINUTE) % REQUEST_CODE_RANGE
            ).toInt()

    /**
     * The snoozed alarm is the same occurrence at a moment the event's
     * reminders do not cover, so it needs a request code of its own; the
     * broadcast it carries is marked as snoozed and skips the window checks.
     */
    private fun snoozeIntent(context: Context, eventId: Long, eventStart: Long): PendingIntent {
        val intent = Intent(context, AgendaAlarmReceiver::class.java).apply {
            action = ACTION_RING
            putExtra(EVENT_ID, eventId)
            putExtra(EVENT_OCCURRENCE_TS, eventStart)
            putExtra(EVENT_ALARM_SNOOZED, true)
        }
        return PendingIntent.getBroadcast(
            context,
            (REQUEST_CODE_BASE + SNOOZE_SLOT +
                (eventId * 31 + eventStart / 3600) % (REQUEST_CODE_RANGE - SNOOZE_SLOT)).toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private const val REQUEST_CODE_BASE = 43_000
    private const val REQUEST_CODE_RANGE = 5_000
    private const val SNOOZE_SLOT = 2_500L
    private const val SECONDS_PER_MINUTE = 60L
}
