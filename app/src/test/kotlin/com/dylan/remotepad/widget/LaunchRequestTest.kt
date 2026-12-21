package com.dylan.remotepad.widget

import com.dylan.remotepad.core.data.prefs.AppMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LaunchRequestTest {

    @Test
    fun `沒有主機 id 就不是請求`() {
        assertNull(LaunchRequest.parse(null, "controller"))
        assertNull(LaunchRequest.parse("", "controller"))
        assertNull(LaunchRequest.parse("   ", "stream"))
    }

    @Test
    fun `過長的主機 id 當壞資料`() {
        assertNull(LaunchRequest.parse("a".repeat(129), "controller"))
    }

    @Test
    fun `認得的模式照帶`() {
        assertEquals(LaunchRequest("abc", AppMode.STREAM), LaunchRequest.parse("abc", "stream"))
        assertEquals(LaunchRequest("abc", AppMode.CONTROLLER), LaunchRequest.parse(" abc ", "controller"))
    }

    @Test
    fun `認不得或沒帶模式時當控制器`() {
        assertEquals(LaunchRequest("abc", AppMode.CONTROLLER), LaunchRequest.parse("abc", null))
        assertEquals(LaunchRequest("abc", AppMode.CONTROLLER), LaunchRequest.parse("abc", "paywall"))
    }
}
