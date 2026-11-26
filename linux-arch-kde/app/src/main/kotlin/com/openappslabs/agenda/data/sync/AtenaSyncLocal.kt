/*
 * Copyright (c) 2026 Open Apps Labs
 *
 * This file is part of Agenda
 */

package com.openappslabs.agenda.data.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URI

const val ATENA_SYNC_LOOPBACK = "http://127.0.0.1:18765"
const val ATENA_MARKER_AGENDA = "atena.agenda"
const val ATENA_MARKER_AGENDA_TIMERS = "atena.agenda.timers"

@Serializable
data class AtenaSyncSetup(
    val token: String = "",
    val loopbackUrl: String = ATENA_SYNC_LOOPBACK,
    val deviceId: String = "",
    val deviceName: String = ""
)

@Serializable
data class AtenaSyncHubConfig(
    val url: String = "",
    val token: String = ""
)

@Serializable
data class AtenaSyncHubStatus(
    val url: String = "",
    val configured: Boolean = false
)

@Serializable
data class AtenaInstanceDto(
    val instanceId: String = "",
    val name: String = "",
    val markers: List<String> = emptyList(),
    val enabled: Boolean = true,
    val deviceId: String = ""
)

@Serializable
data class AtenaRegisterInstanceRequest(
    val instanceId: String = "",
    val name: String = "",
    val markers: List<String> = emptyList(),
    val enabled: Boolean = true
)

@Serializable
data class AtenaDiscoverResponse(
    val instances: List<AtenaInstanceDto> = emptyList()
)

@Serializable
data class AtenaGrantRequest(
    val localInstanceId: String = "",
    val remoteDeviceId: String = "",
    val remoteInstanceId: String = "",
    val marker: String = ""
)

@Serializable
data class AtenaSendMessageRequest(
    val fromInstanceId: String = "",
    val toInstanceId: String = "",
    val toDeviceId: String = "",
    val marker: String = "",
    val contentType: String = "application/json",
    val payloadBase64: String = ""
)

@Serializable
data class AtenaSendMessageResponse(
    val id: String = "",
    val deliveredLocal: Boolean = false,
    val deliveredRemote: Int = 0
)

@Serializable
data class AtenaMessagesResponse(
    val messages: List<AtenaMessageDto> = emptyList()
)

@Serializable
data class AtenaMessageDto(
    val id: String = "",
    val fromInstanceId: String = "",
    val fromDeviceId: String = "",
    val toInstanceId: String = "",
    val payloadBase64: String = "",
    val contentType: String = "",
    val createdAt: Long = 0L
)

@Serializable
data class AtenaAckRequest(val id: String = "")

object AtenaSyncLocal {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun fetchSetup(baseUrl: String = ATENA_SYNC_LOOPBACK): AtenaSyncSetup {
        val body = request(baseUrl.trimEnd('/') + "/v1/setup", method = "GET", token = null)
        return json.decodeFromString(AtenaSyncSetup.serializer(), body)
    }

    fun putHub(
        daemonUrl: String,
        daemonToken: String,
        hubUrl: String,
        hubToken: String
    ): AtenaSyncHubStatus {
        val payload = json.encodeToString(
            AtenaSyncHubConfig.serializer(),
            AtenaSyncHubConfig(url = hubUrl, token = hubToken)
        )
        val body = request(
            daemonUrl.trimEnd('/') + "/v1/hub",
            method = "PUT",
            token = daemonToken,
            payload = payload
        )
        return json.decodeFromString(AtenaSyncHubStatus.serializer(), body)
    }

    fun isLocalDaemon(url: String): Boolean {
        val host = url.trim().removePrefix("http://").removePrefix("https://")
            .substringBefore('/').substringBefore(':').lowercase()
        return host == "127.0.0.1" || host == "localhost" || host == "::1"
    }

    fun agendaInstanceId(deviceId: String): String =
        "agenda-" + deviceId.trim().ifBlank { "local" }

    fun registerAgendaInstance(config: SyncConfig): AtenaInstanceDto {
        val id = agendaInstanceId(config.deviceId)
        val payload = json.encodeToString(
            AtenaRegisterInstanceRequest.serializer(),
            AtenaRegisterInstanceRequest(
                instanceId = id,
                name = config.deviceName.ifBlank { "Agenda" },
                markers = listOf(ATENA_MARKER_AGENDA, ATENA_MARKER_AGENDA_TIMERS),
                enabled = true
            )
        )
        val body = request(
            config.serverUrl.trimEnd('/').ifBlank { ATENA_SYNC_LOOPBACK } + "/v1/instances",
            method = "POST",
            token = config.token,
            payload = payload
        )
        return json.decodeFromString(AtenaInstanceDto.serializer(), body)
    }

    fun discoverAgenda(config: SyncConfig): List<AtenaInstanceDto> {
        val base = config.serverUrl.trimEnd('/').ifBlank { ATENA_SYNC_LOOPBACK }
        val body = request(
            "$base/v1/discover?marker=$ATENA_MARKER_AGENDA",
            method = "GET",
            token = config.token
        )
        return json.decodeFromString(AtenaDiscoverResponse.serializer(), body).instances
    }

    fun ensurePeerGrants(config: SyncConfig): Int {
        val localId = agendaInstanceId(config.deviceId)
        val peers = discoverAgenda(config).filter {
            it.instanceId != localId && it.deviceId.isNotBlank()
        }
        val base = config.serverUrl.trimEnd('/').ifBlank { ATENA_SYNC_LOOPBACK }
        var created = 0
        for (peer in peers) {
            for (marker in listOf(ATENA_MARKER_AGENDA, ATENA_MARKER_AGENDA_TIMERS)) {
                val payload = json.encodeToString(
                    AtenaGrantRequest.serializer(),
                    AtenaGrantRequest(
                        localInstanceId = localId,
                        remoteDeviceId = peer.deviceId,
                        remoteInstanceId = peer.instanceId,
                        marker = marker
                    )
                )
                runCatching {
                    request("$base/v1/grants", method = "POST", token = config.token, payload = payload)
                    created++
                }
            }
        }
        return created
    }

    fun sendOpaque(
        config: SyncConfig,
        toInstanceId: String,
        toDeviceId: String,
        marker: String,
        payloadBase64: String,
        contentType: String
    ): AtenaSendMessageResponse {
        val base = config.serverUrl.trimEnd('/').ifBlank { ATENA_SYNC_LOOPBACK }
        val payload = json.encodeToString(
            AtenaSendMessageRequest.serializer(),
            AtenaSendMessageRequest(
                fromInstanceId = agendaInstanceId(config.deviceId),
                toInstanceId = toInstanceId,
                toDeviceId = toDeviceId,
                marker = marker,
                contentType = contentType,
                payloadBase64 = payloadBase64
            )
        )
        val body = request("$base/v1/bus/send", method = "POST", token = config.token, payload = payload)
        return json.decodeFromString(AtenaSendMessageResponse.serializer(), body)
    }

    fun pullInbox(config: SyncConfig): List<AtenaMessageDto> {
        val base = config.serverUrl.trimEnd('/').ifBlank { ATENA_SYNC_LOOPBACK }
        val id = agendaInstanceId(config.deviceId)
        val body = request(
            "$base/v1/bus/inbox?toInstanceId=$id",
            method = "GET",
            token = config.token
        )
        return json.decodeFromString(AtenaMessagesResponse.serializer(), body).messages
    }

    fun ackMessage(config: SyncConfig, messageId: String): Boolean {
        val base = config.serverUrl.trimEnd('/').ifBlank { ATENA_SYNC_LOOPBACK }
        val payload = json.encodeToString(AtenaAckRequest.serializer(), AtenaAckRequest(id = messageId))
        return runCatching {
            request("$base/v1/bus/ack", method = "POST", token = config.token, payload = payload)
            true
        }.getOrDefault(false)
    }

    /**
     * Zero-friction path: point prefs at the local daemon. A previous remote
     * hub URL is parked as the daemon's hub fallback. Returns true when the
     * saved config changed.
     */
    fun adoptLocalDaemon(preferences: SyncPreferences): Boolean {
        val setup = fetchSetup()
        val loopback = setup.loopbackUrl.ifBlank { ATENA_SYNC_LOOPBACK }
        val current = preferences.read()
        if (current.isConfigured && isLocalDaemon(current.serverUrl)) {
            // The daemon mints a new pairing token when its database is
            // recreated. A stale token would keep Agenda on 401 forever, and
            // the setup endpoint is loopback-only, so adopting it is safe.
            val adopted = if (setup.token.isNotBlank() && setup.token != current.token) {
                preferences.update { it.copy(token = setup.token) }
            } else {
                current
            }
            runCatching {
                registerAgendaInstance(adopted)
                if (adopted.busMessagingActive()) ensurePeerGrants(adopted)
            }
            return adopted.token != current.token
        }
        if (current.isConfigured && !isLocalDaemon(current.serverUrl)) {
            runCatching {
                putHub(loopback, setup.token, current.serverUrl, current.token)
            }
        }
        preferences.update {
            it.copy(
                serverUrl = loopback,
                token = setup.token,
                deviceName = it.deviceName.ifBlank {
                    setup.deviceName.ifBlank { "Agenda" }
                }
            )
        }
        val updated = preferences.read()
        runCatching {
            registerAgendaInstance(updated)
            if (updated.busMessagingActive()) ensurePeerGrants(updated)
        }
        return true
    }

    private fun request(
        url: String,
        method: String,
        token: String?,
        payload: String? = null
    ): String {
        val connection = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 3_000
            readTimeout = 5_000
            setRequestProperty("Accept", "application/json")
            if (!token.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
            if (payload != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                OutputStreamWriter(outputStream, Charsets.UTF_8).use { it.write(payload) }
            }
        }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            throw IllegalStateException("HTTP $code from $url")
        }
        return body
    }
}
