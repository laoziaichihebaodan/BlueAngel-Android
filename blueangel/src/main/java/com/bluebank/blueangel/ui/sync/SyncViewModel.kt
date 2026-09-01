package com.bluebank.blueangel.ui.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.sync.SyncManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SyncViewModel @Inject constructor(
    private val syncManager: SyncManager,
    connectionManager: ConnectionManager,
) : ViewModel() {

    val syncState = syncManager.state
    val lastSuccessfulSyncAt = syncManager.lastSuccessfulSyncAt
    val connectionState = connectionManager.state

    fun syncNow() {
        viewModelScope.launch { if (!syncManager.syncAll()) Unit }
    }
}

