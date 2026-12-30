package com.github.damontecres.wholphin.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenHoldTest {
    private val hold = ScreenHold()
    private val first = Any()
    private val second = Any()

    @Test
    fun `the film before closing late does not let the screen sleep`() {
        hold.ask(first, true)
        hold.ask(second, true)
        assertFalse(hold.ask(first, false))
        assertTrue(hold.held)
    }

    @Test
    fun `pausing and stopping let the screen sleep`() {
        hold.ask(first, true)
        assertTrue(hold.ask(first, false))
        assertFalse(hold.held)
        hold.ask(first, true)
        assertTrue(hold.held)
        assertTrue(hold.ask(first, false))
        assertTrue(hold.ask(first, false))
        assertFalse(hold.held)
    }
}
