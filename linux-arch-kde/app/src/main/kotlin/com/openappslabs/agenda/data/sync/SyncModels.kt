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

package com.openappslabs.agenda.data.sync

import com.openappslabs.agenda.data.model.Event
import com.openappslabs.agenda.data.model.QuickTimer
import kotlinx.serialization.Serializable

/**
 * Wire format shared with `POST /api/v1/tools/agenda/sync`.
 *
 * Every field has a default so a client one version behind still syncs and the
 * server stays tolerant of an older one.
 */
@Serializable
data class AgendaEventDto(
    val uuid: String = "",
    val title: String = "",
    val description: String = "",
    val location: String = "",
    val startTime: Long = 0L,
    val endTime: Long = 0L,
    val allDay: Boolean = false,
    val color: String = "",
    val createdTime: Long = 0L,
    val updatedTime: Long = 0L,
    /** Repeat interval in seconds; 0 is a single event. */
    val repeatInterval: Int = 0,
    /** Weekday bitmask (Monday = bit 0) or the monthly/yearly day rule. */
    val repeatRule: Int = 0,
    /** Last allowed occurrence start, in seconds; 0 repeats forever. */
    val repeatLimit: Long = 0L,
    /** `YYYYMMdd` day codes the series skips. */
    val exceptions: List<String> = emptyList()
)

@Serializable
data class AgendaDeletionDto(
    val uuid: String = "",
    val deletedAt: Long = 0L
)

@Serializable
data class AgendaSyncRequestDto(
    val cursor: Long = 0L,
    val deviceId: String = "",
    val deviceName: String = "",
    val events: List<AgendaEventDto> = emptyList(),
    val deletions: List<AgendaDeletionDto> = emptyList()
)

@Serializable
data class AgendaSyncResponseDto(
    val cursor: Long = 0L,
    val serverTime: Long = 0L,
    val events: List<AgendaEventDto> = emptyList(),
    val deletions: List<AgendaDeletionDto> = emptyList()
)

/**
 * Quick timers travel on their own stream, with their own cursor, so a timer
 * cursor can never be read as an events one.
 */
@Serializable
data class AgendaTimerDto(
    val uuid: String = "",
    val title: String = "",
    val endTime: Long = 0L,
    val createdTime: Long = 0L,
    val updatedTime: Long = 0L
)

@Serializable
data class AgendaTimerDeletionDto(
    val uuid: String = "",
    val deletedAt: Long = 0L
)

@Serializable
data class AgendaTimerSyncRequestDto(
    val cursor: Long = 0L,
    val deviceId: String = "",
    val deviceName: String = "",
    val timers: List<AgendaTimerDto> = emptyList(),
    val deletions: List<AgendaTimerDeletionDto> = emptyList()
)

@Serializable
data class AgendaTimerSyncResponseDto(
    val cursor: Long = 0L,
    val serverTime: Long = 0L,
    val timers: List<AgendaTimerDto> = emptyList(),
    val deletions: List<AgendaTimerDeletionDto> = emptyList()
)

@Serializable
data class SyncErrorDto(
    val error: String = ""
)

fun Event.toSyncDto(): AgendaEventDto = AgendaEventDto(
    uuid = uuid,
    title = title,
    description = description,
    location = location,
    startTime = startTime,
    endTime = endTime,
    allDay = allDay,
    color = color,
    createdTime = createdTime,
    updatedTime = updatedTime,
    repeatInterval = repeatInterval,
    repeatRule = repeatRule,
    repeatLimit = repeatLimit,
    exceptions = exceptions
)

fun QuickTimer.toSyncDto(): AgendaTimerDto = AgendaTimerDto(
    uuid = uuid,
    title = title,
    endTime = endTime,
    createdTime = createdTime,
    updatedTime = updatedTime
)
