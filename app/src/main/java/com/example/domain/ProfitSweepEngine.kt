package com.example.domain

data class SweepEvaluation(
    val shouldSweep: Boolean,
    val sweepAmount: Double,
    val remainingBalance: Double,
    val reason: String
)

/**
 * Deterministic engine that checks whether an agent's simulated credit balance
 * exceeds its configured profit threshold and computes the surplus sweep to the creator payout slot.
 */
object ProfitSweepEngine {

    fun evaluate(
        balanceCredits: Double,
        thresholdCredits: Double,
        operatingReserveCredits: Double,
        creatorPayoutAddress: String,
        manualTrigger: Boolean = false
    ): SweepEvaluation {
        val target = creatorPayoutAddress.trim()
        if (target.isEmpty()) {
            return SweepEvaluation(
                shouldSweep = false,
                sweepAmount = 0.0,
                remainingBalance = balanceCredits,
                reason = "No creator payout account slot configured."
            )
        }

        val safeReserve = operatingReserveCredits.coerceAtLeast(0.0)
        val surplus = roundCredits(balanceCredits - safeReserve)

        if (!manualTrigger && balanceCredits < thresholdCredits) {
            return SweepEvaluation(
                shouldSweep = false,
                sweepAmount = 0.0,
                remainingBalance = balanceCredits,
                reason = "Balance below auto-sweep threshold (${AgentIdentityGenerator.formatCredits(thresholdCredits)})."
            )
        }

        if (surplus <= 0.01) {
            return SweepEvaluation(
                shouldSweep = false,
                sweepAmount = 0.0,
                remainingBalance = balanceCredits,
                reason = "No surplus above operating reserve (${AgentIdentityGenerator.formatCredits(safeReserve)})."
            )
        }

        val remaining = roundCredits((balanceCredits - surplus).coerceAtLeast(0.0))
        return SweepEvaluation(
            shouldSweep = true,
            sweepAmount = surplus,
            remainingBalance = remaining,
            reason = if (manualTrigger) {
                "Manual surplus sweep prepared to $target."
            } else {
                "Profit threshold reached (${AgentIdentityGenerator.formatCredits(thresholdCredits)}); sweeping surplus to $target."
            }
        )
    }

    fun roundCredits(value: Double): Double = Math.round(value * 100.0) / 100.0
}
