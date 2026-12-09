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

package com.openappslabs.agenda.data.holiday

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HolidayScheduleTest {

    private val today = LocalDate.of(2026, 11, 1)

    @Test
    fun `never fetched and enabled is due`() {
        assertTrue(HolidayPreferences.isDue(HolidayConfig(enabled = true), today))
    }

    @Test
    fun `disabled is never due`() {
        assertFalse(HolidayPreferences.isDue(HolidayConfig(enabled = false), today))
    }

    @Test
    fun `already fetched in the same month is not due`() {
        val config = HolidayConfig(enabled = true, lastFetchDay = "2026-11-01")
        assertFalse(HolidayPreferences.isDue(config, today))
    }

    @Test
    fun `a new month makes it due again`() {
        val config = HolidayConfig(enabled = true, lastFetchDay = "2026-10-01")
        assertTrue(HolidayPreferences.isDue(config, today))
    }

    @Test
    fun `a failed attempt today is not retried on every tick`() {
        val config = HolidayConfig(enabled = true, lastAttemptDay = "2026-11-01")
        assertFalse(HolidayPreferences.isDue(config, today))
    }

    @Test
    fun `the day after a failed attempt tries again`() {
        val config = HolidayConfig(enabled = true, lastAttemptDay = "2026-11-01")
        assertTrue(HolidayPreferences.isDue(config, today.plusDays(1)))
    }
}
