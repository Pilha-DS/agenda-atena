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

import com.openappslabs.agenda.data.model.HolidayDraft
import com.openappslabs.agenda.data.model.HolidaySource
import com.openappslabs.agenda.data.source.AgendaDatabase
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HolidayRepositoryTest {

    private lateinit var file: Path
    private lateinit var repository: HolidayRepository

    @BeforeTest
    fun setUp() {
        file = Files.createTempFile("agenda-holidays-test", ".db")
        val database = AgendaDatabase(file).also { it.init() }
        repository = HolidayRepository(database) { 1_000L }
    }

    @AfterTest
    fun tearDown() {
        Files.deleteIfExists(file)
    }

    @Test
    fun `adds a manual holiday on its date`() {
        val date = LocalDate.of(2026, 9, 7)
        val holiday = repository.add(HolidayDraft(date, "  Independência  "))

        assertEquals("Independência", holiday.name)
        assertEquals(HolidaySource.MANUAL, holiday.source)
        assertEquals(listOf("Independência"), repository.on(date).map { it.name })
    }

    @Test
    fun `a refresh replaces the api rows and keeps the manual ones`() {
        val date = LocalDate.of(2026, 12, 25)
        repository.add(HolidayDraft(date, "Natal em família"))
        repository.replaceFetched(listOf(HolidayDraft(date, "Natal")))

        val afterFirst = repository.on(date)
        assertEquals(2, afterFirst.size)
        assertEquals(1, afterFirst.count { it.source == HolidaySource.MANUAL })

        repository.replaceFetched(listOf(HolidayDraft(date, "Natal (novo nome)")))

        val afterSecond = repository.on(date).associateBy { it.source }
        assertEquals(2, afterSecond.size)
        assertEquals("Natal em família", afterSecond[HolidaySource.MANUAL]?.name)
        assertEquals("Natal (novo nome)", afterSecond[HolidaySource.BRASIL_API]?.name)
    }

    @Test
    fun `repeated entries in the response are collapsed`() {
        val date = LocalDate.of(2026, 2, 17)
        val count = repository.replaceFetched(
            listOf(HolidayDraft(date, "Carnaval"), HolidayDraft(date, "Carnaval"))
        )
        assertEquals(1, count)
        assertEquals(1, repository.on(date).size)
    }

    @Test
    fun `between is inclusive on both ends`() {
        repository.replaceFetched(
            listOf(
                HolidayDraft(LocalDate.of(2026, 1, 1), "Confraternização mundial"),
                HolidayDraft(LocalDate.of(2026, 2, 16), "Carnaval")
            )
        )

        val found = repository.between(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 16))
        assertEquals(2, found.size)
        assertTrue(found.all { it.source == HolidaySource.BRASIL_API })
    }

    @Test
    fun `deleting removes only the chosen row`() {
        val first = repository.add(HolidayDraft(LocalDate.of(2026, 5, 1), "Dia do trabalho"))
        repository.add(HolidayDraft(LocalDate.of(2026, 5, 1), "Aniversário da cidade"))

        repository.delete(first)

        assertEquals(
            listOf("Aniversário da cidade"),
            repository.on(LocalDate.of(2026, 5, 1)).map { it.name }
        )
    }
}
