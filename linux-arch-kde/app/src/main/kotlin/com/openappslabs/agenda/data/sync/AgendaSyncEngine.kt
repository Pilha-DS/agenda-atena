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

import androidx.compose.runtime.Immutable
import com.openappslabs.agenda.data.repository.EventRepository
import com.openappslabs.agenda.data.repository.QuickTimerRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

@Immutable
data class SyncUiState(
    val configured: Boolean = false,
    val running: Boolean = false,
    val cursor: Long = 0L,
    val lastSyncAt: Long = 0L,
    val pushed: Int = 0,
    val pulled: Int = 0,
    val error: SyncErrorKind? = null,
    val errorDetail: String? = null,
    /** Server clock minus this device's clock, in milliseconds. */
    val clockSkewMs: Long = 0L,
    val busPeerNames: List<String> = emptyList(),
    val usedBus: Boolean = false,
    val busMessagingEnabled: Boolean = true,
    /** Lane chosen by the SDK selector in the last stream round. */
    val streamTransport: String? = null,
    /** Why no lane won (`not_eligible`, `backoff`, `no_lane`). */
    val streamTransportReason: String? = null
) {
    val hasClockSkew: Boolean get() = abs(clockSkewMs) > CLOCK_SKEW_WARNING_MS

    private companion object {
        const val CLOCK_SKEW_WARNING_MS = 5 * 60 * 1000L
    }
}

/**
 * The sync loop of the desktop app.
 *
 * Triggers: a local change (debounced, so a burst of edits is one request),
 * a periodic pull so the other device's events show up, and the manual button.
 * One mutex keeps two triggers from overlapping.
 */
class AgendaSyncEngine(
    private val repository: EventRepository,
    private val timerRepository: QuickTimerRepository,
    private val preferences: SyncPreferences,
    private val scope: CoroutineScope,
    private val client: AgendaSyncClient = AgendaSyncClient(),
    private val onChange: () -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis
) {

    private val initialConfig = preferences.read()

    private val _state = MutableStateFlow(
        SyncUiState(
            configured = initialConfig.isConfigured || initialConfig.hasStreams,
            cursor = initialConfig.cursor,
            lastSyncAt = initialConfig.lastSyncAt
        )
    )
    val state: StateFlow<SyncUiState> = _state.asStateFlow()

    private val mutex = Mutex()
    private val started = AtomicBoolean(false)
    private val busJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Atena Protocol v1: embedded, service and hub over universal snapshots. */
    private val streams = AgendaStreams(repository, timerRepository, scope, onChange)

    /** CONFLATED: a burst of saves becomes one push. */
    private val triggers = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    fun start() {
        if (!started.compareAndSet(false, true)) return
        subscribe()
    }

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun subscribe() {
        scope.launch {
            triggers.debounce(PUSH_DEBOUNCE_MS).collect { runSync() }
        }

        // One pull at startup, then keep pulling while the app is open.
        scope.launch {
            // End users should not type URL/token: pick up the local daemon when
            // it is running, and park a former hub URL as fallback automatically.
            runCatching { AtenaSyncLocal.adoptLocalDaemon(preferences) }
            val config = preferences.read()
            if (config.isConfigured || config.hasStreams) runSync()
            while (isActive) {
                // Universal streams are owned by the unified SDK facade's
                // event-driven coordinator; the app no longer runs a fixed
                // pull timer while stream modes are active. Local changes and
                // manual requests still arrive through [triggers].
                if (preferences.read().hasStreams) {
                    kotlinx.coroutines.awaitCancellation()
                }
                delay(PERIODIC_SYNC_MS)
                runSync()
            }
        }
    }

    /** Called after every local write; the actual push is debounced. */
    fun notifyLocalChange() {
        triggers.tryEmit(Unit)
    }

    suspend fun syncNow() = runSync()

    /** Validates URL + token before saving; returns the server clock on success. */
    suspend fun testConnection(serverUrl: String, token: String): Result<Long> =
        withContext(Dispatchers.IO) {
            runCatching {
                client.ping(SyncConfig(serverUrl = serverUrl.trim(), token = token.trim()))
            }
        }

    fun clearError() {
        _state.update { it.copy(error = null, errorDetail = null) }
    }

    private suspend fun runSync() = withContext(Dispatchers.IO) {
        syncUnderLock()
    }

    private fun runBusSync(
        config: SyncConfig,
        pendingEvents: List<AgendaEventDto>,
        pendingDeletions: List<AgendaDeletionDto>,
        pendingEventPairs: List<Pair<String, Long>>,
        pendingDeletionIds: List<String>,
        pendingTimers: List<AgendaTimerDto>,
        pendingTimerDeletions: List<AgendaTimerDeletionDto>,
        pendingTimerPairs: List<Pair<String, Long>>,
        pendingTimerDeletionIds: List<String>
    ): AgendaBusRoundResult {
        AtenaSyncLocal.registerAgendaInstance(config)
        AtenaSyncLocal.ensurePeerGrants(config)

        var drained = 0
        for (message in AtenaSyncLocal.pullInbox(config)) {
            when {
                message.contentType.contains("agenda.timers") ||
                    message.contentType == AGENDA_TIMERS_BUS_CONTENT_TYPE -> {
                    val envelope = decodeAgendaTimersBusEnvelope(message.payloadBase64, busJson)
                    if (envelope != null) {
                        timerRepository.applyPulled(envelope.timers, envelope.deletions)
                        drained += envelope.timers.size + envelope.deletions.size
                    }
                }
                else -> {
                    val envelope = decodeAgendaBusEnvelope(message.payloadBase64, busJson)
                    if (envelope != null) {
                        repository.applyPulled(envelope.events, envelope.deletions)
                        drained += envelope.events.size + envelope.deletions.size
                    }
                }
            }
            AtenaSyncLocal.ackMessage(config, message.id)
        }

        val localId = AtenaSyncLocal.agendaInstanceId(config.deviceId)
        val peers = AtenaSyncLocal.discoverAgenda(config).filter {
            it.instanceId != localId && it.deviceId.isNotBlank() && it.deviceId != config.deviceId
        }
        if (peers.isEmpty()) {
            return AgendaBusRoundResult(drained = drained, usedPeers = false)
        }

        val hasPending = pendingEvents.isNotEmpty() || pendingDeletions.isNotEmpty() ||
            pendingTimers.isNotEmpty() || pendingTimerDeletions.isNotEmpty()
        if (!hasPending) {
            return AgendaBusRoundResult(
                drained = drained,
                peers = peers,
                usedPeers = true,
                deliveredRemote = 1
            )
        }

        var deliveredRemote = 0
        if (pendingEvents.isNotEmpty() || pendingDeletions.isNotEmpty()) {
            val envelope = AgendaBusEnvelope(
                fromInstanceId = localId,
                fromDeviceId = config.deviceId,
                fromDeviceName = config.deviceName,
                sentAt = clock(),
                events = pendingEvents,
                deletions = pendingDeletions
            )
            val payload = envelope.toBase64(busJson)
            for (peer in peers) {
                val result = runCatching {
                    AtenaSyncLocal.sendOpaque(
                        config = config,
                        toInstanceId = peer.instanceId,
                        toDeviceId = peer.deviceId,
                        marker = ATENA_MARKER_AGENDA,
                        payloadBase64 = payload,
                        contentType = AGENDA_BUS_CONTENT_TYPE
                    )
                }.getOrNull()
                if (result != null && result.deliveredRemote > 0) deliveredRemote += result.deliveredRemote
            }
            if (deliveredRemote > 0) {
                repository.markSynced(SyncMerge.confirmedPushes(pendingEventPairs, emptyMap()))
                repository.markDeletionsPublished(pendingDeletionIds)
            }
        }

        if (pendingTimers.isNotEmpty() || pendingTimerDeletions.isNotEmpty()) {
            val envelope = AgendaTimersBusEnvelope(
                fromInstanceId = localId,
                fromDeviceId = config.deviceId,
                fromDeviceName = config.deviceName,
                sentAt = clock(),
                timers = pendingTimers,
                deletions = pendingTimerDeletions
            )
            val payload = envelope.toBase64(busJson)
            var timerDelivered = 0
            for (peer in peers) {
                val result = runCatching {
                    AtenaSyncLocal.sendOpaque(
                        config = config,
                        toInstanceId = peer.instanceId,
                        toDeviceId = peer.deviceId,
                        marker = ATENA_MARKER_AGENDA_TIMERS,
                        payloadBase64 = payload,
                        contentType = AGENDA_TIMERS_BUS_CONTENT_TYPE
                    )
                }.getOrNull()
                if (result != null && result.deliveredRemote > 0) timerDelivered += result.deliveredRemote
            }
            if (timerDelivered > 0) {
                deliveredRemote += timerDelivered
                timerRepository.markSynced(SyncMerge.confirmedPushes(pendingTimerPairs, emptyMap()))
                timerRepository.markDeletionsPublished(pendingTimerDeletionIds)
            }
        }

        return AgendaBusRoundResult(
            drained = drained,
            sent = pendingEvents.size + pendingDeletions.size +
                pendingTimers.size + pendingTimerDeletions.size,
            deliveredRemote = deliveredRemote,
            peers = peers,
            usedPeers = true
        )
    }

    /**
     * Runs off the UI thread on purpose: the HTTP request and the SQLite
     * writes inside would otherwise freeze the window for the whole timeout.
     */
    private suspend fun syncUnderLock() {
        mutex.withLock {
            val config = preferences.read()
            if (!config.isConfigured && !config.hasStreams) {
                _state.update { it.copy(configured = false, running = false) }
                return
            }

            _state.update {
                it.copy(configured = true, running = true, error = null, errorDetail = null)
            }

            if (config.hasStreams) {
                try {
                    val round = streams.sync(config)
                    val now = clock()
                    // The widget/status reads lastSyncAt from the config, so a
                    // successful stream round must persist it here too.
                    if (round.error == null) {
                        preferences.saveCursor(cursor = config.cursor, syncedAt = now)
                    }
                    _state.update {
                        it.copy(
                            running = false,
                            configured = true,
                            lastSyncAt = if (round.error == null) now else it.lastSyncAt,
                            pushed = round.published,
                            pulled = round.pulled,
                            clockSkewMs = 0L,
                            error = if (round.error != null) SyncErrorKind.NETWORK else null,
                            errorDetail = round.error,
                            busPeerNames = emptyList(),
                            usedBus = false,
                            busMessagingEnabled = config.busMessagingActive(),
                            streamTransport = round.transport,
                            streamTransportReason = round.transportReason
                        )
                    }
                } finally {
                    onChange()
                }
                return
            }

            try {
                val pendingEvents = repository.pendingEvents()
                val pendingDeletions = repository.pendingDeletions()
                val pendingTimers = timerRepository.pendingTimers()
                val pendingTimerDeletions = timerRepository.pendingDeletions()

                // Every tombstone travels, not only the new ones: a deletion
                // has to keep reaching a device that was offline or that
                // missed the round, or the event comes back.
                val allDeletions = repository.deletions()
                val allTimerDeletions = timerRepository.deletions()

                val busRound = if (
                    config.busMessagingActive() && AtenaSyncLocal.isLocalDaemon(config.serverUrl)
                ) {
                    runCatching {
                        runBusSync(
                            config = config,
                            pendingEvents = pendingEvents.map { it.toSyncDto() },
                            pendingDeletions = allDeletions.map {
                                AgendaDeletionDto(uuid = it.uuid, deletedAt = it.deletedAt)
                            },
                            pendingEventPairs = pendingEvents.map { it.uuid to it.updatedTime },
                            pendingDeletionIds = pendingDeletions.map { it.uuid },
                            pendingTimers = pendingTimers.map { it.toSyncDto() },
                            pendingTimerDeletions = allTimerDeletions.map {
                                AgendaTimerDeletionDto(uuid = it.uuid, deletedAt = it.deletedAt)
                            },
                            pendingTimerPairs = pendingTimers.map { it.uuid to it.updatedTime },
                            pendingTimerDeletionIds = pendingTimerDeletions.map { it.uuid }
                        )
                    }.getOrNull()
                } else {
                    null
                }

                val skipAdapter = busRound != null &&
                    busRound.usedPeers &&
                    busRound.deliveredRemote > 0
                val now = clock()

                if (skipAdapter) {
                    preferences.saveCursor(cursor = config.cursor, syncedAt = now)
                    preferences.saveTimerCursor(cursor = config.timerCursor, syncedAt = now)
                    _state.update {
                        it.copy(
                            running = false,
                            configured = true,
                            cursor = config.cursor,
                            lastSyncAt = now,
                            pushed = busRound!!.sent,
                            pulled = busRound.drained,
                            clockSkewMs = 0L,
                            error = null,
                            errorDetail = null,
                            busPeerNames = busRound.peers.map { it.name.ifBlank { it.instanceId } },
                            usedBus = true,
                            busMessagingEnabled = config.busMessagingActive()
                        )
                    }
                    return
                }

                val request = AgendaSyncRequestDto(
                    cursor = config.cursor,
                    deviceId = config.deviceId,
                    deviceName = config.deviceName,
                    events = pendingEvents.map { it.toSyncDto() },
                    deletions = allDeletions.map {
                        AgendaDeletionDto(uuid = it.uuid, deletedAt = it.deletedAt)
                    }
                )

                val response = client.sync(config, request)
                repository.applyPulled(response.events, response.deletions)

                val pushed = pendingEvents.map { it.uuid to it.updatedTime }
                val serverVersions = response.events.associate { it.uuid to it.updatedTime }
                repository.markSynced(SyncMerge.confirmedPushes(pushed, serverVersions))
                repository.markDeletionsPublished(pendingDeletions.map { it.uuid })

                preferences.saveCursor(cursor = response.cursor, syncedAt = now)

                // Quick timers are a separate stream: a failure here keeps the
                // events cursor already saved and only retries the timers. An
                // older server (a hub that has not been updated yet, for
                // instance) may not expose the timers route at all; a 404 is
                // "not supported", not a broken sync, so the events still count.
                val timerRequest = AgendaTimerSyncRequestDto(
                    cursor = config.timerCursor,
                    deviceId = config.deviceId,
                    deviceName = config.deviceName,
                    timers = pendingTimers.map { it.toSyncDto() },
                    deletions = allTimerDeletions.map {
                        AgendaTimerDeletionDto(uuid = it.uuid, deletedAt = it.deletedAt)
                    }
                )
                val timerResponse = try {
                    client.syncTimers(config, timerRequest)
                } catch (error: SyncException) {
                    if (error.statusCode == 404) null else throw error
                }
                val pulledTimers = timerResponse?.let { it.timers.size + it.deletions.size } ?: 0

                if (timerResponse != null) {
                    timerRepository.applyPulled(timerResponse.timers, timerResponse.deletions)

                    val pushedTimers = pendingTimers.map { it.uuid to it.updatedTime }
                    val serverTimerVersions = timerResponse.timers.associate {
                        it.uuid to it.updatedTime
                    }
                    timerRepository.markSynced(
                        SyncMerge.confirmedPushes(pushedTimers, serverTimerVersions)
                    )
                    timerRepository.markDeletionsPublished(pendingTimerDeletions.map { it.uuid })
                    preferences.saveTimerCursor(cursor = timerResponse.cursor, syncedAt = now)
                }

                _state.update {
                    it.copy(
                        running = false,
                        configured = true,
                        cursor = response.cursor,
                        lastSyncAt = now,
                        pushed = pendingEvents.size + pendingDeletions.size +
                            pendingTimers.size + pendingTimerDeletions.size,
                        pulled = response.events.size + response.deletions.size +
                            pulledTimers +
                            (busRound?.drained ?: 0),
                        clockSkewMs = response.serverTime - now,
                        error = null,
                        errorDetail = null,
                        busPeerNames = busRound?.peers?.map {
                            it.name.ifBlank { it.instanceId }
                        }.orEmpty(),
                        usedBus = false,
                        busMessagingEnabled = config.busMessagingActive()
                    )
                }
            } catch (error: SyncException) {
                _state.update {
                    it.copy(running = false, error = error.kind, errorDetail = error.message)
                }
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        running = false,
                        error = SyncErrorKind.NETWORK,
                        errorDetail = error.message
                    )
                }
            } finally {
                onChange()
            }
        }
    }

    private companion object {
        const val PUSH_DEBOUNCE_MS = 2_000L
        const val PERIODIC_SYNC_MS = 10_000L
    }
}
