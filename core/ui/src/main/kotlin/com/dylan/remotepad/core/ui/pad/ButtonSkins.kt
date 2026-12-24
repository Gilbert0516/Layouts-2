package com.dylan.remotepad.core.ui.pad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.dylan.remotepad.core.input.layout.PadControlKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * Gambar kustom untuk tombol virtual. Tiap tombol di tiap layout punya id sendiri (params.skinId),
 * jadi mengganti gambar tidak menimpa layout lain. File: files/button_skins/<id><akhiran>.png
 */
object ButtonSkins {
    private const val MAX_SIDE = 512f

    /** Akhiran kunci untuk gambar bulatan joystick (kunci dasar + KNOB_SUFFIX). */
    const val KNOB_SUFFIX: String = "_KNOB"

    /** Kontrol gabungan: gambar mode D-pad. */
    const val DPAD_SUFFIX: String = "_DPAD"

    /** Kontrol gabungan: gambar tombol ganti mode. */
    const val PILL_SUFFIX: String = "_PILL"

    private val suffixes = listOf("", KNOB_SUFFIX, DPAD_SUFFIX, PILL_SUFFIX)

    fun suffixOf(key: String): String = suffixes.firstOrNull { it.isNotEmpty() && key.endsWith(it) }.orEmpty()

    private val images = mutableStateMapOf<String, ImageBitmap>()
    private var loaded = false

    fun supports(kind: PadControlKind): Boolean = true

    fun get(kind: PadControlKind): ImageBitmap? = images[kind.name]

    /** Ambil gambar berdasarkan kunci (skinKey): nama jenis tombol, atau COMBO_<id> untuk tombol COMBO. */
    fun get(key: String): ImageBitmap? = images[key]

    private fun dir(context: Context): File = File(context.filesDir, "button_skins").also { it.mkdirs() }

    suspend fun load(context: Context) {
        if (loaded) return
        val found = withContext(Dispatchers.IO) {
            val map = HashMap<String, ImageBitmap>()
            dir(context).listFiles()?.forEach { file ->
                val bmp = BitmapFactory.decodeFile(file.absolutePath)
                if (bmp != null) map[file.nameWithoutExtension] = bmp.asImageBitmap()
            }
            map
        }
        images.putAll(found)
        loaded = true
    }

    suspend fun set(context: Context, key: String, uri: Uri): Boolean {
        val bmp: Bitmap = withContext(Dispatchers.IO) {
            runCatching<Bitmap?> {
                val raw = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                    ?: return@runCatching null
                val scale = MAX_SIDE / maxOf(raw.width, raw.height)
                val sized = if (scale < 1f) {
                    Bitmap.createScaledBitmap(
                        raw,
                        (raw.width * scale).roundToInt().coerceAtLeast(1),
                        (raw.height * scale).roundToInt().coerceAtLeast(1),
                        true,
                    )
                } else {
                    raw
                }
                val scaled = trim(sized)
                File(dir(context), "$key.png").outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
                scaled
            }.getOrNull()
        } ?: return false
        images[key] = bmp.asImageBitmap()
        return true
    }

    /** Buang tepi transparan supaya gambar pas dengan hitbox. */
    private fun trim(src: Bitmap): Bitmap {
        if (!src.hasAlpha()) return src
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        var left = w
        var top = h
        var right = -1
        var bottom = -1
        for (i in px.indices) {
            if (px[i] ushr 24 > 8) {
                left = minOf(left, i % w)
                right = maxOf(right, i % w)
                top = minOf(top, i / w)
                bottom = maxOf(bottom, i / w)
            }
        }
        return if (right < 0) src else Bitmap.createBitmap(src, left, top, right - left + 1, bottom - top + 1)
    }

    /** Salin gambar ke id baru (agar layout lain tidak ikut berubah); uri null berarti hapus bagian [suffix]. */
    suspend fun replace(context: Context, old: String, new: String, suffix: String, uri: Uri?): Boolean {
        val keep = suffixes.filter { it != suffix && old.isNotBlank() }
        withContext(Dispatchers.IO) {
            keep.forEach {
                val file = File(dir(context), "$old$it.png")
                if (file.exists()) file.copyTo(File(dir(context), "$new$it.png"), overwrite = true)
            }
        }
        keep.forEach { s -> images[old + s]?.let { images[new + s] = it } }
        return uri == null || set(context, new + suffix, uri)
    }

    suspend fun clear(context: Context, key: String) {
        withContext(Dispatchers.IO) { File(dir(context), "$key.png").delete() }
        images.remove(key)
    }
}
