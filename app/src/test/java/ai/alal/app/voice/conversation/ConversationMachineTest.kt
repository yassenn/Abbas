package ai.alal.app.voice.conversation

import ai.alal.app.voice.conversation.ConversationEffect.FreshTurn
import ai.alal.app.voice.conversation.ConversationEffect.Send
import ai.alal.app.voice.conversation.ConversationEffect.StopReply
import ai.alal.app.voice.conversation.ConversationPhase.Listening
import ai.alal.app.voice.conversation.ConversationPhase.Speaking
import ai.alal.app.voice.conversation.ConversationPhase.Thinking
import ai.alal.app.voice.stt.SttPackFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationMachineTest {
    private fun run(vararg events: ConversationEvent, from: ConversationState = ConversationState()):
        Pair<ConversationState, List<ConversationEffect>> {
        var s = from
        val fx = ArrayList<ConversationEffect>()
        for (e in events) {
            val step = ConversationMachine.reduce(s, e)
            s = step.state
            fx += step.effects
        }
        return s to fx
    }

    private fun heard(t: String) = ConversationEvent.Heard(t)
    private fun reply(g: Boolean, sp: Boolean) = ConversationEvent.Reply(g, sp)

    @Test fun fullTurn() {
        val (s, fx) = run(heard("hello there"), reply(true, false), reply(true, true), reply(false, true), reply(false, false))
        assertEquals(Listening, s.phase)
        assertEquals(listOf(Send, FreshTurn), fx)
    }

    @Test fun phasesFollowTheReply() {
        assertEquals(Thinking, run(heard("hi")).first.phase)
        assertEquals(Thinking, run(heard("hi"), reply(true, false)).first.phase)
        assertEquals(Speaking, run(heard("hi"), reply(true, true)).first.phase)
        assertEquals(Speaking, run(heard("hi"), reply(false, true)).first.phase)
    }

    @Test fun noiseWithoutWordsIsNotSent() {
        val (s, fx) = run(heard("  "), heard("..."))
        assertEquals(Listening, s.phase)
        assertTrue(fx.isEmpty())
    }

    @Test fun nothingIsSentWhileAlalIsBusyOrMicIsOff() {
        assertEquals(listOf(Send), run(heard("one"), heard("two")).second)
        assertTrue(run(ConversationEvent.Mute(true), heard("one")).second.isEmpty())
        assertTrue(run(ConversationEvent.Pause(true), heard("one")).second.isEmpty())
    }

    @Test fun idleBeforeTheReplyStartsKeepsWaiting() {
        val (s, fx) = run(heard("hi"), reply(false, false))
        assertEquals(Thinking, s.phase)
        assertEquals(listOf(Send), fx)
    }

    @Test fun timeoutReturnsToListeningOnlyIfNoReplyCame() {
        assertEquals(Listening, run(heard("hi"), ConversationEvent.ReplyTimeout).first.phase)
        assertEquals(Thinking, run(heard("hi"), reply(true, false), ConversationEvent.ReplyTimeout).first.phase)
    }

    @Test fun bargeInStopsTheReplyAndListens() {
        val (s, fx) = run(heard("hi"), reply(true, true), ConversationEvent.BargeIn)
        assertEquals(Listening, s.phase)
        assertEquals(listOf(Send, StopReply), fx)
        assertTrue(s.transcribing)
    }

    @Test fun aReplyThatIsStillWindingDownDoesNotComeBack() {
        val (s, _) = run(heard("hi"), reply(true, true), ConversationEvent.BargeIn, reply(true, false))
        assertEquals(Listening, s.phase)
        val (s2, fx2) = run(reply(false, false), heard("again"), reply(true, false), from = s)
        assertEquals(Thinking, s2.phase)
        assertEquals(listOf(Send), fx2)
    }

    @Test fun bargeInWhileListeningDoesNothing() {
        val (s, fx) = run(ConversationEvent.BargeIn)
        assertEquals(ConversationState(), s)
        assertTrue(fx.isEmpty())
    }

    @Test fun aReplyReadInOnePieceStillCountsAsSpeaking() {
        // Generation ends before the voice starts: idle for a moment, then speaking.
        val (s, _) = run(heard("hi"), reply(true, false), reply(false, false), reply(false, true))
        assertEquals(Speaking, s.phase)
        assertEquals(Listening, run(reply(false, false), from = s).first.phase)
    }

    @Test fun muteClosesTheMicButLetsTheReplyFinish() {
        val (s, fx) = run(heard("hi"), reply(true, true), ConversationEvent.Mute(true))
        assertEquals(Speaking, s.phase)
        assertFalse(s.micOpen)
        assertFalse(s.watchingForBargeIn)
        assertEquals(listOf(Send), fx)
        val (s2, fx2) = run(reply(false, false), ConversationEvent.Mute(false), from = s)
        assertTrue(s2.transcribing)
        assertEquals(listOf(FreshTurn, FreshTurn), fx2)
    }

    @Test fun pauseStopsTheReplyAndResumeListens() {
        val (s, fx) = run(heard("hi"), reply(true, true), ConversationEvent.Pause(true))
        assertEquals(listOf(Send, StopReply), fx)
        assertFalse(s.micOpen)
        val (s2, fx2) = run(reply(false, false), ConversationEvent.Pause(false), from = s)
        assertTrue(s2.transcribing)
        assertEquals(listOf(FreshTurn), fx2)
    }

    @Test fun pausedIgnoresReplies() {
        val (s, _) = run(ConversationEvent.Pause(true), reply(true, true))
        assertEquals(Listening, s.phase)
    }

    @Test fun tidyTranscript() {
        assertEquals("What's the weather I wonder", TranscriptText.tidy("WHAT'S THE WEATHER I WONDER"))
        assertEquals("I'm fine and I'll wait", TranscriptText.tidy("  I'M FINE  AND I'LL WAIT "))
        assertEquals("Already Mixed case", TranscriptText.tidy("already Mixed case"))
        assertEquals("", TranscriptText.tidy("   "))
        assertFalse(TranscriptText.hasWords(" ' "))
    }

    @Test fun bargeInNeedsSustainedSpeech() {
        val d = BargeInDetector(250)
        // A 100 ms cough.
        repeat(3) { assertFalse(d.onFrame(true, 32)) }
        repeat(6) { assertFalse(d.onFrame(false, 32)) }
        // Real speech with one short dip.
        var fired = false
        val frames = listOf(true, true, true, false, true, true, true, true, true, true)
        for (f in frames) fired = d.onFrame(f, 32) || fired
        assertTrue(fired)
        d.reset()
        assertFalse(d.onFrame(true, 32))
    }

    @Test fun preRollKeepsTheNewestAudioInOrder() {
        val p = PreRoll(4)
        p.add(floatArrayOf(1f, 2f))
        assertEquals(listOf(1f, 2f), p.drain().toList())
        p.add(floatArrayOf(1f, 2f, 3f))
        p.add(floatArrayOf(4f, 5f, 6f), 2)
        assertEquals(listOf(2f, 3f, 4f, 5f), p.drain().toList())
        assertEquals(0, p.drain().size)
    }

    @Test fun packFilesPreferQuantisedEncoderAndJoiner() {
        val f = SttPackFiles.pick(
            listOf(
                "encoder-epoch-99-avg-1.onnx", "encoder-epoch-99-avg-1.int8.onnx", "decoder-epoch-99-avg-1.onnx",
                "joiner-epoch-99-avg-1.int8.onnx", "tokens.txt", "README.md", "test_wavs",
            )
        )!!
        assertEquals("encoder-epoch-99-avg-1.int8.onnx", f.encoder)
        assertEquals("decoder-epoch-99-avg-1.onnx", f.decoder)
        assertEquals("joiner-epoch-99-avg-1.int8.onnx", f.joiner)
        assertNull(SttPackFiles.pick(listOf("encoder.onnx", "tokens.txt")))
    }

    @Test fun mutingMidSentenceSendsWhatWasHeardSoFar() {
        val (s, fx) = run(ConversationEvent.Mute(true, "What is the weather"))
        assertEquals(ConversationPhase.Thinking, s.phase)
        assertTrue(s.muted)
        assertEquals(listOf(ConversationEffect.Send), fx)
    }

    @Test fun mutingWithNothingSaidOnlyTurnsTheMicrophoneOff() {
        val (s, fx) = run(ConversationEvent.Mute(true, ""))
        assertEquals(ConversationPhase.Listening, s.phase)
        assertTrue(s.muted)
        assertTrue(fx.isEmpty())
    }

    @Test fun theReplyToAMutedTurnPlaysAndTheMicrophoneStaysOff() {
        val (s, _) = run(ConversationEvent.Mute(true, "hello there"), reply(true, true), reply(false, false))
        assertEquals(ConversationPhase.Listening, s.phase)
        assertTrue(s.muted)
        assertTrue(!s.micOpen)
    }
}
