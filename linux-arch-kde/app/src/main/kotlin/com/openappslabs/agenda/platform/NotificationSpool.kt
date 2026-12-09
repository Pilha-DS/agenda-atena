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

import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.Path

/**
 * The interactive half of the toast spool: one `.json` per notification put
 * there by `atena-notifyd`, the session notification server.
 *
 * The answer goes the other way through [resultDir]: `<id>.<key>` when a
 * button was pressed, `<id>.__closed` with `expired` or `dismissed` when the
 * card went away by itself or was dismissed. The server watches that
 * directory, answers on the bus (`ActionInvoked`/`NotificationClosed`) and
 * deletes the request.
 *
 * Written and read as files for the same reason as [ToastSpool]: the server is
 * another process and must not have to call into the JVM.
 */
object NotificationSpool {

    fun prepare() {
        runCatching { Files.createDirectories(IpcBridge.notifyDir) }
        runCatching { Files.createDirectories(IpcBridge.notifyOutDir) }
    }

    fun stamp(): Long = runCatching {
        Files.getLastModifiedTime(IpcBridge.notifyDir).toMillis()
    }.getOrDefault(0L)

    fun drain(now: Long = System.currentTimeMillis()): List<ToastNotification> =
        drain(IpcBridge.notifyDir, now)

    internal fun drain(dir: Path, now: Long): List<ToastNotification> {
        val files = pendingFiles(dir)
        if (files.isEmpty()) return emptyList()

        val notifications = ArrayList<ToastNotification>(files.size)
        for (file in files) {
            val age = runCatching {
                now - Files.getLastModifiedTime(file).toMillis()
            }.getOrNull()
            val content = runCatching { Files.readString(file) }.getOrNull()
            runCatching { Files.deleteIfExists(file) }
            if (age == null || content == null) continue
            if (!NotificationRequests.isFresh(age)) continue
            NotificationRequests.parse(file.fileName.toString(), content)?.let(notifications::add)
        }
        return notifications
    }

    /**
     * Tells the server what happened to [notificationId]. Best effort: the
     * server may have given up on it already (it has its own timeout), and
     * that is not an error here.
     */
    fun report(notificationId: Long, key: String, detail: String = "") {
        if (notificationId <= 0) return
        runCatching {
            Files.createDirectories(IpcBridge.notifyOutDir)
            val encoded = URLEncoder.encode(key, Charsets.UTF_8)
            val name = "$notificationId.$encoded"
            val temp = IpcBridge.notifyOutDir.resolve(".$name.tmp")
            val final = IpcBridge.notifyOutDir.resolve(name)
            Files.writeString(temp, detail)
            runCatching { Files.move(temp, final, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
                .onFailure {
                    Files.move(
                        temp, final,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE
                    )
                }
        }
    }

    private fun pendingFiles(dir: Path): List<Path> = runCatching {
        if (!Files.isDirectory(dir)) return emptyList()
        Files.list(dir).use { stream ->
            stream
                .filter { it.fileName.toString().endsWith(NotificationRequests.SUFFIX) }
                .sorted()
                .toList()
        }
    }.getOrDefault(emptyList())
}
