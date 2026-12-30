package es.igarciadelamo.aztarna

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dagger.hilt.android.AndroidEntryPoint
import es.igarciadelamo.aztarna.core.ui.theme.AztarnaTheme
import es.igarciadelamo.aztarna.feature.home.presentation.HomeScreen

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AztarnaTheme {
                HomeScreen()
            }
        }
    }
}
