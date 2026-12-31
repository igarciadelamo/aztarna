package es.igarciadelamo.aztarna.feature.settings.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import es.igarciadelamo.aztarna.core.datastore.SettingsDataSource
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Owns the night-vision switch. It lives outside the Home ViewModel because the theme is applied in
 * the activity, above the screen: reading it from the same DataStore keeps both in sync.
 */
@HiltViewModel
class NightVisionViewModel @Inject constructor(
    private val settings: SettingsDataSource,
) : ViewModel() {

    val enabled: StateFlow<Boolean> = settings.nightVision
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun toggle() {
        viewModelScope.launch {
            settings.setNightVision(!settings.nightVision.first())
        }
    }
}
