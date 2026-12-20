package app.libre.helpers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast
import androidx.core.content.IntentCompat

/**
 * Handles callbacks from [PackageInstaller] self-update sessions.
 * When Android requires confirmation (e.g. first update or updateOwnership held elsewhere),
 * launches the system confirmation [Intent] automatically.
 */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = IntentCompat.getParcelableExtra(
                    intent,
                    Intent.EXTRA_INTENT,
                    Intent::class.java
                ) ?: return
                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirmIntent) }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                UpdateHelper.cleanUpOldApks(context)
                Toast.makeText(context, "Libre updated successfully", Toast.LENGTH_SHORT).show()
            }

            PackageInstaller.STATUS_FAILURE_ABORTED -> Unit

            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Toast.makeText(
                    context,
                    msg?.takeIf { it.isNotBlank() } ?: "Update install failed (status $status)",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
