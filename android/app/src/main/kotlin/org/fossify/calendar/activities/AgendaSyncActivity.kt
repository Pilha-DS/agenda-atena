package org.fossify.calendar.activities

import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import org.fossify.calendar.R
import org.fossify.calendar.databases.EventsDatabase
import org.fossify.calendar.databinding.ActivityAgendaSyncBinding
import org.fossify.calendar.extensions.config
import org.fossify.calendar.helpers.ATENA_SYNC_LOOPBACK
import org.fossify.calendar.helpers.AgendaSyncClient
import org.fossify.calendar.helpers.AgendaSyncEngine
import org.fossify.calendar.helpers.AgendaSyncResult
import org.fossify.calendar.helpers.AtenaSyncLocal
import org.fossify.calendar.helpers.statusMessage
import org.fossify.calendar.jobs.AgendaSyncWorker
import kotlinx.coroutines.runBlocking
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.extensions.hideKeyboard
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.commons.helpers.ensureBackgroundThread

/**
 * Atena Sync settings: apps talk only to the local daemon; hub credentials
 * go to the daemon via PUT /v1/hub so transport toggles can disable the hub.
 */
class AgendaSyncActivity : SimpleActivity() {

    private val binding by viewBinding(ActivityAgendaSyncBinding::inflate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        binding.agendaSyncUrl.setText(config.agendaSyncUrl)
        binding.agendaSyncToken.setText(config.agendaSyncToken)
        binding.agendaSyncDevice.setText(config.agendaSyncDeviceName)
        binding.agendaSyncSave.setOnClickListener { saveAndSync() }
        binding.agendaSyncDisconnect.setOnClickListener { confirmDisconnect() }
        binding.agendaSyncUseLocal.setOnClickListener { useLocalDaemon() }
        binding.agendaSyncMigrateLocal.setOnClickListener { migrateRemoteHubToDaemon() }
        binding.agendaSyncHubSave.setOnClickListener { saveHubOnDaemon() }
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        setupTopAppBar(binding.agendaSyncAppbar, NavigationIcon.Arrow)
        updateTextColors(binding.agendaSyncHolder)
        refreshStatus()
    }

    private fun useLocalDaemon() {
        ensureBackgroundThread {
            try {
                AtenaSyncLocal.adoptLocalDaemon(config)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    binding.agendaSyncUrl.setText(config.agendaSyncUrl)
                    binding.agendaSyncToken.setText(config.agendaSyncToken)
                    if (config.agendaSyncDeviceName.isNotBlank()) {
                        binding.agendaSyncDevice.setText(config.agendaSyncDeviceName)
                    }
                    AgendaSyncWorker.schedulePeriodic(this)
                    refreshStatus()
                    runSync(showResult = true)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if (!isDestroyed) toast(R.string.agenda_sync_local_missing)
                }
            }
        }
    }

    private fun migrateRemoteHubToDaemon() {
        val remoteUrl = binding.agendaSyncUrl.text?.toString().orEmpty().trim()
        val remoteToken = binding.agendaSyncToken.text?.toString().orEmpty().trim()
        if (remoteUrl.isEmpty() || remoteToken.isEmpty() || AtenaSyncLocal.isLocalDaemon(remoteUrl)) {
            toast(R.string.agenda_sync_missing_fields)
            return
        }
        ensureBackgroundThread {
            try {
                val setup = AtenaSyncLocal.fetchSetup()
                val daemonUrl = setup.loopbackUrl.ifBlank { ATENA_SYNC_LOOPBACK }
                AtenaSyncLocal.putHub(daemonUrl, setup.token, remoteUrl, remoteToken)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    binding.agendaSyncUrl.setText(daemonUrl)
                    binding.agendaSyncToken.setText(setup.token)
                    binding.agendaSyncHubUrl.setText(remoteUrl)
                    binding.agendaSyncHubToken.setText(remoteToken)
                    toast(R.string.agenda_sync_migrated)
                    saveAndSync()
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if (!isDestroyed) toast(R.string.agenda_sync_local_missing)
                }
            }
        }
    }

    private fun saveHubOnDaemon() {
        val daemonUrl = binding.agendaSyncUrl.text?.toString().orEmpty().trim()
        val daemonToken = binding.agendaSyncToken.text?.toString().orEmpty().trim()
        val hubUrl = binding.agendaSyncHubUrl.text?.toString().orEmpty().trim()
        val hubToken = binding.agendaSyncHubToken.text?.toString().orEmpty().trim()
        if (!AtenaSyncLocal.isLocalDaemon(daemonUrl) || daemonToken.isEmpty()) {
            toast(R.string.agenda_sync_local_missing)
            return
        }
        if (hubUrl.isEmpty() || hubToken.isEmpty()) {
            toast(R.string.agenda_sync_missing_fields)
            return
        }
        ensureBackgroundThread {
            try {
                AtenaSyncLocal.putHub(daemonUrl, daemonToken, hubUrl, hubToken)
                runOnUiThread {
                    if (!isDestroyed) toast(R.string.agenda_sync_hub_saved)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if (!isDestroyed) toast(R.string.agenda_sync_local_missing)
                }
            }
        }
    }

    private fun saveAndSync() {
        val url = binding.agendaSyncUrl.text?.toString().orEmpty().trim()
        val token = binding.agendaSyncToken.text?.toString().orEmpty().trim()
        val deviceName = binding.agendaSyncDevice.text?.toString().orEmpty().trim()

        if (url.isEmpty() || token.isEmpty()) {
            toast(R.string.agenda_sync_missing_fields)
            return
        }

        val previousBase = AgendaSyncClient.baseUrl(config.agendaSyncUrl)
        val newBase = AgendaSyncClient.baseUrl(url)
        if (previousBase.isNotEmpty() && previousBase != newBase) {
            config.agendaSyncCursor = 0L
            config.agendaTimerCursor = 0L
            ensureBackgroundThread {
                val database = EventsDatabase.getInstance(applicationContext)
                database.AgendaSyncDao().resetAllSyncedTimes()
                database.QuickTimersDao().resetAllPending()
            }
        }

        config.agendaSyncUrl = url
        config.agendaSyncToken = token
        if (deviceName.isNotEmpty()) {
            config.agendaSyncDeviceName = deviceName
        }

        hideKeyboard()
        AgendaSyncWorker.schedulePeriodic(this)
        refreshStatus()
        runSync(showResult = true)
    }

    private fun runSync(showResult: Boolean) {
        if (!config.agendaSyncConfigured) {
            toast(R.string.agenda_sync_missing_fields)
            return
        }

        binding.agendaSyncSave.isEnabled = false
        binding.agendaSyncStatus.setText(R.string.agenda_sync_running)

        ensureBackgroundThread {
            val result = runBlocking { AgendaSyncEngine.sync(applicationContext) }
            runOnUiThread {
                if (isDestroyed) {
                    return@runOnUiThread
                }
                binding.agendaSyncSave.isEnabled = true
                refreshStatus()
                renderResult(result, showResult)
            }
        }
    }

    private fun refreshStatus() {
        binding.agendaSyncSave.setText(
            if (config.agendaSyncConfigured) R.string.agenda_sync_now else R.string.agenda_sync_save
        )
        val remoteConfigured = config.agendaSyncConfigured && !AtenaSyncLocal.isLocalDaemon(config.agendaSyncUrl)
        binding.agendaSyncMigrateLocal.visibility = if (remoteConfigured) View.VISIBLE else View.GONE
        binding.agendaSyncStatus.text = when {
            !config.agendaSyncConfigured -> getString(R.string.agenda_sync_not_configured)
            config.agendaSyncLastAt == 0L -> getString(R.string.agenda_sync_never_synced)
            else -> lastSyncText()
        }
    }

    private fun renderResult(result: AgendaSyncResult, showResult: Boolean) {
        binding.agendaSyncStatus.text = when {
            !result.configured -> getString(R.string.agenda_sync_not_configured)
            result.ok && !showResult -> lastSyncText()
            else -> result.statusMessage(this)
        }
    }

    private fun lastSyncText(): String {
        val relative = DateTimeRelative(config.agendaSyncLastAt)
        return getString(R.string.agenda_sync_last_sync, relative)
    }

    private fun DateTimeRelative(at: Long): CharSequence =
        DateUtils.getRelativeTimeSpanString(
            at,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS
        )

    private fun confirmDisconnect() {
        ConfirmationDialog(
            activity = this,
            messageId = R.string.agenda_sync_disconnect_confirmation
        ) {
            config.clearAgendaSync()
            AgendaSyncWorker.cancelPeriodic(this)
            AgendaSyncWorker.cancelPending(this)
            ensureBackgroundThread {
                val database = EventsDatabase.getInstance(applicationContext)
                database.AgendaSyncDao().resetAllSyncedTimes()
                database.QuickTimersDao().resetAllPending()
            }
            binding.agendaSyncUrl.setText("")
            binding.agendaSyncToken.setText("")
            binding.agendaSyncHubUrl.setText("")
            binding.agendaSyncHubToken.setText("")
            refreshStatus()
        }
    }
}
