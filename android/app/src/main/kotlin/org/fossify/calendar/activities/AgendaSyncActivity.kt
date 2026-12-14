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
import org.fossify.calendar.helpers.AtenaSyncSetup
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
import java.util.UUID

/**
 * Atena Sync settings: apps talk only to the local daemon; hub credentials
 * go to the daemon via PUT /v1/hub so transport toggles can disable the hub.
 */
class AgendaSyncActivity : SimpleActivity() {

    private val binding by viewBinding(ActivityAgendaSyncBinding::inflate)

    /** Set once the loopback daemon answers; null means "no daemon on this device". */
    private var daemon: AtenaSyncSetup? = null
    private var manualExpanded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        binding.agendaSyncUrl.setText(config.agendaSyncUrl)
        binding.agendaSyncToken.setText(config.agendaSyncToken)
        binding.agendaSyncDevice.setText(config.agendaSyncDeviceName)
        binding.agendaSyncSave.setOnClickListener {
            // Automatic mode has nothing to save: the button only pulls/pushes.
            if (manualExpanded || daemon == null) saveAndSync() else runSync(showResult = true)
        }
        binding.agendaSyncDisconnect.setOnClickListener { confirmDisconnect() }
        binding.agendaSyncUseLocal.setOnClickListener { useLocalDaemon() }
        binding.agendaSyncMigrateLocal.setOnClickListener { migrateRemoteHubToDaemon() }
        binding.agendaSyncHubSave.setOnClickListener { saveHubOnDaemon() }
        binding.agendaSyncManualToggle.setOnClickListener {
            manualExpanded = !manualExpanded
            applyManualVisibility()
        }
        populateStreamMethods()
        binding.agendaStreamSave.setOnClickListener { saveStreamMethods() }
        applyManualVisibility()
        refreshStatus()
        detectDaemon()
    }

    override fun onResume() {
        super.onResume()
        setupTopAppBar(binding.agendaSyncAppbar, NavigationIcon.Arrow)
        updateTextColors(binding.agendaSyncHolder)
        refreshStatus()
        detectDaemon()
    }

    /**
     * Looks for the loopback daemon and adopts it on the spot. This is the whole
     * configuration: when the Atena Sync app is running there is nothing to
     * type, and the manual fields stay out of the way.
     */
    private fun detectDaemon() {
        ensureBackgroundThread {
            val setup = runCatching { AtenaSyncLocal.fetchSetup() }.getOrNull()
            if (setup != null) {
                // Adopting here also heals a stale token after the daemon
                // recreated its database.
                runCatching { AtenaSyncLocal.adoptLocalDaemon(config) }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                daemon = setup
                if (setup != null && config.agendaSyncConfigured) {
                    binding.agendaSyncUrl.setText(config.agendaSyncUrl)
                    binding.agendaSyncToken.setText(config.agendaSyncToken)
                    // A daemon that appeared after the last start also means the
                    // background pull should be (re)scheduled.
                    AgendaSyncWorker.schedulePeriodic(this)
                }
                applyManualVisibility()
                refreshStatus()
            }
        }
    }

    private fun applyManualVisibility() {
        val showFields = manualExpanded || daemon == null
        binding.agendaSyncManualFields.visibility = if (showFields) View.VISIBLE else View.GONE
        binding.agendaSyncManualToggle.visibility = if (daemon != null) View.VISIBLE else View.GONE
        binding.agendaSyncManualToggle.setText(
            if (manualExpanded) R.string.agenda_sync_manual_hide else R.string.agenda_sync_manual_advanced
        )
    }

    private fun useLocalDaemon() {
        ensureBackgroundThread {
            try {
                AtenaSyncLocal.adoptLocalDaemon(config)
                daemon = runCatching { AtenaSyncLocal.fetchSetup() }.getOrNull()
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    binding.agendaSyncUrl.setText(config.agendaSyncUrl)
                    binding.agendaSyncToken.setText(config.agendaSyncToken)
                    if (config.agendaSyncDeviceName.isNotBlank()) {
                        binding.agendaSyncDevice.setText(config.agendaSyncDeviceName)
                    }
                    applyManualVisibility()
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

    /**
     * Reflects the saved combination in the switches. The SERVICE method reuses
     * the server URL/token of the manual block, so there is no second copy of
     * the daemon credentials.
     */
    private fun populateStreamMethods() {
        val modes = config.agendaStreamModes.split(',')
            .map { it.trim().uppercase() }
            .toSet()
        binding.agendaStreamEmbedded.isChecked = "EMBEDDED" in modes
        binding.agendaStreamService.isChecked = "SERVICE" in modes
        binding.agendaStreamHub.isChecked = "HUB" in modes
        binding.agendaStreamEmbeddedToken.setText(config.agendaStreamEmbeddedToken)
        binding.agendaStreamHubUrl.setText(config.agendaStreamHubUrl)
        binding.agendaStreamHubToken.setText(config.agendaStreamHubToken)
    }

    private fun saveStreamMethods() {
        val modes = buildList {
            if (binding.agendaStreamEmbedded.isChecked) add("EMBEDDED")
            if (binding.agendaStreamService.isChecked) add("SERVICE")
            if (binding.agendaStreamHub.isChecked) add("HUB")
        }
        if (modes.isEmpty()) {
            toast(R.string.agenda_stream_no_methods)
            return
        }
        if ("SERVICE" in modes && !config.agendaSyncConfigured) {
            toast(R.string.agenda_stream_service_missing)
            return
        }
        if ("HUB" in modes &&
            binding.agendaStreamHubUrl.text.isNullOrBlank()
        ) {
            toast(R.string.agenda_sync_missing_fields)
            return
        }

        // The embedded method needs a shared secret; generating one on first
        // save avoids a dead switch and can be copied to the other device.
        var embeddedToken = binding.agendaStreamEmbeddedToken.text?.toString().orEmpty().trim()
        if ("EMBEDDED" in modes && embeddedToken.isEmpty()) {
            embeddedToken = UUID.randomUUID().toString()
            binding.agendaStreamEmbeddedToken.setText(embeddedToken)
        }

        config.agendaStreamModes = modes.joinToString(",")
        config.agendaStreamEmbeddedToken = embeddedToken
        config.agendaStreamHubUrl = binding.agendaStreamHubUrl.text?.toString().orEmpty().trim()
        config.agendaStreamHubToken = binding.agendaStreamHubToken.text?.toString().orEmpty().trim()

        hideKeyboard()
        AgendaSyncWorker.schedulePeriodic(this)
        refreshStatus()
        runSync(showResult = true)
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
        if (!config.agendaSyncConfigured && !config.agendaStreamsActive) {
            // The first sync may arrive before the startup adoption finished (or
            // before the daemon was up): one more try keeps it automatic.
            ensureBackgroundThread {
                runCatching { AtenaSyncLocal.adoptLocalDaemon(config) }
                if (!config.agendaSyncConfigured) {
                    runOnUiThread { if (!isDestroyed) toast(R.string.agenda_sync_missing_fields) }
                    return@ensureBackgroundThread
                }
                daemon = runCatching { AtenaSyncLocal.fetchSetup() }.getOrNull()
                runOnUiThread { if (!isDestroyed) startSync(showResult) }
            }
            return
        }
        startSync(showResult)
    }

    private fun startSync(showResult: Boolean) {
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
            if (config.agendaSyncConfigured || config.agendaStreamsActive) {
                R.string.agenda_sync_now
            } else {
                R.string.agenda_sync_save
            }
        )
        val remoteConfigured = config.agendaSyncConfigured && !AtenaSyncLocal.isLocalDaemon(config.agendaSyncUrl)
        binding.agendaSyncMigrateLocal.visibility = if (remoteConfigured) View.VISIBLE else View.GONE
        // With a daemon on this device the app re-adopts on the next round, so
        // "disconnect" would only undo itself; it stays for the manual path.
        binding.agendaSyncDisconnect.visibility = if (daemon == null) View.VISIBLE else View.GONE

        // The automatic path: a daemon on this device means no configuration at
        // all, so the summary says so instead of asking for URL and token.
        val setup = daemon
        binding.agendaSyncAutoStatus.text = when {
            setup == null -> getString(R.string.agenda_sync_auto_unavailable)
            else -> getString(
                R.string.agenda_sync_auto_active,
                setup.deviceName.ifBlank { setup.loopbackUrl }
            )
        }

        binding.agendaSyncStatus.text = when {
            !config.agendaSyncConfigured && !config.agendaStreamsActive ->
                getString(R.string.agenda_sync_not_configured)
            config.agendaSyncLastAt == 0L -> getString(R.string.agenda_sync_never_synced)
            else -> lastSyncText()
        }
    }

    private fun renderResult(result: AgendaSyncResult, showResult: Boolean) {
        val lane = when {
            result.streamTransport != null ->
                getString(
                    R.string.agenda_sync_stream_lane,
                    com.openappslabs.atena.sdk.selection.transportLabel(result.streamTransport)
                )
            result.streamTransportReason != null ->
                getString(R.string.agenda_sync_stream_blocked, result.streamTransportReason)
            else -> null
        }
        val status = when {
            !result.configured -> getString(R.string.agenda_sync_not_configured)
            result.ok && !showResult -> lastSyncText()
            else -> result.statusMessage(this)
        }
        binding.agendaSyncStatus.text = if (lane != null) "$status\n$lane" else status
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
