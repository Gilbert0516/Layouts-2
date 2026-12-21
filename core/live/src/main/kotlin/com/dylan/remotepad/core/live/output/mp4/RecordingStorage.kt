package com.dylan.remotepad.core.live.output.mp4

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException

/**
 * 錄影檔放哪（docs/28 §7.6、§7.9）。只寫一份、寫完不複製：
 *
 * - **API 29 以上**：開錄時就在 `MediaStore`（`Movies/Relaypad`）建一筆 `IS_PENDING = 1` 的項目，
 *   拿它的 FD 交給 `MediaMuxer` 直接寫；收尾時把 `IS_PENDING` 清成 0，相簿與檔案 app 才看得到。
 *   寫到一半當掉留下的是 pending 項目，別的 app 看不到，系統過幾天會自己清掉。
 *   建不了這筆（MediaStore 壞了、外部儲存沒掛上）才退回 app 專屬目錄。
 * - **API 26 到 28**：寫公用目錄要 WRITE_EXTERNAL_STORAGE，我們不要這個權限，只寫 app 專屬的 Movies 目錄。
 *
 * 第三輪是先寫 app 目錄、收尾後複製一份進 MediaStore、原檔不刪：同一支錄影佔兩倍空間，
 * 而且一小時的錄影複製要好幾十秒，還是在呼叫端（引擎）的執行緒上。
 */
internal class RecordingStorage(private val context: Context) {

    fun directory(): File {
        val ext = runCatching { context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) }.getOrNull()
        val dir = ext ?: File(context.filesDir, "movies")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** 不覆蓋既有檔：同名時加 `-1`、`-2`。 */
    fun newFile(baseName: String): File {
        val dir = directory()
        val safe = sanitize(baseName)
        var f = File(dir, "$safe.mp4")
        var n = 1
        while (f.exists()) f = File(dir, "$safe-${n++}.mp4")
        return f
    }

    /**
     * 剩餘空間。app 專屬的外部目錄跟 `Movies/` 在同一個主要外部儲存卷上，所以兩種寫法都看這個。
     */
    fun usableSpace(): Long = runCatching { directory().usableSpace }.getOrDefault(Long.MAX_VALUE)

    /**
     * 開一個寫入目標，`MediaMuxer` 已經建好。API 29 以上先試 MediaStore，不行再退回 app 目錄。
     *
     * @throws IOException 兩種都開不了
     */
    fun open(baseName: String): RecordingTarget {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            openMediaStore(baseName)?.let { return it }
        }
        val file = newFile(baseName)
        val muxer = try {
            MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } catch (e: Exception) {
            file.delete()
            throw IOException("開不了錄影檔：${e.javaClass.simpleName}", e)
        }
        return FileTarget(muxer, file)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun openMediaStore(baseName: String): RecordingTarget? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "${sanitize(baseName)}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$ALBUM")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = try {
            resolver.insert(collection, values)
        } catch (e: Exception) {
            Log.w(TAG, "建不了相簿項目，改寫 app 目錄：${e.javaClass.simpleName}")
            null
        } ?: return null
        var pfd: ParcelFileDescriptor? = null
        return try {
            // MediaMuxer 收尾要回頭改 moov 與 mdat 的大小，FD 一定要可以 seek、可讀寫（"rw"，不是 "w"）
            pfd = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("openFileDescriptor 回 null")
            val muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            MediaStoreTarget(muxer, resolver, uri, pfd)
        } catch (e: Exception) {
            Log.w(TAG, "相簿項目開不了寫入，改寫 app 目錄：${e.javaClass.simpleName}")
            runCatching { pfd?.close() }
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    companion object {
        private const val TAG = "RelaypadRecorder"
        const val ALBUM = "Relaypad"

        /** 檔名只留安全的字元；其餘換成底線（使用者不會自己取名，這裡防的是呼叫端帶進奇怪字元）。 */
        fun sanitize(baseName: String): String {
            val s = baseName.trim().map { c ->
                if (c.isLetterOrDigit() || c == '-' || c == '_' || c == '.' || c == ' ') c else '_'
            }.joinToString("").trim('.', ' ')
            return s.ifEmpty { "Relaypad" }.take(100)
        }
    }
}

/** 收尾後的檔案資訊。 */
internal class CommittedRecording(val path: String?, val contentUri: String?, val sizeBytes: Long)

/**
 * 一次錄影（或一次回放存檔）寫到哪裡。[muxer] 由 [Mp4FileWriter] 用，它 release 之後才可以呼叫
 * [commit] 或 [discard]（兩者擇一、只呼叫一次）。
 */
internal sealed class RecordingTarget(val muxer: MediaMuxer) {

    /** 收尾成功：讓檔案對外可見（MediaStore 清掉 pending）並回傳它在哪、多大。 */
    abstract fun commit(): CommittedRecording?

    abstract fun discard()
}

private class FileTarget(muxer: MediaMuxer, private val file: File) : RecordingTarget(muxer) {

    override fun commit(): CommittedRecording = CommittedRecording(file.absolutePath, null, file.length())

    override fun discard() {
        file.delete()
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
private class MediaStoreTarget(
    muxer: MediaMuxer,
    private val resolver: ContentResolver,
    private val uri: Uri,
    private val pfd: ParcelFileDescriptor,
) : RecordingTarget(muxer) {

    override fun commit(): CommittedRecording {
        val size = runCatching { pfd.statSize }.getOrDefault(-1L)
        runCatching { pfd.close() }
        val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
        val published = runCatching { resolver.update(uri, values, null, null) > 0 }.getOrDefault(false)
        // 清不掉 pending 時檔案還在、自己這個 app 仍然打得開（項目是我們建的），只是相簿暫時看不到：
        // 照樣回傳 URI，不要把整支錄影當失敗丟掉
        if (!published) Log.w(TAG, "相簿項目的 IS_PENDING 清不掉")
        return CommittedRecording(queryPath(), uri.toString(), if (size >= 0) size else querySize())
    }

    override fun discard() {
        runCatching { pfd.close() }
        runCatching { resolver.delete(uri, null, null) }
    }

    /** MediaStore 回報的實際路徑（DATA 欄位在 29 起標成 deprecated，但讀得到；讀不到回 null）。 */
    @Suppress("DEPRECATION")
    private fun queryPath(): String? = runCatching {
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull()

    private fun querySize(): Long = runCatching {
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }.getOrNull() ?: 0L

    private companion object {
        const val TAG = "RelaypadRecorder"
    }
}
