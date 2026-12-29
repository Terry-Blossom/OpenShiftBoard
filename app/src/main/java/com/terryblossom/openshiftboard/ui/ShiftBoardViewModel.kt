package com.terryblossom.openshiftboard.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.terryblossom.openshiftboard.ShiftBoardApp
import com.terryblossom.openshiftboard.data.ImportResult
import com.terryblossom.openshiftboard.data.ShiftEntity
import com.terryblossom.openshiftboard.data.ShiftRepository
import com.terryblossom.openshiftboard.data.ShiftWithWorkplace
import com.terryblossom.openshiftboard.data.WorkplaceEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.YearMonth

@OptIn(ExperimentalCoroutinesApi::class)
class ShiftBoardViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = ShiftRepository((application as ShiftBoardApp).database)

    private val _calendarMonth = MutableStateFlow(YearMonth.now())
    val calendarMonth: StateFlow<YearMonth> = _calendarMonth.asStateFlow()

    val workplaces: StateFlow<List<WorkplaceEntity>> = repository.observeWorkplaces()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val calendarShifts: StateFlow<List<ShiftWithWorkplace>> =
        _calendarMonth.flatMapLatest { month ->
            repository.observeShiftsBetween(
                month.atDay(1).toEpochDay(),
                month.plusMonths(1).atDay(1).toEpochDay(),
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _salaryMonth = MutableStateFlow(YearMonth.now())
    val salaryMonth: StateFlow<YearMonth> = _salaryMonth.asStateFlow()

    private val _salaryWorkplaceFilter = MutableStateFlow<Long?>(null)
    val salaryWorkplaceFilter: StateFlow<Long?> = _salaryWorkplaceFilter.asStateFlow()

    val salaryShifts: StateFlow<List<ShiftWithWorkplace>> =
        _salaryMonth.flatMapLatest { month ->
            repository.observeShiftsBetween(
                month.atDay(1).toEpochDay(),
                month.plusMonths(1).atDay(1).toEpochDay(),
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun previousCalendarMonth() = _calendarMonth.update { it.minusMonths(1) }

    fun nextCalendarMonth() = _calendarMonth.update { it.plusMonths(1) }

    fun goToCurrentCalendarMonth() {
        _calendarMonth.value = YearMonth.now()
    }

    fun previousSalaryMonth() = _salaryMonth.update { it.minusMonths(1) }

    fun nextSalaryMonth() = _salaryMonth.update { it.plusMonths(1) }

    fun setSalaryWorkplaceFilter(workplaceId: Long?) {
        _salaryWorkplaceFilter.value = workplaceId
    }

    fun addShift(shift: ShiftEntity) = viewModelScope.launch { repository.addShift(shift) }

    fun updateShift(shift: ShiftEntity) = viewModelScope.launch { repository.updateShift(shift) }

    fun deleteShift(shift: ShiftEntity) = viewModelScope.launch { repository.deleteShift(shift) }

    fun addWorkplace(workplace: WorkplaceEntity, onDone: (() -> Unit)? = null) = viewModelScope.launch {
        repository.addWorkplace(workplace)
        onDone?.invoke()
    }

    fun updateWorkplace(workplace: WorkplaceEntity, onDone: (() -> Unit)? = null) = viewModelScope.launch {
        repository.updateWorkplace(workplace)
        onDone?.invoke()
    }

    fun deleteWorkplace(workplace: WorkplaceEntity) = viewModelScope.launch {
        repository.deleteWorkplace(workplace)
        if (_salaryWorkplaceFilter.value == workplace.id) {
            _salaryWorkplaceFilter.value = null
        }
    }

    suspend fun exportCsv(): String = repository.exportCsv()

    suspend fun importCsv(text: String): ImportResult = repository.importCsv(text)
}
