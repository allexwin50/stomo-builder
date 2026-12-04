package com.stomo.builder

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.stomo.builder.ui.HomeScreen
import com.stomo.builder.ui.theme.StomoBuilderTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            StomoBuilderTheme {
                HomeScreen()
            }
        }
    }
}
