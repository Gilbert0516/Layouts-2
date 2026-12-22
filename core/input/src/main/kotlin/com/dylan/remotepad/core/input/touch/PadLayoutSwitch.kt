package com.dylan.remotepad.core.input.touch

/**
 * Permintaan ganti layout dari sebuah tombol (lihat PadControlParams.switchLayoutId).
 *
 * [targetId] adalah id layout tujuan. Nilai null berarti: tombol "pindah saat ditahan" sudah dilepas,
 * jadi kembali ke layout sebelum tombol itu ditahan. [hold] true bila perpindahan hanya berlaku selama ditahan.
 */
data class PadLayoutSwitch(val targetId: String?, val hold: Boolean)
