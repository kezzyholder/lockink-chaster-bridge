package net.lockink.bridge.oauth

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.lockink.bridge.config.Settings
import net.lockink.bridge.ui.MainActivity

/**
 * Receives the OAuth redirect (lockinkbridge://auth?code=...&state=...),
 * validates state, exchanges the code for tokens, stores them, and returns
 * to MainActivity.
 */
class AuthActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val data = intent?.data
        val settings = Settings(this)

        if (data == null) { finishToMain(); return }

        val error = data.getQueryParameter("error")
        if (error != null) {
            toast("Login failed: $error")
            finishToMain(); return
        }

        val code = data.getQueryParameter("code")
        val state = data.getQueryParameter("state")
        if (code.isNullOrBlank()) { finishToMain(); return }
        if (state.isNullOrBlank() || state != settings.oauthState) {
            toast("Login failed: state mismatch")
            finishToMain(); return
        }

        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val tokens = ChasterOAuth.exchangeCode(code, settings.codeVerifier)
                    ChasterOAuth.store(settings, tokens)
                    settings.oauthState = ""
                    settings.codeVerifier = ""
                    true
                } catch (e: Exception) {
                    false
                }
            }
            toast(if (ok) "Signed in to Chaster" else "Could not complete sign-in")
            finishToMain()
        }
    }

    private fun finishToMain() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
