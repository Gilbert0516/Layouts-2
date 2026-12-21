package com.dylan.remotepad.feature.controller.layouts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.db.LayoutOrientation
import com.dylan.remotepad.core.data.repo.PadLayoutRepository
import com.dylan.remotepad.core.input.layout.PadLayoutSeeder
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PadLayoutsUiState(
    val loaded: Boolean = false,
    val landscape: List<LayoutListItem> = emptyList(),
    val portrait: List<LayoutListItem> = emptyList(),
    /** 正在看的分頁；手機上永遠是橫向（直向分頁不顯示）。 */
    val tab: LayoutOrientation = LayoutOrientation.LANDSCAPE,
    /** 改名對話框開著時是哪一列。 */
    val renaming: LayoutListItem? = null,
    /** 刪除確認框開著時是哪一列。 */
    val deleting: LayoutListItem? = null,
)

/**
 * 佈局清單頁（19 B2c）：橫直分頁、改名、刪除。
 *
 * 改名直接改資料庫那一列，不經過編輯器：編輯器對內建佈局是「改了就另存副本」，
 * 拿它來改名只會多出一份副本。刪除正在被手柄頁使用的佈局時，手柄頁的佈局觀察者
 * 找不到那個 id 就會退回標準（見 ControllerSessionViewModel.observeLayouts）。
 */
@HiltViewModel
class PadLayoutsViewModel @Inject constructor(
    private val repository: PadLayoutRepository,
    private val seeder: PadLayoutSeeder,
) : ViewModel() {

    private val _uiState = MutableStateFlow(PadLayoutsUiState())
    val uiState: StateFlow<PadLayoutsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            // 從設定直接進來、還沒開過手柄或串流的安裝，資料庫裡可能一列內建佈局都沒有
            runCatching { seeder.seedOrRefresh() }
            repository.observeLayouts().collect { stored ->
                _uiState.update {
                    it.copy(
                        loaded = true,
                        landscape = PadLayoutsLogic.itemsFor(stored, LayoutOrientation.LANDSCAPE),
                        portrait = PadLayoutsLogic.itemsFor(stored, LayoutOrientation.PORTRAIT),
                    )
                }
            }
        }
    }

    fun selectTab(tab: LayoutOrientation) = _uiState.update { it.copy(tab = tab) }

    fun startRename(item: LayoutListItem) {
        if (!item.editable) return
        _uiState.update { it.copy(renaming = item) }
    }

    fun dismissRename() = _uiState.update { it.copy(renaming = null) }

    fun confirmRename(input: String) {
        val target = _uiState.value.renaming ?: return
        // 空白名稱不收也不關框：確認鈕沒有停用態，關掉等於默默吞掉這次操作
        if (PadLayoutsLogic.normalizeName(input) == null) return
        _uiState.update { it.copy(renaming = null) }
        viewModelScope.launch {
            val stored = repository.load(target.id) ?: return@launch
            val updated = PadLayoutsLogic.renamed(stored, input, System.currentTimeMillis()) ?: return@launch
            repository.save(updated)
        }
    }

    fun startDelete(item: LayoutListItem) {
        if (!item.editable) return
        _uiState.update { it.copy(deleting = item) }
    }

    fun dismissDelete() = _uiState.update { it.copy(deleting = null) }

    fun confirmDelete() {
        val target = _uiState.value.deleting ?: return
        _uiState.update { it.copy(deleting = null) }
        if (!target.editable) return
        viewModelScope.launch { repository.delete(target.id) }
    }
}
