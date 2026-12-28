package ai.alal.app.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Test

class MailPasswordTest {
    @Test fun spacesOfAnAppPasswordAreRemoved() {
        assertEquals("abcdefghijklmnop", mailPassword("abcd efgh ijkl mnop", "imap.gmail.com"))
        assertEquals("abcdefghijklmnop", mailPassword(" abcd efgh\u00A0ijkl mnop ", "IMAP.gmail.com"))
        assertEquals("abcdefghijklmnop", mailPassword("abcd efgh ijkl mnop", "imap.mail.yahoo.com"))
    }

    @Test fun aRealPasswordIsKeptAsTyped() {
        assertEquals("correct horse battery", mailPassword("correct horse battery", "mail.example.org"))
        assertEquals("My Pass 1", mailPassword("My Pass 1", "imap.notgmail.com"))
    }
}
