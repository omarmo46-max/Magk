package com.magk.app.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SendButtonMatcherTest {
    private fun s(text: String? = null, desc: String? = null, id: String? = null, clickable: Boolean = true, enabled: Boolean = true) =
        SendButtonMatcher.score(text, desc, id, clickable, enabled)

    @Test fun `recognises send in the shipped languages and by resource id`() {
        for (d in listOf("Send", "إرسال", "Envoyer", "Enviar", "Senden", "Invia", "Отправить", "Wyślij", "Gönder", "送信", "보내기", "发送", "發送", "ส่ง", "Kirim"))
            assertTrue("'$d' not recognised", s(desc = d) > 0)
        assertTrue(s(id = "com.whatsapp:id/send") > 0)
        assertTrue(s(id = "org.telegram.messenger:id/chat_send_button") > 0)
        assertTrue(s(desc = "Send", id = "com.whatsapp:id/send") > s(desc = "Send"))
    }

    @Test fun `does not confuse send with voice notes attachments or disabled buttons`() {
        assertEquals(0, s(desc = "Voice message"))
        assertEquals(0, s(desc = "Send voice message"))
        assertEquals(0, s(desc = "Attach"))
        assertEquals(0, s(desc = "Send to"))
        assertEquals(0, s(desc = "Send", enabled = false))
        assertEquals(0, s(id = "com.whatsapp:id/voice_note_btn"))
        assertEquals(0, s(text = "Hello, send me the file when you can"))   // message text is not a button label
    }

    @Test fun `clickable nodes rank above equal non-clickable ones`() {
        assertTrue(s(desc = "Send", clickable = true) > s(desc = "Send", clickable = false))
    }
}
