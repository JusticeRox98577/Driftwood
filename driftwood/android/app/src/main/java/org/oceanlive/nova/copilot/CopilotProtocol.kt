package org.oceanlive.nova.copilot

import org.json.JSONArray
import org.json.JSONObject

/**
 * The wire format of POST /copilot on the Ocean Live API (ask-proxy src/copilot.ts). Pure: no android.*, unit-tested.
 *
 * The protocol is stateless on the server: every request carries the question, the context and every later turn,
 * append-only, with the assistant content exactly as the server returned it (the signed `state` covers a hash of it,
 * so a changed block is refused with 409 stale_state). /copilot itself carries text only (a question's audio is
 * transcribed separately by /copilot/stt, see CopilotStt) and no coordinates are ever sent:
 * tool results name chargers by an opaque id ("c1") with a rounded distance ([CopilotTools.coarseDist]).
 */
object CopilotProtocol {
    const val VERSION = 1
    /**
     * The car's backstop on tool rounds. The server enforces the real limit (COPILOT_MAX_ROUNDS, settable 1 to 10) and
     * forces an answer on its last round, so the car only guards against a runaway loop at the server's maximum.
     */
    const val MAX_ROUNDS = 10
    const val MAX_FOLLOW_UPS = 2
    const val MAX_QUESTION_CHARS = 500
    const val MAX_TOOL_RESULT_CHARS = 6_000
    const val MAX_BODY_BYTES = 96 * 1024

    /** What the car tells the server about itself. Never a position. */
    data class Context(
        val units: String,          // "mi" | "km"
        val temp: String,           // "F" | "C"
        val localTime: String,      // ISO 8601 with offset
        val driving: Boolean,
        val lang: String = "en-US",
    ) {
        fun json(): JSONObject = JSONObject().put("units", units).put("temp", temp).put("localTime", localTime)
            .put("driving", driving).put("lang", lang)
    }

    /** One tool call Claude asked for. */
    data class ToolUse(val id: String, val name: String, val input: JSONObject)

    /** One tool's answer for the next request. [content] is a JSON string at most [MAX_TOOL_RESULT_CHARS] long. */
    data class ToolResult(val toolUseId: String, val content: String, val isError: Boolean = false)

    /** The final answer, worded for speech and for the screen. */
    data class Answer(val speech: String, val display: String)

    /** Longest answer the car speaks / shows, whatever the server sends (the prompt asks for ~35 words). */
    const val MAX_SPEECH_CHARS = 300
    const val MAX_SCREEN_CHARS = 400

    /**
     * [s] cut to [max] characters at a sentence end where possible, else at a word, with "…". Control characters
     * dropped. Pure.
     */
    fun clamp(s: String, max: Int): String {
        val t = s.filter { it == '\n' || !Character.isISOControl(it) }.trim()
        if (t.length <= max) return t
        val cut = t.take(max)
        val sentence = maxOf(cut.lastIndexOf(". "), cut.lastIndexOf("? "), cut.lastIndexOf("! "))
        if (sentence >= max / 2) return cut.substring(0, sentence + 1)
        val word = cut.lastIndexOf(' ')
        return (if (word >= max / 2) cut.substring(0, word) else cut.take(max - 1)).trimEnd(',', ';', ':', ' ') + "…"
    }

    /** An answer within the car's limits. */
    fun clamped(a: Answer): Answer = Answer(clamp(a.speech, MAX_SPEECH_CHARS), clamp(a.display, MAX_SCREEN_CHARS))

    /** One parsed /copilot reply. [content] is kept as the server sent it (it goes back unchanged). */
    data class Reply(
        val content: JSONArray,
        val stopReason: String,
        val state: String?,
        val toolUses: List<ToolUse>,
        val answer: Answer?,
    ) {
        val wantsTools: Boolean get() = toolUses.isNotEmpty() && stopReason == "tool_use"
    }

    class BadReply(message: String) : Exception(message)

    /** The question as sent: trimmed, single-spaced, at most [MAX_QUESTION_CHARS]. */
    fun cleanQuestion(q: String): String = q.trim().replace(Regex("\\s+"), " ").take(MAX_QUESTION_CHARS)

    /** The request body. [turns] are append-only; [state] is null on round 0. */
    fun request(device: String, question: String, context: Context, turns: JSONArray, state: String?): String =
        JSONObject()
            .put("v", VERSION)
            .put("device", device)
            .put("question", cleanQuestion(question))
            .put("context", context.json())
            .put("turns", turns)
            .put("state", state ?: JSONObject.NULL)
            .toString()

    /** The assistant turn to append: the reply's content blocks exactly as they came. */
    fun assistantTurn(content: JSONArray): JSONObject = JSONObject().put("role", "assistant").put("content", content)

    /** ONE user turn holding exactly one tool_result per tool_use of the last assistant turn, in the same order. */
    fun toolResultsTurn(uses: List<ToolUse>, results: Map<String, ToolResult>): JSONObject {
        val arr = JSONArray()
        for (u in uses) {
            val r = results[u.id] ?: ToolResult(u.id, errorJson("no_result", "The tool gave no answer."), true)
            arr.put(JSONObject().put("type", "tool_result").put("tool_use_id", u.id)
                .put("content", clip(r.content)).put("is_error", r.isError))
        }
        return JSONObject().put("role", "user").put("content", arr)
    }

    /** A follow-up question (allowed only after an end_turn answer). */
    fun followUpTurn(text: String): JSONObject = JSONObject().put("role", "user")
        .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", cleanQuestion(text))))

    /**
     * A tool result never goes over the server's limit. A longer one loses items from the end of its longest list until
     * it fits ("truncated": true); without lists its text is cut. Still valid JSON.
     */
    fun clip(content: String): String {
        if (content.length <= MAX_TOOL_RESULT_CHARS) return content
        runCatching { JSONObject(content) }.getOrNull()?.let { o ->
            o.put("truncated", true)
            while (true) {
                val s = o.toString()
                if (s.length <= MAX_TOOL_RESULT_CHARS) return s
                val list = o.keys().asSequence().mapNotNull { o.optJSONArray(it) }.filter { it.length() > 0 }.maxByOrNull { it.toString().length } ?: break
                list.remove(list.length() - 1)
            }
        }
        var n = MAX_TOOL_RESULT_CHARS - 200
        while (true) {
            val s = JSONObject().put("truncated", true).put("partial", content.take(n)).toString()
            if (s.length <= MAX_TOOL_RESULT_CHARS) return s
            n = (n - (s.length - MAX_TOOL_RESULT_CHARS)).coerceAtLeast(n / 2)    // quotes in the text are escaped: each takes two
        }
    }

    fun errorJson(code: String, message: String): String = JSONObject().put("error", code).put("message", message).toString()

    /**
     * Parses a 200 reply of ask-proxy src/copilot.ts:
     *  - {v:1, kind:"tools", round, content, toolCalls:[{id,name,input}], state}
     *  - {v:1, kind:"answer", content, answer:{speech, screen}, followUpsLeft, state|null}
     *  - {v:1, kind:"declined", reason:"refusal", speech}   (no content, no state)
     * A reply without `kind` (an older server) is read from its content blocks and `stop_reason`.
     * Throws [BadReply] when it isn't one.
     */
    fun parseReply(body: String): Reply {
        val o = runCatching { JSONObject(body) }.getOrElse { throw BadReply("not json") }
        val kind = o.optString("kind", "")
        if (kind == "declined") {
            val speech = o.optString("speech").takeIf { it.isNotBlank() } ?: "Sorry, I can't help with that one."
            return Reply(JSONArray(), "refusal", null, emptyList(), Answer(speech, speech))
        }
        if (kind == "error") throw BadReply("error reply: " + o.optString("reason"))
        val content = o.optJSONArray("content") ?: throw BadReply("no content")
        val stop = when (kind) {
            "tools" -> "tool_use"
            "answer" -> "end_turn"
            else -> o.optString("stop_reason", "")
        }
        val state = if (o.isNull("state")) null else o.optString("state").takeIf { it.isNotEmpty() }
        val uses = ArrayList<ToolUse>()
        val text = StringBuilder()
        for (i in 0 until content.length()) {
            val b = content.optJSONObject(i) ?: continue
            when (b.optString("type")) {
                "tool_use" -> {
                    val id = b.optString("id"); val name = b.optString("name")
                    if (id.isEmpty() || name.isEmpty()) throw BadReply("tool_use without id or name")
                    uses += ToolUse(id, name, b.optJSONObject("input") ?: JSONObject())
                }
                "text" -> text.append(b.optString("text"))
            }
        }
        if (kind == "tools" && uses.isEmpty()) throw BadReply("tools reply without tool_use")
        if (kind == "tools" && state == null) throw BadReply("tools reply without state")
        val answer = o.optJSONObject("answer")?.let(::answerOf)
            ?: if (uses.isEmpty() || stop != "tool_use") answerOfText(text.toString()) else null
        return Reply(content, stop, state, uses, answer)
    }

    /** An answer object: {"speech": .., "screen": ..} as the server sends it (other spellings accepted). */
    fun answerOf(o: JSONObject): Answer? {
        val speech = firstString(o, "speech", "say", "spoken", "voice")
        val display = firstString(o, "screen", "display", "text", "answer")
        if (speech.isNullOrBlank() && display.isNullOrBlank()) return null
        return Answer(speech?.takeIf { it.isNotBlank() } ?: display!!, display?.takeIf { it.isNotBlank() } ?: speech!!)
    }

    /** The final text block: the structured-output JSON when it is one, otherwise plain text. */
    fun answerOfText(text: String): Answer? {
        val t = text.trim()
        if (t.isEmpty()) return null
        if (t.startsWith("{")) runCatching { answerOf(JSONObject(t)) }.getOrNull()?.let { return it }
        return Answer(t, t)
    }

    private fun firstString(o: JSONObject, vararg keys: String): String? {
        for (k in keys) if (o.has(k) && !o.isNull(k)) o.optString(k).takeIf { it.isNotBlank() }?.let { return it.trim() }
        return null
    }

    /** Why the server refused ({"error": .., "reason": ..}), or null. */
    fun errorReason(body: String?): String? = body?.let {
        runCatching { JSONObject(it).optString("reason").takeIf { r -> r.isNotEmpty() } }.getOrNull()
    }

    /** The server's error code in a non-200 body ({"error": "..."}, or {"kind":"error","reason": "..."} on a 502), or null. */
    fun errorCode(body: String?): String? = body?.let {
        runCatching {
            val o = JSONObject(it)
            o.optString("error").takeIf { e -> e.isNotEmpty() }
                ?: o.optString("reason").takeIf { r -> r.isNotEmpty() && o.optString("kind") == "error" }
        }.getOrNull()
    }
}
