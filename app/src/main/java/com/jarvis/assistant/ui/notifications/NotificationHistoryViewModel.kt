package com.jarvis.assistant.ui.notifications

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.access.NotificationAccessSnapshot
import com.jarvis.assistant.notifications.data.NotificationHistoryRepository
import com.jarvis.assistant.notifications.model.AppNotificationRule
import com.jarvis.assistant.notifications.model.NotificationGlobalSettings
import com.jarvis.assistant.notifications.model.NotificationHistoryRecord
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NotificationHistoryUiState(
    val records: List<NotificationHistoryRecord> = emptyList(),
    val appFilterOptions: List<Pair<String, String>> = emptyList(),
    val selectedPackageFilter: String? = null,
    val searchQuery: String = "",
    val accessSnapshot: NotificationAccessSnapshot = NotificationAccessSnapshot(),
    val globalSettings: NotificationGlobalSettings = NotificationGlobalSettings(),
    val rulesByPackage: Map<String, AppNotificationRule> = emptyMap(),
    val showClearConfirmDialog: Boolean = false,
    val isClearing: Boolean = false,
    val statusMessage: String? = null,
    val available: Boolean = false,
)

private data class HistoryFilterState(
    val selectedPackageFilter: String? = null,
    val searchQuery: String = "",
    val showClearConfirmDialog: Boolean = false,
    val isClearing: Boolean = false,
    val statusMessage: String? = null,
)

class NotificationHistoryViewModel(
    private val historyRepository: NotificationHistoryRepository?,
    private val preferencesRepository: NotificationPreferencesRepository?,
    private val accessChecker: NotificationAccessChecker?,
) : ViewModel() {

    private val filterState = MutableStateFlow(HistoryFilterState())

    private val rawRecordsFlow = historyRepository?.observeHistory(NotificationHistoryRepository.MAX_HISTORY_ROWS)
        ?: flowOf(emptyList())
    private val globalFlow = preferencesRepository?.globalSettings
        ?: flowOf(NotificationGlobalSettings())
    private val rulesFlow = preferencesRepository?.appRules
        ?: flowOf(emptyMap())
    private val accessFlow = accessChecker?.snapshot
        ?: flowOf(NotificationAccessSnapshot())

    val uiState: StateFlow<NotificationHistoryUiState> = combine(
        rawRecordsFlow,
        globalFlow,
        rulesFlow,
        accessFlow,
        filterState,
    ) { records, global, rules, access, filter ->
        val apps = records
            .map { it.packageName to it.appLabel.ifBlank { it.packageName } }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }

        val q = filter.searchQuery.trim().lowercase()
        val filtered = records.filter { rec ->
            val pkgMatches = filter.selectedPackageFilter == null || rec.packageName == filter.selectedPackageFilter
            val queryMatches = q.isEmpty() ||
                rec.appLabel.lowercase().contains(q) ||
                rec.packageName.lowercase().contains(q) ||
                (rec.title?.lowercase()?.contains(q) == true) ||
                (rec.body?.lowercase()?.contains(q) == true)
            pkgMatches && queryMatches
        }

        NotificationHistoryUiState(
            records = filtered,
            appFilterOptions = apps,
            selectedPackageFilter = filter.selectedPackageFilter,
            searchQuery = filter.searchQuery,
            accessSnapshot = access,
            globalSettings = global,
            rulesByPackage = rules,
            showClearConfirmDialog = filter.showClearConfirmDialog,
            isClearing = filter.isClearing,
            statusMessage = filter.statusMessage,
            available = historyRepository != null,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = NotificationHistoryUiState(
            accessSnapshot = accessChecker?.snapshot?.value ?: NotificationAccessSnapshot(),
            globalSettings = preferencesRepository?.currentGlobalSettings() ?: NotificationGlobalSettings(),
            rulesByPackage = preferencesRepository?.currentAppRules() ?: emptyMap(),
            available = historyRepository != null,
        ),
    )

    fun refresh() {
        accessChecker?.refresh()
        historyRepository?.let { repo ->
            viewModelScope.launch {
                repo.enforceRetentionAndCap()
            }
        }
    }

    fun updateSearchQuery(query: String) {
        filterState.update { it.copy(searchQuery = query) }
    }

    fun selectPackageFilter(packageName: String?) {
        filterState.update { it.copy(selectedPackageFilter = packageName) }
    }

    fun openClearConfirmDialog() {
        filterState.update { it.copy(showClearConfirmDialog = true) }
    }

    fun dismissClearConfirmDialog() {
        filterState.update { it.copy(showClearConfirmDialog = false) }
    }

    fun confirmClearAllHistory() {
        val repo = historyRepository ?: return
        filterState.update { it.copy(showClearConfirmDialog = false, isClearing = true) }
        viewModelScope.launch {
            try {
                repo.clearAllHistory()
                filterState.update {
                    it.copy(
                        isClearing = false,
                        selectedPackageFilter = null,
                        statusMessage = "Notification history and Keystore encryption keys cleared.",
                    )
                }
            } catch (t: Throwable) {
                filterState.update {
                    it.copy(
                        isClearing = false,
                        statusMessage = "Failed to clear history: ${t.message ?: t.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    companion object {
        fun factory(
            historyRepository: NotificationHistoryRepository?,
            preferencesRepository: NotificationPreferencesRepository?,
            accessChecker: NotificationAccessChecker?,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return NotificationHistoryViewModel(
                    historyRepository = historyRepository,
                    preferencesRepository = preferencesRepository,
                    accessChecker = accessChecker,
                ) as T
            }
        }
    }
}
