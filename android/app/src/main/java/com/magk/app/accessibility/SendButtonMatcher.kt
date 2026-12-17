package com.magk.app.accessibility

/**
 * Recognises the "send" button of a chat/mail compose screen from the facts an
 * AccessibilityNodeInfo exposes (visible text, content description, resource id).
 *
 * Messaging apps draw Send as an icon-only button whose label lives in the content
 * description and is localised, so matching one English word is not enough. Pure
 * Kotlin so the rules can be unit-tested without a device.
 */
object SendButtonMatcher {
    /** "Send" in the languages the app ships, normalised to lower case. */
    private val EXACT = setOf(
        "send", "إرسال", "ارسال", "envoyer", "enviar", "senden", "invia", "verzenden", "verstuur", "отправить", "отправка",
        "wyślij", "gönder", "odeslat", "trimite", "küldés", "küldd el", "pošalji", "送信", "보내기", "전송", "发送", "發送", "傳送",
        "ส่ง", "kirim", "hantar", "ipadala", "ارسال کردن", "ارسال",
    )

    /** Words that make a "send ..." label something else (attachments, voice notes, "send to ..."). */
    private val NOT_SEND = listOf(
        "voice", "record", "mic", "attach", "camera", "gallery", "emoji", "sticker", "gif", "location", "contact", "document",
        "صوت", "تسجيل", "مرفق", "كاميرا", "send to", "send as", "send later", "schedule", "إرسال إلى", "sending",
    )

    /**
     * @return 0 when the node is not a send button, otherwise a score (higher = better match).
     */
    fun score(text: String?, desc: String?, resourceId: String?, clickable: Boolean, enabled: Boolean): Int {
        if (!enabled) return 0
        val labels = listOfNotNull(text, desc).map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val id = resourceId?.lowercase().orEmpty()
        if (labels.any { l -> NOT_SEND.any { l.contains(it) } }) return 0
        if (id.contains("voice") || id.contains("record") || id.contains("attach") || id.contains("mic")) return 0
        var s = 0
        if (labels.any { it in EXACT }) s = 100
        else if (labels.any { l -> l.length <= 14 && EXACT.any { w -> w.length >= 3 && l.startsWith(w) } }) s = 60
        if (id.substringAfterLast('/').let { it == "send" || it.contains("send_button") || it.contains("send_btn") || it.endsWith("_send") || it.startsWith("send") }) s = maxOf(s, 80) + (if (s > 0) 10 else 0)
        if (s > 0 && clickable) s += 5
        return s
    }
}
