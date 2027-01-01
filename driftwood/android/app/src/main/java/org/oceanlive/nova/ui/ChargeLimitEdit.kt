package org.oceanlive.nova.ui

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.icc.ChargeTire
import org.oceanlive.nova.icc.ChargeTire.Outcome
import org.oceanlive.nova.icc.ChargeTire.Target

/** All edits run on the main thread. One worker finishes verification even if the
 * page closes. Further taps change its destination without cancelling a live write. */
internal class ChargeLimitEdit(private val scope: CoroutineScope, private val quietMs: Long = 375) {
    data class State(val desired: Int? = null, val error: String? = null, val revision: Long = 0, val verified: Int? = null,
                     val finishedAt: Long = 0L)
    private val edits = MutableStateFlow(State())
    val state = edits.asStateFlow()
    private var taps = 0L
    private var running = false

    fun tap(current: Int, more: Boolean, send: suspend (Int, Int) -> Outcome) {
        val old = edits.value
        val step = ChargeTire.plan(Target.LIMIT, old.desired ?: current, if (more) 1 else -1)
        if (step !is ChargeTire.Step.Go) return
        queue(current, step.to, send)
    }

    fun rate(current: ChargeTire.Rate?, target: ChargeTire.Rate, send: suspend (ChargeTire.Rate) -> ChargeTire.RateOutcome) {
        queue(current?.amps ?: 0, target.amps) { _, amps ->
            val reply = send(requireNotNull(ChargeTire.Rate.ofAmps(amps)))
            if (reply is ChargeTire.RateOutcome.Set && reply.verified) Outcome.Confirmed(reply.rate.amps)
            else Outcome.Refused(ChargeTire.rateOutcomeText(reply))
        }
    }

    private fun queue(current: Int, to: Int, send: suspend (Int, Int) -> Outcome) {
        edits.value = edits.value.copy(desired = to, error = null)
        taps++
        if (running) return
        running = true
        scope.launch {
            var from = current
            var problem: String? = null
            var unsure = false                                   // the car may have taken a value that wasn't confirmed
            try {
                while (true) {
                    val before = taps
                    delay(quietMs)
                    if (before != taps) continue
                    val target = edits.value.desired ?: break
                    if (target == from && !unsure) break
                    val outcome = send(from, target)
                    if (outcome !is Outcome.Confirmed) {
                        // the driver has chosen another one meanwhile: that one still goes out, by the same rules
                        if (edits.value.desired != target) { unsure = true; continue }
                        problem = ChargeTire.outcomeText(Target.LIMIT, outcome)
                        break
                    }
                    from = outcome.value; unsure = false
                    if (edits.value.desired == from) break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                problem = "Couldn’t verify the charge limit. Check the car’s reading."
            } finally {
                running = false
                edits.value = State(error = problem, revision = edits.value.revision + 1, verified = from.takeIf { problem == null },
                    finishedAt = System.nanoTime())
            }
        }
    }
}

internal val energyLimit by lazy { ChargeLimitEdit(MainScope()) }
internal val energyRate by lazy { ChargeLimitEdit(MainScope()) }
