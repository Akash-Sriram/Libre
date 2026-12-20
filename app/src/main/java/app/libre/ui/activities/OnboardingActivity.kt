package app.libre.ui.activities

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import app.libre.R
import app.libre.constants.PreferenceKeys
import app.libre.databinding.ActivityOnboardingBinding
import app.libre.extensions.dpToPx
import app.libre.helpers.BackupHelper
import app.libre.helpers.PreferenceHelper
import app.libre.ui.base.BaseActivity
import app.libre.ui.extensions.onSystemInsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * First-launch onboarding screen that explains required runtime permissions and lets
 * the user either restore an existing JSON backup or start fresh.
 */
class OnboardingActivity : BaseActivity() {

    private lateinit var binding: ActivityOnboardingBinding
    private var hasPromptedOnce = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updatePermissionStates()
    }

    private val restoreBackupLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            restoreAndFinish(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOnboardingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.root.onSystemInsets { _, insets ->
            binding.onboardingContent.setPadding(
                24f.dpToPx(),
                32f.dpToPx() + insets.top,
                24f.dpToPx(),
                28f.dpToPx() + insets.bottom
            )
        }

        binding.rowPermNotifications.isVisible = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        binding.btnGrantPermissions.setOnClickListener {
            val missing = missingPermissions()
            if (missing.isEmpty()) return@setOnClickListener
            val shouldOpenSettings = hasPromptedOnce && missing.none {
                shouldShowRequestPermissionRationale(it)
            }
            if (shouldOpenSettings) {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null)
                    )
                )
            } else {
                hasPromptedOnce = true
                permissionLauncher.launch(missing.toTypedArray())
            }
        }

        binding.btnRestoreBackup.setOnClickListener {
            restoreBackupLauncher.launch("application/json")
        }

        binding.btnStartFresh.setOnClickListener {
            completeOnboardingAndLaunchMain()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                finishAffinity()
            }
        })

        updatePermissionStates()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionStates()
    }

    private fun missingPermissions(): List<String> {
        val missing = mutableListOf<String>()
        val audioPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (ContextCompat.checkSelfPermission(this, audioPerm) != PackageManager.PERMISSION_GRANTED) {
            missing.add(audioPerm)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        return missing
    }

    private fun updatePermissionStates() {
        val audioPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        val audioGranted = ContextCompat.checkSelfPermission(this, audioPerm) == PackageManager.PERMISSION_GRANTED
        binding.badgePermAudio.setText(
            if (audioGranted) R.string.onboarding_perm_granted else R.string.onboarding_perm_needed
        )
        binding.badgePermAudio.alpha = if (audioGranted) 1.0f else 0.75f

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val notifGranted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            binding.badgePermNotifications.setText(
                if (notifGranted) R.string.onboarding_perm_granted else R.string.onboarding_perm_needed
            )
            binding.badgePermNotifications.alpha = if (notifGranted) 1.0f else 0.75f
        }

        val allGranted = missingPermissions().isEmpty()
        binding.btnGrantPermissions.isEnabled = !allGranted
        binding.btnGrantPermissions.setText(
            if (allGranted) R.string.onboarding_all_granted else R.string.onboarding_grant_permissions
        )
    }

    private fun restoreAndFinish(uri: Uri) {
        binding.restoreProgressRow.isVisible = true
        binding.btnRestoreBackup.isEnabled = false
        binding.btnStartFresh.isEnabled = false
        binding.btnGrantPermissions.isEnabled = false

        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    BackupHelper.restoreAdvancedBackup(applicationContext, uri)
                }.isSuccess
            }
            if (ok) {
                completeOnboardingAndLaunchMain()
            } else {
                binding.restoreProgressRow.isVisible = false
                binding.btnRestoreBackup.isEnabled = true
                binding.btnStartFresh.isEnabled = true
                updatePermissionStates()
                Toast.makeText(this@OnboardingActivity, R.string.onboarding_restore_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun completeOnboardingAndLaunchMain() {
        PreferenceHelper.putBoolean(PreferenceKeys.ONBOARDING_COMPLETED, true)
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
        )
        finish()
    }
}
