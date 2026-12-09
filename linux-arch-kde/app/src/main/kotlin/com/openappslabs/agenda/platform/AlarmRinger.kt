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

import java.util.concurrent.atomic.AtomicBoolean

/**
 * The clock-style alarm of an event reminder: the sound repeats until it is
 * stopped, instead of a single chime.
 *
 * A daemon thread, like the other background loops, so a hidden window cannot
 * keep it alive. The safety deadline is the last resort for a ringing nobody
 * heard; the user normally stops it from the notification's button.
 */
object AlarmRinger {

    /** Long enough to notice, short enough not to overlap the next round. */
    private const val INTERVAL_MS = 3_000L

    /** A phone alarm gives up after a while too; this is the desktop equivalent. */
    const val MAX_RING_MS = 5 * 60_000L

    private val active = AtomicBoolean(false)

    @Volatile
    private var thread: Thread? = null

    val isRinging: Boolean get() = active.get()

    fun start(maxDurationMs: Long = MAX_RING_MS) {
        if (!active.compareAndSet(false, true)) return
        val deadline = System.currentTimeMillis() + maxDurationMs
        thread = Thread({
            try {
                while (active.get() && System.currentTimeMillis() < deadline) {
                    AlarmSound.play()
                    Thread.sleep(INTERVAL_MS)
                }
            } catch (_: InterruptedException) {
                // stopped from the notification
            } finally {
                active.set(false)
                thread = null
            }
        }, "agenda-alarm-ring").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        active.set(false)
        thread?.interrupt()
        thread = null
    }
}
