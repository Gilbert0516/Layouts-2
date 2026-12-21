package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class ConnectLogRecorderTest {

    /** 假的原生 log 出口：記錄掛上／拿掉，並能手動餵一行。 */
    private class FakeTap : NativeLogTap {
        val listeners = mutableListOf<NativeLogListener>()
        var added = 0
        var removed = 0

        override fun addListener(listener: NativeLogListener) {
            added++
            listeners += listener
        }

        override fun removeListener(listener: NativeLogListener) {
            removed++
            listeners -= listener
        }

        fun emit(level: LogLevel, message: String) = listeners.toList().forEach { it.onLine(level, message) }
    }

    private class FakeClock(var now: Long) : () -> Long {
        override fun invoke(): Long = now
    }

    // ---- ConnectLogBook ----

    @Test
    fun `consecutive duplicate kinds collapse into one line`() {
        val book = ConnectLogBook(startedAtMs = 0)
        book.add(1_000, ConnectLogKind.WAITING_CONSOLE, null)
        repeat(12) { book.add(2_000L + it, ConnectLogKind.CONSOLE_ANSWERED, "192.168.31.133") }
        val entries = book.snapshot().entries
        assertEquals(listOf(ConnectLogKind.WAITING_CONSOLE, ConnectLogKind.CONSOLE_ANSWERED), entries.map { it.kind })
        assertEquals(2_000L, entries.last().elapsedMs)
    }

    @Test
    fun `a later detail fills in a duplicate that had none`() {
        // 「Responding to request」先到、帶位址的「Sent response to」後到
        val book = ConnectLogBook(startedAtMs = 0)
        book.add(5_000, ConnectLogKind.CONSOLE_ANSWERED, null)
        book.add(5_001, ConnectLogKind.CONSOLE_ANSWERED, "192.168.31.133")
        val entry = book.snapshot().entries.single()
        assertEquals("192.168.31.133", entry.detail)
        assertEquals(5_000L, entry.elapsedMs)
    }

    @Test
    fun `the same kind again after something else is a new line`() {
        val book = ConnectLogBook(startedAtMs = 0)
        book.add(0, ConnectLogKind.TOKEN_REUSED, null)
        book.add(1, ConnectLogKind.FAILED, null)
        book.add(2, ConnectLogKind.TOKEN_REFRESHED, null)
        book.add(3, ConnectLogKind.FAILED, null)
        assertEquals(4, book.snapshot().entries.size)
    }

    @Test
    fun `details are masked and raw lines keep only the newest`() {
        val book = ConnectLogBook(startedAtMs = 0, rawCap = 3)
        book.add(0, ConnectLogKind.PUBLIC_ADDRESS, "113.87.1.2")
        assertEquals("113.87.*.*", book.snapshot().entries.single().detail)
        (1..5).forEach { book.addRaw(it.toLong(), "line $it") }
        assertEquals(listOf("line 3", "line 4", "line 5"), book.snapshot().raw.map { it.text })
    }

    // ---- ConnectLogRecorder ----

    @Test
    fun `recorder merges kotlin steps and native lines in order and freezes on stop`() = runBlocking {
        val tap = FakeTap()
        val clock = FakeClock(10_000)
        val recorder = ConnectLogRecorder(tap, clock)

        recorder.start()
        assertEquals(10_000L, recorder.snapshot.value.startedAtMs)
        assertEquals(1, tap.listeners.size)

        clock.now = 11_000
        recorder.add(ConnectLogKind.TOKEN_REUSED)
        clock.now = 30_000
        tap.emit(LogLevel.INFO, "decode_customdata1: customData1 contains 1 extra byte(s); ignoring extras")
        clock.now = 41_000
        tap.emit(LogLevel.INFO, "Responding to request")
        tap.emit(LogLevel.INFO, "Sent response to 192.168.31.133:9303")
        tap.emit(LogLevel.VERBOSE, "chiaki_holepunch_session_punch_holes: Control connection established.")
        tap.emit(LogLevel.INFO, "     0 01 02 03 04 05 06 07 08 09 0a 0b 0c 0d 0e 0f 10 ................")
        recorder.add(ConnectLogKind.CONNECTED)

        recorder.stop()
        assertEquals(1, tap.removed)
        assertTrue(tap.listeners.isEmpty())

        val snapshot = recorder.snapshot.value
        assertEquals(
            listOf(
                ConnectLogKind.TOKEN_REUSED,
                ConnectLogKind.WAITING_CONSOLE,
                ConnectLogKind.CONSOLE_ANSWERED,
                ConnectLogKind.CONNECTED,
            ),
            snapshot.entries.map { it.kind },
        )
        assertEquals(listOf(1_000L, 20_000L, 31_000L, 31_000L), snapshot.entries.map { it.elapsedMs })
        assertEquals("192.168.31.133", snapshot.entries[2].detail)
        assertEquals(
            listOf(
                "decode_customdata1: customData1 contains 1 extra byte(s); ignoring extras",
                "Responding to request",
                "Sent response to 192.168.31.133:9303",
            ),
            snapshot.raw.map { it.text },
        )

        // 凍結之後什麼都進不來
        recorder.add(ConnectLogKind.FAILED)
        recorder.stop()
        assertEquals(snapshot, recorder.snapshot.value)
        assertEquals(1, tap.removed)
    }

    @Test
    fun `steps added before start are ignored`() = runBlocking {
        val tap = FakeTap()
        val recorder = ConnectLogRecorder(tap, FakeClock(0))
        recorder.add(ConnectLogKind.TOKEN_REFRESHED)
        recorder.start()
        recorder.stop()
        assertTrue(recorder.snapshot.value.entries.isEmpty())
        assertNull(recorder.snapshot.value.entries.firstOrNull())
    }
}
