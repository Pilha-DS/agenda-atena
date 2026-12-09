/*
 * Copyright (c) 2026 Open Apps Labs
 *
 * This file is part of Agenda
 */

package org.fossify.calendar.helpers

import org.junit.Assert.assertEquals
import org.junit.Test

class AgendaAlarmsLeadsTest {

    @Test
    fun twoRemindersRingTwice() {
        // "2 minutos antes" and "1 minuto antes" on the same event: the ringing
        // starts at 2 minutes and comes back at 1 minute.
        assertEquals(listOf(120L, 60L), AgendaAlarms.leadsOfMinutes(listOf(1, 2), 10))
    }

    @Test
    fun theEarliestReminderComesFirst() {
        assertEquals(listOf(3_600L, 600L, 60L), AgendaAlarms.leadsOfMinutes(listOf(1, 60, 10), 10))
    }

    @Test
    fun repeatedRemindersRingOnce() {
        assertEquals(listOf(300L), AgendaAlarms.leadsOfMinutes(listOf(5, 5, 5), 10))
    }

    @Test
    fun anEventWithoutRemindersFallsBackToTheConfiguredLead() {
        assertEquals(listOf(600L), AgendaAlarms.leadsOfMinutes(emptyList(), 10))
    }
}
