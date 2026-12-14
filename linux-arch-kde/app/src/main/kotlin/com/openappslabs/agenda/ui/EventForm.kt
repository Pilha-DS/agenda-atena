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

import com.openappslabs.agenda.data.model.Event
import com.openappslabs.agenda.data.model.EventDraft
import com.openappslabs.agenda.data.model.EventTimes
import com.openappslabs.agenda.data.model.Recurrence
import com.openappslabs.agenda.ui.i18n.Strings
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** What the editor form collects, before validation. */
data class EventFormValues(
    val uuid: String? = null,
    val title: String = "",
    val dateText: String = "",
    val startText: String = "",
    val endText: String = "",
    val allDay: Boolean = false,
    val location: String = "",
    val description: String = "",
    /** Repeat interval in seconds; 0 is a single event. */
    val repeatInterval: Int = 0,
    /**
     * The stored series rule. Only used when the interval is unchanged, so
     * editing a phone event that repeats "last Friday" keeps that rule.
     */
    val repeatRule: Int = 0
)

/**
 * Turns the text fields into a draft. Kept pure (no Compose, no database) so a
 * bad date or an inverted time range can be unit tested.
 */
object EventForm {

    private val lenientTime: DateTimeFormatter = DateTimeFormatter.ofPattern("H:mm")
    private val strictTime: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    sealed interface Result {
        data class Ok(val draft: EventDraft) : Result
        data class Invalid(val message: String) : Result
    }

    fun valuesFrom(event: Event): EventFormValues {
        val start = EventTimes.toLocalDateTime(event.startTime)
        val end = EventTimes.toLocalDateTime(event.endTime)
        return EventFormValues(
            uuid = event.uuid,
            title = event.title,
            dateText = start.toLocalDate().format(EventTimes.dateFormat),
            startText = start.toLocalTime().format(strictTime),
            endText = end.toLocalTime().format(strictTime),
            allDay = event.allDay,
            location = event.location,
            description = event.description,
            repeatInterval = event.repeatInterval,
            repeatRule = event.repeatRule
        )
    }

    fun build(values: EventFormValues): Result {
        val title = values.title.trim()
        if (title.isEmpty()) return Result.Invalid(Strings.errorTitle)

        val date = parseDate(values.dateText)
            ?: return Result.Invalid(Strings.errorDate)
        val repeatRule = ruleFor(values.repeatInterval, date, values.repeatRule)

        if (values.allDay) {
            val (start, end) = EventTimes.allDayRange(date)
            return Result.Ok(
                EventDraft(
                    uuid = values.uuid,
                    title = title,
                    description = values.description.trim(),
                    location = values.location.trim(),
                    startTime = start,
                    endTime = end,
                    allDay = true,
                    repeatInterval = values.repeatInterval,
                    repeatRule = repeatRule
                )
            )
        }

        val startTime = parseTime(values.startText)
            ?: return Result.Invalid(Strings.errorTime)
        val endTime = parseTime(values.endText)
            ?: return Result.Invalid(Strings.errorTime)
        // `end == start` is legal (a task from the phone is a point in time);
        // only an inverted range is rejected.
        if (endTime.isBefore(startTime)) return Result.Invalid(Strings.errorEndBeforeStart)

        return Result.Ok(
            EventDraft(
                uuid = values.uuid,
                title = title,
                description = values.description.trim(),
                location = values.location.trim(),
                startTime = EventTimes.toMillis(date, startTime),
                endTime = EventTimes.toMillis(date, endTime),
                allDay = false,
                repeatInterval = values.repeatInterval,
                repeatRule = repeatRule
            )
        )
    }

    /**
     * The rule that makes the chosen interval repeat on the chosen date's day.
     * An unchanged interval keeps the rule the event already had (the phone may
     * have created a "last Friday" or "4th Monday" series).
     */
    private fun ruleFor(interval: Int, date: LocalDate, existingRule: Int): Int = when {
        interval <= 0 -> 0
        interval % Recurrence.YEAR == 0 -> if (existingRule > 0) existingRule else Recurrence.RULE_SAME_DAY
        interval % Recurrence.MONTH == 0 -> if (existingRule > 0) existingRule else Recurrence.RULE_SAME_DAY
        interval % Recurrence.WEEK == 0 -> 1 shl (date.dayOfWeek.value - 1)
        else -> 0
    }

    private fun parseDate(text: String): LocalDate? = try {
        LocalDate.parse(text.trim(), EventTimes.dateFormat)
    } catch (error: DateTimeParseException) {
        null
    }

    /** Accepts "9:30" and "09:30"; the stored value is always zero-padded. */
    private fun parseTime(text: String): LocalTime? = try {
        LocalTime.parse(text.trim(), lenientTime)
    } catch (error: DateTimeParseException) {
        null
    }
}
