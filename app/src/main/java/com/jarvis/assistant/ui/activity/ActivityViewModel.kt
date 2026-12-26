package com.jarvis.assistant.ui.activity

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jarvis.assistant.data.execution.ExecutionHistoryRepository
import com.jarvis.assistant.device.control.ControlResultStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn

@OptIn(ExperimentalCoroutinesApi::class)
class ActivityViewModel(
    private val historyRepository: ExecutionHistoryRepository,
) : ViewModel() {

    private val selectedStatus = MutableStateFlow<ControlResultStatus?>(null)

    val uiState: StateFlow<ActivityUiState> = combine(
        selectedStatus.flatMapLatest { filter -> historyRepository.observeHistory(filter) },
        historyRepository.observeCount(),
        selectedStatus,
    ) { entries, totalCount, filter ->
        ActivityUiState(
            entries = entries,
            selectedStatus = filter,
            totalCount = totalCount,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ActivityUiState(),
    )

    fun selectStatusFilter(status: ControlResultStatus?) {
        selectedStatus.value = status
    }

    companion object {
        fun factory(historyRepository: ExecutionHistoryRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ActivityViewModel(historyRepository) as T
                }
            }
    }
}
