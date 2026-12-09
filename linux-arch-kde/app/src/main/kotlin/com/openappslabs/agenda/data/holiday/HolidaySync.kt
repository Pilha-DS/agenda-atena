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

import com.openappslabs.agenda.data.repository.HolidayRepository
import java.time.LocalDate

/**
 * One fetch of the year and the bookkeeping around it. Kept free of threads so
 * the monthly thread and the settings button share exactly the same path.
 *
 * A refresh replaces the API rows in a single transaction; the hand-made ones
 * are untouched.
 */
class HolidaySync(
    private val api: HolidayApi,
    private val repository: HolidayRepository,
    private val preferences: HolidayPreferences,
    private val clock: () -> Long = System::currentTimeMillis,
    private val today: () -> LocalDate = { LocalDate.now() }
) {

    /** Fetches the current year, replaces the API rows and records the result. */
    fun fetchNow(): Int {
        val day = today()
        return try {
            val drafts = api.fetchYear(day.year)
            val count = repository.replaceFetched(drafts)
            preferences.update {
                it.copy(
                    lastFetchDay = day.toString(),
                    lastAttemptDay = day.toString(),
                    lastFetchAt = clock(),
                    lastFetchedCount = count,
                    lastError = ""
                )
            }
            count
        } catch (error: Exception) {
            recordFailure(error)
            throw error
        }
    }

    /**
     * The monthly job: `null` when nothing was due, the number of holidays
     * when the fetch succeeded. A failure is recorded and rethrown so the
     * window can tell the user what happened.
     */
    fun fetchIfDue(): Int? {
        val day = today()
        if (!HolidayPreferences.isDue(preferences.read(), day)) return null
        return fetchNow()
    }

    private fun recordFailure(error: Exception) {
        val message = error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName.orEmpty()
        runCatching {
            preferences.update {
                it.copy(lastAttemptDay = today().toString(), lastError = message)
            }
        }
    }
}
