package com.reclaim

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.rememberNavController
import com.reclaim.core.designsystem.ui.theme.ReclaimTheme
import com.reclaim.core.enforcement.EnforcementRuntime
import com.reclaim.core.enforcement.service.EnforcementService
import com.reclaim.ui.ReclaimNavHost
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    /**
     * Set when the intervention wall or its fallback notification opens Reclaim.
     *
     * A flow rather than a direct navigation call because `singleTask` means the second arrival lands in
     * [onNewIntent], where there is no composition to navigate from.
     */
    private val pendingEarnTarget = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        pendingEarnTarget.value = intent?.getStringExtra(EnforcementService.EXTRA_EARN_TARGET)
        setContent {
            ReclaimTheme(darkTheme = isSystemInDarkTheme()) {
                val target by pendingEarnTarget.collectAsStateWithLifecycle()
                ReclaimNavHost(
                    nav = rememberNavController(),
                    pendingTarget = target,
                    onTargetHandled = { pendingEarnTarget.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EnforcementService.EXTRA_EARN_TARGET)
            ?.let { pendingEarnTarget.value = it }
    }

    override fun onResume() {
        super.onResume()
        EnforcementRuntime.reclaimUiVisible = true
    }

    override fun onStop() {
        EnforcementRuntime.reclaimUiVisible = false
        super.onStop()
    }
}
