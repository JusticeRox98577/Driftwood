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
    data class State(val desired: Int? = null, val error: String? = null, val revision: Long = 0, val verified: Int? = null)
    private val edits = MutableStateFlow(State())
    val state = edits.asStateFlow()
    private var taps = 0L
    private var running = false

    fun tap(current: Int, more: Boolean, send: suspend (Int, Int) -> Outcome) {
        val old = edits.value
        val step = ChargeTire.plan(Target.LIMIT, old.desired ?: current, if (more) 1 else -1)
        if (step !is ChargeTire.Step.Go) return
        edits.value = old.copy(desired = step.to, error = null)
        taps++
        if (running) return
        running = true
        scope.launch {
            var from = current
            var problem: String? = null
            try {
                while (true) {
                    val before = taps
                    delay(quietMs)
                    if (before != taps) continue
                    val target = edits.value.desired ?: break
                    if (target == from) break
                    val outcome = send(from, target)
                    if (outcome !is Outcome.Confirmed) {
                        problem = ChargeTire.outcomeText(Target.LIMIT, outcome)
                        break
                    }
                    from = outcome.value
                    if (edits.value.desired == from) break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                problem = "Couldn’t verify the charge limit. Check the car’s reading."
            } finally {
                running = false
                edits.value = State(error = problem, revision = edits.value.revision + 1, verified = from.takeIf { problem == null })
            }
        }
    }
}

internal val energyLimit by lazy { ChargeLimitEdit(MainScope()) }
