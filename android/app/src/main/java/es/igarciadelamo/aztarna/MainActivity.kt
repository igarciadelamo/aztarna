package es.igarciadelamo.aztarna

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import es.igarciadelamo.aztarna.core.ui.theme.AztarnaTheme
import es.igarciadelamo.aztarna.feature.home.presentation.HomeScreen
import es.igarciadelamo.aztarna.feature.settings.presentation.NightVisionViewModel

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is dark only, so the system bars are dark with light icons on every API level;
        // the default would leave a white navigation bar under a black screen.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            // The theme is applied here, above the screen, so night vision repaints everything;
            // HomeScreen toggles it through the same DataStore value.
            val nightVision by hiltViewModel<NightVisionViewModel>()
                .enabled
                .collectAsStateWithLifecycle()

            AztarnaTheme(nightVision = nightVision) {
                // A Surface, so text inside any screen inherits the theme's content colour instead
                // of the platform default black.
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                ) {
                    HomeScreen()
                }
            }
        }
    }
}
