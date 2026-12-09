package org.fossify.calendar

import android.util.Log
import org.fossify.calendar.extensions.config
import org.fossify.calendar.extensions.hasDummyAlarm
import org.fossify.calendar.helpers.AtenaSyncLocal
import org.fossify.calendar.jobs.AgendaNotifyWorker
import org.fossify.calendar.jobs.AgendaSyncWorker
import org.fossify.calendar.jobs.AppStartupWorker
import org.fossify.commons.FossifyApp
import org.fossify.commons.helpers.ensureBackgroundThread

class App : FossifyApp() {
    override fun onCreate() {
        super.onCreate()
        config.useMonthlyDailyAsStartView()
        if (!hasDummyAlarm()) {
            AppStartupWorker.start(this)
        }
        // Prefer local Atena Sync with no typing; then schedule the periodic pull.
        ensureBackgroundThread {
            runCatching { AtenaSyncLocal.adoptLocalDaemon(config) }
                .onSuccess { Log.i("AgendaSync", "auto-configured, changed=$it") }
                .onFailure { Log.w("AgendaSync", "auto-configure failed", it) }
            AgendaSyncWorker.schedulePeriodic(this)
            // 10s while the process is alive (WorkManager cannot go below 15 min).
            AgendaSyncWorker.startFastLoop(this)
        }
        // WorkManager keeps periodic work across reboots, but scheduling on
        // every start is what makes an install upgrade start notifying without
        // waiting for the user to open the app first.
        AgendaNotifyWorker.schedulePeriodic(this)
    }
}
