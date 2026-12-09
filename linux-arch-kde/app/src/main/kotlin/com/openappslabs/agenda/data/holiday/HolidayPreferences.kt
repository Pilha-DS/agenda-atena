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

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.YearMonth

/**
 * Holiday settings. The automatic fetch is off by default: it is an extra
 * network call, and the app works without it.
 *
 * `lastFetchDay` is the last day the API answered, not a setting the user
 * edits: it survives a restart so the month is fetched exactly once.
 */
@Serializable
data class HolidayConfig(
    val enabled: Boolean = false,
    /** Only Brazil for now; BrasilAPI exposes one country per endpoint. */
    val region: String = REGION_BRAZIL,
    val lastFetchDay: String = "",
    /** Updated on every try, so a failed fetch is not retried every minute. */
    val lastAttemptDay: String = "",
    val lastFetchAt: Long = 0L,
    val lastFetchedCount: Int = 0,
    val lastError: String = ""
) {
    companion object {
        const val REGION_BRAZIL = "BR"
    }
}

/** Settings file (`~/.config/agenda/holidays.json`), written atomically. */
class HolidayPreferences(private val file: Path) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun read(): HolidayConfig = runCatching {
        if (!Files.exists(file)) return@runCatching null
        json.decodeFromString(HolidayConfig.serializer(), Files.readString(file))
    }.getOrNull() ?: HolidayConfig()

    fun save(config: HolidayConfig) {
        val parent = file.toAbsolutePath().parent
        parent?.let { Files.createDirectories(it) }
        val temp = file.resolveSibling("${file.fileName}.tmp")
        Files.writeString(temp, json.encodeToString(HolidayConfig.serializer(), config))
        runCatching {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun update(transform: (HolidayConfig) -> HolidayConfig): HolidayConfig {
        val updated = transform(read())
        save(updated)
        return updated
    }

    companion object {
        /**
         * Once a month: `true` when the last good fetch was in another month.
         * Checking the month instead of `dayOfMonth == 1` means the update
         * still happens when the app was closed on the 1st.
         */
        fun isDue(config: HolidayConfig, today: LocalDate): Boolean {
            if (!config.enabled) return false
            // A failed attempt is retried on the next day, not every tick.
            if (config.lastAttemptDay == today.toString()) return false
            val last = config.lastFetchDay
                .takeIf { it.isNotBlank() }
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                ?: return true
            return YearMonth.from(last) != YearMonth.from(today)
        }
    }
}
