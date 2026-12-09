package org.fossify.calendar.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import org.fossify.calendar.extensions.config
import org.fossify.calendar.extensions.eventsDB
import org.fossify.calendar.helpers.AgendaAlarms
import org.fossify.calendar.helpers.EVENT_ALARM_SNOOZED
import org.fossify.calendar.helpers.EVENT_ID
import org.fossify.calendar.helpers.EVENT_LEAD_SECONDS
import org.fossify.calendar.helpers.EVENT_OCCURRENCE_TS
import org.fossify.calendar.services.AgendaAlarmService
import org.fossify.commons.helpers.ensureBackgroundThread

/**
 * Receives the exact alarm of an event and starts the ringing.
 *
 * The event is read again here on purpose: the alarm only knows an id and the
 * occurrence start, so an event deleted, moved or turned into an all-day one
 * after the alarm was set does not ring.
 */
class AgendaAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AgendaAlarms.ACTION_RING) {
            return
        }

        val eventId = intent.getLongExtra(EVENT_ID, -1L)
        val occurrenceStart = intent.getLongExtra(EVENT_OCCURRENCE_TS, -1L)
        if (eventId == -1L || occurrenceStart == -1L) {
            return
        }
        // Each reminder of the event is its own alarm, so the lead that fired
        // travels with it. -1 means an alarm armed by an older version.
        val leadSeconds = intent.getLongExtra(EVENT_LEAD_SECONDS, -1L)
        // A snoozed alarm fires at a moment the reminders do not cover.
        val snoozed = intent.getBooleanExtra(EVENT_ALARM_SNOOZED, false)

        val pendingResult = goAsync()
        ensureBackgroundThread {
            try {
                val reason = skipReason(context, eventId, occurrenceStart, leadSeconds, snoozed)
                if (reason == null) {
                    Log.i(TAG, "ringing event $eventId at $occurrenceStart (lead ${leadSeconds}s, snoozed $snoozed)")
                    AgendaAlarmService.start(context, eventId, occurrenceStart)
                } else {
                    Log.i(TAG, "alarm for event $eventId skipped: $reason")
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    /** `null` when the alarm should ring, otherwise why it should not. */
    private fun skipReason(
        context: Context,
        eventId: Long,
        occurrenceStart: Long,
        alarmLeadSeconds: Long,
        snoozed: Boolean
    ): String? {
        val event = context.eventsDB.getEventOrTaskWithId(eventId) ?: return "gone"
        if (event.getIsAllDay() || event.isTask()) return "not-timed"

        val config = context.config
        if (!config.agendaNotifyEnabled || !config.agendaNotifyRemind) return "disabled"

        // The user asked for this one explicitly: it can land after the start.
        if (snoozed) return null

        // A reminder removed from the event must not ring anymore, even though
        // its alarm was already armed.
        val eventLeads = AgendaAlarms.leadsSeconds(context, event)
        val leadSeconds = if (alarmLeadSeconds >= 0L) {
            if (alarmLeadSeconds !in eventLeads) return "reminder-removed"
            alarmLeadSeconds
        } else {
            eventLeads.first()
        }

        val now = System.currentTimeMillis() / 1000L
        // A stale alarm after a reboot, or one whose event already ended.
        if (now > occurrenceStart + LATE_TOLERANCE_SECONDS) return "too-late"
        // Fired before the window, i.e. the alarm outlived a reschedule.
        if (now < occurrenceStart - leadSeconds - EARLY_TOLERANCE_SECONDS) return "too-early"
        return null
    }

    private companion object {
        const val TAG = "AgendaAlarm"

        /** An alarm that fires this long after the start is stale. */
        const val LATE_TOLERANCE_SECONDS = 5L * 60L

        /** Clock drift and doze wake-ups around the trigger time. */
        const val EARLY_TOLERANCE_SECONDS = 60L
    }
}
