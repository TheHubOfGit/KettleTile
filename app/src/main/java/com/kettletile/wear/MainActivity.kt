package com.kettletile.wear

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.kettletile.wear.kettle.KettleController
import com.kettletile.wear.kettle.KettlePrefs
import com.kettletile.wear.ui.KettleKeyScreen
import com.kettletile.wear.ui.KettleScreen
import com.kettletile.wear.ui.KettleSettingsScreen
import com.kettletile.wear.ui.KettleTheme
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        lifecycleScope.launch {
            combine(KettleController.state, KettlePrefs.state) { k, s ->
                k.heating && s.keepScreenOn
            }.collect { keepOn ->
                if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        setContent {
            KettleTheme {
                AppScaffold(timeText = {}) {
                    val perms = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestMultiplePermissions(),
                    ) { results ->
                        if (results.values.all { it }) KettleController.refreshIfWatching()
                    }
                    LaunchedEffect(Unit) {
                        val needed = arrayOf(
                            Manifest.permission.BLUETOOTH_SCAN,
                            Manifest.permission.BLUETOOTH_CONNECT,
                        ).filter {
                            ContextCompat.checkSelfPermission(this@MainActivity, it) != PackageManager.PERMISSION_GRANTED
                        }
                        if (needed.isNotEmpty()) perms.launch(needed.toTypedArray())
                    }

                    val nav = rememberSwipeDismissableNavController()
                    SwipeDismissableNavHost(navController = nav, startDestination = "kettle") {
                        composable("kettle") {
                            KettleScreen(onOpenSettings = { nav.navigate("settings") })
                        }
                        composable("settings") {
                            KettleSettingsScreen(
                                onEditKey = { nav.navigate("key") },
                                onKeyCleared = { nav.popBackStack("kettle", inclusive = false) },
                            )
                        }
                        composable("key") {
                            KettleKeyScreen(onSaved = { nav.popBackStack("kettle", inclusive = false) })
                        }
                    }
                }
            }
        }
    }
}
