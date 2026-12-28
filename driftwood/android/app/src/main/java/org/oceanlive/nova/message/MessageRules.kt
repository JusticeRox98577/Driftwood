package org.oceanlive.nova.message

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import org.oceanlive.nova.ui.NovaIcon
import org.oceanlive.nova.ui.NovaLook

/** What a message is about: the icon before its words. The caller says which. */
enum class MessageIcon(val icon: NovaIcon) {
    INFO(NovaIcon.INFO), DONE(NovaIcon.DONE), WARNING(NovaIcon.WARNING), CLIMATE(NovaIcon.CLIMATE), CAMPING(NovaIcon.TENT), CAMERA(NovaIcon.CAMERA),
    TRUNK(NovaIcon.TAILGATE), VOLUME(NovaIcon.VOLUME), SCREEN(NovaIcon.SCREEN), VOICE(NovaIcon.MIC), VIDEO(NovaIcon.TV), DOWNLOAD(NovaIcon.DOWNLOAD),
}

data class Message(val text: String, val icon: MessageIcon)

/** Where a message stands and how long. Pure. */
object MessageRules {
    private const val LEAST_MS = 3_000L
    private const val MOST_MS = 9_000L

    /** Long enough to read: a look at it, then about 18 letters a second. */
    fun showMs(text: String): Long = (2_000L + text.length * 55L).coerceIn(LEAST_MS, MOST_MS)

    /**
     * The top of a [pill] px tall message on a [screen] px tall screen. [percent]: CoastPlay's "Notification height": 0 is
     * its foot on the screen's lower edge, 50 the middle, 100 its top on the upper edge, even steps between. [camera]: the
     * rows of the car's camera picture while it is up, which the message leaves free ([gap]) on the side it was nearer to.
     */
    fun top(percent: Int, screen: Int, pill: Int, camera: IntRange? = null, gap: Int = 0): Int {
        val room = (screen - pill).coerceAtLeast(0)
        val at = room - Math.round(room * percent.coerceIn(0, 100) / 100f)
        if (camera == null || at > camera.last + gap || at + pill < camera.first - gap) return at
        val sides = listOf(camera.first - gap - pill, camera.last + 1 + gap).filter { it in 0..room }
        return sides.minByOrNull { Math.abs(it - at) } ?: at
    }
}

/**
 * Whose turn it is: one message at a time, the newest. The same one again starts its time anew. In Reverse none shows
 * (the car's camera does); the newest waits for the end of it and then has its whole time.
 */
internal class MessageTurn {
    var message: Message? = null
        private set
    var waiting = false
        private set
    private var until = 0L

    fun say(m: Message, now: Long, reverse: Boolean) { message = m; waiting = reverse; until = now + MessageRules.showMs(m.text) }

    /** One look at the clock and the gear: what shows now, if anything. */
    fun look(now: Long, reverse: Boolean): Message? {
        val m = message ?: return null
        when {
            reverse -> waiting = true
            waiting -> { waiting = false; until = now + MessageRules.showMs(m.text) }
            now >= until -> message = null
        }
        return message.takeIf { !waiting }
    }

    fun dismiss() { message = null; waiting = false }
}

/** The pill's colours in a look: always solid, since any app may be behind it, and with a line that shows on the look's own ground too. */
class MessageColours(val fill: Color, val line: Color, val ink: Color, val icon: Color) {
    companion object {
        fun of(look: NovaLook, icon: MessageIcon): MessageColours {
            val p = look.palette; val fill = p.toast.copy(alpha = 1f); val ink = p.ink.copy(alpha = 1f)
            return MessageColours(fill, lerp(fill, ink, .35f), ink, if (icon == MessageIcon.WARNING) p.warn else p.accent)
        }
    }
}
