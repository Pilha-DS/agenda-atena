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

import java.time.LocalDate

/**
 * Where a holiday came from. A monthly refresh replaces everything the API
 * brought, but never what the user typed by hand.
 */
enum class HolidaySource(val stored: String) {
    MANUAL("manual"),
    BRASIL_API("brasilapi");

    companion object {
        fun fromStored(value: String): HolidaySource =
            entries.firstOrNull { it.stored == value } ?: MANUAL
    }
}

/**
 * A holiday is not an event: it has no time, no reminder and is never pushed
 * to the hub. It only paints the day on the calendar and shows a line in the
 * day list.
 */
data class Holiday(
    val id: Long,
    val date: LocalDate,
    val name: String,
    val source: HolidaySource
)

data class HolidayDraft(
    val date: LocalDate,
    val name: String
)
