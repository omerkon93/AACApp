package com.kon.myaacapp.service.backup.onedrive

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.kon.myaacapp.app.MainActivity
import com.kon.myaacapp.app.MyApplication
import kotlinx.coroutines.launch

/**
 * Receives the OAuth 2.0 Authorization Code + PKCE callback from the system browser,
 * exchanges the authorization code via [OneDriveAuthManager], and brings [MainActivity]
 * back to the foreground without recreating it.
 */
class OneDriveOAuthRedirectActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleRedirectIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleRedirectIntent(intent)
    }

    private fun handleRedirectIntent(incoming: Intent?) {
        val callbackUri = incoming?.data?.toString()
        val app = applicationContext as? MyApplication
        if (!callbackUri.isNullOrBlank() && app != null) {
            app.applicationScope.launch {
                app.appContainer.oneDriveAuthManager.handleAuthorizationRedirect(callbackUri)
            }
        }

        val resumeMain = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(resumeMain)
        finish()
    }
}
