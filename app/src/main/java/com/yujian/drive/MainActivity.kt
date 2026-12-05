package com.yujian.drive

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yujian.drive.navigation.YujianApp
import com.yujian.drive.service.TripRecorderService
import com.yujian.drive.ui.theme.YujianTheme

class MainActivity : ComponentActivity() {
    private var pendingTripId by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pendingTripId = intent?.getStringExtra(TripRecorderService.EXTRA_TRIP_ID)
        val container = (application as YujianApplication).container
        setContent {
            YujianTheme {
                YujianApp(
                    container = container,
                    initialTripId = pendingTripId,
                    onInitialTripConsumed = { pendingTripId = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingTripId = intent.getStringExtra(TripRecorderService.EXTRA_TRIP_ID)
    }
}
