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

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A button of a notification, as the client asked for it on the bus. */
@Serializable
data class ToastAction(val key: String, val label: String)

/**
 * A notification from the session server (`atena-notifyd`), not from a script.
 *
 * Unlike [ToastRequest], this one is JSON: it is written by a program, not by
 * shell, and it carries the notification id, the lifetime and the buttons the
 * client expects answers for.
 */
@Serializable
data class ToastNotification(
    val id: Long = 0,
    val title: String = "",
    val body: String = "",
    val urgent: Boolean = false,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    val actions: List<ToastAction> = emptyList()
) {
    companion object {
        const val DEFAULT_TIMEOUT_MS = 4_000L
    }
}

object NotificationRequests {

    const val SUFFIX = ".json"

    /** Result key written when the card goes away without a button press. */
    const val CLOSED_KEY = "__closed"

    /** Same grace as the script spool: a request from long ago is not shown. */
    const val MAX_AGE_MS = 5L * 60L * 1000L

    private val json = Json { ignoreUnknownKeys = true }

    fun parse(fileName: String, content: String): ToastNotification? {
        if (!fileName.endsWith(SUFFIX)) return null
        val parsed = runCatching {
            json.decodeFromString(ToastNotification.serializer(), content)
        }.getOrNull() ?: return null
        if (parsed.title.isBlank() && parsed.body.isBlank()) return null
        return parsed.copy(
            title = parsed.title.trim().take(160),
            body = parsed.body.trim(),
            timeoutMs = parsed.timeoutMs.coerceIn(1_000L, 30_000L),
            actions = parsed.actions
                .filter { it.key.isNotBlank() && it.label.isNotBlank() }
                .take(3)
        )
    }

    fun isFresh(ageMillis: Long, maxAgeMs: Long = MAX_AGE_MS): Boolean = ageMillis <= maxAgeMs
}
