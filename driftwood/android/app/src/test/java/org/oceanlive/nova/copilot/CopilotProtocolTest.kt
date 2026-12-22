package org.oceanlive.nova.copilot

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CopilotProtocolTest {
    private val ctx = CopilotProtocol.Context("mi", "F", "2026-12-13T08:40:00-06:00", driving = true)

    @Test fun requestShape() {
        val body = JSONObject(CopilotProtocol.request("abcd1234", "  find a   fast charger ", ctx, JSONArray(), null))
        assertEquals(1, body.getInt("v"))
        assertEquals("abcd1234", body.getString("device"))
        assertEquals("find a fast charger", body.getString("question"))
        assertTrue(body.isNull("state"))
        assertEquals(0, body.getJSONArray("turns").length())
        val c = body.getJSONObject("context")
        assertEquals("mi", c.getString("units")); assertTrue(c.getBoolean("driving"))
        // never a position
        assertFalse(body.toString().contains("lat")); assertFalse(body.toString().contains("lon\""))
    }

    @Test fun questionIsClipped() {
        assertEquals(CopilotProtocol.MAX_QUESTION_CHARS, CopilotProtocol.cleanQuestion("a".repeat(900)).length)
    }

    @Test fun parsesToolUse() {
        val r = CopilotProtocol.parseReply("""{"content":[{"type":"thinking","thinking":"","signature":"sig"},
            {"type":"tool_use","id":"toolu_1","name":"find_chargers","input":{"fast_only":true}},
            {"type":"tool_use","id":"toolu_2","name":"get_car_status","input":{}}],"stop_reason":"tool_use","state":"s.1"}""")
        assertTrue(r.wantsTools)
        assertEquals(listOf("toolu_1", "toolu_2"), r.toolUses.map { it.id })
        assertTrue(r.toolUses[0].input.getBoolean("fast_only"))
        assertEquals("s.1", r.state)
        assertNull(r.answer)
        // content kept unchanged (thinking signature included)
        assertEquals("sig", r.content.getJSONObject(0).getString("signature"))
    }

    @Test fun parsesStructuredAnswer() {
        val r = CopilotProtocol.parseReply("""{"content":[{"type":"text","text":"{\"speech\":\"Yes, with 24% left.\",\"display\":\"You'll arrive with about 24%.\"}"}],"stop_reason":"end_turn","state":"x"}""")
        assertFalse(r.wantsTools)
        assertEquals("Yes, with 24% left.", r.answer!!.speech)
        assertEquals("You'll arrive with about 24%.", r.answer!!.display)
    }

    @Test fun parsesAnswerObjectAndPlainText() {
        val a = CopilotProtocol.parseReply("""{"content":[],"stop_reason":"end_turn","state":null,"answer":{"speech":"Hi"}}""").answer!!
        assertEquals("Hi", a.speech); assertEquals("Hi", a.display)
        val b = CopilotProtocol.parseReply("""{"content":[{"type":"text","text":"Plain answer."}],"stop_reason":"end_turn"}""").answer!!
        assertEquals("Plain answer.", b.speech)
    }

    @Test(expected = CopilotProtocol.BadReply::class) fun badReply() { CopilotProtocol.parseReply("<html>") }

    @Test fun toolResultsInOneTurnInOrder() {
        val uses = listOf(CopilotProtocol.ToolUse("a", "x", JSONObject()), CopilotProtocol.ToolUse("b", "y", JSONObject()))
        val t = CopilotProtocol.toolResultsTurn(uses, mapOf("b" to CopilotProtocol.ToolResult("b", "{\"ok\":1}")))
        assertEquals("user", t.getString("role"))
        val c = t.getJSONArray("content")
        assertEquals(2, c.length())
        assertEquals("a", c.getJSONObject(0).getString("tool_use_id"))
        assertTrue(c.getJSONObject(0).getBoolean("is_error"))          // missing result -> error result, never absent
        assertEquals("{\"ok\":1}", c.getJSONObject(1).getString("content"))
        assertEquals("tool_result", c.getJSONObject(1).getString("type"))
    }

    @Test fun clipKeepsLimitAndJson() {
        val big = JSONObject().put("x", "y".repeat(20_000)).toString()
        val c = CopilotProtocol.clip(big)
        assertTrue(c.length <= CopilotProtocol.MAX_TOOL_RESULT_CHARS)
        JSONObject(c)  // still JSON
        assertEquals("{}", CopilotProtocol.clip("{}"))
    }

    @Test fun clipDropsListItemsNotTheWholeResult() {
        val list = org.json.JSONArray()
        for (i in 1..60) list.put(JSONObject().put("id", "c$i").put("name", "Charging place with a \"quoted\" name $i").put("address", "x".repeat(80)))
        val c = JSONObject(CopilotProtocol.clip(JSONObject().put("from", "here").put("tags", org.json.JSONArray(listOf("a", "b"))).put("chargers", list).toString()))
        assertTrue(c.toString().length <= CopilotProtocol.MAX_TOOL_RESULT_CHARS)
        assertTrue(c.getBoolean("truncated"))
        assertEquals("here", c.getString("from"))
        assertEquals(2, c.getJSONArray("tags").length())
        val kept = c.getJSONArray("chargers")
        assertTrue("${kept.length()}", kept.length() in 20..59)
        assertEquals("c1", kept.getJSONObject(0).getString("id"))    // the nearest (first) ones stay
    }

    @Test fun clipOfTextFullOfQuotesStillFits() {
        for (ch in listOf("\"", "\\", "\u0001")) {
            val c = CopilotProtocol.clip(ch.repeat(9_000))
            assertTrue(c.length <= CopilotProtocol.MAX_TOOL_RESULT_CHARS)
            assertTrue(JSONObject(c).getString("partial").length > 500)
        }
    }

    @Test fun errorCodes() {
        assertEquals("stale_state", CopilotProtocol.errorCode("{\"error\":\"stale_state\"}"))
        assertNull(CopilotProtocol.errorCode("nope"))
        assertEquals(CopilotError.Kind.SIGNED_OUT, CopilotClient.errorOf(CopilotClient.HttpError(401, "{\"error\":\"signin_required\"}")).kind)
        assertEquals(CopilotError.Kind.STALE, CopilotClient.errorOf(CopilotClient.HttpError(409, null)).kind)
        assertEquals(CopilotError.Kind.LIMIT, CopilotClient.errorOf(CopilotClient.HttpError(429, null)).kind)
        assertEquals(CopilotError.Kind.DISABLED, CopilotClient.errorOf(CopilotClient.HttpError(404, null)).kind)
        assertEquals(CopilotError.Kind.SERVER, CopilotClient.errorOf(CopilotClient.HttpError(500, null)).kind)
        assertEquals(CopilotError.Kind.OFFLINE, CopilotClient.errorOf(java.net.UnknownHostException("x")).kind)
    }

    @Test fun refusalsSayWhichLimitItIs() {
        fun kind(code: Int, body: String) = CopilotClient.errorOf(CopilotClient.HttpError(code, body)).kind
        assertEquals(CopilotError.Kind.LIMIT, kind(429, """{"error":"rate_limited","reason":"daily_limit"}"""))
        assertEquals(CopilotError.Kind.TOO_LONG, kind(429, """{"error":"rate_limited","reason":"conversation_budget"}"""))
        assertEquals(CopilotError.Kind.DISABLED, kind(429, """{"error":"rate_limited","reason":"not_enabled"}"""))
        assertEquals(CopilotError.Kind.DISABLED, kind(429, """{"error":"rate_limited","reason":"blocked"}"""))
        assertEquals(CopilotError.Kind.DISABLED, kind(503, """{"error":"budget"}"""))
        assertEquals(CopilotError.Kind.DISABLED, kind(503, """{"error":"not_configured"}"""))
        assertEquals(CopilotError.Kind.SERVER, kind(503, """{"error":"busy"}"""))
        assertNull(CopilotProtocol.errorReason("nope"))
        assertNull(CopilotProtocol.errorReason("""{"error":"busy"}"""))
    }

    // ---- the exact reply shapes of ask-proxy src/copilot.ts

    @Test fun serverToolsReply() {
        val r = CopilotProtocol.parseReply("""{"v":1,"kind":"tools","round":1,"content":[{"type":"thinking","thinking":"","signature":"sig"},
            {"type":"tool_use","id":"toolu_1","name":"find_chargers","input":{"where":"along_route","min_power_kw":50,"amenities":["coffee"]}}],
            "toolCalls":[{"id":"toolu_1","name":"find_chargers","input":{"where":"along_route"}}],"state":"abc.def"}""")
        assertTrue(r.wantsTools); assertEquals("abc.def", r.state); assertEquals(listOf("toolu_1"), r.toolUses.map { it.id })
        assertEquals(2, r.content.length()); assertNull(r.answer)
    }

    @Test fun serverAnswerReply() {
        val r = CopilotProtocol.parseReply("""{"v":1,"kind":"answer","content":[{"type":"text","text":"{\"speech\":\"Yes.\",\"screen\":\"Arrive with 24%.\"}"}],
            "answer":{"speech":"Yes.","screen":"Arrive with 24%."},"followUpsLeft":2,"state":"s.t"}""")
        assertFalse(r.wantsTools); assertEquals("Yes.", r.answer!!.speech); assertEquals("Arrive with 24%.", r.answer!!.display); assertEquals("s.t", r.state)
        val last = CopilotProtocol.parseReply("""{"v":1,"kind":"answer","content":[{"type":"text","text":"x"}],"answer":{"speech":"A","screen":"B"},"followUpsLeft":0,"state":null}""")
        assertNull(last.state)
    }

    @Test fun serverDeclinedReply() {
        val r = CopilotProtocol.parseReply("""{"v":1,"kind":"declined","reason":"refusal","speech":"Sorry, I can't help with that one."}""")
        assertFalse(r.wantsTools); assertNull(r.state); assertEquals("Sorry, I can't help with that one.", r.answer!!.speech)
    }

    @Test fun serverErrorBodies() {
        assertEquals("max_tokens", CopilotProtocol.errorCode("""{"v":1,"kind":"error","reason":"max_tokens"}"""))
        assertEquals("bad_request", CopilotProtocol.errorCode("""{"error":"bad_request","reason":"rounds"}"""))
        assertEquals(CopilotError.Kind.LIMIT, CopilotClient.errorOf(CopilotClient.HttpError(429, """{"error":"rate_limited","reason":"daily_limit"}""")).kind)
        assertEquals(CopilotError.Kind.SIGNED_OUT, CopilotClient.errorOf(CopilotClient.HttpError(401, """{"error":"signin_required"}""")).kind)
        assertEquals(CopilotError.Kind.STALE, CopilotClient.errorOf(CopilotClient.HttpError(409, """{"error":"stale_state","reason":"hash"}""")).kind)
    }

    @Test fun langTagIsServerSafe() {
        assertEquals("en-US", CopilotSession.langTag(java.util.Locale.US))
        assertEquals("de", CopilotSession.langTag(java.util.Locale.GERMAN))
        assertEquals("en-US", CopilotSession.langTag(java.util.Locale.forLanguageTag("en-US-u-ca-gregory")))
    }

    @Test fun answersAreClamped() {
        val long = "First sentence here. " + "word ".repeat(120)
        val c = CopilotProtocol.clamp(long, CopilotProtocol.MAX_SPEECH_CHARS)
        assertTrue(c.length <= CopilotProtocol.MAX_SPEECH_CHARS)
        assertEquals("Short.", CopilotProtocol.clamp("Short.", 300))
        val a = CopilotProtocol.clamped(CopilotProtocol.Answer("x ".repeat(400), "y ".repeat(400)))
        assertTrue(a.speech.length <= 300 && a.display.length <= 400)
    }
}
