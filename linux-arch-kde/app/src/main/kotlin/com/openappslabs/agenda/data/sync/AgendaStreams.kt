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

import com.openappslabs.agenda.data.model.Deletion
import com.openappslabs.agenda.data.model.Event
import com.openappslabs.agenda.data.model.QuickTimer
import com.openappslabs.agenda.data.repository.EventRepository
import com.openappslabs.agenda.data.repository.QuickTimerRepository
import com.openappslabs.agenda.platform.Xdg
import com.openappslabs.atena.sdk.client.AppStreamClient
import com.openappslabs.atena.sdk.discovery.JmDnsPeerDiscovery
import com.openappslabs.atena.sdk.discovery.PeerRegistry
import com.openappslabs.atena.sdk.engine.AtenaSyncEngine
import com.openappslabs.atena.sdk.engine.SyncMethods
import com.openappslabs.atena.sdk.engine.SyncMode
import com.openappslabs.atena.sdk.model.AppStreamDto
import com.openappslabs.atena.sdk.peer.PeerServer
import com.openappslabs.atena.sdk.store.FileBlobStore
import com.openappslabs.atena.sdk.store.FileStreamStore
import com.openappslabs.atena.sdk.transport.RemoteAppTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement

/**
 * Snapshot of the whole calendar. The protocol does not interpret it; the
 * `contract` constant is what says whose format this is.
 */
@Serializable
private data class EventsSnapshotDto(
    val events: List<AgendaEventDto> = emptyList(),
    val deletions: List<AgendaDeletionDto> = emptyList()
)

@Serializable
private data class TimersSnapshotDto(
    val timers: List<AgendaTimerDto> = emptyList(),
    val deletions: List<AgendaTimerDeletionDto> = emptyList()
)

/** Outcome of one universal-stream round, folded into [SyncUiState]. */
data class StreamRoundResult(
    val active: Boolean = false,
    val published: Int = 0,
    val pulled: Int = 0,
    val changes: Int = 0,
    val error: String? = null,
    /** Lane chosen by the SDK selector for the last peer it evaluated. */
    val transport: String? = null,
    /** Why no lane won, when that is the case. */
    val transportReason: String? = null
)

/**
 * The three Atena Protocol v1 methods for the desktop app.
 *
 * The SQLite database stays the source of truth; the SDK keeps a file replica
 * with one snapshot of `events` and one of `timers` and carries them over
 * Embedded, Service and Hub. Only [AtenaSyncEngine.publish] creates a clock,
 * and it runs only when the database has a local edit or the replica is
 * missing. A pull copies the winner's clock and is applied with the same LWW
 * rules the legacy adapter uses.
 */
class AgendaStreams(
    private val repository: EventRepository,
    private val timerRepository: QuickTimerRepository,
    private val scope: CoroutineScope
) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val root = Xdg.dataDir.resolve("atena")
    private val store = FileStreamStore(root, deviceId = { deviceId })
    private val blobs = FileBlobStore(root)

    @Volatile
    private var deviceId: String = "local"

    private val mutex = Mutex()
    private var engine: AtenaSyncEngine? = null
    private var engineSignature: String = ""
    private var embeddedServer: PeerServer? = null
    private var embeddedDiscovery: JmDnsPeerDiscovery? = null

    suspend fun sync(config: SyncConfig): StreamRoundResult {
        if (!config.hasStreams) return StreamRoundResult(active = false)
        deviceId = config.deviceId
        val active = engineFor(config)
            ?: return StreamRoundResult(active = true, error = "no sync method has all the required fields")

        val pendingEvents = repository.pendingEvents()
        val pendingDeletions = repository.pendingDeletions()
        val pendingTimers = timerRepository.pendingTimers()
        val pendingTimerDeletions = timerRepository.pendingDeletions()

        // Converge first, then apply, and only then publish. Publishing before
        // the pull sends this device's snapshot as the new winner and drops
        // every event that only the other side had — the cause of "created on
        // the phone, never showed up on the PC".
        var changes = active.syncNow()
        var engineError = streamError(active)
        var pulled = 0
        active.snapshot(APP_ID, EVENTS_ID)?.let { winner ->
            pulled += applyEvents(winner, pendingEvents, pendingDeletions)
        }
        active.snapshot(APP_ID, TIMERS_ID)?.let { winner ->
            pulled += applyTimers(winner, pendingTimers, pendingTimerDeletions)
        }

        // The local rows now carry both sides, so a publish cannot lose data.
        val published = publishIfNeeded(
            active,
            pendingEvents,
            pendingDeletions,
            pendingTimers,
            pendingTimerDeletions
        )
        if (published > 0) {
            changes += active.syncNow()
            engineError = streamError(active)
        }

        val plan = active.lastTransportPlan
        val lane = plan?.selected
        val laneReason = plan?.takeIf { it.selected == null }?.let { choice ->
            choice.candidates.firstOrNull()?.blockers?.firstOrNull() ?: "no_lane"
        }

        return StreamRoundResult(
            active = true,
            published = published,
            pulled = pulled,
            changes = changes,
            error = engineError,
            transport = lane,
            transportReason = laneReason
        )
    }

    /**
     * A failed method does not mean the replica is stale: another method may
     * have converged it, and the daemon replicates the stream on its own. The
     * round only counts as failed when no method got through.
     */
    private fun streamError(engine: AtenaSyncEngine): String? {
        val state = engine.state.value
        return if (state.methods.values.any { it.ok }) null else state.lastError
    }

    fun close() {
        engine?.close()
        engine = null
        engineSignature = ""
        embeddedDiscovery?.close()
        embeddedDiscovery = null
        embeddedServer?.close()
        embeddedServer = null
    }

    // --- Publishing ------------------------------------------------------

    private suspend fun publishIfNeeded(
        engine: AtenaSyncEngine,
        pendingEvents: List<Event>,
        pendingDeletions: List<Deletion>,
        pendingTimers: List<QuickTimer>,
        pendingTimerDeletions: List<Deletion>
    ): Int {
        var published = 0
        val eventsDirty = pendingEvents.isNotEmpty() || pendingDeletions.isNotEmpty()
        if (engine.snapshot(APP_ID, EVENTS_ID) == null || eventsDirty) {
            engine.publish(
                APP_ID,
                EVENTS_ID,
                EVENTS_CONTRACT,
                json.encodeToJsonElement(
                    EventsSnapshotDto.serializer(),
                    EventsSnapshotDto(
                        events = repository.all().map { it.toSyncDto() },
                        // Every tombstone, not only the pending ones: the
                        // snapshot is the only place a device that missed a
                        // deletion can still learn about it.
                        deletions = repository.deletions().map {
                            AgendaDeletionDto(uuid = it.uuid, deletedAt = it.deletedAt)
                        }
                    )
                ),
                syncNow = false
            )
            published += pendingEvents.size + pendingDeletions.size
        }

        val timersDirty = pendingTimers.isNotEmpty() || pendingTimerDeletions.isNotEmpty()
        if (engine.snapshot(APP_ID, TIMERS_ID) == null || timersDirty) {
            engine.publish(
                APP_ID,
                TIMERS_ID,
                TIMERS_CONTRACT,
                json.encodeToJsonElement(
                    TimersSnapshotDto.serializer(),
                    TimersSnapshotDto(
                        timers = timerRepository.all().map { it.toSyncDto() },
                        deletions = timerRepository.deletions().map {
                            AgendaTimerDeletionDto(uuid = it.uuid, deletedAt = it.deletedAt)
                        }
                    )
                ),
                syncNow = false
            )
            published += pendingTimers.size + pendingTimerDeletions.size
        }
        return published
    }

    // --- Applying the winner --------------------------------------------

    private fun applyEvents(
        stream: AppStreamDto,
        pendingEvents: List<Event>,
        pendingDeletions: List<Deletion>
    ): Int {
        val snapshot = decodeEvents(stream) ?: return 0
        repository.applyPulled(snapshot.events, snapshot.deletions)

        // Only what the winning snapshot actually carries is acknowledged;
        // anything else stays dirty and goes out on the next round.
        val remote = snapshot.events.associateBy { it.uuid }
        val confirmed = pendingEvents
            .filter { event -> remote[event.uuid]?.updatedTime == event.updatedTime }
            .map { it.uuid }
        repository.markSynced(confirmed)

        val remoteDeletions = snapshot.deletions.associateBy { it.uuid }
        val carried = pendingDeletions
            .filter { deletion -> (remoteDeletions[deletion.uuid]?.deletedAt ?: -1L) >= deletion.deletedAt }
            .map { it.uuid }
        repository.markDeletionsPublished(carried)

        // Rows newer than the winner were not acknowledged above; mark them so
        // the merged local state is published again (bookkeeping only).
        val dirty = repository.all().mapNotNull { event ->
            val winner = remote[event.uuid]
            if (event.uuid.isNotBlank() && (winner == null || event.updatedTime > winner.updatedTime)) {
                event.uuid
            } else {
                null
            }
        }
        repository.markDirty(dirty)
        return snapshot.events.size + snapshot.deletions.size
    }

    private fun applyTimers(
        stream: AppStreamDto,
        pendingTimers: List<QuickTimer>,
        pendingDeletions: List<Deletion>
    ): Int {
        val snapshot = decodeTimers(stream) ?: return 0
        timerRepository.applyPulled(snapshot.timers, snapshot.deletions)

        val remote = snapshot.timers.associateBy { it.uuid }
        val confirmed = pendingTimers
            .filter { timer -> remote[timer.uuid]?.updatedTime == timer.updatedTime }
            .map { it.uuid }
        timerRepository.markSynced(confirmed)

        val remoteDeletions = snapshot.deletions.associateBy { it.uuid }
        val carried = pendingDeletions
            .filter { deletion -> (remoteDeletions[deletion.uuid]?.deletedAt ?: -1L) >= deletion.deletedAt }
            .map { it.uuid }
        timerRepository.markDeletionsPublished(carried)

        val dirty = timerRepository.all().mapNotNull { timer ->
            val winner = remote[timer.uuid]
            if (timer.uuid.isNotBlank() && (winner == null || timer.updatedTime > winner.updatedTime)) {
                timer.uuid
            } else {
                null
            }
        }
        timerRepository.markDirty(dirty)
        return snapshot.timers.size + snapshot.deletions.size
    }

    private fun decodeEvents(stream: AppStreamDto): EventsSnapshotDto? {
        val data = stream.data ?: return null
        return runCatching {
            json.decodeFromJsonElement(EventsSnapshotDto.serializer(), data)
        }.onFailure {
            System.err.println("agenda: unreadable events snapshot: ${it.message}")
        }.getOrNull()
    }

    private fun decodeTimers(stream: AppStreamDto): TimersSnapshotDto? {
        val data = stream.data ?: return null
        return runCatching {
            json.decodeFromJsonElement(TimersSnapshotDto.serializer(), data)
        }.onFailure {
            System.err.println("agenda: unreadable timers snapshot: ${it.message}")
        }.getOrNull()
    }

    // --- Method construction and lifecycle ------------------------------

    private suspend fun engineFor(config: SyncConfig): AtenaSyncEngine? = mutex.withLock {
        val modes = config.streamModes
            .mapNotNull { runCatching { SyncMode.valueOf(it.trim().uppercase()) }.getOrNull() }
            .toSet()
        if (modes.isEmpty()) return@withLock null

        val signature = signature(config, modes)
        engine?.let { if (signature == engineSignature) return@withLock it }
        closeLocked()

        val methods = buildMap {
            if (SyncMode.EMBEDDED in modes) {
                val token = config.embeddedToken
                if (token.isNotBlank()) {
                    val name = config.deviceName.ifBlank { "Agenda" }
                    val server = PeerServer(
                        port = EMBEDDED_PORT,
                        store = store,
                        blobs = blobs,
                        tokenValidator = { it == token },
                        deviceId = config.deviceId,
                        deviceName = name
                    )
                    server.start()
                    embeddedServer = server
                    val registry = PeerRegistry()
                    val discovery = JmDnsPeerDiscovery(
                        deviceId = config.deviceId,
                        deviceName = name,
                        port = server.actualPort,
                        registry = registry
                    )
                    discovery.start()
                    embeddedDiscovery = discovery
                    val transport = RemoteAppTransport(
                        id = "lan",
                        client = AppStreamClient(),
                        token = { token }
                    )
                    put(
                        SyncMode.EMBEDDED,
                        SyncMethods.embedded(registry, store, listOf(transport))
                    )
                }
            }
            if (SyncMode.SERVICE in modes && config.serverUrl.isNotBlank() && config.token.isNotBlank()) {
                put(
                    SyncMode.SERVICE,
                    SyncMethods.service(
                        baseUrl = { config.serverUrl },
                        token = { config.token },
                        store = store
                    )
                )
            }
            if (SyncMode.HUB in modes && config.hubStreamUrl.isNotBlank()) {
                put(
                    SyncMode.HUB,
                    SyncMethods.hub(
                        baseUrl = { config.hubStreamUrl },
                        token = { config.hubStreamToken },
                        store = store
                    )
                )
            }
        }
        if (methods.isEmpty()) return@withLock null

        val created = AtenaSyncEngine(
            local = store,
            methods = methods,
            deviceId = config.deviceId,
            scope = scope
        )
        engine = created
        engineSignature = signature
        created
    }

    private fun closeLocked() {
        engine?.close()
        engine = null
        engineSignature = ""
        embeddedDiscovery?.close()
        embeddedDiscovery = null
        embeddedServer?.close()
        embeddedServer = null
    }

    private fun signature(config: SyncConfig, modes: Set<SyncMode>): String = buildString {
        append(modes.sortedBy { it.name }.joinToString(",") { it.name })
        append('|').append(config.deviceId)
        append('|').append(config.deviceName)
        append('|').append(config.serverUrl)
        append('|').append(config.token)
        append('|').append(config.embeddedToken)
        append('|').append(config.hubStreamUrl)
        append('|').append(config.hubStreamToken)
    }

    private companion object {
        /** Agenda owns this port; Jotter uses 18767. */
        const val EMBEDDED_PORT = 18768

        const val APP_ID = "com.openappslabs.agenda"
        const val EVENTS_ID = "events"
        const val EVENTS_CONTRACT = "com.openappslabs.agenda/events@1"
        const val TIMERS_ID = "timers"
        const val TIMERS_CONTRACT = "com.openappslabs.agenda/timers@1"
    }
}
