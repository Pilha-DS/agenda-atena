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

package com.openappslabs.agenda.data.source

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet

/**
 * The local SQLite database.
 *
 * One file, opened per operation: the desktop app writes rarely (a save, a
 * sync) and WAL keeps a read from waiting for a write. No ORM on purpose —
 * the schema is small and the sync code needs precise SQL anyway.
 */
class AgendaDatabase(private val file: Path) {

    @Volatile
    private var ready = false

    fun init() {
        file.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        open().use { connection ->
            createSchema(connection)
        }
        ready = true
    }

    fun <T> read(block: (Connection) -> T): T {
        ensureReady()
        return open().use(block)
    }

    /** Everything that changes the dataset happens in one transaction. */
    fun <T> write(block: (Connection) -> T): T {
        ensureReady()
        return open().use { connection ->
            connection.autoCommit = false
            try {
                val result = block(connection)
                connection.commit()
                result
            } catch (error: Throwable) {
                runCatching { connection.rollback() }
                throw error
            }
        }
    }

    /**
     * The schema is created by a background thread at startup, so a query can
     * arrive first. Whoever gets here first creates it once; the rest wait.
     */
    private fun ensureReady() {
        if (ready) return
        synchronized(this) {
            if (!ready) init()
        }
    }

    private fun open(): Connection {
        val connection = DriverManager.getConnection("jdbc:sqlite:${file.toAbsolutePath()}")
        connection.createStatement().use { statement ->
            statement.execute("PRAGMA busy_timeout = 5000")
            statement.execute("PRAGMA foreign_keys = ON")
        }
        return connection
    }

    private fun createSchema(connection: Connection) {
        val statements = listOf(
            """
            CREATE TABLE IF NOT EXISTS events (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                uuid TEXT NOT NULL UNIQUE,
                title TEXT NOT NULL DEFAULT '',
                description TEXT NOT NULL DEFAULT '',
                location TEXT NOT NULL DEFAULT '',
                start_time INTEGER NOT NULL,
                end_time INTEGER NOT NULL,
                is_all_day INTEGER NOT NULL DEFAULT 0,
                color TEXT NOT NULL DEFAULT '',
                created_time INTEGER NOT NULL,
                updated_time INTEGER NOT NULL,
                needs_sync INTEGER NOT NULL DEFAULT 1,
                repeat_interval INTEGER NOT NULL DEFAULT 0,
                repeat_rule INTEGER NOT NULL DEFAULT 0,
                repeat_limit INTEGER NOT NULL DEFAULT 0,
                repeat_exceptions TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS index_events_range ON events (start_time, end_time)",
            "CREATE INDEX IF NOT EXISTS index_events_pending ON events (needs_sync, updated_time)",
            """
            CREATE TABLE IF NOT EXISTS tombstones (
                uuid TEXT PRIMARY KEY,
                deleted_at INTEGER NOT NULL,
                published INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS meta (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            )
            """.trimIndent(),
            /**
             * The quick timers ("assuntos rápidos"). `notified` is local: each
             * device rings once, and `needs_sync` keeps the row in the push
             * until the hub confirms the version.
             */
            """
            CREATE TABLE IF NOT EXISTS quick_timers (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                uuid TEXT NOT NULL UNIQUE,
                title TEXT NOT NULL DEFAULT '',
                end_time INTEGER NOT NULL,
                created_time INTEGER NOT NULL,
                updated_time INTEGER NOT NULL,
                needs_sync INTEGER NOT NULL DEFAULT 1,
                notified INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS index_quick_timers_end ON quick_timers (end_time)",
            "CREATE INDEX IF NOT EXISTS index_quick_timers_pending " +
                "ON quick_timers (needs_sync, updated_time)",
            """
            CREATE TABLE IF NOT EXISTS quick_timer_tombstones (
                uuid TEXT PRIMARY KEY,
                deleted_at INTEGER NOT NULL,
                published INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
            /**
             * Holidays sit apart from events on purpose: no time, no uuid and
             * no `needs_sync`, because they are never pushed to the hub. The
             * monthly refresh only replaces the `brasilapi` rows.
             */
            """
            CREATE TABLE IF NOT EXISTS holidays (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                date TEXT NOT NULL,
                name TEXT NOT NULL DEFAULT '',
                source TEXT NOT NULL DEFAULT 'manual',
                created_time INTEGER NOT NULL
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS index_holidays_date ON holidays (date)"
        )
        connection.createStatement().use { statement ->
            statements.forEach(statement::execute)
        }
        // Additive upgrade for a database created before `published` existed:
        // CREATE TABLE IF NOT EXISTS leaves an existing table untouched. The
        // default is 0 so a tombstone from the old behaviour goes out once more.
        addColumnIfMissing(connection, "tombstones", "published", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(connection, "quick_timer_tombstones", "published", "INTEGER NOT NULL DEFAULT 0")
        // Repeating events started travelling over the streams after this schema;
        // an existing table gets the columns here instead of losing the series.
        addColumnIfMissing(connection, "events", "repeat_interval", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(connection, "events", "repeat_rule", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(connection, "events", "repeat_limit", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(connection, "events", "repeat_exceptions", "TEXT NOT NULL DEFAULT ''")
    }

    private fun addColumnIfMissing(
        connection: Connection,
        table: String,
        column: String,
        definition: String
    ) {
        if (hasColumn(connection, table, column)) return
        runCatching {
            connection.execute("ALTER TABLE $table ADD COLUMN $column $definition")
        }
    }

    private fun hasColumn(connection: Connection, table: String, column: String): Boolean {
        val statements = connection.createStatement()
        return statements.use { statement ->
            statement.executeQuery("PRAGMA table_info($table)").use { result ->
                while (result.next()) {
                    if (result.getString("name") == column) return@use true
                }
                false
            }
        }
    }
}

internal fun Connection.execute(sql: String, vararg args: Any?): Int =
    prepareStatement(sql).use { statement ->
        args.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
        statement.executeUpdate()
    }

internal fun <T> Connection.query(sql: String, vararg args: Any?, map: (ResultSet) -> T): T? =
    prepareStatement(sql).use { statement ->
        args.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
        statement.executeQuery().use { result -> if (result.next()) map(result) else null }
    }

internal fun <T> Connection.queryList(sql: String, vararg args: Any?, map: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { statement ->
        args.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
        statement.executeQuery().use { result ->
            buildList {
                while (result.next()) add(map(result))
            }
        }
    }
