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

package com.openappslabs.agenda.platform

import com.openappslabs.agenda.data.holiday.HolidaySync

/**
 * The monthly holiday refresh. The window may stay closed for days, but this
 * process keeps running (the panel prewarms it at login), so the check lives
 * here rather than in a composable.
 *
 * One tick per minute is enough for something that only happens once a month;
 * [HolidaySync] itself decides whether a fetch is due, so the thread does not
 * depend on the app being open exactly on the 1st.
 */
class HolidayService(
    private val sync: HolidaySync,
    private val onChanged: () -> Unit = {},
    private val tickMillis: Long = TICK_MS
) {

    @Volatile
    private var running = false

    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread(::loop, "agenda-holidays").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }

    private fun loop() {
        while (running) {
            tick()
            try {
                Thread.sleep(tickMillis)
            } catch (interrupted: InterruptedException) {
                break
            }
        }
    }

    /** One round. Exposed so a test can drive it without a thread. */
    fun tick() {
        val fetched = runCatching { sync.fetchIfDue() }
            .onFailure { System.err.println("agenda: holiday refresh failed: $it") }
            .getOrNull()
        if (fetched != null) runCatching(onChanged)
    }

    private companion object {
        const val TICK_MS = 60_000L
    }
}
