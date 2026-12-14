package org.fossify.calendar.jobs

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.fossify.calendar.extensions.config
import org.fossify.calendar.helpers.AGENDA_SYNC_INTERVAL_MINUTES
import org.fossify.calendar.helpers.AGENDA_SYNC_INTERVAL_MS
import org.fossify.calendar.helpers.AGENDA_SYNC_PERIODIC_WORK
import org.fossify.calendar.helpers.AGENDA_SYNC_WORK
import org.fossify.calendar.helpers.AgendaSyncEngine
import org.fossify.calendar.helpers.AgendaSyncErrorKind
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One round of the Atena Hub sync, on WorkManager.
 *
 * Triggered by a local edit (debounced), by the in-process tick every
 * [AGENDA_SYNC_INTERVAL_MS] while the app is alive, by the WorkManager
 * fallback when the process is dead, and by the "sync now" button. There is
 * no network constraint on purpose: the manifest drops ACCESS_NETWORK_STATE,
 * and a failed attempt is retried anyway.
 */
class AgendaSyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val result = AgendaSyncEngine.sync(applicationContext)
        return when {
            result.ok || !result.configured -> Result.success()
            result.error == AgendaSyncErrorKind.NETWORK ||
                result.error == AgendaSyncErrorKind.SERVER -> Result.retry()

            // A rejected token or a broken response will not fix itself by retrying.
            else -> Result.success()
        }
    }

    companion object {
        private const val TAG = "AgendaSync"

        /** A burst of edits becomes one push. */
        private const val DEBOUNCE_SECONDS = 5L

        private val fastLoopStarted = AtomicBoolean(false)
        private val fastLoopScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun syncSoon(context: Context) {
            // No early return on `configured`: the worker adopts the loopback
            // daemon itself, so an edit made before the first adoption still
            // becomes a push.
            WorkManager.getInstance(context).enqueueUniqueWork(
                AGENDA_SYNC_WORK,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<AgendaSyncWorker>()
                    .setInitialDelay(DEBOUNCE_SECONDS, TimeUnit.SECONDS)
                    .build()
            )
        }

        /**
         * Same rhythm as the Linux app: one pull at start, then every 10s while
         * the process lives. WorkManager cannot schedule below 15 minutes, so
         * this loop covers the open-app case.
         */
        fun startFastLoop(context: Context) {
            if (!fastLoopStarted.compareAndSet(false, true)) return
            val appContext = context.applicationContext
            fastLoopScope.launch {
                val config = appContext.config
                if (config.agendaSyncConfigured || config.agendaStreamsActive) {
                    runCatching { AgendaSyncEngine.sync(appContext) }
                        .onFailure { Log.w(TAG, "fast-loop startup sync failed", it) }
                }
                while (isActive) {
                    val current = appContext.config
                    if (current.agendaStreamsActive) {
                        // Universal streams are driven by the unified SDK
                        // facade (events, local edits, network changes and a
                        // light adaptive reconcile). No fixed pull timer runs
                        // here while stream modes are active.
                        delay(60_000)
                        continue
                    }
                    delay(AGENDA_SYNC_INTERVAL_MS)
                    if (!current.agendaSyncConfigured) continue
                    runCatching { AgendaSyncEngine.sync(appContext) }
                        .onFailure { Log.w(TAG, "fast-loop sync failed", it) }
                }
            }
        }

        fun schedulePeriodic(context: Context) {
            val config = context.config
            if (!config.agendaSyncConfigured && !config.agendaStreamsActive) {
                cancelPeriodic(context)
                return
            }
            // Keep a long-interval WorkManager tick for when the process dies;
            // the 10s cadence lives in [startFastLoop].
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                AGENDA_SYNC_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<AgendaSyncWorker>(
                    AGENDA_SYNC_INTERVAL_MINUTES,
                    TimeUnit.MINUTES
                ).build()
            )
        }

        fun cancelPeriodic(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(AGENDA_SYNC_PERIODIC_WORK)
        }

        fun cancelPending(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(AGENDA_SYNC_WORK)
        }
    }
}
