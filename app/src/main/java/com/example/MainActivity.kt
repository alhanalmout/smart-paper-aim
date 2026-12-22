package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.auth.AuthScreen
import com.example.auth.MISSING_FIREBASE_CONFIG_MESSAGE
import com.example.auth.MISSING_WEB_CLIENT_ID_MESSAGE
import com.example.auth.authStateFlow
import com.example.auth.getFirebaseAuthOrNull
import com.example.ui.SmartPaperApp
import com.example.ui.screens.OfflineMonitorScreen
import com.example.ui.theme.SmartPaperTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent BEFORE Compose UI, ViewModels, or Firebase calls.
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            SmartPaperTheme {
                AppContent()
            }
        }
    }
}

@Composable
private fun AppContent() {
    val context = LocalContext.current
    val auth = remember(context) { getFirebaseAuthOrNull(context) }
    var showOfflineMonitor by remember { mutableStateOf(false) }

    if (showOfflineMonitor) {
        OfflineMonitorScreen(
            configurationMessage = if (auth == null) {
                MISSING_FIREBASE_CONFIG_MESSAGE
            } else {
                MISSING_WEB_CLIENT_ID_MESSAGE
            },
            onBack = { showOfflineMonitor = false }
        )
        return
    }

    if (auth == null) {
        AuthScreen(
            onAuthSuccess = {},
            configurationWarning = MISSING_FIREBASE_CONFIG_MESSAGE,
            onOpenOfflineMonitor = { showOfflineMonitor = true }
        )
        return
    }

    val currentUser by auth.authStateFlow().collectAsStateWithLifecycle(initialValue = auth.currentUser)
    val user = currentUser

    if (user == null) {
        AuthScreen(
            onAuthSuccess = {},
            onOpenOfflineMonitor = { showOfflineMonitor = true }
        )
    } else {
        key(user.uid) {
            SmartPaperApp(currentUserId = user.uid)
        }
    }
}
