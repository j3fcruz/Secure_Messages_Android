package com.patronhubdevs.securemessages.messaging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ContactCardTest {
    private val alice = Identity.generate("Alice")

    @Test
    fun `card round trips and keeps fingerprint`() {
        val text = ContactCards.encode(alice)
        assertTrue(text.startsWith("PHDCARD1:") && text.length < 600, "length ${text.length}")
        val card = assertIs<Decoded.Ok<ContactCard>>(ContactCards.decode(text)).value
        assertEquals("Alice", card.name)
        assertEquals(alice.fingerprint, card.fingerprint)
    }

    @Test
    fun `card is found inside surrounding text`() {
        val text = "Hi! add me:\n${ContactCards.encode(alice)}\nthanks"
        assertIs<Decoded.Ok<ContactCard>>(ContactCards.decode(text))
    }

    @Test
    fun `tampered card is rejected`() {
        val text = ContactCards.encode(alice)
        var rejected = 0; var total = 0
        for (i in ContactCards.PREFIX.length until text.length step 5) {
            total++
            if (ContactCards.decode(flipChar(text, i)) is Decoded.Err) rejected++
        }
        assertEquals(total, rejected)
    }

    @Test
    fun `garbage and wrong prefix are FORMAT errors`() {
        assertEquals(Decoded.Err(CardError.FORMAT), ContactCards.decode("nothing here"))
        assertEquals(Decoded.Err(CardError.FORMAT), ContactCards.decode("PHDCARD1:@@@"))
    }

    @Test
    fun `fingerprint display is stable and spaced`() {
        val f = alice.fingerprint
        assertEquals(f.display, f.display)
        assertEquals(8, f.display.split(" ").size)
        assertNotEquals(f, Identity.generate("Alice").fingerprint)
    }
}
