package com.example.shelfplayer.playback

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PairedCarFocusTest {
    private var inCall = false
    private var playing = true
    private var released = 0
    private var stopped = 0
    private val resumes = mutableListOf<() -> Boolean>()
    private val focus = PairedCarFocus(
        inCall = { inCall },
        pause = {
            if (playing) {
                playing = false
                { true }
            } else {
                null
            }
        },
        resume = { resumes.add(it) },
    )

    @Test
    fun `refusing observation keeps focus and leaves the car inactive`() {
        assertFalse(focus.begin({ null }) { released++ })
        assertFalse(focus.active)
        assertEquals(0, released)
    }

    @Test
    fun `repeated notifications allow just one resume for an interrupted car`() {
        val changed = start()
        assertTrue(focus.begin({ error("already observing") }) { released++ })
        assertEquals(1, released)
        inCall = true
        changed()
        changed()
        assertFalse(playing)
        inCall = false
        changed()
        changed()
        assertTrue(resumes.single()())
        focus.close()
        focus.close()
        assertEquals(1, stopped)
        assertFalse(resumes.single()())
    }

    @Test
    fun `old callbacks and queued resumes cannot act on a new observation`() {
        val previous = start()
        inCall = true
        previous()
        inCall = false
        previous()
        focus.close()
        val current = start()
        assertFalse(resumes.single()())
        playing = true
        inCall = true
        previous()
        assertTrue(playing)
        current()
        assertFalse(playing)
    }

    @Test
    fun `a car already paused when the call starts stays paused`() {
        playing = false
        val changed = start()
        inCall = true
        changed()
        inCall = false
        changed()
        assertTrue(resumes.isEmpty())
    }

    private fun start(): () -> Unit {
        lateinit var callback: () -> Unit
        assertTrue(
            focus.begin({ changed ->
                callback = changed
                { stopped++ }
            }) { released++ },
        )
        return callback
    }
}
