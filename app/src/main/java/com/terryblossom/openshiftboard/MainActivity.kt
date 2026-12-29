package com.terryblossom.openshiftboard

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.terryblossom.openshiftboard.ui.ShiftBoardRoot
import com.terryblossom.openshiftboard.ui.theme.OpenShiftBoardTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            OpenShiftBoardTheme {
                ShiftBoardRoot()
            }
        }
    }
}
