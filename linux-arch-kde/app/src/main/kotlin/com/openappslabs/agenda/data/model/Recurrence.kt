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

package com.openappslabs.agenda.data.model

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * Expands a repeating event into the occurrences that touch a time window.
 *
 * The fields and their meaning are the phone's (`repeat_interval` in seconds,
 * `repeat_rule` as a bitmask of weekdays for weekly repetition or the
 * "which day of the month" rule for monthly/yearly, `repeat_limit` as the last
 * allowed start in seconds and `repetition_exceptions` as `YYYYMMdd` day
 * codes). Same rules, so an event created on either device repeats the same
 * way on the other; the stored row stays a single event.
 */
object Recurrence {

    const val DAY = 86_400
    const val WEEK = 604_800
    const val MONTH = 2_592_000
    const val YEAR = 31_536_000

    /** Monthly/yearly: repeat on the same day number (25th every month). */
    const val RULE_SAME_DAY = 1

    /** Monthly/yearly: the last weekday, e.g. last Sunday. */
    const val RULE_ORDER_WEEKDAY_USE_LAST = 2

    /** Monthly: the last day of the month. */
    const val RULE_LAST_DAY = 3

    /** Monthly/yearly: the same ordinal weekday, e.g. 4th Monday. */
    const val RULE_ORDER_WEEKDAY = 4

    /** A daily event repeating for decades is not a query problem; a loop is. */
    private const val MAX_OCCURRENCES = 20_000

    private val DAY_CODE: DateTimeFormatter = DateTimeFormatter.ofPattern("YYYYMMdd")

    fun isRepeating(event: Event): Boolean = event.repeatInterval > 0

    /** Occurrences of [event] overlapping `[from, to)`, in chronological order. */
    fun expand(event: Event, from: Long, to: Long): List<Event> {
        if (!isRepeating(event)) {
            return if (EventTimes.overlaps(event, from, to)) listOf(event) else emptyList()
        }
        val zone = ZoneId.systemDefault()
        val base = Instant.ofEpochMilli(event.startTime).atZone(zone).toLocalDateTime()
        val duration = (event.endTime - event.startTime).coerceAtLeast(1L)
        val limitMillis = if (event.repeatLimit > 0L) event.repeatLimit * 1000L else 0L
        val exceptions = event.exceptions.toSet()
        val firstWeek = weekStart(base.toLocalDate())
        val weekly = event.repeatInterval % WEEK == 0
        val weekStep = (event.repeatInterval / WEEK).coerceAtLeast(1)

        val occurrences = ArrayList<Event>()
        var cursor = base
        var guard = 0
        while (guard++ < MAX_OCCURRENCES) {
            val startMillis = millisOf(cursor, zone)
            if (startMillis > to) break
            if (limitMillis > 0L && startMillis > limitMillis) break
            val selected = !weekly || weekdaySelected(cursor.dayOfWeek, event, base)
            val properWeek = !weekly || weekStep == 1 ||
                ChronoUnit.WEEKS.between(firstWeek, weekStart(cursor.toLocalDate())) % weekStep == 0L
            val skipped = exceptions.contains(cursor.format(DAY_CODE))
            if (selected && properWeek && !skipped &&
                EventTimes.overlaps(startMillis, startMillis + duration, from, to)
            ) {
                occurrences += event.copy(
                    startTime = startMillis,
                    endTime = startMillis + duration
                )
            }
            cursor = next(cursor, event)
        }
        return occurrences
    }

    private fun millisOf(dateTime: LocalDateTime, zone: ZoneId): Long =
        dateTime.atZone(zone).toInstant().toEpochMilli()

    private fun weekdaySelected(day: DayOfWeek, event: Event, base: LocalDateTime): Boolean {
        val mask = event.repeatRule
        // A weekly event with no mask (an older row) repeats on its own weekday.
        if (mask and 0x7F == 0) return day == base.dayOfWeek
        return (mask and (1 shl (day.value - 1))) != 0
    }

    private fun weekStart(date: LocalDate): LocalDate =
        date.minusDays((date.dayOfWeek.value - 1).toLong())

    private fun next(cursor: LocalDateTime, event: Event): LocalDateTime {
        val interval = event.repeatInterval.toLong()
        return when {
            interval % YEAR == 0L -> nextYear(cursor, event, (interval / YEAR).toInt())
            interval % MONTH == 0L -> nextMonth(cursor, event, (interval / MONTH).toInt())            // Weekly repeats are walked day by day; the weekday mask filters them.
            interval % WEEK == 0L -> cursor.plusDays(1)
            interval % DAY == 0L -> cursor.plusDays(interval / DAY)
            else -> cursor.plusSeconds(interval)
        }
    }

    private fun nextMonth(cursor: LocalDateTime, event: Event, step: Int): LocalDateTime {
        val target = cursor.plusMonths(step.toLong())
        return when (event.repeatRule) {
            RULE_ORDER_WEEKDAY -> ordinalWeekday(cursor, target, step)
            RULE_ORDER_WEEKDAY_USE_LAST -> if (isLastWeekdayOfMonth(cursor.toLocalDate())) {
                lastWeekdayOfMonth(target, cursor.dayOfWeek)
            } else {
                ordinalWeekday(cursor, target, step)
            }
            RULE_LAST_DAY -> lastDayOfMonth(target)
            else -> sameDayOfMonth(cursor, step)
        }
    }

    private fun nextYear(cursor: LocalDateTime, event: Event, step: Int): LocalDateTime {
        val target = cursor.plusYears(step.toLong())
        return when (event.repeatRule) {
            RULE_ORDER_WEEKDAY -> ordinalWeekday(cursor, target, step * 12)
            RULE_ORDER_WEEKDAY_USE_LAST -> if (isLastWeekdayOfMonth(cursor.toLocalDate())) {
                lastWeekdayOfMonth(target, cursor.dayOfWeek)
            } else {
                ordinalWeekday(cursor, target, step * 12)
            }
            else -> sameDayOfYear(cursor, step)
        }
    }

    /** Same day number; a month too short skips to the next one that has it. */
    private fun sameDayOfMonth(cursor: LocalDateTime, step: Int): LocalDateTime {
        var candidate = cursor.plusMonths(step.toLong())
        var guard = 0
        while (candidate.dayOfMonth != cursor.dayOfMonth && guard++ < 24) {
            candidate = cursor.plusMonths(step.toLong() * (guard + 1))
        }
        return candidate
    }

    private fun lastDayOfMonth(target: LocalDateTime): LocalDateTime {
        val month = YearMonth.from(target)
        return month.atEndOfMonth().atTime(target.toLocalTime())
    }

    private fun sameDayOfYear(cursor: LocalDateTime, step: Int): LocalDateTime {
        var candidate = cursor.plusYears(step.toLong())
        // 29 February waits for a leap year instead of sliding to the 28th.
        var guard = 0
        while (candidate.dayOfMonth != cursor.dayOfMonth && guard++ < 8) {
            candidate = cursor.plusYears(step.toLong() * (guard + 1))
        }
        return candidate
    }

    private fun ordinalWeekday(cursor: LocalDateTime, target: LocalDateTime, monthStep: Int): LocalDateTime {
        val ordinal = (cursor.dayOfMonth - 1) / 7 + 1
        val day = cursor.dayOfWeek
        var month = YearMonth.from(target)
        var guard = 0
        while (guard++ < 24) {
            val date = nthWeekday(month, day, ordinal)
            if (date != null) return date.atTime(cursor.toLocalTime())
            month = month.plusMonths(monthStep.toLong())
        }
        return target
    }

    private fun nthWeekday(month: YearMonth, day: DayOfWeek, ordinal: Int): LocalDate? {
        val first = month.atDay(1).with(TemporalAdjusters.nextOrSame(day))
        val date = first.plusWeeks((ordinal - 1).toLong())
        return date.takeIf { YearMonth.from(it) == month }
    }

    private fun lastWeekdayOfMonth(target: LocalDateTime, day: DayOfWeek): LocalDateTime {
        val month = YearMonth.from(target)
        return month.atEndOfMonth().with(TemporalAdjusters.previousOrSame(day))
            .atTime(target.toLocalTime())
    }

    private fun isLastWeekdayOfMonth(date: LocalDate): Boolean =
        date.plusWeeks(1).month != date.month

    /** Day code in the same `YYYYMMdd` shape the phone stores in its exceptions. */
    fun dayCode(millis: Long): String =
        Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate().format(DAY_CODE)
}
