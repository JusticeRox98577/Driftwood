package org.oceanlive.nova.copilot

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class CopilotLoopTest {
    private val ctx = CopilotProtocol.Context("km", "C", "2026-12-13T08:40:00+01:00", driving = false)

    private fun toolReply(round: Int, vararg names: String): String {
        val content = JSONArray()
        names.forEachIndexed { i, n -> content.put(JSONObject().put("type", "tool_use").put("id", "t${round}_$i").put("name", n).put("input", JSONObject())) }
        return JSONObject().put("content", content).put("stop_reason", "tool_use").put("state", "st$round").toString()
    }

    private fun answer(text: String, state: String = "fin") = JSONObject()
        .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", JSONObject().put("speech", text).put("display", text).toString())))
        .put("stop_reason", "end_turn").put("state", state).toString()

    private val okTools = CopilotToolRunner { u -> CopilotProtocol.ToolResult(u.id, "{\"ok\":true}") }

    @Test fun toolsThenAnswer() = runBlocking {
        val sent = ArrayList<JSONObject>()
        val replies = ArrayDeque(listOf(toolReply(1, "get_car_status", "find_chargers"), answer("Two chargers ahead.")))
        val loop = CopilotLoop({ b -> sent += JSONObject(b); replies.removeFirst() }, okTools, "dev12345", toolDispatcher = Dispatchers.Default)
        val a = loop.ask("find a fast charger with coffee", ctx)
        assertEquals("Two chargers ahead.", a.speech)
        assertEquals(2, sent.size)
        assertEquals(0, sent[0].getJSONArray("turns").length())
        assertTrue(sent[0].isNull("state"))
        val turns = sent[1].getJSONArray("turns")
        assertEquals(2, turns.length())
        assertEquals("assistant", turns.getJSONObject(0).getString("role"))
        val results = turns.getJSONObject(1).getJSONArray("content")
        assertEquals(2, results.length())                              // all results in ONE user turn
        assertEquals("t1_0", results.getJSONObject(0).getString("tool_use_id"))
        assertEquals("t1_1", results.getJSONObject(1).getString("tool_use_id"))
        assertEquals("st1", sent[1].getString("state"))
        assertEquals(sent[0].getString("question"), sent[1].getString("question"))
    }

    /** The exact /copilot reply shapes (ask-proxy src/copilot.ts): kind tools, then kind answer, then a follow-up. */
    @Test fun serverShapesWithFollowUp() = runBlocking {
        val sent = ArrayList<JSONObject>()
        val think = JSONObject().put("type", "thinking").put("thinking", "").put("signature", "sig==")
        val use = JSONObject().put("type", "tool_use").put("id", "toolu_A").put("name", "get_battery").put("input", JSONObject())
        val tools = JSONObject().put("v", 1).put("kind", "tools").put("round", 1).put("content", JSONArray().put(think).put(use))
            .put("toolCalls", JSONArray().put(JSONObject().put("id", "toolu_A").put("name", "get_battery").put("input", JSONObject()))).put("state", "S1")
        fun ans(state: String?, left: Int) = JSONObject().put("v", 1).put("kind", "answer")
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "{\"speech\":\"62%.\",\"screen\":\"Battery 62%\"}")))
            .put("answer", JSONObject().put("speech", "62%.").put("screen", "Battery 62%")).put("followUpsLeft", left)
            .put("state", state ?: JSONObject.NULL).toString()
        val replies = ArrayDeque(listOf(tools.toString(), ans("S2", 2), ans(null, 1)))
        val loop = CopilotLoop({ b -> sent += JSONObject(b); replies.removeFirst() }, okTools, "dev12345", toolDispatcher = Dispatchers.Default)
        val a = loop.ask("what's my battery", ctx)
        assertEquals("62%.", a.speech); assertEquals("Battery 62%", a.display)
        val t1 = sent[1].getJSONArray("turns")
        assertEquals("S1", sent[1].getString("state"))
        // the assistant content goes back unchanged, thinking block included
        assertEquals("sig==", t1.getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("signature"))
        assertTrue(loop.canFollowUp)
        loop.followUp("and the range")
        val t2 = sent[2].getJSONArray("turns")
        assertEquals(4, t2.length()); assertEquals("S2", sent[2].getString("state"))
        assertEquals("text", t2.getJSONObject(3).getJSONArray("content").getJSONObject(0).getString("type"))
        assertFalse(loop.canFollowUp)                                  // the server sent no state
    }

    @Test fun toolsRunInParallel() = runBlocking {
        val running = AtomicInteger(); var peak = 0
        val tools = CopilotToolRunner { u ->
            val n = running.incrementAndGet(); synchronized(this) { peak = maxOf(peak, n) }
            delay(200); running.decrementAndGet()
            CopilotProtocol.ToolResult(u.id, "{}")
        }
        val replies = ArrayDeque(listOf(toolReply(1, "a", "b", "c"), answer("ok")))
        CopilotLoop({ replies.removeFirst() }, tools, "dev12345", toolDispatcher = Dispatchers.Default).ask("q", ctx)
        assertEquals(3, peak)
    }

    @Test fun roundLimit() = runBlocking {
        var calls = 0
        val loop = CopilotLoop({ calls++; toolReply(calls, "get_car_status") }, okTools, "dev12345", maxRounds = 6, toolDispatcher = Dispatchers.Default)
        try { loop.ask("q", ctx); fail() } catch (e: CopilotError) { assertEquals(CopilotError.Kind.TOO_MANY_ROUNDS, e.kind) }
        assertEquals(7, calls)                // 6 tool rounds, then the forced-answer round still asked for tools
        assertFalse(loop.canFollowUp)
    }

    @Test fun toolTimeoutAndFailureBecomeErrorResults() = runBlocking {
        val tools = CopilotToolRunner { u ->
            when (u.name) { "slow" -> { delay(5_000); CopilotProtocol.ToolResult(u.id, "{}") }; else -> error("boom") }
        }
        val sent = ArrayList<JSONObject>()
        val replies = ArrayDeque(listOf(toolReply(1, "slow", "bad"), answer("done")))
        CopilotLoop({ b -> sent += JSONObject(b); replies.removeFirst() }, tools, "dev12345", toolTimeoutMs = { 100L }, toolDispatcher = Dispatchers.Default).ask("q", ctx)
        val res = sent[1].getJSONArray("turns").getJSONObject(1).getJSONArray("content")
        assertTrue(res.getJSONObject(0).getBoolean("is_error"))
        assertTrue(res.getJSONObject(0).getString("content").contains("timeout"))
        assertTrue(res.getJSONObject(1).getBoolean("is_error"))
    }

    @Test fun followUpsAppendAndAreLimited() = runBlocking {
        val sent = ArrayList<JSONObject>()
        var n = 0
        val loop = CopilotLoop({ b -> sent += JSONObject(b); answer("a${n++}") }, okTools, "dev12345", toolDispatcher = Dispatchers.Default)
        loop.ask("first", ctx)
        assertTrue(loop.canFollowUp)
        loop.followUp("and then?")
        val turns = sent[1].getJSONArray("turns")
        assertEquals(2, turns.length())
        assertEquals("user", turns.getJSONObject(1).getString("role"))
        assertEquals("text", turns.getJSONObject(1).getJSONArray("content").getJSONObject(0).getString("type"))
        assertEquals("first", sent[1].getString("question"))
        loop.followUp("and after?")
        assertFalse(loop.canFollowUp)        // MAX_FOLLOW_UPS = 2
    }

    @Test fun failureResetsConversation() = runBlocking {
        val loop = CopilotLoop({ throw CopilotError(CopilotError.Kind.OFFLINE, "x") }, okTools, "dev12345", toolDispatcher = Dispatchers.Default)
        try { loop.ask("q", ctx); fail() } catch (e: CopilotError) { assertEquals(CopilotError.Kind.OFFLINE, e.kind) }
        assertFalse(loop.canFollowUp)
    }

    @Test fun badReplyIsServerError() = runBlocking {
        val loop = CopilotLoop({ "{}" }, okTools, "dev12345", toolDispatcher = Dispatchers.Default)
        try { loop.ask("q", ctx); fail() } catch (e: CopilotError) { assertEquals(CopilotError.Kind.SERVER, e.kind) }
    }
}
