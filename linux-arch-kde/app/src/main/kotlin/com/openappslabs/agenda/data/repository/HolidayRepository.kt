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

package com.openappslabs.agenda.data.repository

import com.openappslabs.agenda.data.model.Holiday
import com.openappslabs.agenda.data.model.HolidayDraft
import com.openappslabs.agenda.data.model.HolidaySource
import com.openappslabs.agenda.data.source.AgendaDatabase
import com.openappslabs.agenda.data.source.execute
import com.openappslabs.agenda.data.source.query
import com.openappslabs.agenda.data.source.queryList
import java.sql.ResultSet
import java.time.LocalDate

/**
 * Holidays live in their own table: no sync, no reminders, no times. The only
 * write that touches more than one row is the monthly replace, which deletes
 * the API rows and inserts the new ones in the same transaction.
 */
class HolidayRepository(
    private val database: AgendaDatabase,
    private val clock: () -> Long = System::currentTimeMillis
) {

    fun between(from: LocalDate, to: LocalDate): List<Holiday> = database.read { connection ->
        connection.queryList(
            "$SELECT_HOLIDAY WHERE date >= ? AND date <= ? ORDER BY date, name",
            from.toString(), to.toString(), map = ::readHoliday
        )
    }

    fun on(date: LocalDate): List<Holiday> = between(date, date)

    fun all(): List<Holiday> = database.read { connection ->
        connection.queryList("$SELECT_HOLIDAY ORDER BY date, name", map = ::readHoliday)
    }

    fun add(draft: HolidayDraft): Holiday {
        val name = draft.name.trim()
        val created = clock()
        return database.write { connection ->
            connection.execute(
                "INSERT INTO holidays(date, name, source, created_time) VALUES(?,?,?,?)",
                draft.date.toString(), name, HolidaySource.MANUAL.stored, created
            )
            connection.query(
                "$SELECT_HOLIDAY WHERE id = (SELECT MAX(id) FROM holidays)",
                map = ::readHoliday
            ) ?: Holiday(id = 0, date = draft.date, name = name, source = HolidaySource.MANUAL)
        }
    }

    fun delete(holiday: Holiday) {
        database.write { connection ->
            connection.execute("DELETE FROM holidays WHERE id = ?", holiday.id)
        }
    }

    /**
     * Replaces the rows that came from the API, keeping the hand-made ones.
     * One transaction, so a failed fetch never leaves the month half empty.
     */
    fun replaceFetched(drafts: List<HolidayDraft>): Int {
        val created = clock()
        return database.write { connection ->
            connection.execute(
                "DELETE FROM holidays WHERE source = ?",
                HolidaySource.BRASIL_API.stored
            )
            for (draft in drafts.distinctBy { it.date to it.name }) {
                connection.execute(
                    "INSERT INTO holidays(date, name, source, created_time) VALUES(?,?,?,?)",
                    draft.date.toString(), draft.name.trim(), HolidaySource.BRASIL_API.stored, created
                )
            }
            drafts.distinctBy { it.date to it.name }.size
        }
    }

    private fun readHoliday(result: ResultSet): Holiday = Holiday(
        id = result.getLong("id"),
        date = LocalDate.parse(result.getString("date")),
        name = result.getString("name") ?: "",
        source = HolidaySource.fromStored(result.getString("source") ?: "")
    )

    private companion object {
        const val SELECT_HOLIDAY = "SELECT id, date, name, source FROM holidays"
    }
}
