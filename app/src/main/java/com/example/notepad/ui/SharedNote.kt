package com.example.notepad.ui

import android.content.Intent

/** Text another app shared, already cleaned up: [title] is one line, [body] plain text. */
data class SharedNote(val title: String, val body: String, val truncated: Boolean = false) {

    fun putInto(intent: Intent): Intent = intent.putExtra(EXTRA_TITLE, title).putExtra(EXTRA_BODY, body)

    companion object {
        /** The text travels in intents and in the editor's saved state, which the system caps at
         *  about 1 MB (two bytes per character) for the whole app. */
        const val MAX_BODY_LENGTH = 100_000
        const val MAX_TITLE_LENGTH = 200

        private const val EXTRA_TITLE = "shared_title"
        private const val EXTRA_BODY = "shared_body"

        /** Null when there's nothing to make a note of. */
        fun parse(subject: String?, text: String?): SharedNote? {
            val title = clean(subject).replace(Regex("\\s+"), " ").trim()
            val body = clean(text).trim()
            if (title.isEmpty() && body.isEmpty()) return null
            return SharedNote(
                title = title.takeWhole(MAX_TITLE_LENGTH),
                body = body.takeWhole(MAX_BODY_LENGTH),
                truncated = title.length > MAX_TITLE_LENGTH || body.length > MAX_BODY_LENGTH
            )
        }

        /** What [putInto] stored, on this app's own intents. */
        fun from(intent: Intent): SharedNote? =
            parse(intent.getStringExtra(EXTRA_TITLE), intent.getStringExtra(EXTRA_BODY))

        private fun clean(raw: String?): String = raw.orEmpty()
            .replace("\r\n", "\n").replace('\r', '\n')
            .filter { it == '\n' || it == '\t' || !it.isISOControl() }
    }
}

/** At most [max] characters, without cutting an emoji in half. */
internal fun String.takeWhole(max: Int): String {
    val cut = take(max)
    return if (length > max && cut.last().isHighSurrogate()) cut.dropLast(1) else cut
}
