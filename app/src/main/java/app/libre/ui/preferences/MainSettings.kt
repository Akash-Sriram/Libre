package app.libre.ui.preferences

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import app.libre.BuildConfig
import app.libre.R
import app.libre.constants.PreferenceKeys
import app.libre.extensions.toastFromMainDispatcher
import app.libre.helpers.BackupHelper
import app.libre.helpers.LocalAudioMatcher
import app.libre.helpers.PreferenceHelper
import app.libre.helpers.UpdateHelper
import app.libre.helpers.WifiSyncHelper
import app.libre.ui.base.BasePreferenceFragment
import app.libre.ui.dialogs.RequireRestartDialog
import app.libre.util.TextUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.encodeToStream

class MainSettings : BasePreferenceFragment() {

    private var pendingBackupTrigger: Boolean = false

    private val selectBackupFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) {
            pendingBackupTrigger = false
            return@registerForActivityResult
        }
        requireContext().contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        PreferenceHelper.putString(PreferenceKeys.BACKUP_FOLDER_URI, uri.toString())
        updateBackupFolderSummary()

        if (pendingBackupTrigger) {
            pendingBackupTrigger = false
            triggerBackup()
        }
    }

    private val selectOfflineFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        requireContext().contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        PreferenceHelper.putString(PreferenceKeys.OFFLINE_SONGS_FOLDER_URI, uri.toString())
        LocalAudioMatcher.startAutoScan(requireContext()) {
            updateOfflineFolderSummary()
        }
    }

    private val getBackupFile =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) return@registerForActivityResult
            lifecycleScope.launch(Dispatchers.IO) {
                BackupHelper.restoreAdvancedBackup(requireContext().applicationContext, uri)
                withContext(Dispatchers.Main) {
                    runCatching {
                        RequireRestartDialog().show(childFragmentManager, this@MainSettings::class.java.name)
                    }
                }
            }
        }

    @OptIn(ExperimentalSerializationApi::class)
    private fun triggerBackup() {
        val folder = BackupHelper.getBackupFolder(requireContext())
        if (folder != null && folder.exists() && folder.canWrite()) {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val file = BackupHelper.getCompleteBackupFile()
                    val backupFileName = BackupHelper.generateBackupFileName()
                    val documentFile = folder.createFile("application/json", backupFileName)
                    if (documentFile != null) {
                        requireContext().contentResolver.openOutputStream(documentFile.uri)?.use { outputStream ->
                            app.libre.api.JsonHelper.json.encodeToStream(file, outputStream)
                        }

                        // Unified pruning for all LibreTube backup variations
                        BackupHelper.pruneBackupFolder(folder, maxKeep = 5)

                        requireContext().toastFromMainDispatcher(R.string.backup_created_success_folder)
                    } else {
                        requireContext().toastFromMainDispatcher(R.string.backup_creation_failed)
                    }
                } catch (e: Exception) {
                    requireContext().toastFromMainDispatcher(R.string.backup_creation_failed)
                }
            }
        } else {
            // Path not set -> redirect to folder picker, and trigger backup upon selection
            pendingBackupTrigger = true
            selectBackupFolder.launch(null)
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.settings, rootKey)

        // Offline Music Folder
        findPreference<Preference>("offline_songs_pref")?.setOnPreferenceClickListener {
            val uriStr = PreferenceHelper.getString(PreferenceKeys.OFFLINE_SONGS_FOLDER_URI, "")
            val uri = if (uriStr.isNotEmpty()) Uri.parse(uriStr) else null
            selectOfflineFolder.launch(uri)
            true
        }

        // Rescan Offline Audio
        findPreference<Preference>("rescan_offline_songs")?.setOnPreferenceClickListener { pref ->
            val ctx = context ?: return@setOnPreferenceClickListener true
            pref.summary = "Scanning offline library..."
            Toast.makeText(ctx, "Scanning offline audio...", Toast.LENGTH_SHORT).show()
            LocalAudioMatcher.startAutoScan(ctx) { count ->
                if (!isAdded) return@startAutoScan
                updateOfflineFolderSummary()
                lifecycleScope.launch(Dispatchers.Default) {
                    val items = LocalAudioMatcher.getAllOfflineStreamItems()
                    val albums = app.libre.helpers.OfflineLibraryHelper.buildGroups(items, app.libre.helpers.OfflinePivot.ALBUMS, null).size
                    val artists = app.libre.helpers.OfflineLibraryHelper.buildGroups(items, app.libre.helpers.OfflinePivot.ARTISTS, null).size
                    val genres = app.libre.helpers.OfflineLibraryHelper.buildGroups(items, app.libre.helpers.OfflinePivot.GENRES, null)
                        .count { !it.title.equals("Unknown Genre", ignoreCase = true) }
                    val summaryText = "$count tracks · $albums albums · $artists artists · $genres genres"
                    withContext(Dispatchers.Main) {
                        if (!isAdded) return@withContext
                        pref.summary = summaryText
                        context?.let { safeCtx ->
                            Toast.makeText(safeCtx, "Scan complete: $summaryText", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            true
        }

        // Backup Folder
        findPreference<Preference>("backup_folder")?.setOnPreferenceClickListener {
            val uriStr = PreferenceHelper.getString(PreferenceKeys.BACKUP_FOLDER_URI, "")
            val uri = if (uriStr.isNotEmpty()) Uri.parse(uriStr) else null
            selectBackupFolder.launch(uri)
            true
        }

        // Auto Backup Toggle
        findPreference<SwitchPreferenceCompat>("enable_auto_backup")?.setOnPreferenceChangeListener { _, newValue ->
            val enabled = newValue as? Boolean ?: true
            if (enabled) {
                // Instantly create an initial backup right away
                triggerBackup()
                // Schedule periodic daily 2:00 AM maintenance
                BackupHelper.enqueueAutoBackupWork(requireContext())
            }
            true
        }

        // Create Backup Now
        findPreference<Preference>("backup_now")?.setOnPreferenceClickListener {
            triggerBackup()
            true
        }

        // Restore Backup
        findPreference<Preference>("restore")?.setOnPreferenceClickListener {
            getBackupFile.launch("*/*")
            true
        }

        // Open Supported Links in Libre
        findPreference<Preference>("open_supported_links")?.setOnPreferenceClickListener {
            val ctx = context ?: return@setOnPreferenceClickListener true
            try {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    startActivity(
                        Intent(
                            android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS,
                            android.net.Uri.parse("package:${ctx.packageName}")
                        )
                    )
                } else {
                    startActivity(
                        Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:${ctx.packageName}")
                        )
                    )
                }
            } catch (_: Exception) {
                Toast.makeText(ctx, R.string.error, Toast.LENGTH_SHORT).show()
            }
            true
        }

        // Version & Update Check
        val update = findPreference<Preference>("update")
        update?.summary = BuildConfig.VERSION_NAME
        update?.setOnPreferenceClickListener {
            UpdateHelper.checkForUpdate(requireContext())
            true
        }

        // Crash Logs & Diagnostics
        findPreference<Preference>("crash_logs")?.setOnPreferenceClickListener {
            val reports = app.libre.crash.CrashManager.getAllReports()
            if (reports.isEmpty()) {
                com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.crash_logs)
                    .setMessage(R.string.no_crash_logs)
                    .setPositiveButton(R.string.okay, null)
                    .show()
            } else {
                val combinedText = reports.joinToString("\n\n---\n\n") { it.toFormattedMarkdown() }
                val dialogView = android.view.LayoutInflater.from(requireContext()).inflate(R.layout.dialog_crash_logs, null)
                val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                    .setTitle("${getString(R.string.crash_logs)} (${reports.size})")
                    .setView(dialogView)
                    .show()

                dialogView.findViewById<android.widget.TextView>(R.id.crash_text).text = combinedText
                
                dialogView.findViewById<android.widget.Button>(R.id.btn_copy).setOnClickListener {
                    app.libre.helpers.ClipboardHelper.save(requireContext(), text = combinedText, notify = true)
                }
                dialogView.findViewById<android.widget.Button>(R.id.btn_share).setOnClickListener {
                    val sendIntent = Intent().apply {
                        action = Intent.ACTION_SEND
                        putExtra(Intent.EXTRA_TEXT, combinedText)
                        type = "text/plain"
                    }
                    startActivity(Intent.createChooser(sendIntent, getString(R.string.share)))
                }
                dialogView.findViewById<android.widget.Button>(R.id.btn_clear).setOnClickListener {
                    app.libre.crash.CrashManager.clearAllReports()
                    updateCrashLogsSummary()
                    android.widget.Toast.makeText(requireContext(), "Crash logs cleared", android.widget.Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            }
            true
        }

        findPreference<Preference>("diagnostic_logs")?.setOnPreferenceClickListener {
            val reportText = app.libre.crash.DiagnosticLogHelper.readReport(requireContext())
            val dialogView = layoutInflater.inflate(R.layout.dialog_crash_logs, null)
            val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.diagnostic_logs)
                .setView(dialogView)
                .setPositiveButton(R.string.close, null)
                .create()
            dialog.show()
            dialogView.findViewById<android.widget.TextView>(R.id.crash_text).text = reportText
            dialogView.findViewById<android.widget.Button>(R.id.btn_copy).setOnClickListener {
                app.libre.helpers.ClipboardHelper.save(requireContext(), text = reportText, notify = true)
            }
            dialogView.findViewById<android.widget.Button>(R.id.btn_share).setOnClickListener {
                val sendIntent = Intent().apply {
                    action = Intent.ACTION_SEND
                    putExtra(Intent.EXTRA_TEXT, reportText)
                    type = "text/plain"
                }
                startActivity(Intent.createChooser(sendIntent, getString(R.string.share)))
            }
            dialogView.findViewById<android.widget.Button>(R.id.btn_clear).setOnClickListener {
                app.libre.crash.DiagnosticLogHelper.clear(requireContext())
                android.widget.Toast.makeText(requireContext(), "Diagnostic log cleared", android.widget.Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            true
        }
    }

    override fun onResume() {
        super.onResume()
        updateBackupFolderSummary()
        updateOfflineFolderSummary()
        updateWifiSyncStatus()
        updateCrashLogsSummary()
    }

    private fun updateCrashLogsSummary() {
        val crashLogsPref = findPreference<Preference>("crash_logs") ?: return
        val count = app.libre.crash.CrashManager.getAllReports().size
        crashLogsPref.summary = if (count == 0) {
            getString(R.string.no_crash_logs)
        } else {
            "$count crash report(s) recorded"
        }
    }

    private fun updateWifiSyncStatus() {
        val wifiSyncPref = findPreference<Preference>("wifi_sync_status") ?: return
        if (WifiSyncHelper.isRunningStatus) {
            wifiSyncPref.title = "Wi-Fi Sync: Running"
            wifiSyncPref.summary = WifiSyncHelper.getServerAddress()
        } else {
            wifiSyncPref.title = "Wi-Fi Sync: Inactive"
            wifiSyncPref.summary = "Wi-Fi is disconnected or server is stopped"
        }
    }

    private fun getDisplayPath(uriString: String): String {
        return try {
            val decoded = Uri.decode(uriString)
            if (decoded.contains("primary:")) {
                "Internal Storage/" + decoded.substringAfter("primary:")
            } else {
                val segments = decoded.split("/")
                segments.lastOrNull() ?: uriString
            }
        } catch (e: Exception) {
            uriString
        }
    }

    private fun updateBackupFolderSummary() {
        if (!isAdded) return
        val backupFolderPreference = findPreference<Preference>("backup_folder") ?: return
        val uriString = PreferenceHelper.getString(PreferenceKeys.BACKUP_FOLDER_URI, "")
        if (uriString.isNotEmpty()) {
            val displayPath = getDisplayPath(uriString)
            backupFolderPreference.summary = getString(R.string.backup_folder_summary_set, displayPath)
        } else {
            backupFolderPreference.summary = getString(R.string.backup_folder_summary_not_set)
        }
    }

    private fun updateOfflineFolderSummary() {
        if (!isAdded) return
        val offlineFolderPreference = findPreference<Preference>("offline_songs_pref") ?: return
        val uriString = PreferenceHelper.getString(PreferenceKeys.OFFLINE_SONGS_FOLDER_URI, "")
        val count = LocalAudioMatcher.indexedTrackCount
        val countSuffix = if (count > 0) " • $count local tracks indexed" else ""
        if (uriString.isNotEmpty()) {
            val displayPath = getDisplayPath(uriString)
            offlineFolderPreference.summary = getString(R.string.offline_songs_folder_summary_set, displayPath) + countSuffix
        } else {
            offlineFolderPreference.summary = if (count > 0) {
                "Internal Storage/Music • $count local tracks indexed"
            } else {
                getString(R.string.offline_songs_folder_summary_not_set)
            }
        }
    }
}
