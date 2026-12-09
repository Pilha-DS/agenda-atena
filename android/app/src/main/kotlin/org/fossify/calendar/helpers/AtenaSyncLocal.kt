package org.fossify.calendar.helpers

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

const val ATENA_SYNC_LOOPBACK = "http://127.0.0.1:18765"
const val ATENA_MARKER_AGENDA = "atena.agenda"
const val ATENA_MARKER_AGENDA_TIMERS = "atena.agenda.timers"

data class AtenaSyncSetup(
    val token: String = "",
    val loopbackUrl: String = ATENA_SYNC_LOOPBACK,
    val deviceId: String = "",
    val deviceName: String = ""
)

data class AtenaSyncHubStatus(
    val url: String = "",
    val configured: Boolean = false
)

data class AtenaInstanceDto(
    val instanceId: String = "",
    val name: String = "",
    val markers: List<String> = emptyList(),
    val deviceId: String = ""
)

/** Talks to the local Atena Sync daemon (setup + hub fallback) using org.json. */
object AtenaSyncLocal {

    fun fetchSetup(baseUrl: String = ATENA_SYNC_LOOPBACK): AtenaSyncSetup {
        val body = request(baseUrl.trimEnd('/') + "/v1/setup", method = "GET", token = null)
        val json = JSONObject(body)
        return AtenaSyncSetup(
            token = json.optString("token"),
            loopbackUrl = json.optString("loopbackUrl", ATENA_SYNC_LOOPBACK),
            deviceId = json.optString("deviceId"),
            deviceName = json.optString("deviceName")
        )
    }

    fun putHub(
        daemonUrl: String,
        daemonToken: String,
        hubUrl: String,
        hubToken: String
    ): AtenaSyncHubStatus {
        val payload = JSONObject()
            .put("url", hubUrl)
            .put("token", hubToken)
            .toString()
        val body = request(
            daemonUrl.trimEnd('/') + "/v1/hub",
            method = "PUT",
            token = daemonToken,
            payload = payload
        )
        val json = JSONObject(body)
        return AtenaSyncHubStatus(
            url = json.optString("url"),
            configured = json.optBoolean("configured")
        )
    }

    /**
     * True when the daemon at [baseUrl] serves the Atena Protocol v1 app
     * streams. Older daemons answer 404, and the app must stay on the legacy
     * document sync in that case.
     */
    fun supportsAppStreams(baseUrl: String, token: String): Boolean = runCatching {
        request(baseUrl.trimEnd('/') + "/v1/apps", method = "GET", token = token)
        true
    }.getOrDefault(false)

    /**
     * Automatic mode should not silently stay on the legacy protocol when the
     * device's daemon already supports streams: flipping SERVICE on here is
     * what makes the local daemon replication carry notes, events and timers.
     */
    private fun adoptAppStreams(config: Config) {
        if (config.agendaStreamModes.isNotBlank()) return
        if (config.agendaSyncUrl.isBlank() || config.agendaSyncToken.isBlank()) return
        if (!supportsAppStreams(config.agendaSyncUrl, config.agendaSyncToken)) return
        config.agendaStreamModes = "SERVICE"
        Log.i("AgendaSync", "local daemon supports app streams; using SERVICE")
    }

    fun isLocalDaemon(url: String): Boolean {
        val host = url.trim().removePrefix("http://").removePrefix("https://")
            .substringBefore('/').substringBefore(':').lowercase()
        return host == "127.0.0.1" || host == "localhost" || host == "::1"
    }

    fun agendaInstanceId(deviceId: String): String =
        "agenda-" + deviceId.trim().ifBlank { "local" }

    fun registerAgendaInstance(config: Config): AtenaInstanceDto {
        val id = agendaInstanceId(config.agendaSyncDeviceId.ifBlank { "local" })
        val payload = JSONObject()
            .put("instanceId", id)
            .put("name", config.agendaSyncDeviceName.ifBlank { "Agenda" })
            .put(
                "markers",
                JSONArray().put(ATENA_MARKER_AGENDA).put(ATENA_MARKER_AGENDA_TIMERS)
            )
            .put("enabled", true)
            .toString()
        val body = request(
            config.agendaSyncUrl.trimEnd('/').ifBlank { ATENA_SYNC_LOOPBACK } + "/v1/instances",
            method = "POST",
            token = config.agendaSyncToken,
            payload = payload
        )
        val json = JSONObject(body)
        val markers = json.optJSONArray("markers") ?: JSONArray()
        return AtenaInstanceDto(
            instanceId = json.optString("instanceId"),
            name = json.optString("name"),
            markers = (0 until markers.length()).map { markers.getString(it) },
            deviceId = json.optString("deviceId")
        )
    }

    fun discoverAgenda(config: Config): List<AtenaInstanceDto> {
        val base = config.agendaSyncUrl.trimEnd('/').ifBlank { ATENA_SYNC_LOOPBACK }
        val body = request(
            "$base/v1/discover?marker=$ATENA_MARKER_AGENDA",
            method = "GET",
            token = config.agendaSyncToken
        )
        val arr = JSONObject(body).optJSONArray("instances") ?: JSONArray()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val markers = o.optJSONArray("markers") ?: JSONArray()
            AtenaInstanceDto(
                instanceId = o.optString("instanceId"),
                name = o.optString("name"),
                markers = (0 until markers.length()).map { markers.getString(it) },
                deviceId = o.optString("deviceId")
            )
        }
    }

    fun ensurePeerGrants(config: Config): Int {
        val localId = agendaInstanceId(config.agendaSyncDeviceId.ifBlank { "local" })
        val peers = discoverAgenda(config).filter {
            it.instanceId != localId && it.deviceId.isNotBlank()
        }
        val base = config.agendaSyncUrl.trimEnd('/').ifBlank { ATENA_SYNC_LOOPBACK }
        var created = 0
        for (peer in peers) {
            for (marker in listOf(ATENA_MARKER_AGENDA, ATENA_MARKER_AGENDA_TIMERS)) {
                val payload = JSONObject()
                    .put("localInstanceId", localId)
                    .put("remoteDeviceId", peer.deviceId)
                    .put("remoteInstanceId", peer.instanceId)
                    .put("marker", marker)
                    .toString()
                runCatching {
                    request("$base/v1/grants", method = "POST", token = config.agendaSyncToken, payload = payload)
                    created++
                }
            }
        }
        return created
    }

    fun busMessagingActive(config: Config): Boolean {
        if (System.getenv("ATENA_BUS_MESSAGING") == "0") return false
        return config.agendaBusMessagingEnabled || System.getenv("ATENA_BUS_MESSAGING") == "1"
    }

    fun sendOpaque(
        config: Config,
        toInstanceId: String,
        toDeviceId: String,
        marker: String,
        payloadBase64: String,
        contentType: String
    ): Boolean {
        val base = config.agendaSyncUrl.trimEnd('/').ifBlank { ATENA_SYNC_LOOPBACK }
        val payload = JSONObject()
            .put("fromInstanceId", agendaInstanceId(config.agendaSyncDeviceId))
            .put("toInstanceId", toInstanceId)
            .put("toDeviceId", toDeviceId)
            .put("marker", marker)
            .put("contentType", contentType)
            .put("payloadBase64", payloadBase64)
            .toString()
        val body = request("$base/v1/bus/send", method = "POST", token = config.agendaSyncToken, payload = payload)
        return JSONObject(body).optInt("deliveredRemote", 0) > 0
    }

    fun pullInbox(config: Config): List<JSONObject> {
        val base = config.agendaSyncUrl.trimEnd('/').ifBlank { ATENA_SYNC_LOOPBACK }
        val id = agendaInstanceId(config.agendaSyncDeviceId)
        val body = request(
            "$base/v1/bus/inbox?toInstanceId=$id",
            method = "GET",
            token = config.agendaSyncToken
        )
        val arr = JSONObject(body).optJSONArray("messages") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    fun ackMessage(config: Config, messageId: String): Boolean {
        val base = config.agendaSyncUrl.trimEnd('/').ifBlank { ATENA_SYNC_LOOPBACK }
        val payload = JSONObject().put("id", messageId).toString()
        return runCatching {
            request("$base/v1/bus/ack", method = "POST", token = config.agendaSyncToken, payload = payload)
            true
        }.getOrDefault(false)
    }

    /**
     * Zero-friction path: point the app at the local daemon. A previous remote
     * hub URL is parked as the daemon's hub fallback. Returns true when the
     * saved config changed.
     */
    fun adoptLocalDaemon(config: Config): Boolean {
        val setup = fetchSetup()
        val loopback = setup.loopbackUrl.ifBlank { ATENA_SYNC_LOOPBACK }
        if (config.agendaSyncConfigured && isLocalDaemon(config.agendaSyncUrl)) {
            // The daemon mints a new pairing token when its database is
            // recreated. A stale token would keep Agenda on 401 forever, and
            // the setup endpoint is loopback-only, so adopting it is safe.
            val adopted = if (setup.token.isNotBlank() && setup.token != config.agendaSyncToken) {
                config.agendaSyncToken = setup.token
                true
            } else {
                false
            }
            runCatching {
                registerAgendaInstance(config)
            }.onSuccess {
                Log.i("AgendaSync", "registered ${it.instanceId} on ${config.agendaSyncUrl}")
            }.onFailure {
                Log.w("AgendaSync", "instance register failed on ${config.agendaSyncUrl}", it)
            }
            if (busMessagingActive(config)) runCatching { ensurePeerGrants(config) }
            adoptAppStreams(config)
            return adopted
        }
        if (config.agendaSyncConfigured && !isLocalDaemon(config.agendaSyncUrl)) {
            runCatching {
                putHub(loopback, setup.token, config.agendaSyncUrl, config.agendaSyncToken)
            }
        }
        config.agendaSyncUrl = loopback
        config.agendaSyncToken = setup.token
        if (config.agendaSyncDeviceName.isBlank()) {
            config.agendaSyncDeviceName = setup.deviceName.ifBlank { "Agenda" }
        }
        adoptAppStreams(config)
        runCatching {
            registerAgendaInstance(config)
        }.onSuccess {
            Log.i("AgendaSync", "registered ${it.instanceId} on ${config.agendaSyncUrl}")
        }.onFailure {
            Log.w("AgendaSync", "instance register failed on ${config.agendaSyncUrl}", it)
        }
        if (busMessagingActive(config)) runCatching { ensurePeerGrants(config) }
        return true
    }

    private fun request(
        url: String,
        method: String,
        token: String?,
        payload: String? = null
    ): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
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
