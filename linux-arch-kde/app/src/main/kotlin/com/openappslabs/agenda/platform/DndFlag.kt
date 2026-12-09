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

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * The Do Not Disturb flag of the session notification server.
 *
 * It is a file, not a setting of this app: `atena-notifyd` owns the
 * notification server and reads the same path on every notification, so the
 * switch here and `atena-notify dnd on|off` in a terminal are the same thing —
 * including when the server is not running yet.
 */
object DndFlag {

    val file: Path = Xdg.configDir.resolve("atena-notify").resolve("dnd")

    fun isEnabled(): Boolean = runCatching {
        Files.exists(file) && Files.readString(file).trim() == "1"
    }.getOrDefault(false)

    fun set(enabled: Boolean) {
        runCatching {
            Files.createDirectories(file.toAbsolutePath().parent)
            val temp = file.resolveSibling("${file.fileName}.tmp")
            Files.writeString(temp, if (enabled) "1\n" else "0\n")
            runCatching {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }.onFailure {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}
