package org.oceanlive.nova.profile

/**
 * What a driver chose to be shown by, in place of the first letter of the name: one or two letters of their own, one of
 * our line icons or an emoji. Kept as one short text ([encode], [Profile.picture]; empty: the first letter, as ever), in
 * the profile's file and beside the name and colour on the account. A Driftwood that doesn't know it leaves it alone and
 * shows the letter; one that knows it but not this very icon does the same, and keeps the text as it came.
 */
sealed class ProfilePicture {
    data class Letters(val text: String) : ProfilePicture()
    data class Icon(val icon: ProfileIcon) : ProfilePicture()
    data class Emoji(val text: String) : ProfilePicture()

    fun encode(): String = when (this) {
        is Letters -> LETTERS + text
        is Icon -> ICON + icon.id
        is Emoji -> EMOJI + text
    }

    companion object {
        private const val LETTERS = "t:"
        private const val ICON = "i:"
        private const val EMOJI = "e:"
        const val MAX = 32
        const val MAX_LETTERS = 2

        /** Pure: [kept] as a picture; null: none chosen, or one this Driftwood doesn't know. */
        fun of(kept: String): ProfilePicture? = when {
            kept.startsWith(LETTERS) -> letters(kept.drop(2))?.let { Letters(it) }
            kept.startsWith(ICON) -> ProfileIcon.entries.firstOrNull { it.id == kept.drop(2) }?.let { Icon(it) }
            kept.startsWith(EMOJI) -> kept.drop(2).takeIf { it.isNotBlank() && it.none { c -> c.isLetterOrDigit() || c.isWhitespace() } }?.let { Emoji(it) }
            else -> null
        }

        /** Pure: as typed, one or two capital letters or digits; null: neither. */
        fun letters(typed: String): String? {
            val out = StringBuilder()
            var n = 0; var i = 0
            // capitals first: one letter can become two (ß)
            val s = typed.uppercase(java.util.Locale.ROOT)
            while (i < s.length && n < MAX_LETTERS) {
                val c = s.codePointAt(i); i += Character.charCount(c)
                if (Character.isLetterOrDigit(c)) { out.appendCodePoint(c); n++ }
            }
            return out.toString().takeIf { it.isNotEmpty() }
        }

        /** Pure: what came from a file or the account, or nothing when it can't be one of these texts. */
        fun clean(raw: String?): String = raw?.takeIf { it.length in 3..MAX && it[1] == ':' && it.none { c -> c.isISOControl() } } ?: ""

        /** To choose from, all of them known to Android 8; the ones this screen can't draw aren't offered (ui/ProfileUi.kt). */
        val EMOJIS = listOf("😀", "😎", "🤠", "🤖", "👽", "👻", "🐶", "🐱", "🦊", "🐻", "🐼", "🦁",
            "🐸", "🐙", "🦄", "🐝", "🌵", "🌴", "🌻", "🍀", "🍕", "⚽", "🎸", "🚀")
    }
}

/** Our line icons for a driver, drawn in ui/ProfileIcons.kt. [id] is what a profile keeps: never change one. */
enum class ProfileIcon(val id: String, val label: String) {
    STAR("star", "Star"), HEART("heart", "Heart"), BOLT("bolt", "Lightning"), SUN("sun", "Sun"), MOON("moon", "Moon"), WAVES("waves", "Waves"),
    MOUNTAINS("mountains", "Mountains"), PINE("pine", "Pine tree"), LEAF("leaf", "Leaf"), FLAME("flame", "Flame"), BOAT("boat", "Sailboat"), CAR("car", "Car"),
    NOTE("note", "Music"), PAW("paw", "Paw"), CROWN("crown", "Crown"), CUP("cup", "Coffee"),
}
