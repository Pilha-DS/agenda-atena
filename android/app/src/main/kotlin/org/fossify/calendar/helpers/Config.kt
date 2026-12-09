package org.fossify.calendar.helpers

import android.content.Context
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Build
import org.fossify.calendar.R
import org.fossify.calendar.extensions.config
import org.fossify.calendar.extensions.scheduleCalDAVSync
import org.fossify.commons.extensions.getDefaultAlarmTitle
import org.fossify.commons.helpers.BaseConfig
import org.fossify.commons.helpers.DAY_MINUTES
import org.fossify.commons.helpers.YEAR_SECONDS
import java.util.UUID

class Config(context: Context) : BaseConfig(context) {
    companion object {
        fun newInstance(context: Context) = Config(context)
    }

    var showWeekNumbers: Boolean
        get() = prefs.getBoolean(WEEK_NUMBERS, false)
        set(showWeekNumbers) = prefs.edit().putBoolean(WEEK_NUMBERS, showWeekNumbers).apply()

    var startWeeklyAt: Int
        get() = prefs.getInt(START_WEEKLY_AT, 7)
        set(startWeeklyAt) = prefs.edit().putInt(START_WEEKLY_AT, startWeeklyAt).apply()

    var startWeekWithCurrentDay: Boolean
        get() = prefs.getBoolean(START_WEEK_WITH_CURRENT_DAY, false)
        set(startWeekWithCurrentDay) = prefs.edit()
            .putBoolean(START_WEEK_WITH_CURRENT_DAY, startWeekWithCurrentDay).apply()

    var showMidnightSpanningEventsAtTop: Boolean
        get() = prefs.getBoolean(SHOW_MIDNIGHT_SPANNING_EVENTS_AT_TOP, true)
        set(midnightSpanning) = prefs.edit()
            .putBoolean(SHOW_MIDNIGHT_SPANNING_EVENTS_AT_TOP, midnightSpanning).apply()

    var allowCustomizeDayCount: Boolean
        get() = prefs.getBoolean(ALLOW_CUSTOMIZE_DAY_COUNT, true)
        set(allow) = prefs.edit().putBoolean(ALLOW_CUSTOMIZE_DAY_COUNT, allow).apply()

    var vibrateOnReminder: Boolean
        get() = prefs.getBoolean(VIBRATE, false)
        set(vibrate) = prefs.edit().putBoolean(VIBRATE, vibrate).apply()

    @Deprecated("Not used on Oreo+ devices")
    var reminderSoundUri: String
        get() = prefs.getString(
            REMINDER_SOUND_URI,
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION).toString()
        )!!
        set(reminderSoundUri) = prefs.edit().putString(REMINDER_SOUND_URI, reminderSoundUri).apply()

    @Deprecated("Not used on Oreo+ devices")
    var reminderSoundTitle: String
        get() = prefs.getString(
            REMINDER_SOUND_TITLE,
            context.getDefaultAlarmTitle(RingtoneManager.TYPE_NOTIFICATION)
        )!!
        set(reminderSoundTitle) = prefs.edit().putString(REMINDER_SOUND_TITLE, reminderSoundTitle)
            .apply()

    @Deprecated("Not used on Oreo+ devices")
    var lastSoundUri: String
        get() = prefs.getString(LAST_SOUND_URI, "")!!
        set(lastSoundUri) = prefs.edit().putString(LAST_SOUND_URI, lastSoundUri).apply()

    var lastReminderChannel: Long
        get() = prefs.getLong(LAST_REMINDER_CHANNEL_ID, 0L)
        set(lastReminderChannel) = prefs.edit()
            .putLong(LAST_REMINDER_CHANNEL_ID, lastReminderChannel).apply()

    var storedView: Int
        get() = prefs.getInt(VIEW, MONTHLY_DAILY_VIEW)
        set(view) = prefs.edit().putInt(VIEW, view).apply()

    /**
     * The start screen is the month grid with the selected day's events right
     * under it, like the desktop app. An install from before that preference
     * sits on the plain month view, where the grid takes the whole screen and
     * the day's events only appear after opening the day: move it once, then
     * respect whatever the user picks in the view switcher.
     */
    fun useMonthlyDailyAsStartView() {
        if (prefs.getBoolean(DEFAULT_VIEW_MIGRATED, false)) return
        if (prefs.getInt(VIEW, MONTHLY_VIEW) == MONTHLY_VIEW) {
            prefs.edit().putInt(VIEW, MONTHLY_DAILY_VIEW).apply()
        }
        prefs.edit().putBoolean(DEFAULT_VIEW_MIGRATED, true).apply()
    }

    var lastEventReminderMinutes1: Int
        get() = prefs.getInt(LAST_EVENT_REMINDER_MINUTES, 10)
        set(lastEventReminderMinutes) = prefs.edit()
            .putInt(LAST_EVENT_REMINDER_MINUTES, lastEventReminderMinutes).apply()

    var lastEventReminderMinutes2: Int
        get() = prefs.getInt(LAST_EVENT_REMINDER_MINUTES_2, REMINDER_OFF)
        set(lastEventReminderMinutes2) = prefs.edit()
            .putInt(LAST_EVENT_REMINDER_MINUTES_2, lastEventReminderMinutes2).apply()

    var lastEventReminderMinutes3: Int
        get() = prefs.getInt(LAST_EVENT_REMINDER_MINUTES_3, REMINDER_OFF)
        set(lastEventReminderMinutes3) = prefs.edit()
            .putInt(LAST_EVENT_REMINDER_MINUTES_3, lastEventReminderMinutes3).apply()

    var displayPastEvents: Int
        get() = prefs.getInt(DISPLAY_PAST_EVENTS, DAY_MINUTES)
        set(displayPastEvents) = prefs.edit().putInt(DISPLAY_PAST_EVENTS, displayPastEvents).apply()

    var displayCalendars: Set<String>
        get() = prefs.getStringSet(DISPLAY_CALENDARS, HashSet())!!
        set(displayCalendars) = prefs.edit().remove(DISPLAY_CALENDARS)
            .putStringSet(DISPLAY_CALENDARS, displayCalendars).apply()

    var quickFilterCalendars: Set<String>
        get() = prefs.getStringSet(QUICK_FILTER_CALENDARS, HashSet())!!
        set(quickFilterCalendars) = prefs.edit().remove(QUICK_FILTER_CALENDARS)
            .putStringSet(QUICK_FILTER_CALENDARS, quickFilterCalendars).apply()

    fun addQuickFilterCalendar(type: String) {
        val currQuickFilterCalendars = HashSet(quickFilterCalendars)
        currQuickFilterCalendars.add(type)
        quickFilterCalendars = currQuickFilterCalendars
    }

    val holidayPaths: Set<String>
        get() = prefs.getStringSet(HOLIDAY_PATHS, emptySet())!!.toSet()

    val holidayReminders: ArrayList<Int>
        get() = prefs.getString(HOLIDAY_REMINDERS, REMINDER_DEFAULT_VALUE)!!
            .split(",").map { it.toInt() }.toCollection(ArrayList())

    val holidayDataVersion: String
        get() = prefs.getString(HOLIDAY_DATA_VERSION, "")!!

    /** Automatic BrasilAPI fetch, off by default (it needs the network). */
    var brasilApiHolidaysAutoFetch: Boolean
        get() = prefs.getBoolean(BRASILAPI_HOLIDAY_AUTO, false)
        set(value) = prefs.edit().putBoolean(BRASILAPI_HOLIDAY_AUTO, value).apply()

    val brasilApiHolidayRegion: String
        get() = prefs.getString(BRASILAPI_HOLIDAY_REGION, BRASILAPI_HOLIDAY_REGION_BRAZIL)!!

    var brasilApiHolidayLastFetchDay: String
        get() = prefs.getString(BRASILAPI_HOLIDAY_LAST_FETCH_DAY, "")!!
        set(value) = prefs.edit().putString(BRASILAPI_HOLIDAY_LAST_FETCH_DAY, value).apply()

    var brasilApiHolidayLastAttemptDay: String
        get() = prefs.getString(BRASILAPI_HOLIDAY_LAST_ATTEMPT_DAY, "")!!
        set(value) = prefs.edit().putString(BRASILAPI_HOLIDAY_LAST_ATTEMPT_DAY, value).apply()

    val hasPendingHolidayUpdate: Boolean
        get() = prefs.contains(HOLIDAY_PATHS) && holidayDataVersion.isEmpty()

    var showHolidayManagementNotice: Boolean
        get() = prefs.getBoolean(HOLIDAY_MANAGEMENT_NOTICE, false)
        set(show) = prefs.edit().putBoolean(HOLIDAY_MANAGEMENT_NOTICE, show).apply()

    fun initializeHolidayManagementNotice(versionCode: Int) {
        if (!prefs.contains(HOLIDAY_MANAGEMENT_NOTICE)) {
            showHolidayManagementNotice = lastVersion in 1..<versionCode
        }
    }

    fun saveHolidaySelection(paths: Set<String>, reminders: List<Int>, version: String): Boolean =
        prefs.edit()
            .putStringSet(HOLIDAY_PATHS, paths)
            .putString(HOLIDAY_REMINDERS, reminders.joinToString(","))
            .putString(HOLIDAY_DATA_VERSION, version)
            .commit()

    var listWidgetViewToOpen: Int
        get() = prefs.getInt(LIST_WIDGET_VIEW_TO_OPEN, DAILY_VIEW)
        set(viewToOpenFromListWidget) = prefs.edit()
            .putInt(LIST_WIDGET_VIEW_TO_OPEN, viewToOpenFromListWidget).apply()

    var caldavSync: Boolean
        get() = prefs.getBoolean(CALDAV_SYNC, false)
        set(caldavSync) {
            context.scheduleCalDAVSync(caldavSync)
            prefs.edit().putBoolean(CALDAV_SYNC, caldavSync).apply()
        }

    var caldavSyncedCalendarIds: String
        get() = prefs.getString(CALDAV_SYNCED_CALENDAR_IDS, "")!!
        set(calendarIDs) = prefs.edit().putString(CALDAV_SYNCED_CALENDAR_IDS, calendarIDs).apply()

    /**
     * Atena Hub: the sync is off while there is no URL and token, and the
     * events keep working locally, exactly like before the feature existed.
     */
    var agendaSyncUrl: String
        get() = prefs.getString(AGENDA_SYNC_URL, "")!!
        set(url) = prefs.edit().putString(AGENDA_SYNC_URL, url.trim()).apply()

    var agendaSyncToken: String
        get() = prefs.getString(AGENDA_SYNC_TOKEN, "")!!
        set(token) = prefs.edit().putString(AGENDA_SYNC_TOKEN, token.trim()).apply()

    var agendaSyncDeviceName: String
        get() = prefs.getString(AGENDA_SYNC_DEVICE_NAME, "")!!.ifEmpty { Build.MODEL ?: "" }
        set(name) = prefs.edit().putString(AGENDA_SYNC_DEVICE_NAME, name.trim()).apply()

    /** Stable per-install id, so renaming the device keeps its history. */
    val agendaSyncDeviceId: String
        get() {
            val stored = prefs.getString(AGENDA_SYNC_DEVICE_ID, "")!!
            if (stored.isNotEmpty()) {
                return stored
            }
            val generated = UUID.randomUUID().toString()
            prefs.edit().putString(AGENDA_SYNC_DEVICE_ID, generated).apply()
            return generated
        }

    var agendaSyncCursor: Long
        get() = prefs.getLong(AGENDA_SYNC_CURSOR, 0L)
        set(cursor) = prefs.edit().putLong(AGENDA_SYNC_CURSOR, cursor).apply()

    /** Quick timers are a stream of their own: the events cursor means nothing here. */
    var agendaTimerCursor: Long
        get() = prefs.getLong(AGENDA_TIMER_CURSOR, 0L)
        set(cursor) = prefs.edit().putLong(AGENDA_TIMER_CURSOR, cursor).apply()

    var agendaSyncLastAt: Long
        get() = prefs.getLong(AGENDA_SYNC_LAST_AT, 0L)
        set(syncedAt) = prefs.edit().putLong(AGENDA_SYNC_LAST_AT, syncedAt).apply()

    /** Prefer opaque bus sync; falls back to Sync Adapter. */
    var agendaBusMessagingEnabled: Boolean
        get() = prefs.getBoolean(AGENDA_BUS_MESSAGING, true)
        set(enabled) = prefs.edit().putBoolean(AGENDA_BUS_MESSAGING, enabled).apply()

    /**
     * Day notifications: the morning summary and the heads-up before each
     * event. On by default — they are the reason the app runs in the
     * background — and they work with or without the hub.
     */
    var agendaNotifyEnabled: Boolean
        get() = prefs.getBoolean(AGENDA_NOTIFY_ENABLED, true)
        set(enabled) = prefs.edit().putBoolean(AGENDA_NOTIFY_ENABLED, enabled).apply()

    var agendaNotifyDigest: Boolean
        get() = prefs.getBoolean(AGENDA_NOTIFY_DIGEST, true)
        set(enabled) = prefs.edit().putBoolean(AGENDA_NOTIFY_DIGEST, enabled).apply()

    /** Minutes since midnight, e.g. 420 for 07:00. */
    var agendaNotifyDigestAt: Int
        get() = prefs.getInt(AGENDA_NOTIFY_DIGEST_AT, AGENDA_NOTIFY_DEFAULT_DIGEST_AT)
        set(minutes) = prefs.edit().putInt(AGENDA_NOTIFY_DIGEST_AT, minutes).apply()

    var agendaNotifyRemind: Boolean
        get() = prefs.getBoolean(AGENDA_NOTIFY_REMIND, true)
        set(enabled) = prefs.edit().putBoolean(AGENDA_NOTIFY_REMIND, enabled).apply()

    var agendaNotifyLead: Int
        get() = prefs.getInt(AGENDA_NOTIFY_LEAD, AGENDA_NOTIFY_DEFAULT_LEAD)
        set(minutes) = prefs.edit().putInt(AGENDA_NOTIFY_LEAD, minutes.coerceIn(1, DAY_MINUTES)).apply()

    /** Day code (yyyyMMdd) of the last digest, so it shows up once a day. */
    var agendaNotifyDigestDay: String
        get() = prefs.getString(AGENDA_NOTIFY_DIGEST_DAY, "")!!
        set(dayCode) = prefs.edit().putString(AGENDA_NOTIFY_DIGEST_DAY, dayCode).apply()

    /** "uuid@startTS" already announced, kept small by the worker. */
    var agendaNotifySent: Set<String>
        get() = prefs.getStringSet(AGENDA_NOTIFY_SENT, emptySet()) ?: emptySet()
        set(keys) = prefs.edit().putStringSet(AGENDA_NOTIFY_SENT, keys).apply()

    val agendaSyncConfigured: Boolean
        get() = agendaSyncUrl.isNotEmpty() && agendaSyncToken.isNotEmpty()

    /**
     * Atena Protocol v1 methods, comma-separated (`EMBEDDED,SERVICE,HUB`).
     * Empty keeps the legacy document sync exactly as it was.
     */
    var agendaStreamModes: String
        get() = prefs.getString(AGENDA_STREAM_MODES, "")!!
        set(modes) = prefs.edit().putString(AGENDA_STREAM_MODES, modes).apply()

    /** Pairing secret of this device's embedded server. */
    var agendaStreamEmbeddedToken: String
        get() = prefs.getString(AGENDA_STREAM_EMBEDDED_TOKEN, "")!!
        set(token) = prefs.edit().putString(AGENDA_STREAM_EMBEDDED_TOKEN, token.trim()).apply()

    /** The hub used directly by the app (HUB method), not the daemon's fallback. */
    var agendaStreamHubUrl: String
        get() = prefs.getString(AGENDA_STREAM_HUB_URL, "")!!
        set(url) = prefs.edit().putString(AGENDA_STREAM_HUB_URL, url.trim()).apply()

    var agendaStreamHubToken: String
        get() = prefs.getString(AGENDA_STREAM_HUB_TOKEN, "")!!
        set(token) = prefs.edit().putString(AGENDA_STREAM_HUB_TOKEN, token.trim()).apply()

    val agendaStreamsActive: Boolean
        get() = agendaStreamModes.isNotBlank()

    /** Forgets the server and the token; the device id survives a reconnect. */
    fun clearAgendaSync() {
        prefs.edit()
            .remove(AGENDA_SYNC_URL)
            .remove(AGENDA_SYNC_TOKEN)
            .remove(AGENDA_SYNC_CURSOR)
            .remove(AGENDA_TIMER_CURSOR)
            .remove(AGENDA_SYNC_LAST_AT)
            .apply()
    }

    var lastUsedCaldavCalendarId: Int
        get() = prefs.getInt(
            LAST_USED_CALDAV_CALENDAR,
            getSyncedCalendarIdsAsList().firstOrNull() ?: STORED_LOCALLY_ONLY
        )
        set(calendarId) = prefs.edit().putInt(LAST_USED_CALDAV_CALENDAR, calendarId).apply()

    var lastUsedLocalCalendarId: Long
        get() = prefs.getLong(LAST_USED_LOCAL_CALENDAR_ID, LOCAL_CALENDAR_ID)
        set(lastUsedLocalCalendarId) = prefs.edit()
            .putLong(LAST_USED_LOCAL_CALENDAR_ID, lastUsedLocalCalendarId).apply()

    var lastUsedIgnoreCalendarsState: Boolean
        get() = prefs.getBoolean(LAST_USED_IGNORE_CALENDARS_STATE, false)
        set(lastUsedIgnoreCalendarsState) = prefs.edit()
            .putBoolean(LAST_USED_IGNORE_CALENDARS_STATE, lastUsedIgnoreCalendarsState).apply()

    var reminderAudioStream: Int
        get() = prefs.getInt(REMINDER_AUDIO_STREAM, AudioManager.STREAM_NOTIFICATION)
        set(reminderAudioStream) = prefs.edit().putInt(REMINDER_AUDIO_STREAM, reminderAudioStream)
            .apply()

    var replaceDescription: Boolean
        get() = prefs.getBoolean(REPLACE_DESCRIPTION, false)
        set(replaceDescription) = prefs.edit().putBoolean(REPLACE_DESCRIPTION, replaceDescription)
            .apply()

    var displayDescription: Boolean
        get() = prefs.getBoolean(DISPLAY_DESCRIPTION, true)
        set(displayDescription) = prefs.edit().putBoolean(DISPLAY_DESCRIPTION, displayDescription)
            .apply()

    var showGrid: Boolean
        get() = prefs.getBoolean(SHOW_GRID, false)
        set(showGrid) = prefs.edit().putBoolean(SHOW_GRID, showGrid).apply()

    var loopReminders: Boolean
        get() = prefs.getBoolean(LOOP_REMINDERS, false)
        set(loopReminders) = prefs.edit().putBoolean(LOOP_REMINDERS, loopReminders).apply()

    var dimPastEvents: Boolean
        get() = prefs.getBoolean(DIM_PAST_EVENTS, true)
        set(dimPastEvents) = prefs.edit().putBoolean(DIM_PAST_EVENTS, dimPastEvents).apply()

    var dimCompletedTasks: Boolean
        get() = prefs.getBoolean(DIM_COMPLETED_TASKS, true)
        set(dimCompletedTasks) = prefs.edit().putBoolean(DIM_COMPLETED_TASKS, dimCompletedTasks)
            .apply()

    fun getSyncedCalendarIdsAsList() =
        caldavSyncedCalendarIds.split(",").filter { it.trim().isNotEmpty() }
            .map { Integer.parseInt(it) }.toMutableList() as ArrayList<Int>

    fun getDisplayCalendarsAsList() =
        displayCalendars.map { it.toLong() }.toMutableList() as ArrayList<Long>

    fun addDisplayCalendar(type: String) {
        addDisplayCalendars(HashSet(listOf(type)))
    }

    private fun addDisplayCalendars(types: Set<String>) {
        val currDisplayCalendars = HashSet(displayCalendars)
        currDisplayCalendars.addAll(types)
        displayCalendars = currDisplayCalendars
    }

    fun removeDisplayCalendars(types: Set<String>) {
        val currDisplayCalendars = HashSet(displayCalendars)
        currDisplayCalendars.removeAll(types)
        displayCalendars = currDisplayCalendars
    }

    var usePreviousEventReminders: Boolean
        get() = prefs.getBoolean(USE_PREVIOUS_EVENT_REMINDERS, true)
        set(usePreviousEventReminders) = prefs.edit()
            .putBoolean(USE_PREVIOUS_EVENT_REMINDERS, usePreviousEventReminders).apply()

    var defaultReminder1: Int
        get() = prefs.getInt(DEFAULT_REMINDER_1, 10)
        set(defaultReminder1) = prefs.edit().putInt(DEFAULT_REMINDER_1, defaultReminder1).apply()

    var defaultReminder2: Int
        get() = prefs.getInt(DEFAULT_REMINDER_2, REMINDER_OFF)
        set(defaultReminder2) = prefs.edit().putInt(DEFAULT_REMINDER_2, defaultReminder2).apply()

    var defaultReminder3: Int
        get() = prefs.getInt(DEFAULT_REMINDER_3, REMINDER_OFF)
        set(defaultReminder3) = prefs.edit().putInt(DEFAULT_REMINDER_3, defaultReminder3).apply()

    var pullToRefresh: Boolean
        get() = prefs.getBoolean(PULL_TO_REFRESH, false)
        set(pullToRefresh) = prefs.edit().putBoolean(PULL_TO_REFRESH, pullToRefresh).apply()

    var lastVibrateOnReminder: Boolean
        get() = prefs.getBoolean(LAST_VIBRATE_ON_REMINDER, context.config.vibrateOnReminder)
        set(lastVibrateOnReminder) = prefs.edit()
            .putBoolean(LAST_VIBRATE_ON_REMINDER, lastVibrateOnReminder).apply()

    var defaultStartTime: Int
        get() = prefs.getInt(DEFAULT_START_TIME, DEFAULT_START_TIME_NEXT_FULL_HOUR)
        set(defaultStartTime) = prefs.edit().putInt(DEFAULT_START_TIME, defaultStartTime).apply()

    var defaultDuration: Int
        get() = prefs.getInt(DEFAULT_DURATION, 0)
        set(defaultDuration) = prefs.edit().putInt(DEFAULT_DURATION, defaultDuration).apply()

    var defaultCalendarId: Long
        get() = prefs.getLong(DEFAULT_CALENDAR_ID, -1L)
        set(defaultCalendarId) = prefs.edit().putLong(DEFAULT_CALENDAR_ID, defaultCalendarId)
            .apply()

    var allowChangingTimeZones: Boolean
        get() = prefs.getBoolean(ALLOW_CHANGING_TIME_ZONES, false)
        set(allowChangingTimeZones) = prefs.edit()
            .putBoolean(ALLOW_CHANGING_TIME_ZONES, allowChangingTimeZones).apply()

    var addBirthdaysAutomatically: Boolean
        get() = prefs.getBoolean(ADD_BIRTHDAYS_AUTOMATICALLY, false)
        set(addBirthdaysAutomatically) = prefs.edit()
            .putBoolean(ADD_BIRTHDAYS_AUTOMATICALLY, addBirthdaysAutomatically).apply()

    var addAnniversariesAutomatically: Boolean
        get() = prefs.getBoolean(ADD_ANNIVERSARIES_AUTOMATICALLY, false)
        set(addAnniversariesAutomatically) = prefs.edit()
            .putBoolean(ADD_ANNIVERSARIES_AUTOMATICALLY, addAnniversariesAutomatically).apply()

    var birthdayReminders: ArrayList<Int>
        get() = prefs.getString(BIRTHDAY_REMINDERS, REMINDER_DEFAULT_VALUE)!!.split(",")
            .map { it.toInt() }.toMutableList() as ArrayList<Int>
        set(birthdayReminders) = prefs.edit()
            .putString(BIRTHDAY_REMINDERS, birthdayReminders.joinToString(",")).apply()

    var anniversaryReminders: ArrayList<Int>
        get() = prefs.getString(ANNIVERSARY_REMINDERS, REMINDER_DEFAULT_VALUE)!!.split(",")
            .map { it.toInt() }.toMutableList() as ArrayList<Int>
        set(anniversaryReminders) = prefs.edit()
            .putString(ANNIVERSARY_REMINDERS, anniversaryReminders.joinToString(",")).apply()

    var exportEvents: Boolean
        get() = prefs.getBoolean(EXPORT_EVENTS, true)
        set(exportEvents) = prefs.edit().putBoolean(EXPORT_EVENTS, exportEvents).apply()

    var exportTasks: Boolean
        get() = prefs.getBoolean(EXPORT_TASKS, true)
        set(exportTasks) = prefs.edit().putBoolean(EXPORT_TASKS, exportTasks).apply()

    var exportPastEntries: Boolean
        get() = prefs.getBoolean(EXPORT_PAST_EVENTS, true)
        set(exportPastEvents) = prefs.edit().putBoolean(EXPORT_PAST_EVENTS, exportPastEvents)
            .apply()

    var weeklyViewItemHeightMultiplier: Float
        get() = prefs.getFloat(WEEKLY_VIEW_ITEM_HEIGHT_MULTIPLIER, 1f)
        set(weeklyViewItemHeightMultiplier) = prefs.edit()
            .putFloat(WEEKLY_VIEW_ITEM_HEIGHT_MULTIPLIER, weeklyViewItemHeightMultiplier).apply()

    var weeklyViewDays: Int
        get() = prefs.getInt(WEEKLY_VIEW_DAYS, 7)
        set(weeklyViewDays) = prefs.edit().putInt(WEEKLY_VIEW_DAYS, weeklyViewDays).apply()

    var highlightWeekends: Boolean
        get() = prefs.getBoolean(HIGHLIGHT_WEEKENDS, false)
        set(highlightWeekends) = prefs.edit().putBoolean(HIGHLIGHT_WEEKENDS, highlightWeekends)
            .apply()

    var highlightWeekendsColor: Int
        get() = prefs.getInt(HIGHLIGHT_WEEKENDS_COLOR, context.resources.getColor(R.color.red_text))
        set(highlightWeekendsColor) = prefs.edit()
            .putInt(HIGHLIGHT_WEEKENDS_COLOR, highlightWeekendsColor).apply()

    var lastUsedEventSpan: Int
        get() = prefs.getInt(LAST_USED_EVENT_SPAN, YEAR_SECONDS)
        set(lastUsedEventSpan) = prefs.edit().putInt(LAST_USED_EVENT_SPAN, lastUsedEventSpan)
            .apply()

    var allowCreatingTasks: Boolean
        get() = prefs.getBoolean(ALLOW_CREATING_TASKS, true)
        set(allowCreatingTasks) = prefs.edit().putBoolean(ALLOW_CREATING_TASKS, allowCreatingTasks)
            .apply()

    var wasFilteredOutWarningShown: Boolean
        get() = prefs.getBoolean(WAS_FILTERED_OUT_WARNING_SHOWN, false)
        set(wasFilteredOutWarningShown) = prefs.edit()
            .putBoolean(WAS_FILTERED_OUT_WARNING_SHOWN, wasFilteredOutWarningShown).apply()

    var autoBackupCalendars: Set<String>
        get() = prefs.getStringSet(AUTO_BACKUP_CALENDARS, HashSet())!!
        set(autoBackupCalendars) = prefs.edit().remove(AUTO_BACKUP_CALENDARS)
            .putStringSet(AUTO_BACKUP_CALENDARS, autoBackupCalendars).apply()

    var autoBackupEvents: Boolean
        get() = prefs.getBoolean(AUTO_BACKUP_EVENTS, true)
        set(autoBackupEvents) = prefs.edit().putBoolean(AUTO_BACKUP_EVENTS, autoBackupEvents)
            .apply()

    var autoBackupTasks: Boolean
        get() = prefs.getBoolean(AUTO_BACKUP_TASKS, true)
        set(autoBackupTasks) = prefs.edit().putBoolean(AUTO_BACKUP_TASKS, autoBackupTasks).apply()

    var autoBackupPastEntries: Boolean
        get() = prefs.getBoolean(AUTO_BACKUP_PAST_ENTRIES, true)
        set(autoBackupPastEntries) = prefs.edit()
            .putBoolean(AUTO_BACKUP_PAST_ENTRIES, autoBackupPastEntries).apply()

    var lastUsedShowListWidgetHeader: Boolean
        get() = prefs.getBoolean(LAST_USED_SHOW_LIST_WIDGET_HEADER, true)
        set(lastUsedShowListWidgetHeader) = prefs.edit()
            .putBoolean(LAST_USED_SHOW_LIST_WIDGET_HEADER, lastUsedShowListWidgetHeader).apply()
}
