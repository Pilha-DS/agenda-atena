package org.fossify.calendar.helpers

import com.google.gson.Gson
import org.fossify.calendar.R
import org.fossify.calendar.activities.SimpleActivity
import org.fossify.calendar.databases.EventsDatabase
import org.fossify.calendar.extensions.calendarsDB
import org.fossify.calendar.extensions.cancelNotification
import org.fossify.calendar.extensions.cancelPendingIntent
import org.fossify.calendar.extensions.config
import org.fossify.calendar.extensions.eventsHelper
import org.fossify.calendar.extensions.scheduleNextEventReminder
import org.fossify.calendar.extensions.seconds
import org.fossify.calendar.extensions.updateWidgets
import org.fossify.calendar.helpers.IcsImporter.ImportResult
import org.fossify.calendar.models.Event
import org.fossify.calendar.models.HolidayMetadata
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.helpers.CHOPPED_LIST_DEFAULT_SIZE
import org.joda.time.DateTime
import org.joda.time.DateTimeZone

class HolidayHelper(private val activity: SimpleActivity) {
    companion object {
        val lock = Any()
    }

    fun load(): HolidayMetadata = activity.assets.open("holidays/metadata.json").bufferedReader().use {
        Gson().fromJson(it, HolidayMetadata::class.java)
    }

    fun refreshIfNeeded(): ImportResult = synchronized(lock) {
        val config = activity.config
        if (config.holidayPaths.isEmpty() && !config.hasPendingHolidayUpdate) return ImportResult.IMPORT_NOTHING_NEW
        updateSelection(config.holidayPaths, config.holidayReminders)
    }

    @Suppress("TooGenericExceptionCaught")
    fun updateSelection(paths: Set<String>, reminders: ArrayList<Int>): ImportResult = synchronized(lock) {
        try {
            val metadata = load()
            val availablePaths = metadata.countries.flatMap { it.paths }.toSet()
            val selectedPaths = paths.intersect(availablePaths)
            val config = activity.config
            if (selectedPaths == config.holidayPaths && reminders == config.holidayReminders &&
                metadata.version == config.holidayDataVersion
            ) {
                return ImportResult.IMPORT_NOTHING_NEW
            }

            var calendarId = activity.calendarsDB.getLocalCalendarIdWithClass(HOLIDAY_EVENT) ?: -1L
            val incoming = ArrayList<Event>()
            for (path in selectedPaths.sorted()) {
                incoming.addAll(
                    IcsImporter(activity).parseHolidays(path, calendarId, reminders) ?: return ImportResult.IMPORT_FAIL
                )
            }
            val holidays = incoming.distinctBy(::holidayKey)
            if (!config.saveHolidaySelection(selectedPaths, reminders, "")) return ImportResult.IMPORT_FAIL
            if (calendarId == -1L && holidays.isNotEmpty()) {
                calendarId = activity.eventsHelper.createPredefinedCalendar(
                    activity.getString(R.string.holidays), R.color.default_holidays_color, HOLIDAY_EVENT
                )
            }
            val removed = replaceHolidays(calendarId, holidays)
            removed.forEach {
                activity.cancelNotification(it)
                activity.cancelPendingIntent(it)
            }
            holidays.forEach { activity.scheduleNextEventReminder(it, false) }
            activity.updateWidgets()
            val saved = config.saveHolidaySelection(selectedPaths, reminders, metadata.version)
            if (saved) ImportResult.IMPORT_OK else ImportResult.IMPORT_FAIL
        } catch (e: Exception) {
            activity.showErrorToast(e)
            ImportResult.IMPORT_FAIL
        }
    }

    private fun replaceHolidays(calendarId: Long, holidays: List<Event>): List<Long> {
        val db = EventsDatabase.getInstance(activity)
        val events = db.EventsDao()
        val removed = ArrayList<Long>()
        db.runInTransaction {
            val incomingUids = holidays.map { it.importId }.toSet()
            val owned = events.getAllEventsWithCalendarIds(listOf(calendarId)).filter {
                it.importId.startsWith(MANAGED_HOLIDAY_PREFIX) ||
                    (it.source == SOURCE_IMPORTED_ICS && it.importId in incomingUids)
            }.mapNotNull { it.id }
            removed.addAll(owned)
            removed.chunked(CHOPPED_LIST_DEFAULT_SIZE).forEach {
                events.detachEventsWithParentIds(it)
                events.deleteEvents(it)
            }
            for (holiday in holidays) {
                holiday.calendarId = calendarId
                holiday.importId = MANAGED_HOLIDAY_PREFIX + holidayKey(holiday)
                holiday.id = events.insertOrUpdate(holiday)
            }
        }
        return removed
    }

    private fun holidayKey(event: Event) =
        "${event.importId}:${event.startTS}:${event.endTS}:" +
            "${event.repeatInterval}:${event.repeatRule}:${event.repeatLimit}"

    // ----------------------------------------------------------------------
    // BrasilAPI holidays
    //
    // These live in the same "Feriados" calendar as the ICS import, but under
    // their own import-id prefixes, so the two never delete each other's rows.
    // ----------------------------------------------------------------------

    /**
     * The monthly check: once a month, on the first open after the month
     * changed. Returns the number of holidays when a fetch happened, `null`
     * when nothing was due.
     */
    fun fetchBrasilApiIfDue(): Int? = synchronized(lock) {
        val config = activity.config
        if (!config.brasilApiHolidaysAutoFetch) return null
        val today = Formatter.getTodayCode()
        // A failed try is not retried on every open, only on the next day.
        if (config.brasilApiHolidayLastAttemptDay == today) return null
        if (config.brasilApiHolidayLastFetchDay.take(6) == today.take(6)) return null
        fetchBrasilApiNow()
    }

    /** Fetches the current year and replaces only the API-managed rows. */
    fun fetchBrasilApiNow(): Int = synchronized(lock) {
        val today = Formatter.getTodayCode()
        try {
            val year = today.take(4).toIntOrNull() ?: DateTime().year
            val holidays = BrasilApiHolidays.fetchYear(year)
            replaceBrasilApiHolidays(holidays)
            val config = activity.config
            config.brasilApiHolidayLastFetchDay = today
            config.brasilApiHolidayLastAttemptDay = today
            activity.updateWidgets()
            holidays.size
        } catch (error: Exception) {
            activity.config.brasilApiHolidayLastAttemptDay = today
            throw error
        }
    }

    /** Adds a holiday typed by the user; the monthly refresh keeps it. */
    fun addManualHoliday(title: String, dayCode: String): Boolean = synchronized(lock) {
        val calendarId = ensureHolidayCalendar()
        val event = buildHoliday(
            calendarId = calendarId,
            dayCode = dayCode,
            title = title.trim(),
            importId = "$BRASILAPI_HOLIDAY_MANUAL_PREFIX$dayCode:${System.currentTimeMillis()}"
        )
        activity.eventsHelper.insertEvent(event, addToCalDAV = false, showToasts = false)
        activity.updateWidgets()
        true
    }

    private fun ensureHolidayCalendar(): Long =
        activity.calendarsDB.getLocalCalendarIdWithClass(HOLIDAY_EVENT)
            ?: activity.eventsHelper.createPredefinedCalendar(
                activity.getString(R.string.holidays), R.color.default_holidays_color, HOLIDAY_EVENT
            )

    private fun replaceBrasilApiHolidays(holidays: List<BrasilApiHoliday>) {
        if (holidays.isEmpty()) return
        val calendarId = ensureHolidayCalendar()
        val db = EventsDatabase.getInstance(activity)
        val events = db.EventsDao()
        db.runInTransaction {
            val owned = events.getAllEventsWithCalendarIds(listOf(calendarId))
                .filter { it.importId.startsWith(BRASILAPI_HOLIDAY_API_PREFIX) }
                .mapNotNull { it.id }
            owned.chunked(CHOPPED_LIST_DEFAULT_SIZE).forEach {
                events.detachEventsWithParentIds(it)
                events.deleteEvents(it)
            }
            holidays.forEach { holiday ->
                events.insertOrUpdate(
                    buildHoliday(
                        calendarId = calendarId,
                        dayCode = holiday.dayCode,
                        title = holiday.title,
                        importId = "$BRASILAPI_HOLIDAY_API_PREFIX${holiday.dayCode}:${holiday.title}"
                    )
                )
            }
        }
    }

    private fun buildHoliday(calendarId: Long, dayCode: String, title: String, importId: String): Event {
        // All-day, local midnight to the next midnight (end is exclusive), the
        // same shape the ICS importer produces.
        val start = Formatter.getLocalDateTimeFromCode(dayCode).withTimeAtStartOfDay()
        return Event(
            id = null,
            startTS = start.seconds(),
            endTS = start.plusDays(1).seconds(),
            title = title,
            importId = importId,
            timeZone = DateTimeZone.getDefault().id,
            flags = FLAG_ALL_DAY,
            calendarId = calendarId,
            source = SOURCE_SIMPLE_CALENDAR,
            type = TYPE_EVENT
        )
    }
}
