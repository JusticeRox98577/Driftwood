package org.oceanlive.nova.copilot

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray

/** How a copilot question failed, so the car can word it and choose the offline fallback. */
class CopilotError(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Kind {
        /** No network, DNS failure, connect or read timeout. */
        OFFLINE,
        /** 401: the session token is gone or expired; sign in again in Settings. */
        SIGNED_OUT,
        /** 429 or 402: the account's daily copilot limit or balance. */
        LIMIT,
        /** The server has the copilot switched off (404/403), or off for this account, or its budget for the month is spent. */
        DISABLED,
        /** 409 stale_state: the conversation no longer matches its signed state (start again). */
        STALE,
        /** Any other 4xx/5xx, or a reply that isn't a /copilot reply. */
        SERVER,
        /** Claude still wanted tools after [CopilotProtocol.MAX_ROUNDS] rounds. */
        TOO_MANY_ROUNDS,
        /** The request would be over the server's body limit, or this conversation has cost as much as one may. */
        TOO_LONG,
    }
}

/** Sends one /copilot body and returns the 200 reply body; throws [CopilotError] otherwise. */
fun interface CopilotTransport {
    suspend fun send(body: String): String
}

/** Runs one tool on the car. Must not throw for ordinary failures: answer an error result instead. */
fun interface CopilotToolRunner {
    suspend fun run(use: CopilotProtocol.ToolUse): CopilotProtocol.ToolResult
}

/**
 * The tool loop for one conversation (a question and up to [CopilotProtocol.MAX_FOLLOW_UPS] follow-ups). Pure apart
 * from coroutines: the transport and the tools are injected, so the limits are unit-tested.
 *
 * One HTTP request is one Claude call. While Claude answers with tool_use, the car runs every requested tool at once
 * (each on [toolDispatcher], each with its own [toolTimeoutMs], e.g. 35 s for plan_route) and sends all the results back together in ONE user turn.
 * Not thread-safe: one question at a time (CopilotSession serialises them).
 */
class CopilotLoop(
    private val transport: CopilotTransport,
    private val tools: CopilotToolRunner,
    private val device: String,
    private val maxRounds: Int = CopilotProtocol.MAX_ROUNDS,
    /** Each tool's time limit (CopilotTools.timeoutMs): plan_route and near_destination need far more than a status. */
    private val toolTimeoutMs: (CopilotProtocol.ToolUse) -> Long = CopilotTools::timeoutMs,
    private val toolDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Called before each request with the round number (0-based), for the UI ("Checking chargers…"). */
    private val onRound: (round: Int, uses: List<CopilotProtocol.ToolUse>) -> Unit = { _, _ -> },
) {
    private var question: String? = null
    private var context: CopilotProtocol.Context? = null
    private var turns = JSONArray()
    private var state: String? = null
    var followUps = 0; private set
    /** HTTP requests made for the current question or follow-up. */
    var rounds = 0; private set

    /** A follow-up may be asked: the last question ended with an answer and the follow-up limit isn't reached. */
    val canFollowUp: Boolean get() = question != null && state != null && followUps < CopilotProtocol.MAX_FOLLOW_UPS

    fun reset() { question = null; context = null; turns = JSONArray(); state = null; followUps = 0 }

    /** A new question (the conversation starts over). */
    suspend fun ask(text: String, ctx: CopilotProtocol.Context): CopilotProtocol.Answer {
        reset()
        question = CopilotProtocol.cleanQuestion(text)
        context = ctx
        return runRounds()
    }

    /** A follow-up in the same conversation ("and how long would I charge there?"). */
    suspend fun followUp(text: String): CopilotProtocol.Answer {
        check(canFollowUp) { "no conversation to follow up" }
        followUps++
        turns.put(CopilotProtocol.followUpTurn(text))
        return runRounds()
    }

    private suspend fun runRounds(): CopilotProtocol.Answer {
        rounds = 0
        try {
            var lastUses: List<CopilotProtocol.ToolUse> = emptyList()
            while (true) {
                onRound(rounds, lastUses)
                val body = CopilotProtocol.request(device, question!!, context!!, turns, state)
                if (body.toByteArray(Charsets.UTF_8).size > CopilotProtocol.MAX_BODY_BYTES)
                    throw CopilotError(CopilotError.Kind.TOO_LONG, "conversation too long")
                rounds++
                val reply = try { CopilotProtocol.parseReply(transport.send(body)) }
                catch (e: CopilotProtocol.BadReply) { throw CopilotError(CopilotError.Kind.SERVER, "bad reply: ${e.message}", e) }
                state = reply.state
                turns.put(CopilotProtocol.assistantTurn(reply.content))
                if (!reply.wantsTools) {
                    return reply.answer ?: throw CopilotError(CopilotError.Kind.SERVER, "reply without an answer (${reply.stopReason})")
                }
                // Claude may call tools on rounds 1..maxRounds; the server forces an answer on the last one.
                if (rounds > maxRounds) throw CopilotError(CopilotError.Kind.TOO_MANY_ROUNDS, "too many tool rounds")
                lastUses = reply.toolUses
                val results = runTools(reply.toolUses)
                turns.put(CopilotProtocol.toolResultsTurn(reply.toolUses, results))
            }
        } catch (e: Throwable) {
            // A failed round leaves the conversation unusable (the next request would not match the signed state).
            reset()
            throw e
        }
    }

    /** All tools at once; one result per tool_use id, whatever happens to each. */
    private suspend fun runTools(uses: List<CopilotProtocol.ToolUse>): Map<String, CopilotProtocol.ToolResult> = coroutineScope {
        uses.distinctBy { it.id }.map { u ->
            async(toolDispatcher) {
                val r = withTimeoutOrNull(toolTimeoutMs(u)) {
                    try { tools.run(u) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Throwable) {
                        CopilotProtocol.ToolResult(u.id, CopilotProtocol.errorJson("tool_failed", e.javaClass.simpleName), true)
                    }
                } ?: CopilotProtocol.ToolResult(u.id, CopilotProtocol.errorJson("timeout", "The car took too long to answer."), true)
                u.id to r.copy(toolUseId = u.id, content = CopilotProtocol.clip(r.content))
            }
        }.awaitAll().toMap()
    }
}
