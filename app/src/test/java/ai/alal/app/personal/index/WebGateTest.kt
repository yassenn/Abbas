package ai.alal.app.personal.index

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebGateTest {
    @Test fun questionsAboutThePhoneNeverReachTheWeb() {
        for (q in listOf(
            "Summarize my messages", "Qui m'a appelé hier ?", "Résume mes textos", "شكون عيط ليا البارح",
            "لخص رسائلي", "chkoun 3ayt liya lbareh"
        )) assertTrue(q, WebGate.staysOnPhone(q))
    }

    @Test fun generalQuestionsAndExplicitSearchesDo() {
        for (q in listOf(
            "Who won the world cup in 1998?", "Qui est le président du Sénégal ?", "ما هي عاصمة اليابان",
            "Search the web for calls for papers", "Quelle est la météo aujourd'hui ?", "شنو هو الطقس اليوم", "قلب على مطعم مفتوح اليوم"
        )) assertFalse(q, WebGate.staysOnPhone(q))
    }
}
