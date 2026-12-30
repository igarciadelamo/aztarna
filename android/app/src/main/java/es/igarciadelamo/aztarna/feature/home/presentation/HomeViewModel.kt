package es.igarciadelamo.aztarna.feature.home.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import es.igarciadelamo.aztarna.core.data.ForecastRepository
import es.igarciadelamo.aztarna.core.data.HomeUiState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: ForecastRepository,
) : ViewModel() {

    val state: StateFlow<HomeUiState> = repository.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState.Loading)

    init {
        syncIfNeeded()
    }

    /** Pull to refresh, and the retry button in the error and stale notices. */
    fun refresh() {
        viewModelScope.launch { repository.refresh() }
    }

    private fun syncIfNeeded() {
        viewModelScope.launch { repository.refreshIfNeeded() }
    }
}
