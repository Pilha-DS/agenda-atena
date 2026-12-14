/*
 * Copyright (c) 2026 Open Apps Labs
 *
 * This file is part of Agenda
 *
 * Agenda is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 *
 * Agenda is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with Agenda.
 * If not, see <https://www.gnu.org/licenses/>.
 */

package com.openappslabs.agenda.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.openappslabs.agenda.data.holiday.HolidayConfig
import com.openappslabs.agenda.data.holiday.HolidayPreferences
import com.openappslabs.agenda.data.holiday.HolidaySync
import com.openappslabs.agenda.data.model.Event
import com.openappslabs.agenda.data.model.EventTimes
import com.openappslabs.agenda.data.model.Holiday
import com.openappslabs.agenda.data.model.HolidayDraft
import com.openappslabs.agenda.data.model.QuickTimer
import com.openappslabs.agenda.data.model.QuickTimerTimes
import com.openappslabs.agenda.data.notify.NotifyPlan
import com.openappslabs.agenda.data.notify.NotifyPreferences
import com.openappslabs.agenda.data.repository.EventRepository
import com.openappslabs.agenda.data.repository.HolidayRepository
import com.openappslabs.agenda.data.repository.QuickTimerRepository
import com.openappslabs.agenda.data.sync.ATENA_SYNC_LOOPBACK
import com.openappslabs.agenda.data.sync.AgendaSyncEngine
import com.openappslabs.agenda.data.sync.AtenaSyncLocal
import com.openappslabs.agenda.data.sync.SyncConfig
import com.openappslabs.agenda.data.sync.SyncErrorKind
import com.openappslabs.agenda.data.sync.SyncException
import com.openappslabs.agenda.data.sync.SyncPreferences
import com.openappslabs.agenda.data.sync.SyncUiState
import com.openappslabs.agenda.platform.WindowPreferences
import com.openappslabs.agenda.ui.i18n.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * State of the window. The composables only read these values and call the
 * functions below — loading, validating and persisting happens here.
 */
class AgendaState(
    private val repository: EventRepository,
    private val timerRepository: QuickTimerRepository,
    private val holidayRepository: HolidayRepository,
    private val syncEngine: AgendaSyncEngine,
    private val preferences: SyncPreferences,
    private val notifyPreferences: NotifyPreferences,
    private val holidayPreferences: HolidayPreferences,
    private val holidaySync: HolidaySync,
    private val windowPreferences: WindowPreferences,
    private val scope: CoroutineScope,
    private val onDataChanged: () -> Unit = {}
) {

    /** Cancelled and replaced on every navigation, so stale loads never land. */
    private var loadJob: Job? = null

    private val locale: Locale = Locale.forLanguageTag("pt-BR")
    private val monthFormat = DateTimeFormatter.ofPattern("MMMM", locale)
    private val dayFormat = DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM", locale)
    private val clockFormat = DateTimeFormatter.ofPattern("HH:mm", locale)

    var selectedDate by mutableStateOf(EventTimes.today())
        private set
    var visibleMonth by mutableStateOf(YearMonth.now())
        private set
    var view by mutableStateOf(CalendarView.Days)
        private set
    var selectedEvents by mutableStateOf<List<Event>>(emptyList())
        private set
    var dayCounts by mutableStateOf<Map<LocalDate, Int>>(emptyMap())
        private set
    /**
     * Events of every day in the grid, in the same order as the day list. The
     * hover preview on the calendar reads it; the dots only need the size.
     */
    var dayEvents by mutableStateOf<Map<LocalDate, List<Event>>>(emptyMap())
        private set
    /**
     * Holidays of the visible grid, by day. They are painted apart from the
     * events (orange instead of the accent blue) and never appear in counts.
     */
    var holidaysByDay by mutableStateOf<Map<LocalDate, List<Holiday>>>(emptyMap())
        private set
    var selectedHolidays by mutableStateOf<List<Holiday>>(emptyList())
        private set
    var timers by mutableStateOf<List<QuickTimer>>(emptyList())
        private set
    /** Which page the window shows: the calendar or the quick timers. */
    var screen by mutableStateOf(AgendaScreen.Calendar)
        private set
    /** Wall clock for the countdown label; the timers page ticks it every second. */
    var nowMillis by mutableStateOf(System.currentTimeMillis())
        private set
    var syncState by mutableStateOf(syncEngine.state.value)
        private set
    var syncConfig by mutableStateOf(preferences.read())
        private set
    var notifyConfig by mutableStateOf(notifyPreferences.read())
        private set
    var holidayConfig by mutableStateOf(holidayPreferences.read())
        private set
    /** Message of the last holiday fetch (settings dialog), `null` when idle. */
    var holidayStatus by mutableStateOf<String?>(null)
        private set
    var editor by mutableStateOf<EventFormValues?>(null)
        private set
    var holidayEditor by mutableStateOf<HolidayFormValues?>(null)
        private set
    var syncOpen by mutableStateOf(false)
        private set

    /** Whether the window hides when the user clicks outside of it. */
    var closeOnClickOutside by mutableStateOf(windowPreferences.read().closeOnClickOutside)
        private set

    /**
     * Sunday-first 6x7 grid of the visible month. The leading and trailing
     * cells carry the real dates of the adjacent months, so every week is full.
     */
    val gridDays: List<LocalDate>
        get() = monthGridDays(visibleMonth)

    /** Start of the decade shown by the "Anos" tab. */
    val decadeStart: Int
        get() = (visibleMonth.year / 10) * 10

    /** Label at the top of the calendar, changing with the current [view]. */
    val calendarLabel: String
        get() = when (view) {
            CalendarView.Days -> capitalize(visibleMonth.atDay(1).format(monthFormat))
            CalendarView.Months -> visibleMonth.year.toString()
            CalendarView.Years -> "$decadeStart – ${decadeStart + 9}"
        }

    val selectedDayLabel: String
        get() = dayLabel(selectedDate)

    /** "Quinta-feira, 26 de novembro" — the title of a day, selected or hovered. */
    fun dayLabel(date: LocalDate): String = capitalize(date.format(dayFormat))

    /** Events of [date] in the visible grid, ordered by start time. */
    fun eventsOn(date: LocalDate): List<Event> = dayEvents[date].orEmpty()

    /** Holidays of [date] in the visible grid; empty on a normal day. */
    fun holidaysOn(date: LocalDate): List<Holiday> = holidaysByDay[date].orEmpty()

    fun isHoliday(date: LocalDate): Boolean = holidaysByDay[date].orEmpty().isNotEmpty()

    val syncLine: String
        get() {
            val state = syncState
            if (!state.configured) return Strings.notConfigured
            if (state.running) return Strings.syncing
            when (state.error) {
                SyncErrorKind.UNAUTHORIZED -> return Strings.unauthorized
                null -> Unit
                else -> return Strings.offline
            }
            if (state.lastSyncAt <= 0L) return Strings.neverSynced
            val time = Instant.ofEpochMilli(state.lastSyncAt)
                .atZone(ZoneId.systemDefault())
                .toLocalTime()
                .format(clockFormat)
            return "Sincronizado às $time"
        }

    init {
        scope.launch {
            syncEngine.state.collect { updated ->
                syncState = updated
                if (!updated.running) refresh()
            }
        }
        // First paint does not wait for SQLite: the calendar shows the month
        // immediately and the dots appear when the query comes back.
        refresh()
    }

    /**
     * Re-reads the visible grid off the UI thread. A new request cancels the
     * previous one, so navigating months quickly never applies stale data on
     * top of newer data.
     */
    private fun refresh() {
        loadJob?.cancel()
        loadJob = scope.launch {
            val days = gridDays
            val date = selectedDate
            val loaded = withContext(Dispatchers.IO) {
                val events = repository.eventsForDate(date)
                val gridEvents = repository.eventsBetween(
                    EventTimes.startOfDay(days.first()),
                    EventTimes.endOfDay(days.last())
                )
                val perDay = days.distinct().associateWith { day ->
                    gridEvents.filter { EventTimes.isOn(it, day) }
                }
                val gridHolidays = holidayRepository.between(days.first(), days.last())
                DayPage(
                    events = events,
                    eventsByDay = perDay,
                    timers = timerRepository.all(),
                    holidaysByDay = days.distinct().associateWith { day ->
                        gridHolidays.filter { it.date == day }
                    },
                    holidaysToday = gridHolidays.filter { it.date == date }
                )
            }
            selectedEvents = loaded.events
            dayEvents = loaded.eventsByDay
            dayCounts = loaded.eventsByDay.mapValues { (_, events) -> events.size }
            holidaysByDay = loaded.holidaysByDay
            selectedHolidays = loaded.holidaysToday
            timers = loaded.timers
            onDataChanged()
        }
    }

    fun select(date: LocalDate) {
        selectedDate = date
        if (YearMonth.from(date) != visibleMonth) visibleMonth = YearMonth.from(date)
        refresh()
    }

    /** Switches the calendar page without touching the selected day. */
    fun showView(updated: CalendarView) {
        view = updated
    }

    /** Moves one step back in whatever the current page shows. */
    fun previousPeriod() = shiftPeriod(-1)

    fun nextPeriod() = shiftPeriod(1)

    private fun shiftPeriod(direction: Int) {
        visibleMonth = when (view) {
            CalendarView.Days -> visibleMonth.plusMonths(direction.toLong())
            CalendarView.Months -> visibleMonth.plusYears(direction.toLong())
            CalendarView.Years -> visibleMonth.plusYears(direction * 10L)
        }
        refresh()
    }

    fun selectMonth(month: YearMonth) {
        visibleMonth = month
        view = CalendarView.Days
        refresh()
    }

    fun selectYear(year: Int) {
        visibleMonth = visibleMonth.withYear(year)
        view = CalendarView.Months
        refresh()
    }

    fun goToday() {
        view = CalendarView.Days
        select(EventTimes.today())
    }

    // ------------------------------------------------------------------
    // Quick timers ("assuntos rápidos")
    // ------------------------------------------------------------------

    fun showTimers() {
        screen = AgendaScreen.Timers
        nowMillis = System.currentTimeMillis()
        reloadTimers()
    }

    fun showCalendar() {
        screen = AgendaScreen.Calendar
        refresh()
    }

    /** Called once a second by the timers page; only the countdown labels read it. */
    fun updateClock(now: Long = System.currentTimeMillis()) {
        nowMillis = now
    }

    /** Re-reads the list off the UI thread (the timer thread rings, the sync pulls). */
    fun reloadTimers() {
        scope.launch {
            timers = withContext(Dispatchers.IO) { timerRepository.all() }
            nowMillis = System.currentTimeMillis()
        }
    }

    /** Returns a message for the form to show, or `null` when it was created. */
    fun addTimer(titleText: String, durationText: String): String? {
        val title = titleText.trim()
        if (title.isEmpty()) return Strings.errorTimerTitle
        val duration = QuickTimerTimes.parseDuration(durationText) ?: return Strings.errorTimerDuration

        val timer = timerRepository.save(title, nowMillis + duration.toMillis())
        timers = (timers + timer).sortedBy { it.endTime }
        nowMillis = System.currentTimeMillis()
        syncEngine.notifyLocalChange()
        return null
    }

    fun removeTimer(uuid: String) {
        val timer = timers.firstOrNull { it.uuid == uuid } ?: return
        timerRepository.delete(timer)
        timers = timers.filterNot { it.uuid == uuid }
        syncEngine.notifyLocalChange()
    }

    /** Removes every finished countdown at once, so the list stays about now. */
    fun clearFinishedTimers() {
        val now = System.currentTimeMillis()
        val finished = timers.filter { it.endTime <= now }
        if (finished.isEmpty()) return
        finished.forEach(timerRepository::delete)
        timers = timers.filterNot { it.endTime <= now }
        nowMillis = now
        syncEngine.notifyLocalChange()
    }

    fun newEvent() {
        val now = LocalTime.now()
        val date = selectedDate
        val start = if (date == EventTimes.today()) nextHalfHour(now) else LocalTime.of(9, 0)
        editor = EventFormValues(
            dateText = date.format(EventTimes.dateFormat),
            startText = start.format(clockFormat),
            endText = start.plusHours(1).format(clockFormat)
        )
    }

    fun edit(event: Event) {
        // An occurrence carries its series' uuid but the occurrence's times: the
        // editor opens the stored series, so a save applies to every occurrence.
        editor = EventForm.valuesFrom(repository.find(event.uuid) ?: event)
    }

    fun dismissEditor() {
        editor = null
    }

    // ------------------------------------------------------------------
    // Holidays ("feriados")
    // ------------------------------------------------------------------

    /** Opens the manual holiday form with the selected day prefilled. */
    fun newHoliday() {
        holidayEditor = HolidayFormValues(
            dateText = selectedDate.format(EventTimes.dateFormat)
        )
    }

    fun dismissHolidayEditor() {
        holidayEditor = null
    }

    /** Returns a message for the form to show, or `null` when it was created. */
    fun saveHoliday(values: HolidayFormValues): String? {
        val name = values.name.trim()
        if (name.isEmpty()) return Strings.errorHolidayName
        val date = runCatching {
            LocalDate.parse(values.dateText.trim(), EventTimes.dateFormat)
        }.getOrNull() ?: return Strings.errorDate

        holidayRepository.add(HolidayDraft(date = date, name = name))
        holidayEditor = null
        selectedDate = date
        if (YearMonth.from(date) != visibleMonth) visibleMonth = YearMonth.from(date)
        refresh()
        return null
    }

    fun deleteHoliday(holiday: Holiday) {
        holidayRepository.delete(holiday)
        refresh()
    }

    /**
     * Persisted right away. Turning the automatic fetch on also fetches now:
     * otherwise the user would only see holidays on the next month.
     */
    fun saveHolidaySettings(enabled: Boolean, region: String) {
        val wasEnabled = holidayConfig.enabled
        holidayConfig = holidayPreferences.update {
            it.copy(enabled = enabled, region = region)
        }
        if (enabled && !wasEnabled) refreshHolidays()
    }

    /** The settings "Buscar agora" button, and the first fetch after enabling. */
    fun refreshHolidays() {
        if (holidayStatus == Strings.holidayFetching) return
        holidayStatus = Strings.holidayFetching
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { holidaySync.fetchNow() } }
                .onSuccess { count ->
                    holidayConfig = holidayPreferences.read()
                    holidayStatus = Strings.holidayFetched(count)
                    refresh()
                }
                .onFailure {
                    holidayConfig = holidayPreferences.read()
                    holidayStatus = Strings.holidayFetchFailed
                }
        }
    }

    /** Called by the monthly thread after it replaced the holidays. */
    fun reloadHolidays() {
        holidayConfig = holidayPreferences.read()
        refresh()
    }

    fun openSyncSettings() {
        syncConfig = preferences.read()
        notifyConfig = notifyPreferences.read()
        holidayConfig = holidayPreferences.read()
        holidayStatus = null
        syncOpen = true
    }

    fun closeSyncSettings() {
        syncOpen = false
    }

    /** Persisted right away: the next click outside already respects it. */
    fun updateCloseOnClickOutside(enabled: Boolean) {
        closeOnClickOutside = windowPreferences.update { it.copy(closeOnClickOutside = enabled) }
            .closeOnClickOutside
    }

    /** Returns a message for the editor to show, or `null` when it was saved. */
    fun save(values: EventFormValues): String? = when (val result = EventForm.build(values)) {
        is EventForm.Result.Invalid -> result.message
        is EventForm.Result.Ok -> {
            val event = repository.save(result.draft)
            editor = null
            selectedDate = EventTimes.toLocalDate(event.startTime)
            visibleMonth = YearMonth.from(selectedDate)
            refresh()
            syncEngine.notifyLocalChange()
            null
        }
    }

    fun delete(uuid: String) {
        val event = repository.find(uuid) ?: return
        repository.delete(event)
        editor = null
        refresh()
        syncEngine.notifyLocalChange()
    }

    /** Returns a message for the dialog to show, or `null` when it was saved. */
    fun saveSyncSettings(url: String, token: String, deviceName: String): String? {
        val error = applySyncConfig(url, token, deviceName)
        if (error != null) return error

        syncOpen = false
        scope.launch { syncEngine.syncNow() }
        return null
    }

    /**
     * The dialog's refresh button: applies what is typed (so a URL just edited
     * is the one used) and pulls right away, reporting the result in the dialog
     * instead of closing it.
     */
    fun refreshFromSettings(
        url: String,
        token: String,
        deviceName: String,
        onResult: (String) -> Unit
    ): String? {
        val error = applySyncConfig(url, token, deviceName)
        if (error != null) return error

        scope.launch {
            syncEngine.syncNow()
            onResult(syncResultLine())
        }
        return null
    }

    private fun syncResultLine(): String {
        val updated = syncEngine.state.value
        if (updated.error == null) return Strings.syncDone(updated.pushed, updated.pulled)
        return when (updated.error) {
            SyncErrorKind.UNAUTHORIZED -> Strings.unauthorized
            else -> Strings.offline
        }
    }

    /** Validates and persists; `null` means it was applied. */
    private fun applySyncConfig(url: String, token: String, deviceName: String): String? {
        val cleanUrl = url.trim()
        val cleanToken = token.trim()
        if (cleanUrl.isEmpty()) return Strings.errorServerUrl
        if (cleanToken.isEmpty()) return Strings.errorToken

        val previous = preferences.read()
        val sameServer = previous.serverUrl.trim() == cleanUrl && previous.token == cleanToken
        val updated: SyncConfig = preferences.update {
            it.copy(
                serverUrl = cleanUrl,
                token = cleanToken,
                deviceName = deviceName.trim().ifBlank { it.deviceName },
                // A different server means the old cursor points into another dataset.
                cursor = if (sameServer) it.cursor else 0L,
                timerCursor = if (sameServer) it.timerCursor else 0L,
                lastSyncAt = if (sameServer) it.lastSyncAt else 0L
            )
        }
        syncConfig = updated
        return null
    }

    /**
     * Applies the notification section. The text fields are validated here
     * instead of in the dialog, so a typo never reaches the file and the
     * message names the field that is wrong.
     */
    fun saveNotifySettings(
        enabled: Boolean,
        digestEnabled: Boolean,
        digestAt: String,
        remindEnabled: Boolean,
        leadMinutes: String
    ): String? {
        val time = NotifyPlan.parseTime(digestAt) ?: return Strings.errorNotifyTime
        val lead = leadMinutes.trim().toIntOrNull() ?: return Strings.errorNotifyLead
        if (lead !in 1..NotifyPlan.MAX_LEAD_MINUTES) return Strings.errorNotifyLead

        notifyConfig = notifyPreferences.update {
            it.copy(
                enabled = enabled,
                digestEnabled = digestEnabled,
                digestAt = NotifyPlan.formatTime(time),
                remindEnabled = remindEnabled,
                leadMinutes = lead
            )
        }
        return null
    }

    fun disconnect() {
        syncConfig = preferences.update {
            it.copy(
                serverUrl = "",
                token = "",
                cursor = 0L,
                timerCursor = 0L,
                lastSyncAt = 0L,
                streamModes = emptySet(),
                embeddedToken = "",
                hubStreamUrl = "",
                hubStreamToken = ""
            )
        }
        syncState = SyncUiState(configured = false)
        syncOpen = false
    }

    /**
     * Saves the direct methods (Atena Protocol v1). `null` means it was applied;
     * an empty embedded secret is generated here so the switch is never dead.
     */
    fun saveStreamMethods(
        modes: Set<String>,
        embeddedToken: String,
        hubStreamUrl: String,
        hubStreamToken: String
    ): String? {
        val normalized = modes.map { it.trim().uppercase() }.toSet()
        if (normalized.isEmpty()) return Strings.streamNoMethods
        if ("SERVICE" in normalized && !preferences.read().isConfigured) {
            return Strings.streamServiceMissing
        }
        if ("HUB" in normalized && hubStreamUrl.isBlank()) return Strings.streamErrorHub

        var token = embeddedToken.trim()
        if ("EMBEDDED" in normalized && token.isEmpty()) token = UUID.randomUUID().toString()

        syncConfig = preferences.update {
            it.copy(
                streamModes = normalized,
                embeddedToken = token,
                hubStreamUrl = hubStreamUrl.trim(),
                hubStreamToken = hubStreamToken.trim()
            )
        }
        scope.launch { syncEngine.syncNow() }
        return null
    }

    fun testConnection(url: String, token: String, onResult: (String) -> Unit) {
        scope.launch {
            val result = syncEngine.testConnection(url, token)
            onResult(
                result.fold(
                    onSuccess = { Strings.testOk },
                    onFailure = { error ->
                        if (error is SyncException && error.kind == SyncErrorKind.UNAUTHORIZED) {
                            Strings.unauthorized
                        } else {
                            "${Strings.syncError}: ${error.message ?: "?"}"
                        }
                    }
                )
            )
        }
    }

    fun useLocalDaemon(onReady: (String, String, String) -> Unit) {
        scope.launch {
            runCatching {
                AtenaSyncLocal.adoptLocalDaemon(preferences)
                preferences.read()
            }.onSuccess { config ->
                onReady(config.serverUrl, config.token, config.deviceName)
                syncEngine.syncNow()
            }.onFailure {
                onReady("", "", Strings.localMissing)
            }
        }
    }

    fun migrateToLocal(
        remoteUrl: String,
        remoteToken: String,
        onReady: (String, String, String, String) -> Unit
    ) {
        scope.launch {
            runCatching {
                val setup = AtenaSyncLocal.fetchSetup()
                val daemonUrl = setup.loopbackUrl.ifBlank { ATENA_SYNC_LOOPBACK }
                AtenaSyncLocal.putHub(daemonUrl, setup.token, remoteUrl, remoteToken)
                onReady(daemonUrl, setup.token, remoteUrl, remoteToken)
            }.onFailure {
                // Signal failure by empty daemon url; UI shows localMissing via message.
                onReady("", "", remoteUrl, remoteToken)
            }
        }
    }

    fun saveHubOnDaemon(
        daemonUrl: String,
        daemonToken: String,
        hubUrl: String,
        hubToken: String,
        onResult: (String?) -> Unit
    ) {
        scope.launch {
            if (!AtenaSyncLocal.isLocalDaemon(daemonUrl)) {
                onResult(Strings.localMissing)
                return@launch
            }
            runCatching {
                AtenaSyncLocal.putHub(daemonUrl, daemonToken, hubUrl, hubToken)
            }.onSuccess {
                onResult(null)
            }.onFailure {
                onResult(Strings.localMissing)
            }
        }
    }

    fun syncNow() {
        scope.launch { syncEngine.syncNow() }
    }

    /** Periodic call from the window: refreshes the date and the status file. */
    fun tick() {
        refresh()
    }

    private fun capitalize(text: String): String =
        text.replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }

    private fun nextHalfHour(time: LocalTime): LocalTime {
        val add = 30 - (time.minute % 30)
        val rounded = time.plusMinutes(add.toLong()).withSecond(0).withNano(0)
        return if (rounded.isBefore(time)) LocalTime.of(9, 0) else rounded
    }
}

/**
 * Everything one refresh needs, read inside a single IO block: the selected
 * day's events and holidays, the grid's events and holidays, and the timers.
 */
private data class DayPage(
    val events: List<Event>,
    val eventsByDay: Map<LocalDate, List<Event>>,
    val timers: List<QuickTimer>,
    val holidaysByDay: Map<LocalDate, List<Holiday>>,
    val holidaysToday: List<Holiday>
)

/**
 * The 42 days drawn for [month], Sunday first. A month that fits in five weeks
 * is pushed down one week, so the calendar always shows six rows — the same
 * grid the Plasma calendar draws.
 */
internal fun monthGridDays(month: YearMonth): List<LocalDate> {
    val first = month.atDay(1)
    // Sunday is 7 in java.time; `value % 7` turns it into a 0 offset.
    val leading = first.dayOfWeek.value % 7
    val padding = if (leading + month.lengthOfMonth() <= 35) 7 else 0
    val start = first.minusDays((leading + padding).toLong())
    return (0 until 42).map { start.plusDays(it.toLong()) }
}
