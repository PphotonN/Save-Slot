package com.saveslot.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.saveslot.app.ui.SaveSlotApp
import com.saveslot.app.ui.theme.SaveSlotTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        // The console face is always dark, so the system bars always need light icons. The default
        // (SystemBarStyle.auto) follows the *system* theme and drew dark icons on the dark shell
        // whenever the phone itself was in light mode.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val container = (application as SaveSlotApplication).container
        setContent {
            SaveSlotTheme {
                SaveSlotApp(container = container)
            }
        }
    }
}
