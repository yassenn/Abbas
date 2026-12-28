package ai.alal.app.viewmodel

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class ActionStatesTest {
    private val key = "message-1#0"

    @Test fun aSecondTapWhileTheActionRunsDoesNotRunItAgain() {
        val afterFirstTap = ActionStates.claim(emptyMap(), key)
        assertNotNull(afterFirstTap)
        assertEquals(ActionStates.RUNNING, afterFirstTap!![key])
        assertNull("a double tap must not send the SMS twice", ActionStates.claim(afterFirstTap, key))
    }

    @Test fun aFinishedActionCannotRunAgain() {
        assertNull(ActionStates.claim(mapOf(key to ActionStates.DONE), key))
    }

    @Test fun aDismissedActionCannotRun() {
        assertNull(ActionStates.claim(mapOf(key to ActionStates.DISMISSED), key))
    }

    @Test fun aFailedActionCanBeRetriedOnce() {
        val retry = ActionStates.claim(mapOf(key to "failed: no signal"), key)
        assertNotNull(retry)
        assertNull(ActionStates.claim(retry!!, key))
    }

    @Test fun otherCardsAreNotAffected() {
        val states = ActionStates.claim(emptyMap(), key)!!
        assertNotNull(ActionStates.claim(states, "message-1#1"))
    }

    @Test fun manyTapsAtOnceRunTheActionOnce() {
        val states = MutableStateFlow<Map<String, String>>(emptyMap())
        val runs = AtomicInteger()
        val go = CountDownLatch(1)
        val taps = List(16) {
            thread {
                go.await()
                while (true) {
                    val current = states.value
                    val next = ActionStates.claim(current, key) ?: break
                    if (states.compareAndSet(current, next)) { runs.incrementAndGet(); break }
                }
            }
        }
        go.countDown()
        taps.forEach { it.join() }
        assertEquals(1, runs.get())
    }

    @Test fun theCardThatJustChangedIsNotTheFirstToGo() {
        var states: Map<String, String> = mapOf("old" to "failed: no signal")
        repeat(499) { states = ActionStates.with(states, "m#$it", ActionStates.DONE) }
        states = ActionStates.with(states, "old", ActionStates.DONE)
        states = ActionStates.with(states, "one more", ActionStates.DONE)
        assertEquals("a sent message must not be offered again", ActionStates.DONE, states["old"])
        assertFalse(states.containsKey("m#0"))
    }

    @Test fun savingKeepsTheOrderAndTheText() {
        val states = (1..50).associate { "m$it#0" to "failed: a=b\nline $it" }
        assertEquals(states.entries.toList(), ActionStates.decode(ActionStates.encode(states))!!.entries.toList())
        assertNull(ActionStates.decode("not json"))
    }

    @Test fun aRunInProgressIsNotSaved() {
        val saved = ActionStates.persisted(mapOf(key to ActionStates.RUNNING, "m#1" to ActionStates.DONE))
        assertEquals(setOf("m#1=done"), saved)
    }

    @Test fun aSettledStateReplacesRunningAndNullRemovesIt() {
        val running = ActionStates.claim(emptyMap(), key)!!
        assertEquals(ActionStates.DONE, ActionStates.with(running, key, ActionStates.DONE)[key])
        assertFalse(ActionStates.with(running, key, null).containsKey(key))
    }
}
