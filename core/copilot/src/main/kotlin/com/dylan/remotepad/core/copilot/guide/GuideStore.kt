package com.dylan.remotepad.core.copilot.guide

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 本機攻略庫（docs/23/08 §3.6）：`filesDir/copilot/guides/<id>.json` ＋ `index.json`。
 *
 * - 所有 IO 在 [Dispatchers.IO]、用 [Mutex] 串行化；寫檔先寫 `.tmp` 再改名，寫到一半被殺不會留下半份。
 * - 超過 [MAX_GUIDES] 份刪 `updatedAt` 最舊的（釘選 v2 再說）。
 * - 壞檔跳過不炸；index.json 壞了就掃目錄重建。
 * - 不含畫面與 key；filesDir 已被既有備份規則整個排除。
 */
@Singleton
class GuideStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val dir = File(context.filesDir, "copilot/guides")
    private val indexFile = File(dir, INDEX_FILE)
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loaded = false

    private val _summaries = MutableStateFlow<List<GuideSummary>>(emptyList())

    /** 依 updatedAt 由新到舊。 */
    val summaries: StateFlow<List<GuideSummary>> = _summaries.asStateFlow()

    init {
        scope.launch { mutex.withLock { ensureLoaded() } }
    }

    suspend fun load(id: String): Guide? = io {
        val file = guideFile(id) ?: return@io null
        if (!file.isFile) return@io null
        try {
            GuideJson.decodeFromString(file.readText())
        } catch (e: Exception) {
            Log.w(TAG, "load $id failed", e)
            null
        }
    }

    suspend fun save(guide: Guide) = io {
        ensureLoaded()
        val file = guideFile(guide.id) ?: return@io
        dir.mkdirs()
        writeAtomic(file, GuideJson.encodeToString(guide))
        val list = (_summaries.value.filter { it.id != guide.id } + guide.toSummary())
            .sortedByDescending { it.updatedAt }
        val kept = list.take(MAX_GUIDES)
        list.drop(MAX_GUIDES).forEach { guideFile(it.id)?.delete() }
        writeIndex(kept)
    }

    suspend fun delete(id: String) = io {
        ensureLoaded()
        guideFile(id)?.delete()
        writeIndex(_summaries.value.filter { it.id != id })
    }

    suspend fun clear() = io {
        dir.listFiles()?.forEach { it.delete() }
        loaded = true
        _summaries.value = emptyList()
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { mutex.withLock { block() } }

    /** 只在持鎖時呼叫。 */
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        _summaries.value = readIndex()
    }

    private fun readIndex(): List<GuideSummary> {
        if (!dir.isDirectory) return emptyList()
        val fromIndex = try {
            if (indexFile.isFile) GuideJson.decodeIndexFromString(indexFile.readText()) else null
        } catch (e: Exception) {
            Log.w(TAG, "read index failed", e)
            null
        }
        if (fromIndex != null) return fromIndex.sortedByDescending { it.updatedAt }
        // 索引不見或壞了：掃目錄重建
        val rebuilt = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") && f.name != INDEX_FILE }
            .orEmpty()
            .mapNotNull { f ->
                try {
                    GuideJson.decodeFromString(f.readText())?.toSummary()
                } catch (_: Exception) {
                    null
                }
            }
            .sortedByDescending { it.updatedAt }
        runCatching { writeIndex(rebuilt) }
        return rebuilt
    }

    private fun writeIndex(list: List<GuideSummary>) {
        dir.mkdirs()
        writeAtomic(indexFile, GuideJson.encodeIndex(list).toString())
        _summaries.value = list
    }

    private fun writeAtomic(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) {
                target.writeText(text)
                tmp.delete()
            }
        }
    }

    /** id 只接受 UUID 形狀的字元，防止路徑穿越。 */
    private fun guideFile(id: String): File? =
        if (id.isNotEmpty() && id.all { it.isLetterOrDigit() || it == '-' }) File(dir, "$id.json") else null

    companion object {
        const val MAX_GUIDES: Int = 50
        private const val TAG = "GuideStore"
        private const val INDEX_FILE = "index.json"
    }
}
