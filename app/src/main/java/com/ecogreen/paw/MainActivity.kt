package com.ecogreen.paw

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ecogreen.paw.ui.PawApp
import com.ecogreen.paw.ui.PawTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PawTheme {
                val vm: PawViewModel = viewModel()
                PawApp(vm)
            }
        }
    }
}
