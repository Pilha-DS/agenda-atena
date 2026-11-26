/*
 * Copyright (c) 2026 Open Apps Labs
 *
 * This file is part of Agenda
 */

package com.openappslabs.agenda.data.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64

const val AGENDA_BUS_CONTENT_TYPE = "application/vnd.atena.agenda.sync+json"
const val AGENDA_TIMERS_BUS_CONTENT_TYPE = "application/vnd.atena.agenda.timers.sync+json"

@Serializable
data class AgendaBusEnvelope(
    val v: Int = 1,
    val kind: String = "agenda.sync",
    val fromInstanceId: String = "",
    val fromDeviceId: String = "",
    val fromDeviceName: String = "",
    val sentAt: Long = 0L,
    val events: List<AgendaEventDto> = emptyList(),
    val deletions: List<AgendaDeletionDto> = emptyList()
)

@Serializable
data class AgendaTimersBusEnvelope(
    val v: Int = 1,
    val kind: String = "agenda.timers.sync",
    val fromInstanceId: String = "",
    val fromDeviceId: String = "",
    val fromDeviceName: String = "",
    val sentAt: Long = 0L,
    val timers: List<AgendaTimerDto> = emptyList(),
    val deletions: List<AgendaTimerDeletionDto> = emptyList()
)

data class AgendaBusRoundResult(
    val drained: Int = 0,
    val sent: Int = 0,
    val deliveredRemote: Int = 0,
    val peers: List<AtenaInstanceDto> = emptyList(),
    val usedPeers: Boolean = false
)

fun AgendaBusEnvelope.toBase64(json: Json): String =
    Base64.getEncoder().encodeToString(
        json.encodeToString(AgendaBusEnvelope.serializer(), this).toByteArray(Charsets.UTF_8)
    )

fun AgendaTimersBusEnvelope.toBase64(json: Json): String =
    Base64.getEncoder().encodeToString(
        json.encodeToString(AgendaTimersBusEnvelope.serializer(), this).toByteArray(Charsets.UTF_8)
    )

fun decodeAgendaBusEnvelope(payloadBase64: String, json: Json): AgendaBusEnvelope? {
    val bytes = runCatching { Base64.getDecoder().decode(payloadBase64) }.getOrNull() ?: return null
    val text = runCatching { bytes.toString(Charsets.UTF_8) }.getOrNull() ?: return null
    return runCatching { json.decodeFromString(AgendaBusEnvelope.serializer(), text) }.getOrNull()
}

fun decodeAgendaTimersBusEnvelope(payloadBase64: String, json: Json): AgendaTimersBusEnvelope? {
    val bytes = runCatching { Base64.getDecoder().decode(payloadBase64) }.getOrNull() ?: return null
    val text = runCatching { bytes.toString(Charsets.UTF_8) }.getOrNull() ?: return null
    return runCatching { json.decodeFromString(AgendaTimersBusEnvelope.serializer(), text) }.getOrNull()
}
