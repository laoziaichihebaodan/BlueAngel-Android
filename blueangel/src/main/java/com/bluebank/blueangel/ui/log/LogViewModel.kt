package com.bluebank.blueangel.ui.log

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluebank.blueangel.data.db.LogEntryDao
import com.bluebank.blueangel.data.db.LogEntryEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LogViewModel @Inject constructor(
    private val logDao: LogEntryDao,
) : ViewModel() {

    private val _category = MutableStateFlow<LogEntryEntity.Category?>(null)
    val category: StateFlow<LogEntryEntity.Category?> = _category

    val logs = _category.flatMapLatest { category ->
        if (category == null) logDao.observeRecent() else logDao.observeByCategory(category)
    }

    fun setCategory(category: LogEntryEntity.Category?) {
        _category.value = category
    }

    fun clear() {
        viewModelScope.launch { logDao.deleteAll() }
    }
}
