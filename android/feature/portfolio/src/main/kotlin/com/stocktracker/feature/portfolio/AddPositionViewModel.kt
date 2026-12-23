package com.stocktracker.feature.portfolio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.stocktracker.core.data.PositionRepository
import com.stocktracker.core.data.sync.SyncCoordinator
import com.stocktracker.core.data.sync.SyncTarget
import com.stocktracker.core.model.Position
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class AddPositionViewModel @Inject constructor(
    private val positionRepository: PositionRepository,
    private val syncCoordinator: SyncCoordinator,
) : ViewModel() {

    /** Saves [trade] as a new lot; its id is replaced, so a copied trade never overwrites its original. */
    fun addPosition(portfolioId: String, trade: Position, onDone: () -> Unit) {
        viewModelScope.launch {
            positionRepository.upsert(portfolioId, trade.copy(id = UUID.randomUUID().toString(), ticker = trade.ticker.uppercase()))
            syncCoordinator.enqueuePush(portfolioId, SyncTarget.POSITIONS)
            onDone()
        }
    }
}
