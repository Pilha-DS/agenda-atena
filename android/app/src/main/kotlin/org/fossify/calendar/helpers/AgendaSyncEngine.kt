package org.fossify.calendar.helpers

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.room.withTransaction
import com.openappslabs.atena.sdk.android.AtenaSyncWaker
import com.openappslabs.atena.sdk.android.NsdPeerDiscovery
import com.openappslabs.atena.sdk.client.AppStreamClient
import com.openappslabs.atena.sdk.discovery.PeerRegistry
import com.openappslabs.atena.sdk.AtenaSync
import com.openappslabs.atena.sdk.AtenaSyncConfig
import com.openappslabs.atena.sdk.SyncOutcome
import com.openappslabs.atena.sdk.android.AndroidNetworkFacts
import com.openappslabs.atena.sdk.engine.EmbeddedBinding
import com.openappslabs.atena.sdk.network.NetworkPolicy
import com.openappslabs.atena.sdk.store.StreamKey
import com.openappslabs.atena.sdk.engine.SyncMode
import com.openappslabs.atena.sdk.peer.PeerServer
import com.openappslabs.atena.sdk.store.FileBlobStore
import com.openappslabs.atena.sdk.store.FileStreamStore
import com.openappslabs.atena.sdk.transport.RemoteAppTransport
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.json.JSONArray
import org.json.JSONObject
import org.fossify.calendar.databases.EventsDatabase
import org.fossify.calendar.extensions.cancelNotification
import org.fossify.calendar.extensions.cancelPendingIntent
import org.fossify.calendar.extensions.config
import org.fossify.calendar.extensions.scheduleNextEventReminder
import org.fossify.calendar.extensions.updateWidgets
import org.fossify.calendar.interfaces.AgendaSyncDao
import org.fossify.calendar.interfaces.EventsDao
import org.fossify.calendar.interfaces.QuickTimersDao
import org.fossify.calendar.models.AgendaSyncEvent
import org.fossify.calendar.models.AgendaSyncTombstone
import org.fossify.calendar.models.Event
import org.fossify.calendar.models.QuickTimer
import org.fossify.calendar.models.QuickTimerTombstone
import java.io.File
import java.util.UUID

data class AgendaSyncResult(
    val configured: Boolean = false,
    val ok: Boolean = false,
    val pushed: Int = 0,
    val pulled: Int = 0,
    val cursor: Long = 0L,
    val error: AgendaSyncErrorKind? = null,
    val errorDetail: String? = null,
    /** Lane chosen by the SDK selector in the last stream round. */
    val streamTransport: String? = null,
    /** Why no lane won (`not_eligible`, `backoff`, `no_lane`). */
    val streamTransportReason: String? = null
)

/**
 * Runs one round of the Atena Hub sync.
 *
 * The app's Room database is the source of truth. A side table
 * ([AgendaSyncEvent]) gives every local event the uuid the hub knows it by and
 * remembers the version the server already has; tombstones carry deletions
 * after the row is gone. Conflicts are last-write-wins on `Event.lastUpdated`,
 * the same rule the Linux app and the hub use.
 *
 * Only local, single, non-repeating events take part. Events from a CalDAV
 * account or an imported file have their own sync, and repeating events have
 * no representation on the hub (the recurrence would be silently lost).
 */
@Suppress("TooManyFunctions")
object AgendaSyncEngine {
    private const val TAG = "AgendaSync"

    /** Atena Protocol v1: identity and contract of the app's two streams. */
    private const val APP_ID = "com.openappslabs.agenda"
    private const val EVENTS_ID = "events"
    private const val EVENTS_CONTRACT = "com.openappslabs.agenda/events@1"
    private const val TIMERS_ID = "timers"
    private const val TIMERS_CONTRACT = "com.openappslabs.agenda/timers@1"

    /** Agenda owns this port; Jotter uses 18767. */
    private const val EMBEDDED_PORT = 18768

    /** The timers stream may not exist on an older server; that is not a failure. */
    private const val HTTP_NOT_FOUND = 404

    /** How often a sync round re-checks the loopback daemon (token self-heal). */
    private const val DAEMON_ADOPT_INTERVAL_MS = 60_000L

    /** One round at a time, so a periodic tick and a manual tap never overlap. */
    private val mutex = Mutex()

    // --- Atena Protocol v1 (embedded / service / hub) ---------------------
    //
    // The three methods share one replica under the app's private directory.
    // `publish` (inside the SDK) is the only place that creates a clock; the
    // pull copies the winner's clock and is applied with the same LWW rule
    // used by the legacy endpoints.
    private var streamEngine: AtenaSync? = null
    private var streamSignature: String = ""
    private var streamStore: FileStreamStore? = null
    private var streamBlobs: FileBlobStore? = null
    private var streamNetworkFacts: AndroidNetworkFacts? = null
    private var streamDeviceId: String = "local"

    /**
     * Last time the loopback daemon was adopted. A daemon that is not installed
     * must not cost a connection attempt on every tick, and a running one only
     * needs the token checked now and then.
     */
    @Volatile
    private var lastDaemonAdoptAt = 0L

    private fun adoptLocalDaemonIfDue(config: Config) {
        val now = System.currentTimeMillis()
        if (now - lastDaemonAdoptAt < DAEMON_ADOPT_INTERVAL_MS) return
        lastDaemonAdoptAt = now
        runCatching { AtenaSyncLocal.adoptLocalDaemon(config) }
            .onFailure { Log.d(TAG, "no local Atena Sync daemon: ${it.message}") }
    }

    @Suppress("TooGenericExceptionCaught")
    suspend fun sync(context: Context, client: AgendaSyncClient = AgendaSyncClient()): AgendaSyncResult {
        val appContext = context.applicationContext
        val config = appContext.config

        // The daemon on this device is a foreground service that ColorOS
        // freezes now and then; when it is down every round fails until the
        // user opens the Atena Sync app. Ask it to start first: one cheap
        // loopback probe when it is already up, the invisible wake Activity
        // when it is not.
        AtenaSyncWaker.ensureRunning(appContext, config.agendaSyncUrl.ifBlank { ATENA_SYNC_LOOPBACK })

        // Automatic configuration: the app only talks to the daemon on this
        // device, and adopting it here (throttled) also heals a token the daemon
        // minted again — no user action, no manual URL.
        adoptLocalDaemonIfDue(config)

        if (!config.agendaSyncConfigured && !config.agendaStreamsActive) {
            return AgendaSyncResult(configured = false)
        }

        return mutex.withLock {
            if (config.agendaStreamsActive) {
                return@withLock runStreamRound(appContext, config)
            }
            val database = EventsDatabase.getInstance(appContext)
            try {
                val outgoing = database.withTransaction { collectOutgoing(database) }
                val busOk = if (
                    AtenaSyncLocal.busMessagingActive(config) &&
                    AtenaSyncLocal.isLocalDaemon(config.agendaSyncUrl)
                ) {
                    runCatching {
                        runBusRound(appContext, database, config, outgoing)
                    }.getOrDefault(false)
                } else {
                    false
                }
                if (busOk) {
                    config.agendaSyncLastAt = System.currentTimeMillis()
                    return@withLock AgendaSyncResult(
                        configured = true,
                        ok = true,
                        pushed = outgoing.events.size + outgoing.deletions.size,
                        pulled = 0,
                        cursor = config.agendaSyncCursor
                    )
                }

                val request = AgendaSyncRequest(
                    cursor = config.agendaSyncCursor,
                    deviceId = config.agendaSyncDeviceId,
                    deviceName = config.agendaSyncDeviceName,
                    events = outgoing.events,
                    deletions = outgoing.deletions
                )

                val response = client.sync(
                    url = config.agendaSyncUrl,
                    token = config.agendaSyncToken,
                    request = request
                )

                val applied = database.withTransaction {
                    applyResponse(appContext, database, response, outgoing)
                }

                // Alarms and widgets are outside the transaction: a read there
                // could race with the still-open write.
                applied.updatedEvents.forEach { appContext.scheduleNextEventReminder(it, false) }
                if (applied.touched) {
                    appContext.updateWidgets()
                }

                config.agendaSyncCursor = response.cursor
                config.agendaSyncLastAt = System.currentTimeMillis()

                // Quick timers are a stream of their own, with their own cursor.
                // An older server (a hub that has not been updated yet) may not
                // expose the timers route at all: a 404 there means "not
                // supported", not a broken sync, so the events above still count
                // and the timers are retried once the server learns the route.
                val timerOutgoing = database.withTransaction { collectTimerOutgoing(database) }
                val timerResponse = try {
                    client.syncTimers(
                        url = config.agendaSyncUrl,
                        token = config.agendaSyncToken,
                        request = AgendaTimerSyncRequest(
                            cursor = config.agendaTimerCursor,
                            deviceId = config.agendaSyncDeviceId,
                            deviceName = config.agendaSyncDeviceName,
                            timers = timerOutgoing.timers,
                            deletions = timerOutgoing.deletions
                        )
                    )
                } catch (error: AgendaSyncException) {
                    if (error.statusCode == HTTP_NOT_FOUND) {
                        Log.i(TAG, "timers not supported by this server; events synced")
                        null
                    } else {
                        throw error
                    }
                }
                var pulledTimers = 0
                if (timerResponse != null) {
                    val timerApplied = database.withTransaction {
                        applyTimerResponse(database, timerResponse, timerOutgoing)
                    }
                    timerApplied.ringable.forEach { QuickTimerAlarms.schedule(appContext, it) }
                    timerApplied.deleted.forEach { QuickTimerAlarms.cancel(appContext, it) }
                    config.agendaTimerCursor = timerResponse.cursor
                    pulledTimers = timerResponse.timers.size + timerResponse.deletions.size
                }

                Log.i(
                    TAG,
                    "sync ok: pushed ${outgoing.events.size}/${outgoing.deletions.size} " +
                        "pulled ${response.events.size}/${response.deletions.size} " +
                        "timers ${timerOutgoing.timers.size}/${timerOutgoing.deletions.size} " +
                        "-> ${timerResponse?.timers?.size ?: 0}/${timerResponse?.deletions?.size ?: 0} " +
                        "cursor=${response.cursor} timerCursor=${timerResponse?.cursor ?: config.agendaTimerCursor}"
                )
                AgendaSyncResult(
                    configured = true,
                    ok = true,
                    pushed = outgoing.events.size + outgoing.deletions.size +
                        timerOutgoing.timers.size + timerOutgoing.deletions.size,
                    pulled = response.events.size + response.deletions.size + pulledTimers,
                    cursor = response.cursor
                )
            } catch (error: AgendaSyncException) {
                Log.w(TAG, "sync failed (${error.kind}): ${error.message}")
                AgendaSyncResult(
                    configured = true,
                    error = error.kind,
                    errorDetail = error.message
                )
            } catch (error: Exception) {
                // Anything unexpected (a database error, a broken cursor) is
                // reported instead of crashing the worker or the settings screen.
                Log.w(TAG, "sync failed: ${error.message}", error)
                AgendaSyncResult(
                    configured = true,
                    error = AgendaSyncErrorKind.NETWORK,
                    errorDetail = error.message
                )
            }
        }
    }

    /**
     * Registers a uuid for every local event that does not have one yet, then
     * picks what has to go up: new/edited events and everything deleted since
     * the last round.
     */
    private fun collectOutgoing(database: EventsDatabase): Outgoing {
        val eventsDao = database.EventsDao()
        val syncDao = database.AgendaSyncDao()

        val syncable = eventsDao.getAllEvents().filter { it.id != null && it.isSyncable() }
        val syncableIds = syncable.mapTo(HashSet()) { it.id!! }
        val links = syncDao.getAll().associateBy { it.eventId }

        val events = ArrayList<AgendaSyncEventDto>(syncable.size)
        val pushedVersions = ArrayList<Pair<String, Long>>(syncable.size)

        for (event in syncable) {
            val id = event.id!!
            if (event.lastUpdated <= 0L) {
                // Very old rows may predate the timestamp; give them one now,
                // otherwise they would look older than every server version.
                event.lastUpdated = System.currentTimeMillis()
                eventsDao.update(event)
            }

            val link = links[id]
            if (link == null) {
                // Never synced: mint its identity now, so the push and any future
                // edit talk about the same event.
                val uuid = UUID.randomUUID().toString()
                syncDao.insertLink(AgendaSyncEvent(eventId = id, uuid = uuid, syncedTime = 0L))
                events.add(AgendaEventMapper.toDto(event, uuid))
                pushedVersions.add(uuid to event.lastUpdated)
            } else if (event.lastUpdated > link.syncedTime) {
                events.add(AgendaEventMapper.toDto(event, link.uuid))
                pushedVersions.add(link.uuid to event.lastUpdated)
            }
        }

        // A link without a matching row means the event was deleted (or stopped
        // being syncable). The tombstone outlives the row.
        val pending = syncDao.getTombstones().associateBy { it.uuid }.toMutableMap()
        for ((eventId, link) in links) {
            if (eventId in syncableIds) {
                continue
            }

            syncDao.deleteLinkByEventId(eventId)
            val previous = pending[link.uuid]?.deletedAt ?: 0L
            val tombstone = AgendaSyncTombstone(
                uuid = link.uuid,
                deletedAt = maxOf(System.currentTimeMillis(), previous + 1),
                published = false
            )
            pending[link.uuid] = tombstone
            syncDao.insertTombstone(tombstone)
        }

        // Every tombstone travels, not only the new ones: that is what stops a
        // device that missed the deletion from resurrecting the event.
        val deletions = pending.values.map { AgendaSyncDeletionDto(it.uuid, it.deletedAt) }
        val unpublished = pending.values.count { !it.published }
        return Outgoing(events, deletions, pushedVersions, unpublished)
    }

    /**
     * Applies the pull and then acknowledges the push, in a single transaction:
     * either the whole step lands or the cursor is not advanced, so a crash in
     * the middle cannot lose a change.
     */
    private fun applyResponse(
        context: Context,
        database: EventsDatabase,
        response: AgendaSyncResponse,
        outgoing: Outgoing,
        carriedDeletions: Set<String>? = null,
        confirmMissing: Boolean = true
    ): Applied {
        val syncDao = database.AgendaSyncDao()
        val eventsDao = database.EventsDao()

        val pulled = applyPulledEvents(context, eventsDao, syncDao, response.events)
        var deleted = false
        for (deletion in response.deletions) {
            if (deletion.uuid.isNotEmpty() &&
                applyPulledDeletion(context, eventsDao, syncDao, deletion)
            ) {
                deleted = true
            }
        }
        acknowledgePushed(syncDao, outgoing, pulled.serverVersions, carriedDeletions, confirmMissing)

        return Applied(
            touched = pulled.updatedEvents.isNotEmpty() || deleted,
            updatedEvents = pulled.updatedEvents
        )
    }

    private fun applyPulledEvents(
        context: Context,
        eventsDao: EventsDao,
        syncDao: AgendaSyncDao,
        events: List<AgendaSyncEventDto>
    ): Pulled {
        val serverVersions = HashMap<String, Long>()
        val updatedEvents = ArrayList<Event>()

        for (dto in events) {
            if (!dto.isUsable()) {
                continue
            }
            serverVersions[dto.uuid] = dto.updatedTime
            val changes = applyPulledEvent(context, eventsDao, syncDao, dto)
            if (changes != null) {
                updatedEvents.add(changes)
            }
        }

        return Pulled(updatedEvents = updatedEvents, serverVersions = serverVersions)
    }

    /** Returns the event when its row changed, so its alarm can be rescheduled. */
    private fun applyPulledEvent(
        context: Context,
        eventsDao: EventsDao,
        syncDao: AgendaSyncDao,
        dto: AgendaSyncEventDto
    ): Event? {
        val link = syncDao.getByUuid(dto.uuid)
        val local = link?.let { eventsDao.getEventOrTaskWithId(it.eventId) }

        if (local == null) {
            // A deletion still waiting to go out is newer than the snapshot we
            // just pulled: the event stays deleted instead of coming back on
            // every round (the snapshot we publish keeps the tombstone).
            val tombstone = syncDao.getTombstones().firstOrNull { it.uuid == dto.uuid }
            if (tombstone != null) {
                if (tombstone.deletedAt >= dto.updatedTime) return null
                syncDao.deleteTombstone(dto.uuid)
            }

            if (link == null) {
                return insertPulledEvent(context, eventsDao, syncDao, dto)
            }

            // The row existed when the push was prepared and is gone now: the
            // user deleted it during the round trip. The deletion is the newer
            // intent, so it becomes a tombstone instead of being resurrected.
            syncDao.deleteLinkByUuid(dto.uuid)
            syncDao.insertTombstone(AgendaSyncTombstone(dto.uuid, System.currentTimeMillis()))
            return null
        }

        // Local is the same version or newer: it stays dirty and wins the next
        // push (LWW by lastUpdated), but the server version is known.
        if (dto.updatedTime <= local.lastUpdated) {
            if (link.syncedTime != dto.updatedTime) {
                syncDao.insertLink(link.copy(syncedTime = dto.updatedTime))
            }
            return null
        }

        val updated = AgendaEventMapper.applyDto(local, dto)
        eventsDao.update(updated)
        syncDao.insertLink(
            AgendaSyncEvent(eventId = updated.id!!, uuid = dto.uuid, syncedTime = dto.updatedTime)
        )
        return updated
    }

    private fun insertPulledEvent(
        context: Context,
        eventsDao: EventsDao,
        syncDao: AgendaSyncDao,
        dto: AgendaSyncEventDto
    ): Event {
        val fresh = AgendaEventMapper.toNewEvent(dto)
        val id = eventsDao.insertOrUpdate(fresh)
        fresh.id = id
        syncDao.insertLink(
            AgendaSyncEvent(eventId = id, uuid = dto.uuid, syncedTime = dto.updatedTime)
        )

        // Show the calendar, otherwise the pull looks like it did nothing.
        val config = context.config
        val calendar = fresh.calendarId.toString()
        if (!config.displayCalendars.contains(calendar)) {
            config.displayCalendars = config.displayCalendars.plus(calendar)
        }
        return fresh
    }

    private fun applyPulledDeletion(
        context: Context,
        eventsDao: EventsDao,
        syncDao: AgendaSyncDao,
        deletion: AgendaSyncDeletionDto
    ): Boolean {
        // The tombstone is recorded even when this device never had the event:
        // it is what keeps the deletion travelling in the snapshots this device
        // publishes later.
        syncDao.insertTombstone(
            AgendaSyncTombstone(deletion.uuid, deletion.deletedAt, published = true)
        )

        val link = syncDao.getByUuid(deletion.uuid)
        if (link == null) {
            return false
        }

        val local = eventsDao.getEventOrTaskWithId(link.eventId)
        if (local == null) {
            syncDao.deleteLinkByUuid(deletion.uuid)
            return false
        }

        // An edit made after the deletion is newer than it: the edit wins and the
        // event comes back on the next push.
        if (deletion.deletedAt < local.lastUpdated) {
            return false
        }

        eventsDao.deleteEvents(listOf(local.id!!))
        syncDao.deleteLinkByUuid(deletion.uuid)
        context.cancelNotification(local.id!!)
        context.cancelPendingIntent(local.id!!)
        return true
    }

    /**
     * Only acknowledges what the server actually kept. When the server holds a
     * newer version of a pushed event, the pull already overwrote the local copy
     * and its version is the one to remember.
     */
    private fun acknowledgePushed(
        syncDao: AgendaSyncDao,
        outgoing: Outgoing,
        serverVersions: Map<String, Long>,
        carriedDeletions: Set<String>? = null,
        confirmMissing: Boolean = true
    ) {
        for ((uuid, localVersion) in outgoing.pushed) {
            val serverVersion = serverVersions[uuid]
            if (serverVersion == null && !confirmMissing) {
                continue
            }
            if ((serverVersion ?: -1L) <= localVersion) {
                val link = syncDao.getByUuid(uuid)
                if (link != null && link.syncedTime < localVersion) {
                    syncDao.insertLink(link.copy(syncedTime = localVersion))
                }
            }
        }

        val cleared = if (carriedDeletions == null) {
            outgoing.deletions.map { it.uuid }
        } else {
            outgoing.deletions.map { it.uuid }.filter { it in carriedDeletions }
        }
        if (cleared.isNotEmpty()) {
            // Marked, never dropped: the deletion has to keep travelling in the
            // published snapshots so a device that missed it cannot bring the
            // event back.
            syncDao.markTombstonesPublished(cleared)
        }
    }

    // ---------------------------------------------------------------------
    // Quick timers ("assuntos rápidos")
    // ---------------------------------------------------------------------

    private fun collectTimerOutgoing(database: EventsDatabase): TimerOutgoing {
        val dao = database.QuickTimersDao()
        val pending = dao.getPending()
        val tombstones = dao.getTombstones()
        return TimerOutgoing(
            timers = pending.map {
                AgendaTimerDto(
                    uuid = it.uuid,
                    title = it.title,
                    endTime = it.endTime,
                    createdTime = it.createdTime,
                    updatedTime = it.updatedTime
                )
            },
            deletions = tombstones.map { AgendaTimerDeletionDto(it.uuid, it.deletedAt) },
            pushed = pending.map { it.uuid to it.updatedTime },
            unpublishedDeletions = tombstones.count { !it.published }
        )
    }

    /**
     * Applies the timer pull and acknowledges the push. Same last-write-wins
     * rule as the events: the newer `updatedTime` wins, and a deletion only
     * removes a timer that was not edited after it.
     *
     * The deadlines that have to ring are returned, so the caller re-arms the
     * alarms outside the transaction.
     */
    private fun applyTimerResponse(
        database: EventsDatabase,
        response: AgendaTimerSyncResponse,
        outgoing: TimerOutgoing,
        carriedDeletions: Set<String>? = null,
        confirmMissing: Boolean = true
    ): TimerApplied {
        val dao = database.QuickTimersDao()
        val serverVersions = HashMap<String, Long>()
        val ringable = ArrayList<QuickTimer>()
        val deleted = ArrayList<String>()

        for (dto in response.timers) {
            if (dto.uuid.isEmpty() || dto.endTime <= 0L) {
                continue
            }
            serverVersions[dto.uuid] = dto.updatedTime
            applyPulledTimer(dao, dto)?.let { ringable.add(it) }
        }

        for (deletion in response.deletions) {
            if (deletion.uuid.isNotEmpty() && applyPulledTimerDeletion(dao, deletion)) {
                deleted.add(deletion.uuid)
            }
        }

        acknowledgeTimerPushes(outgoing, serverVersions, dao, carriedDeletions, confirmMissing)
        return TimerApplied(ringable = ringable, deleted = deleted)
    }

    /** Returns the timer when its alarm has to be re-armed. */
    private fun applyPulledTimer(dao: QuickTimersDao, dto: AgendaTimerDto): QuickTimer? {
        val local = dao.getByUuid(dto.uuid)
        if (local == null) {
            return insertPulledTimer(dao, dto)
        }

        // Local is the same version or newer: it stays dirty and wins the next
        // push, but the server version is known now.
        if (dto.updatedTime <= local.updatedTime) {
            return null
        }

        val createdTime = minOf(dto.createdTime, local.createdTime)
        if (dto.endTime == local.endTime) {
            dao.applyPulledRename(
                uuid = dto.uuid,
                title = dto.title,
                createdTime = createdTime,
                updatedTime = dto.updatedTime
            )
            return null
        }

        // A new deadline is a new countdown: it has to ring again.
        dao.applyPulledEdit(
            uuid = dto.uuid,
            title = dto.title,
            endTime = dto.endTime,
            createdTime = createdTime,
            updatedTime = dto.updatedTime
        )
        return local.copy(
            title = dto.title,
            endTime = dto.endTime,
            createdTime = createdTime,
            updatedTime = dto.updatedTime,
            needsSync = false,
            notified = false
        )
    }

    private fun insertPulledTimer(dao: QuickTimersDao, dto: AgendaTimerDto): QuickTimer? {
        val tombstone = dao.getTombstone(dto.uuid)
        // Deleted here after this version was written: the deletion wins.
        if (tombstone != null && tombstone.deletedAt >= dto.updatedTime) {
            return null
        }
        if (tombstone != null) {
            dao.deleteTombstone(dto.uuid)
        }

        val fresh = QuickTimer(
            uuid = dto.uuid,
            title = dto.title,
            endTime = dto.endTime,
            createdTime = dto.createdTime,
            updatedTime = dto.updatedTime,
            needsSync = false,
            notified = false
        )
        dao.insert(fresh)
        return fresh
    }

    private fun applyPulledTimerDeletion(
        dao: QuickTimersDao,
        deletion: AgendaTimerDeletionDto
    ): Boolean {
        // Recorded even without a local row, so the deletion keeps travelling.
        dao.insertTombstone(
            QuickTimerTombstone(deletion.uuid, deletion.deletedAt, published = true)
        )

        val local = dao.getByUuid(deletion.uuid) ?: return false
        // An edit made after the deletion is newer, so it comes back on the
        // next push.
        if (deletion.deletedAt < local.updatedTime) {
            return false
        }
        dao.deleteByUuid(deletion.uuid)
        return true
    }

    private fun acknowledgeTimerPushes(
        outgoing: TimerOutgoing,
        serverVersions: Map<String, Long>,
        dao: QuickTimersDao,
        carriedDeletions: Set<String>? = null,
        confirmMissing: Boolean = true
    ) {
        val confirmed = outgoing.pushed.mapNotNull { (uuid, localVersion) ->
            val serverVersion = serverVersions[uuid]
            if (serverVersion == null && !confirmMissing) {
                null
            } else if ((serverVersion ?: -1L) <= localVersion) {
                uuid
            } else {
                null
            }
        }
        if (confirmed.isNotEmpty()) {
            dao.markSynced(confirmed)
        }
        val cleared = if (carriedDeletions == null) {
            outgoing.deletions.map { it.uuid }
        } else {
            outgoing.deletions.map { it.uuid }.filter { it in carriedDeletions }
        }
        if (cleared.isNotEmpty()) {
            // Marked, never dropped, for the same reason as the events.
            dao.markTombstonesPublished(cleared)
        }
    }

    /**
     * Opaque bus round compatible with the desktop Agenda envelope.
     * Returns true when remote agenda instances received the push (skip adapter).
     */
    private suspend fun runBusRound(
        context: Context,
        database: EventsDatabase,
        config: Config,
        outgoing: Outgoing
    ): Boolean {
        AtenaSyncLocal.registerAgendaInstance(config)
        AtenaSyncLocal.ensurePeerGrants(config)

        for (message in AtenaSyncLocal.pullInbox(config)) {
            val contentType = message.optString("contentType")
            val payload = message.optString("payloadBase64")
            val id = message.optString("id")
            if (contentType.contains("agenda.timers")) {
                // Timers stay on the Sync Adapter for Android for now.
                AtenaSyncLocal.ackMessage(config, id)
                continue
            }
            val decoded = runCatching {
                String(Base64.decode(payload, Base64.DEFAULT), Charsets.UTF_8)
            }.getOrNull()
            if (decoded != null) {
                val envelope = JSONObject(decoded)
                val eventsArr = envelope.optJSONArray("events") ?: JSONArray()
                val deletionsArr = envelope.optJSONArray("deletions") ?: JSONArray()
                val events = (0 until eventsArr.length()).map {
                    eventsArr.getJSONObject(it).toEventDto()
                }
                val deletions = (0 until deletionsArr.length()).map {
                    val o = deletionsArr.getJSONObject(it)
                    AgendaSyncDeletionDto(
                        uuid = o.optString("uuid"),
                        deletedAt = o.optLong("deletedAt")
                    )
                }
                database.withTransaction {
                    applyResponse(
                        context,
                        database,
                        AgendaSyncResponse(
                            cursor = config.agendaSyncCursor,
                            serverTime = envelope.optLong("sentAt"),
                            events = events,
                            deletions = deletions
                        ),
                        Outgoing(emptyList(), emptyList(), emptyList())
                    )
                }
            }
            AtenaSyncLocal.ackMessage(config, id)
        }

        val localId = AtenaSyncLocal.agendaInstanceId(config.agendaSyncDeviceId)
        val peers = AtenaSyncLocal.discoverAgenda(config).filter {
            it.instanceId != localId && it.deviceId.isNotBlank()
        }
        if (peers.isEmpty()) return false
        if (outgoing.events.isEmpty() && outgoing.deletions.isEmpty()) return true

        val envelope = JSONObject()
            .put("v", 1)
            .put("kind", "agenda.sync")
            .put("fromInstanceId", localId)
            .put("fromDeviceId", config.agendaSyncDeviceId)
            .put("fromDeviceName", config.agendaSyncDeviceName)
            .put("sentAt", System.currentTimeMillis())
            .put("events", JSONArray().apply { outgoing.events.forEach { put(it.toJson()) } })
            .put(
                "deletions",
                JSONArray().apply {
                    outgoing.deletions.forEach {
                        put(JSONObject().put("uuid", it.uuid).put("deletedAt", it.deletedAt))
                    }
                }
            )
        val payload = Base64.encodeToString(envelope.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        var delivered = 0
        for (peer in peers) {
            if (AtenaSyncLocal.sendOpaque(
                    config = config,
                    toInstanceId = peer.instanceId,
                    toDeviceId = peer.deviceId,
                    marker = ATENA_MARKER_AGENDA,
                    payloadBase64 = payload,
                    contentType = "application/vnd.atena.agenda.sync+json"
                )
            ) {
                delivered++
            }
        }
        if (delivered > 0) {
            database.withTransaction {
                acknowledgePushed(database.AgendaSyncDao(), outgoing, emptyMap())
            }
        }
        return delivered > 0
    }

    // ---------------------------------------------------------------------
    // Atena Protocol v1: one snapshot of events and one of timers
    // ---------------------------------------------------------------------

    /**
     * One round over the universal streams. Embedded, service and hub all read
     * and write the same local replica, so any combination converges to the
     * same winner without creating new clocks here.
     */
    private suspend fun runStreamRound(appContext: Context, config: Config): AgendaSyncResult {
        val database = EventsDatabase.getInstance(appContext)
        return try {
            val engine = obtainStreamEngine(appContext, config)
                ?: return AgendaSyncResult(
                    configured = true,
                    error = AgendaSyncErrorKind.NETWORK,
                    errorDetail = "no sync method has every required field"
                )

            val (eventsOutgoing, timersOutgoing) = database.withTransaction {
                collectOutgoing(database) to collectTimerOutgoing(database)
            }
            val eventsDirty = eventsOutgoing.events.isNotEmpty() || eventsOutgoing.unpublishedDeletions > 0
            val timersDirty = timersOutgoing.timers.isNotEmpty() || timersOutgoing.unpublishedDeletions > 0

            // Converge first, apply second, publish last. Publishing before the
            // pull sends this device's snapshot as the new winner and drops
            // every event that only the other side had.
            var outcome = engine.syncNow()
            // A failed method does not mean the replica is stale: another
            // method may have converged it, and the daemon replicates the
            // stream on its own. The round only failed when none got through.
            var streamError = streamError(outcome)

            val applied = database.withTransaction {
                val winnerEvents = engine.snapshot(APP_ID, EVENTS_ID)
                    ?.data?.let { parseEventsSnapshot(it.toString()) }
                    ?: AgendaSyncResponse(serverTime = System.currentTimeMillis())
                val winnerTimers = engine.snapshot(APP_ID, TIMERS_ID)
                    ?.data?.let { parseTimersSnapshot(it.toString()) }
                    ?: AgendaTimerSyncResponse(serverTime = System.currentTimeMillis())

                // Only what the winning snapshot actually carries is confirmed;
                // anything else stays dirty and goes out on the next round.
                val events = applyResponse(
                    appContext,
                    database,
                    winnerEvents,
                    eventsOutgoing,
                    winnerEvents.deletions.map { it.uuid }.toSet(),
                    confirmMissing = false
                )
                val timers = applyTimerResponse(
                    database,
                    winnerTimers,
                    timersOutgoing,
                    winnerTimers.deletions.map { it.uuid }.toSet(),
                    confirmMissing = false
                )

                // The pull only confirms what the winning snapshot carries. A
                // device that used the legacy channel before has its rows marked
                // as already synced, so nothing looks "pending" even though the
                // stream never received them. Flag them here so the snapshot
                // published below is the union instead of the winner alone.
                StreamApplied(
                    events = events,
                    timers = timers,
                    eventsDiverged = markEventsMissingFromWinner(database, winnerEvents),
                    timersDiverged = markTimersMissingFromWinner(database, winnerTimers)
                )
            }
            val eventResult = applied.events
            val timerResult = applied.timers

            eventResult.updatedEvents.forEach { appContext.scheduleNextEventReminder(it, false) }
            if (eventResult.touched) appContext.updateWidgets()
            timerResult.ringable.forEach { QuickTimerAlarms.schedule(appContext, it) }
            timerResult.deleted.forEach { QuickTimerAlarms.cancel(appContext, it) }

            // The rows now carry both sides, so the snapshot published here is
            // the union and cannot lose what the other device had.
            val eventsNeedPublish = eventsDirty || applied.eventsDiverged ||
                engine.snapshot(APP_ID, EVENTS_ID) == null
            val timersNeedPublish = timersDirty || applied.timersDiverged ||
                engine.snapshot(APP_ID, TIMERS_ID) == null
            if (eventsNeedPublish) {
                database.withTransaction {
                    engine.publish(
                        APP_ID,
                        EVENTS_ID,
                        EVENTS_CONTRACT,
                        eventsSnapshot(database),
                        syncNow = false,
                        scheduleSync = false
                    )
                }
            }
            if (timersNeedPublish) {
                database.withTransaction {
                    engine.publish(
                        APP_ID,
                        TIMERS_ID,
                        TIMERS_CONTRACT,
                        timersSnapshot(database),
                        syncNow = false,
                        scheduleSync = false
                    )
                }
            }
            if (eventsNeedPublish || timersNeedPublish) {
                outcome = engine.syncNow()
                streamError = streamError(outcome)
                Log.i(
                    TAG,
                    "published events=${eventsOutgoing.events.size} " +
                        "timers=${timersOutgoing.timers.size} pulled=${eventResult.updatedEvents.size}"
                )
            }

            val plan = engine.lastTransportPlan ?: outcome.transport
            val lane = plan?.selected
            val laneReason = if (lane == null) {
                plan?.takeIf { it.selected == null }?.let { choice ->
                    choice.candidates.firstOrNull()?.blockers?.firstOrNull() ?: "no_lane"
                } ?: outcome.waitingReason
            } else {
                null
            }

            AgendaSyncResult(
                configured = true,
                ok = streamError == null,
                pushed = eventsOutgoing.events.size + eventsOutgoing.deletions.size +
                    timersOutgoing.timers.size + timersOutgoing.deletions.size,
                pulled = eventResult.updatedEvents.size,
                cursor = engine.status.value.lastSyncAt,
                error = if (streamError != null) AgendaSyncErrorKind.NETWORK else null,
                errorDetail = streamError,
                streamTransport = lane,
                streamTransportReason = laneReason
            ).also { config.agendaSyncLastAt = System.currentTimeMillis() }
        } catch (error: Exception) {
            Log.w(TAG, "stream round failed", error)
            AgendaSyncResult(
                configured = true,
                error = AgendaSyncErrorKind.NETWORK,
                errorDetail = error.message
            )
        }
    }

    /**
     * Marks local events the winning snapshot does not carry (or carries an
     * older version of) as pending so they still go out. A device coming from
     * the legacy channel has every row acknowledged, so without this its own
     * events would never enter the stream after the switch — the snapshot
     * would keep the winner alone.
     */
    private fun markEventsMissingFromWinner(
        database: EventsDatabase,
        winner: AgendaSyncResponse
    ): Boolean {
        val syncDao = database.AgendaSyncDao()
        val eventsDao = database.EventsDao()
        val remote = winner.events.associateBy { it.uuid }
        var diverged = false

        for (link in syncDao.getAll()) {
            val local = eventsDao.getEventOrTaskWithId(link.eventId) ?: continue
            if (local.id == null || !local.isSyncable()) continue
            val remoteEvent = remote[link.uuid]
            if (remoteEvent == null || remoteEvent.updatedTime < local.lastUpdated) {
                if (link.syncedTime >= local.lastUpdated) {
                    syncDao.insertLink(link.copy(syncedTime = 0L))
                }
                diverged = true
            }
        }

        val remoteDeletions = winner.deletions.associateBy { it.uuid }
        val missing = syncDao.getTombstones().filter { tombstone ->
            val remoteDeletion = remoteDeletions[tombstone.uuid]
            remoteDeletion == null || remoteDeletion.deletedAt < tombstone.deletedAt
        }
        if (missing.isNotEmpty()) {
            syncDao.markTombstonesUnpublished(missing.map { it.uuid })
            diverged = true
        }
        return diverged
    }

    /** Same rule as [markEventsMissingFromWinner], for the quick timers. */
    private fun markTimersMissingFromWinner(
        database: EventsDatabase,
        winner: AgendaTimerSyncResponse
    ): Boolean {
        val dao = database.QuickTimersDao()
        val remote = winner.timers.associateBy { it.uuid }
        var diverged = false
        val pending = ArrayList<String>()

        for (local in dao.getAll()) {
            val remoteTimer = remote[local.uuid]
            if (remoteTimer == null || remoteTimer.updatedTime < local.updatedTime) {
                if (!local.needsSync) pending.add(local.uuid)
                diverged = true
            }
        }
        if (pending.isNotEmpty()) {
            dao.markTimersPending(pending)
        }

        val remoteDeletions = winner.deletions.associateBy { it.uuid }
        val missing = dao.getTombstones().filter { tombstone ->
            val remoteDeletion = remoteDeletions[tombstone.uuid]
            remoteDeletion == null || remoteDeletion.deletedAt < tombstone.deletedAt
        }
        if (missing.isNotEmpty()) {
            dao.markTombstonesUnpublished(missing.map { it.uuid })
            diverged = true
        }
        return diverged
    }

    private fun eventsSnapshot(database: EventsDatabase): JsonElement {
        val syncDao = database.AgendaSyncDao()
        val links = syncDao.getAll().associateBy { it.eventId }
        val events = database.EventsDao().getAllEvents()
            .filter { it.id != null && it.isSyncable() }
            .mapNotNull { event -> links[event.id]?.let { AgendaEventMapper.toDto(event, it.uuid) } }
        val deletions = syncDao.getTombstones()
        return Json.parseToJsonElement(
            JSONObject()
                .put("events", JSONArray().apply { events.forEach { put(it.toJson()) } })
                .put("deletions", JSONArray().apply {
                    deletions.forEach {
                        put(JSONObject().put("uuid", it.uuid).put("deletedAt", it.deletedAt))
                    }
                })
                .toString()
        )
    }

    private fun timersSnapshot(database: EventsDatabase): JsonElement {
        val dao = database.QuickTimersDao()
        val timers = dao.getAll().map {
            AgendaTimerDto(
                uuid = it.uuid,
                title = it.title,
                endTime = it.endTime,
                createdTime = it.createdTime,
                updatedTime = it.updatedTime
            )
        }
        val deletions = dao.getTombstones()
        return Json.parseToJsonElement(
            JSONObject()
                .put("timers", JSONArray().apply { timers.forEach { put(it.toJson()) } })
                .put("deletions", JSONArray().apply {
                    deletions.forEach {
                        put(JSONObject().put("uuid", it.uuid).put("deletedAt", it.deletedAt))
                    }
                })
                .toString()
        )
    }

    private fun parseEventsSnapshot(raw: String): AgendaSyncResponse {
        val json = JSONObject(raw)
        val events = ArrayList<AgendaSyncEventDto>()
        json.optJSONArray("events")?.let { array ->
            for (index in 0 until array.length()) {
                array.optJSONObject(index)?.let { events.add(it.toEventDto()) }
            }
        }
        val deletions = ArrayList<AgendaSyncDeletionDto>()
        json.optJSONArray("deletions")?.let { array ->
            for (index in 0 until array.length()) {
                array.optJSONObject(index)?.let {
                    deletions.add(
                        AgendaSyncDeletionDto(
                            uuid = it.optString("uuid"),
                            deletedAt = it.optLong("deletedAt")
                        )
                    )
                }
            }
        }
        return AgendaSyncResponse(
            serverTime = System.currentTimeMillis(),
            events = events,
            deletions = deletions
        )
    }

    private fun parseTimersSnapshot(raw: String): AgendaTimerSyncResponse {
        val json = JSONObject(raw)
        val timers = ArrayList<AgendaTimerDto>()
        json.optJSONArray("timers")?.let { array ->
            for (index in 0 until array.length()) {
                array.optJSONObject(index)?.let { timers.add(it.toTimerDto()) }
            }
        }
        val deletions = ArrayList<AgendaTimerDeletionDto>()
        json.optJSONArray("deletions")?.let { array ->
            for (index in 0 until array.length()) {
                array.optJSONObject(index)?.let {
                    deletions.add(
                        AgendaTimerDeletionDto(
                            uuid = it.optString("uuid"),
                            deletedAt = it.optLong("deletedAt")
                        )
                    )
                }
            }
        }
        return AgendaTimerSyncResponse(
            serverTime = System.currentTimeMillis(),
            timers = timers,
            deletions = deletions
        )
    }

    /**
     * Builds (or reuses) the engine for the configured combination. The
     * signature covers every field that changes an endpoint, so editing the
     * settings replaces the engine instead of keeping a stale one.
     */
    private fun obtainStreamEngine(appContext: Context, config: Config): AtenaSync? {
        val modes = streamModes(config)
        if (modes.isEmpty()) return null

        streamDeviceId = config.agendaSyncDeviceId.ifBlank { "local" }
        val signature = streamSignature(config, modes)
        streamEngine?.let { if (signature == streamSignature) return it }
        closeStreamEngine()

        val root = File(File(appContext.filesDir, "atena"), "agenda").toPath()
        val store = streamStore ?: FileStreamStore(root, deviceId = { streamDeviceId })
            .also { streamStore = it }
        val blobs = streamBlobs ?: FileBlobStore(root).also { streamBlobs = it }
        val facts = streamNetworkFacts ?: AndroidNetworkFacts(appContext)
            .also { streamNetworkFacts = it }

        val name = config.agendaSyncDeviceName.ifBlank { "Agenda" }
        val binding = if (SyncMode.EMBEDDED in modes && config.agendaStreamEmbeddedToken.isNotBlank()) {
            EmbeddedBinding(
                port = EMBEDDED_PORT,
                token = config.agendaStreamEmbeddedToken,
                deviceName = name,
                blobs = blobs,
                discovery = { deviceId, deviceName, port, registry ->
                    NsdPeerDiscovery(
                        context = appContext,
                        deviceId = deviceId,
                        deviceName = deviceName,
                        port = port,
                        registry = registry
                    )
                }
            )
        } else {
            null
        }

        val created = AtenaSync(
            config = AtenaSyncConfig(
                appId = APP_ID,
                deviceId = streamDeviceId,
                deviceName = name,
                enabledModes = modes,
                networkPolicy = NetworkPolicy.WIFI_ONLY,
                serviceBaseUrl = config.agendaSyncUrl,
                serviceToken = config.agendaSyncToken,
                hubBaseUrl = config.agendaStreamHubUrl,
                hubToken = config.agendaStreamHubToken,
                streams = setOf(
                    StreamKey(APP_ID, EVENTS_ID),
                    StreamKey(APP_ID, TIMERS_ID)
                )
            ),
            baseStore = store,
            networkFacts = facts,
            embeddedBinding = binding
        )
        created.registerStream(APP_ID, EVENTS_ID) { stream ->
            val data = stream.data ?: return@registerStream
            val parsed = parseEventsSnapshot(data.toString())
            val database = EventsDatabase.getInstance(appContext)
            val applied = database.withTransaction {
                applyResponse(
                    appContext,
                    database,
                    parsed,
                    Outgoing(emptyList(), emptyList(), emptyList()),
                    parsed.deletions.map { it.uuid }.toSet(),
                    confirmMissing = false
                )
            }
            applied.updatedEvents.forEach { appContext.scheduleNextEventReminder(it, false) }
            if (applied.touched) appContext.updateWidgets()
            config.agendaSyncLastAt = System.currentTimeMillis()
        }
        created.registerStream(APP_ID, TIMERS_ID) { stream ->
            val data = stream.data ?: return@registerStream
            val parsed = parseTimersSnapshot(data.toString())
            val database = EventsDatabase.getInstance(appContext)
            val applied = database.withTransaction {
                applyTimerResponse(
                    database,
                    parsed,
                    TimerOutgoing(emptyList(), emptyList(), emptyList()),
                    parsed.deletions.map { it.uuid }.toSet(),
                    confirmMissing = false
                )
            }
            applied.ringable.forEach { QuickTimerAlarms.schedule(appContext, it) }
            applied.deleted.forEach { QuickTimerAlarms.cancel(appContext, it) }
            config.agendaSyncLastAt = System.currentTimeMillis()
        }
        created.start()
        return created.also {
            streamEngine = it
            streamSignature = signature
        }
    }

    private fun streamError(outcome: SyncOutcome): String? {
        if (outcome.executed) return outcome.error
        return outcome.error ?: outcome.waitingReason
    }

    private fun streamModes(config: Config): Set<SyncMode> {
        if (config.agendaStreamModes.isBlank()) return emptySet()
        return config.agendaStreamModes.split(',')
            .mapNotNull { name ->
                runCatching { SyncMode.valueOf(name.trim().uppercase()) }.getOrNull()
            }
            .toSet()
    }

    private fun streamSignature(config: Config, modes: Set<SyncMode>): String = buildString {
        append(modes.sortedBy { it.name }.joinToString(",") { it.name })
        append('|').append(config.agendaSyncDeviceId)
        append('|').append(config.agendaSyncDeviceName)
        append('|').append(config.agendaSyncUrl)
        append('|').append(config.agendaSyncToken)
        append('|').append(config.agendaStreamEmbeddedToken)
        append('|').append(config.agendaStreamHubUrl)
        append('|').append(config.agendaStreamHubToken)
    }

    private fun closeStreamEngine() {
        streamEngine?.close()
        streamEngine = null
        streamSignature = ""
    }

    fun notifyNetworkChanged() {
        streamEngine?.notifyNetworkChanged()
    }

    /**
     * A row that belongs in the universal stream. Tasks are included on purpose:
     * the phone's calendar shows them next to the events, and the Linux app has
     * to show the same day. Only holidays stay out, because each device builds
     * its own from its region, and series exceptions, which travel inside the
     * parent's `repetitionExceptions`.
     */
    private fun Event.isSyncable(): Boolean = parentId == 0L &&
        (source == SOURCE_SIMPLE_CALENDAR || source == SOURCE_IMPORTED_ICS) &&
        !importId.startsWith(MANAGED_HOLIDAY_PREFIX) &&
        !importId.startsWith(BRASILAPI_HOLIDAY_API_PREFIX) &&
        !importId.startsWith(BRASILAPI_HOLIDAY_MANUAL_PREFIX)

    // A zero-length event is legal here (the editor allows end == start), so it
    // must not be dropped: dropped events never get their version confirmed and
    // would be republished on every round, forever.
    private fun AgendaSyncEventDto.isUsable(): Boolean = uuid.isNotEmpty() && startTime > 0L &&
        if (allDay) endTime > startTime else endTime >= startTime

    private data class Outgoing(
        val events: List<AgendaSyncEventDto>,
        val deletions: List<AgendaSyncDeletionDto>,
        val pushed: List<Pair<String, Long>>,
        /** New deletions since the last publish; the only reason to publish again. */
        val unpublishedDeletions: Int = 0
    )

    private data class Pulled(
        val updatedEvents: List<Event>,
        val serverVersions: Map<String, Long>
    )

    private data class Applied(
        val touched: Boolean,
        val updatedEvents: List<Event>
    )

    private data class StreamApplied(
        val events: Applied,
        val timers: TimerApplied,
        /** The winning snapshot does not carry every local row; publish the union. */
        val eventsDiverged: Boolean,
        val timersDiverged: Boolean
    )

    private data class TimerOutgoing(
        val timers: List<AgendaTimerDto>,
        val deletions: List<AgendaTimerDeletionDto>,
        val pushed: List<Pair<String, Long>>,
        val unpublishedDeletions: Int = 0
    )

    private data class TimerApplied(
        val ringable: List<QuickTimer>,
        val deleted: List<String>
    )
}
