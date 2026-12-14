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

import com.openappslabs.agenda.data.model.Deletion
import com.openappslabs.agenda.data.model.Event
import com.openappslabs.agenda.data.model.EventDraft
import com.openappslabs.agenda.data.model.EventTimes
import com.openappslabs.agenda.data.model.Recurrence
import com.openappslabs.agenda.data.source.AgendaDatabase
import com.openappslabs.agenda.data.source.execute
import com.openappslabs.agenda.data.source.query
import com.openappslabs.agenda.data.source.queryList
import com.openappslabs.agenda.data.sync.AgendaDeletionDto
import com.openappslabs.agenda.data.sync.AgendaEventDto
import com.openappslabs.agenda.data.sync.SyncMerge
import java.sql.Connection
import java.sql.ResultSet
import java.time.LocalDate
import java.util.UUID

/**
 * Reads and writes events. All persistence lives here; the UI only sees
 * [Event] and [EventDraft].
 */
class EventRepository(
    private val database: AgendaDatabase,
    private val clock: () -> Long = System::currentTimeMillis
) {

    fun eventsBetween(from: Long, to: Long): List<Event> = database.read { connection ->
        val rows = connection.queryList(
            "$SELECT_EVENT WHERE start_time < ? ORDER BY start_time, is_all_day DESC",
            to, map = ::readEvent
        )
        val expanded = ArrayList<Event>(rows.size)
        for (row in rows) {
            if (Recurrence.isRepeating(row)) {
                // One stored row, many visible occurrences: the series stays a
                // single event on the wire, exactly like on the phone.
                expanded += Recurrence.expand(row, from, to)
            } else if (EventTimes.overlaps(row, from, to)) {
                expanded += row
            }
        }
        expanded.sortWith(compareBy<Event> { it.startTime }.thenByDescending { it.allDay })
        expanded
    }

    fun eventsForDate(date: LocalDate): List<Event> =
        eventsBetween(EventTimes.startOfDay(date), EventTimes.endOfDay(date))

    fun find(uuid: String): Event? = database.read { connection -> findByUuid(connection, uuid) }

    /** Every local event, for the full snapshot the universal streams carry. */
    fun all(): List<Event> = database.read { connection ->
        connection.queryList("$SELECT_EVENT ORDER BY start_time", map = ::readEvent)
    }

    /** Creates or updates, bumps `updatedTime` and marks the row for the next push. */
    fun save(draft: EventDraft): Event {
        val existing = draft.uuid?.let(::find)
        val now = clock()
        // A series keeps its rule and exceptions while the interval is unchanged;
        // switching the interval starts a fresh, coherent rule.
        val sameRepeat = existing != null && existing.repeatInterval == draft.repeatInterval
        val repeatRule = if (sameRepeat) existing.repeatRule else draft.repeatRule
        val repeatLimit = if (sameRepeat) existing.repeatLimit else draft.repeatLimit
        val exceptions = if (sameRepeat) existing.exceptions else emptyList()
        val event = Event(
            id = existing?.id ?: 0,
            uuid = existing?.uuid ?: UUID.randomUUID().toString(),
            title = draft.title.trim(),
            description = draft.description.trim(),
            location = draft.location.trim(),
            startTime = draft.startTime,
            endTime = draft.endTime,
            allDay = draft.allDay,
            color = draft.color,
            createdTime = existing?.createdTime ?: now,
            // A save in the same millisecond as the previous one must still win
            // in last-write-wins, so the timestamp only moves forward.
            updatedTime = maxOf(now, (existing?.updatedTime ?: 0L) + 1L),
            needsSync = true,
            repeatInterval = draft.repeatInterval,
            repeatRule = repeatRule,
            repeatLimit = repeatLimit,
            exceptions = exceptions
        )

        val encodedExceptions = event.exceptions.joinToString(",")
        database.write { connection ->
            if (existing == null) {
                connection.execute(
                    "INSERT INTO events(uuid, title, description, location, start_time, end_time, " +
                        "is_all_day, color, created_time, updated_time, needs_sync, " +
                        "repeat_interval, repeat_rule, repeat_limit, repeat_exceptions) " +
                        "VALUES(?,?,?,?,?,?,?,?,?,?,1,?,?,?,?)",
                    event.uuid, event.title, event.description, event.location,
                    event.startTime, event.endTime, event.allDay.toInt(), event.color,
                    event.createdTime, event.updatedTime,
                    event.repeatInterval, event.repeatRule, event.repeatLimit, encodedExceptions
                )
            } else {
                connection.execute(
                    "UPDATE events SET title = ?, description = ?, location = ?, start_time = ?, " +
                        "end_time = ?, is_all_day = ?, color = ?, updated_time = ?, needs_sync = 1, " +
                        "repeat_interval = ?, repeat_rule = ?, repeat_limit = ?, " +
                        "repeat_exceptions = ? WHERE uuid = ?",
                    event.title, event.description, event.location, event.startTime,
                    event.endTime, event.allDay.toInt(), event.color, event.updatedTime,
                    event.repeatInterval, event.repeatRule, event.repeatLimit, encodedExceptions,
                    event.uuid
                )
            }
            // Editing an event that had been deleted here brings it back.
            connection.execute("DELETE FROM tombstones WHERE uuid = ?", event.uuid)
        }
        return event
    }

    /** Hard delete locally, with a tombstone so the deletion reaches the server. */
    fun delete(event: Event) {
        val deletedAt = maxOf(clock(), event.updatedTime + 1L)
        database.write { connection ->
            connection.execute("DELETE FROM events WHERE uuid = ?", event.uuid)
            connection.execute(
                "INSERT INTO tombstones(uuid, deleted_at, published) VALUES(?,?,0) " +
                    "ON CONFLICT(uuid) DO UPDATE SET deleted_at = excluded.deleted_at, published = 0",
                event.uuid, deletedAt
            )
        }
    }

    fun pendingEvents(): List<Event> = database.read { connection ->
        connection.queryList("$SELECT_EVENT WHERE needs_sync = 1 ORDER BY updated_time", map = ::readEvent)
    }

    /** Deletions not yet carried by a published snapshot; the reason to publish. */
    fun pendingDeletions(): List<Deletion> = database.read { connection ->
        connection.queryList(
            "SELECT uuid, deleted_at FROM tombstones WHERE published = 0 ORDER BY deleted_at"
        ) {
            Deletion(uuid = it.getString(1), deletedAt = it.getLong(2))
        }
    }

    /**
     * Every tombstone this device knows, for the published snapshot.
     *
     * Not only the pending ones: a deletion has to keep travelling forever,
     * otherwise a device that was offline when it happened never learns it and
     * re-sends the event, bringing it back on every device.
     */
    fun deletions(): List<Deletion> = database.read { connection ->
        connection.queryList("SELECT uuid, deleted_at FROM tombstones ORDER BY deleted_at") {
            Deletion(uuid = it.getString(1), deletedAt = it.getLong(2))
        }
    }

    fun markSynced(uuids: List<String>) {
        if (uuids.isEmpty()) return
        database.write { connection ->
            val placeholders = uuids.joinToString(",") { "?" }
            connection.execute(
                "UPDATE events SET needs_sync = 0 WHERE uuid IN ($placeholders)",
                *uuids.toTypedArray()
            )
        }
    }

    /** Marks the deletions a published snapshot already carried; they stay. */
    fun markDeletionsPublished(uuids: List<String>) {
        if (uuids.isEmpty()) return
        database.write { connection ->
            val placeholders = uuids.joinToString(",") { "?" }
            connection.execute(
                "UPDATE tombstones SET published = 1 WHERE uuid IN ($placeholders)",
                *uuids.toTypedArray()
            )
        }
    }

    /**
     * Local rows the winning snapshot did not carry (or carried older) have to
     * go out on the next round. Bookkeeping only: no clock is created.
     */
    fun markDirty(uuids: List<String>) {
        if (uuids.isEmpty()) return
        database.write { connection ->
            val placeholders = uuids.joinToString(",") { "?" }
            connection.execute(
                "UPDATE events SET needs_sync = 1 WHERE uuid IN ($placeholders)",
                *uuids.toTypedArray()
            )
        }
    }

    /** Applies the pull, using the same LWW rules as the server. */
    fun applyPulled(events: List<AgendaEventDto>, deletions: List<AgendaDeletionDto>) {
        database.write { connection ->
            for (dto in events) {
                if (dto.uuid.isBlank()) continue
                val local = findByUuid(connection, dto.uuid)
                val deletion = findTombstone(connection, dto.uuid)
                when (SyncMerge.pullAction(local, deletion, dto.updatedTime)) {
                    SyncMerge.PullAction.INSERT -> {
                        connection.execute("DELETE FROM tombstones WHERE uuid = ?", dto.uuid)
                        connection.execute(
                            "INSERT INTO events(uuid, title, description, location, start_time, " +
                                "end_time, is_all_day, color, created_time, updated_time, needs_sync, " +
                                "repeat_interval, repeat_rule, repeat_limit, repeat_exceptions) " +
                                "VALUES(?,?,?,?,?,?,?,?,?,?,0,?,?,?,?)",
                            dto.uuid, dto.title, dto.description, dto.location,
                            dto.startTime, dto.endTime, dto.allDay.toInt(), dto.color,
                            dto.createdTime, dto.updatedTime,
                            dto.repeatInterval, dto.repeatRule, dto.repeatLimit,
                            dto.exceptions.joinToString(",")
                        )
                    }
                    SyncMerge.PullAction.UPDATE -> connection.execute(
                        "UPDATE events SET title = ?, description = ?, location = ?, start_time = ?, " +
                            "end_time = ?, is_all_day = ?, color = ?, created_time = ?, " +
                            "updated_time = ?, needs_sync = 0, repeat_interval = ?, repeat_rule = ?, " +
                            "repeat_limit = ?, repeat_exceptions = ? WHERE uuid = ?",
                        dto.title, dto.description, dto.location, dto.startTime, dto.endTime,
                        dto.allDay.toInt(), dto.color,
                        minOf(dto.createdTime, local?.createdTime ?: dto.createdTime),
                        dto.updatedTime,
                        dto.repeatInterval, dto.repeatRule, dto.repeatLimit,
                        dto.exceptions.joinToString(","), dto.uuid
                    )
                    SyncMerge.PullAction.IGNORE -> Unit
                }
            }

        for (deletion in deletions) {
            // Recorded even when the event is not here: the tombstone is what
            // keeps the deletion travelling in the snapshots this device sends,
            // so a third device that missed it cannot resurrect the event.
            connection.execute(
                "INSERT INTO tombstones(uuid, deleted_at, published) VALUES(?,?,1) " +
                    "ON CONFLICT(uuid) DO UPDATE SET deleted_at = MAX(deleted_at, excluded.deleted_at)",
                deletion.uuid, deletion.deletedAt
            )
            val local = findByUuid(connection, deletion.uuid) ?: continue
            if (SyncMerge.deletionRemoves(local, deletion.deletedAt)) {
                connection.execute("DELETE FROM events WHERE uuid = ?", deletion.uuid)
            }
        }
        }
    }

    private fun findByUuid(connection: Connection, uuid: String): Event? =
        connection.query("$SELECT_EVENT WHERE uuid = ?", uuid, map = ::readEvent)

    private fun findTombstone(connection: Connection, uuid: String): Deletion? =
        connection.query("SELECT uuid, deleted_at FROM tombstones WHERE uuid = ?", uuid) {
            Deletion(uuid = it.getString(1), deletedAt = it.getLong(2))
        }

    private fun readEvent(result: ResultSet): Event = Event(
        id = result.getInt("id"),
        uuid = result.getString("uuid"),
        title = result.getString("title") ?: "",
        description = result.getString("description") ?: "",
        location = result.getString("location") ?: "",
        startTime = result.getLong("start_time"),
        endTime = result.getLong("end_time"),
        allDay = result.getInt("is_all_day") != 0,
        color = result.getString("color") ?: "",
        createdTime = result.getLong("created_time"),
        updatedTime = result.getLong("updated_time"),
        needsSync = result.getInt("needs_sync") != 0,
        repeatInterval = result.getInt("repeat_interval"),
        repeatRule = result.getInt("repeat_rule"),
        repeatLimit = result.getLong("repeat_limit"),
        exceptions = decodeExceptions(result.getString("repeat_exceptions"))
    )

    private fun decodeExceptions(raw: String?): List<String> =
        raw.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }

    private companion object {
        const val SELECT_EVENT =
            "SELECT id, uuid, title, description, location, start_time, end_time, is_all_day, " +
                "color, created_time, updated_time, needs_sync, repeat_interval, repeat_rule, " +
                "repeat_limit, repeat_exceptions FROM events"
    }
}

private fun Boolean.toInt(): Int = if (this) 1 else 0
