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
 * Gambar kustom untuk tombol virtual. Satu gambar per jenis tombol (misalnya FACE_CROSS),
 * berlaku di semua layout. File disimpan di folder internal aplikasi: files/button_skins/<JENIS>.png
 */
object ButtonSkins {
    private const val MAX_SIDE = 512f

    /** Akhiran kunci untuk gambar bulatan joystick (kunci dasar + KNOB_SUFFIX). */
    const val KNOB_SUFFIX: String = "_KNOB"

    private val supported = setOf(
        PadControlKind.FACE_CROSS, PadControlKind.FACE_MOON, PadControlKind.FACE_BOX, PadControlKind.FACE_PYRAMID,
        PadControlKind.L1, PadControlKind.R1, PadControlKind.L2, PadControlKind.R2,
        PadControlKind.L3, PadControlKind.R3,
        PadControlKind.OPTIONS, PadControlKind.SHARE, PadControlKind.PS, PadControlKind.MIC,
        PadControlKind.COMBO,
    )

    private val images = mutableStateMapOf<String, ImageBitmap>()
    private var loaded = false

    fun supports(kind: PadControlKind): Boolean = kind in supported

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
                val scaled = if (scale < 1f) {
                    Bitmap.createScaledBitmap(
                        raw,
                        (raw.width * scale).roundToInt().coerceAtLeast(1),
                        (raw.height * scale).roundToInt().coerceAtLeast(1),
                        true,
                    )
                } else {
                    raw
                }
                File(dir(context), "$key.png").outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
                scaled
            }.getOrNull()
        } ?: return false
        images[key] = bmp.asImageBitmap()
        return true
    }

    suspend fun clear(context: Context, key: String) {
        withContext(Dispatchers.IO) { File(dir(context), "$key.png").delete() }
        images.remove(key)
    }
}
