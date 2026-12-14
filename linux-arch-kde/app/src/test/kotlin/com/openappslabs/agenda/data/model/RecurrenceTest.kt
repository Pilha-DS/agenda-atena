/*
 * Copyright (c) 2026 Open Apps Labs
 *
 * This file is part of Agenda
 *
 * Agenda is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 */

package com.openappslabs.agenda.data.model

import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RecurrenceTest {

    private val nine = LocalTime.of(9, 0)
    private val ten = LocalTime.of(10, 0)

    private fun series(
        date: LocalDate,
        interval: Int,
        rule: Int = 0,
        limit: Long = 0L,
        exceptions: List<String> = emptyList()
    ) = Event(
        uuid = "uuid",
        title = "Série",
        startTime = EventTimes.toMillis(date, nine),
        endTime = EventTimes.toMillis(date, ten),
        repeatInterval = interval,
        repeatRule = rule,
        repeatLimit = limit,
        exceptions = exceptions
    )

    private fun dates(event: Event, from: LocalDate, to: LocalDate): List<LocalDate> =
        Recurrence.expand(event, EventTimes.startOfDay(from), EventTimes.endOfDay(to))
            .map { EventTimes.toLocalDate(it.startTime) }

    @Test
    fun `daily repeats once per day and keeps the time`() {
        val event = series(LocalDate.of(2026, 11, 10), Recurrence.DAY)
        val occurrences = Recurrence.expand(
            event,
            EventTimes.startOfDay(LocalDate.of(2026, 11, 12)),
            EventTimes.endOfDay(LocalDate.of(2026, 11, 14))
        )
        assertEquals(3, occurrences.size)
        assertTrue(occurrences.all { EventTimes.toLocalDateTime(it.startTime).toLocalTime() == nine })
        assertEquals(3_600_000L, occurrences.first().endTime - occurrences.first().startTime)
    }

    @Test
    fun `weekly uses the weekday mask`() {
        val monday = LocalDate.of(2026, 11, 9) // Monday
        val event = series(monday, Recurrence.WEEK, rule = 1 shl 2) // Wednesday
        assertEquals(
            listOf(LocalDate.of(2026, 11, 11), LocalDate.of(2026, 11, 18)),
            dates(event, LocalDate.of(2026, 11, 9), LocalDate.of(2026, 11, 22))
        )
    }

    @Test
    fun `exceptions skip one occurrence`() {
        val event = series(
            LocalDate.of(2026, 11, 10),
            Recurrence.DAY,
            exceptions = listOf(Recurrence.dayCode(EventTimes.toMillis(LocalDate.of(2026, 11, 12), nine)))
        )
        assertEquals(
            listOf(LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 11), LocalDate.of(2026, 11, 13)),
            dates(event, LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 13))
        )
    }

    @Test
    fun `monthly same day skips months without the day`() {
        val event = series(LocalDate.of(2026, 1, 31), Recurrence.MONTH, rule = Recurrence.RULE_SAME_DAY)
        assertEquals(
            listOf(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 3, 31)),
            dates(event, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 4, 30))
        )
    }

    @Test
    fun `repeat limit stops the series`() {
        val start = LocalDate.of(2026, 11, 10)
        val limit = EventTimes.toMillis(LocalDate.of(2026, 11, 11), nine) / 1000L
        val event = series(start, Recurrence.DAY, limit = limit)
        assertEquals(
            listOf(LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 11)),
            dates(event, start, LocalDate.of(2026, 11, 20))
        )
    }

    @Test
    fun `single event is returned unchanged`() {
        val event = Event(
            uuid = "single",
            title = "Só uma vez",
            startTime = EventTimes.toMillis(LocalDate.of(2026, 11, 10), nine),
            endTime = EventTimes.toMillis(LocalDate.of(2026, 11, 10), ten)
        )
        assertEquals(1, dates(event, LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 10)).size)
        assertTrue(dates(event, LocalDate.of(2026, 11, 11), LocalDate.of(2026, 11, 20)).isEmpty())
    }
}
