package ai.alal.app.mcp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenIdentityTest {
    private val approved = ScreenNode(7, "button", "Delete draft")

    @Test fun theSameItemIsStillTheSame() {
        assertTrue(ScreenIdentity.same(approved, approved.copy()))
    }

    @Test fun aRecycledRowWithAnotherLabelIsRefused() {
        // The list scrolled: the row the agent was shown now holds another item.
        assertFalse(ScreenIdentity.same(approved, approved.copy(label = "Delete account")))
    }

    @Test fun anItemThatChangedKindIsRefused() {
        assertFalse(ScreenIdentity.same(approved, approved.copy(role = "toggle")))
        assertFalse(ScreenIdentity.same(ScreenNode(2, "text", "Title"), ScreenNode(2, "input", "Title", editable = true)))
    }

    @Test fun aFieldThatBecameAPasswordFieldIsRefused() {
        val field = ScreenNode(3, "input", "", editable = true)
        assertFalse(ScreenIdentity.same(field, field.copy(password = true)))
    }

    @Test fun textEntryIsRefusedWhenTheFieldIsAnotherOne() {
        val to = ScreenNode(4, "input", "To", editable = true)
        assertFalse(ScreenIdentity.same(to, to.copy(label = "Amount")))
    }

    @Test fun aToggleThatWasFlippedIsStillTheSameItem() {
        val pin = ScreenNode(5, "toggle", "Pin", checked = false)
        assertTrue(ScreenIdentity.same(pin, pin.copy(checked = true)))
    }

    @Test fun theNumberOnTheListDoesNotMatter() {
        assertTrue(ScreenIdentity.same(approved, approved.copy(id = 9)))
    }
}
