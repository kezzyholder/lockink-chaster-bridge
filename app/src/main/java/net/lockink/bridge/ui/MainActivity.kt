package net.lockink.bridge.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.lockink.bridge.R
import net.lockink.bridge.ble.PodConnection
import net.lockink.bridge.chaster.ChasterApi
import net.lockink.bridge.chaster.ChasterRepository
import net.lockink.bridge.config.Settings
import net.lockink.bridge.databinding.ActivityMainBinding
import net.lockink.bridge.oauth.ChasterOAuth

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var settings: Settings

    private val green = Color.parseColor("#388E3C")
    private val red = Color.parseColor("#D32F2F")
    private val amber = Color.parseColor("#F9A825")

    private val connectionListener: (Boolean) -> Unit = { connected ->
        runOnUiThread { updateConnectIndicator(connected) }
    }

    private var infoJob: Job? = null
    private var countdownJob: Job? = null
    private var currentState: ChasterRepository.LockState? = null
    private var accountName: String? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        settings = Settings(this)

        requestRuntimePermissions()
        updateLoginState()

        binding.loginButton.setOnClickListener { startLogin() }
        binding.logoutButton.setOnClickListener {
            settings.clearSession()
            accountName = null
            updateLoginState()
            toast("Logged out")
        }

        binding.settingsButton.setOnClickListener { showSettingsDialog() }

        binding.unlockButton.setOnClickListener { unlockPod() }

        binding.connectRow.setOnClickListener { connectPod() }
    }

    /** Advanced settings (developer token, lock ID, unlock voltage) in a dialog. */
    private fun showSettingsDialog() {
        val dlg = net.lockink.bridge.databinding.DialogSettingsBinding.inflate(layoutInflater)
        dlg.tokenInput.setText(settings.chasterToken)
        dlg.lockIdInput.setText(settings.lockId)
        dlg.voltageInput.setText(settings.unlockVoltage.toString())
        dlg.autoLockSlider.value = settings.autoLockSec.toFloat()
        dlg.autoLockLabel.text = getString(R.string.hint_autolock, settings.autoLockSec)
        dlg.autoLockSlider.addOnChangeListener { _, value, _ ->
            dlg.autoLockLabel.text = getString(R.string.hint_autolock, value.toInt())
        }

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.btn_settings)
            .setView(dlg.root)
            .setPositiveButton(R.string.btn_save) { _, _ ->
                settings.chasterToken = dlg.tokenInput.text?.toString()?.trim().orEmpty()
                settings.lockId = dlg.lockIdInput.text?.toString()?.trim().orEmpty()
                settings.unlockVoltage = dlg.voltageInput.text?.toString()?.toIntOrNull() ?: 0
                settings.autoLockSec = dlg.autoLockSlider.value.toInt()
                toast("Saved")
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ unlock

    /** Open the pod, but only while the Chaster lock is unlocked or hygiene-open. */
    private fun unlockPod() {
        if (!settings.isLoggedIn) { toast(getString(R.string.unlock_need_login)); return }

        val state = currentState
        if (state == ChasterRepository.LockState.LOCKED) {
            toast(getString(R.string.unlock_blocked_locked)); return
        }

        setStatus("Opening pod…")
        binding.unlockButton.isEnabled = false
        lifecycleScope.launch {
            // Re-check the live state so we don't open a lock that just re-locked.
            val liveState = withContext(Dispatchers.IO) { fetchState() }
            if (liveState == ChasterRepository.LockState.LOCKED) {
                setStatus("Lock is locked — not opening.")
                toast(getString(R.string.unlock_blocked_locked))
                binding.unlockButton.isEnabled = true
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                PodConnection.open(applicationContext, settings).first
            }
            setStatus(result)
            updateConnectIndicator(PodConnection.isConnected)
            binding.unlockButton.isEnabled = true
            startCountdown()
        }
    }

    /** Show a visual countdown over the Unlock button until the pod auto-locks. */
    private fun startCountdown() {
        countdownJob?.cancel()
        countdownJob = lifecycleScope.launch {
            var remaining = settings.autoLockSec
            binding.countdownText.visibility = View.VISIBLE
            while (remaining > 0) {
                binding.countdownText.text = getString(R.string.countdown_label, remaining)
                kotlinx.coroutines.delay(1_000)
                remaining--
            }
            binding.countdownText.visibility = View.GONE
        }
    }

    private suspend fun fetchState(): ChasterRepository.LockState? {
        val repo = ChasterRepository(ChasterApi.create(settings))
        // No active (or configured) lock → unlocked.
        val lockId = repo.resolveLockId(settings.lockId.ifBlank { null })
            ?: ChasterRepository.noLockInfo().let {
                runOnUiThread { applyLockInfo(it) }
                return it.state
            }
        val info = repo.fetchLockInfo(lockId) ?: return currentState
        runOnUiThread { applyLockInfo(info) }
        return info.state
    }

    override fun onResume() {
        super.onResume()
        updateLoginState() // reflect a session created by AuthActivity
        refreshAccountName()
        PodConnection.addListener(connectionListener)
        updateConnectIndicator(PodConnection.isConnected)
        startInfoRefresh()
    }

    override fun onPause() {
        super.onPause()
        PodConnection.removeListener(connectionListener)
        infoJob?.cancel()
        countdownJob?.cancel()
    }

    // ------------------------------------------------------------- pod connect

    private fun connectPod() {
        binding.connectLabel.setText(R.string.pod_connecting)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) {
                PodConnection.connect(applicationContext, settings)
            }
            updateConnectIndicator(PodConnection.isConnected)
            if (!PodConnection.isConnected) toast(result)
        }
    }

    private fun updateConnectIndicator(connected: Boolean) {
        binding.connectDot.setTextColor(if (connected) green else red)
        binding.connectLabel.setText(
            if (connected) R.string.pod_connected else R.string.pod_disconnected
        )
    }

    // ------------------------------------------------------------ chaster info

    /** Refresh lock info + state indicator now, and every 15s while visible. */
    private fun startInfoRefresh() {
        infoJob?.cancel()
        if (!settings.isLoggedIn) return
        infoJob = lifecycleScope.launch {
            while (true) {
                val info = withContext(Dispatchers.IO) {
                    val repo = ChasterRepository(ChasterApi.create(settings))
                    // No active (or configured) lock → treat as unlocked.
                    val lockId = repo.resolveLockId(settings.lockId.ifBlank { null })
                        ?: return@withContext ChasterRepository.noLockInfo()
                    repo.fetchLockInfo(lockId)
                }
                if (info != null) applyLockInfo(info)
                kotlinx.coroutines.delay(15_000)
            }
        }
    }

    private fun applyLockInfo(info: ChasterRepository.LockInfo) {
        // Fallback for the signed-in line if /auth/profile didn't return a name.
        if (accountName == null && info.username != null) {
            accountName = info.username
            updateLoginState()
        }
        binding.infoAccount.text = "Account: ${info.username ?: "—"}"
        binding.infoLock.text = "Lock: ${info.lockName ?: "—"}"
        binding.infoTime.text = "Time remaining: ${info.remaining}"
        binding.infoKeyholder.text = "Keyholder: ${info.keyholder}"

        val (res, color) = when (info.state) {
            ChasterRepository.LockState.UNLOCKED -> R.string.state_unlocked to green
            ChasterRepository.LockState.HYGIENE_OPEN -> R.string.state_hygiene to amber
            ChasterRepository.LockState.LOCKED -> R.string.state_locked to red
        }
        binding.lockStateBig.setText(res)
        binding.lockStateBig.setTextColor(color)

        // Enable Unlock only while the lock is open/hygiene; gray it out when locked.
        binding.unlockButton.isEnabled = info.state != ChasterRepository.LockState.LOCKED

        // When the lock goes back to Locked, drop the pod connection 5s later.
        val prev = currentState
        if (prev != null && prev != ChasterRepository.LockState.LOCKED &&
            info.state == ChasterRepository.LockState.LOCKED
        ) {
            PodConnection.disconnectAfter(5)
        }
        currentState = info.state
    }

    // ------------------------------------------------------------------- OAuth

    private fun startLogin() {
        if (!ChasterOAuth.isConfigured) {
            toast(getString(net.lockink.bridge.R.string.login_not_configured))
            return
        }
        val state = ChasterOAuth.randomState()
        settings.oauthState = state
        val url = ChasterOAuth.buildAuthUrl(state)
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url.toString())))
        } catch (e: Exception) {
            toast("No browser available to sign in")
        }
    }

    private fun updateLoginState() {
        val signedIn = settings.isLoggedIn
        binding.loginButton.visibility = if (signedIn) View.GONE else View.VISIBLE
        binding.logoutButton.visibility = if (signedIn) View.VISIBLE else View.GONE
        binding.loginStatus.text = when {
            !signedIn -> getString(R.string.login_signed_out)
            accountName != null -> getString(R.string.login_signed_in_as, accountName)
            else -> getString(R.string.login_signed_in)
        }
    }

    /** Fetch the signed-in account's username and show it in the status line. */
    private fun refreshAccountName() {
        if (!settings.isLoggedIn) { accountName = null; return }
        lifecycleScope.launch {
            val name = withContext(Dispatchers.IO) {
                ChasterRepository(ChasterApi.create(settings)).fetchAccountName()
            }
            if (name != null) { accountName = name; updateLoginState() }
        }
    }

    // -------------------------------------------------------------------- state

    private fun setStatus(text: String) {
        binding.statusText.text = text
        binding.statusText.visibility = View.VISIBLE
    }
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun requestRuntimePermissions() {
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) permissionLauncher.launch(needed.toTypedArray())
    }
}
