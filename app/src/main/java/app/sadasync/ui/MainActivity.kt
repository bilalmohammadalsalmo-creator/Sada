package app.sadasync.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import app.sadasync.data.LicStatus
import app.sadasync.data.LicenseManager
import app.sadasync.data.AutoUpdater
import app.sadasync.data.UpdateChecker

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { SadaTheme { AdaptiveScale { Root() } } }
    }

    override fun onResume() {
        super.onResume()
        AutoUpdater.uiVisible = true
        AutoUpdater.takeManualInstall()?.let { UpdateChecker.install(this, it) }
    }

    override fun onPause() {
        AutoUpdater.uiVisible = false
        super.onPause()
    }
}

@Composable
private fun Root() {
    val st by LicenseManager.state.collectAsState()
    if (LicenseManager.enforcing && st.status !is LicStatus.Active) SubscriptionScreen(st) else MainScreen()
}
