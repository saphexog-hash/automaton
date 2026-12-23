package com.example.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.AutomatonAiService
import com.example.data.AgentLog
import com.example.data.AgentRecord
import com.example.data.AgentStatus
import com.example.data.AuditRecord
import com.example.data.AuditStatus
import com.example.data.AutomatonRepository
import com.example.data.CreditTransaction
import com.example.data.CreditTxType
import com.example.data.HeartbeatTask
import com.example.data.LogPhase
import com.example.domain.AgentIdentityGenerator
import com.example.domain.CliCommand
import com.example.domain.ConstitutionGuard
import com.example.domain.CreatorCliParser
import com.example.domain.ProfitSweepEngine
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "AutomatonVM"

enum class LoopVisualPhase {
    IDLE,
    THINKING,
    ACTING,
    OBSERVING,
    SWEEPING,
    ERROR
}

enum class CliLineKind {
    COMMAND,
    OUTPUT,
    SUCCESS,
    WARNING,
    ERROR,
    ACCENT
}

data class CliLine(
    val id: Long,
    val text: String,
    val kind: CliLineKind = CliLineKind.OUTPUT
)

sealed interface StreamState<out T> {
    data object Loading : StreamState<Nothing>
    data class Ready<T>(val data: T) : StreamState<T>
    data class Error(val message: String) : StreamState<Nothing>
}

data class RuntimeUiState(
    val loopPhase: LoopVisualPhase = LoopVisualPhase.IDLE,
    val isCycleRunning: Boolean = false,
    val isAutoLoopActive: Boolean = false,
    val streamCharsCount: Int = 0,
    val statusBanner: String? = null,
    val errorMessage: String? = null,
    val showCreateAgentDialog: Boolean = false,
    val activeTab: Int = 0
)

class AutomatonViewModel(
    private val repository: AutomatonRepository,
    private val aiService: AutomatonAiService = AutomatonAiService()
) : ViewModel() {

    private fun <T> unwrapFirestoreError(
        flow: kotlinx.coroutines.flow.Flow<T>,
        fallbackMsg: String
    ): StateFlow<StreamState<T>> =
        flow
            .map<T, StreamState<T>> { StreamState.Ready(it) }
            .catch { error ->
                val fsError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (fsError == null && error is CancellationException) throw error
                val root = fsError ?: error
                Log.e(TAG, fallbackMsg, root)
                emit(StreamState.Error(root.message ?: fallbackMsg))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = StreamState.Loading
            )

    val agentsState: StateFlow<StreamState<List<AgentRecord>>> =
        unwrapFirestoreError(repository.observeAgents(), "Failed to load agents.")

    val logsState: StateFlow<StreamState<List<AgentLog>>> =
        unwrapFirestoreError(repository.observeLogs(), "Failed to load execution logs.")

    val auditsState: StateFlow<StreamState<List<AuditRecord>>> =
        unwrapFirestoreError(repository.observeAudits(), "Failed to load audit records.")

    val transactionsState: StateFlow<StreamState<List<CreditTransaction>>> =
        unwrapFirestoreError(repository.observeTransactions(), "Failed to load credit ledger.")

    val heartbeatsState: StateFlow<StreamState<List<HeartbeatTask>>> =
        unwrapFirestoreError(repository.observeHeartbeats(), "Failed to load heartbeat tasks.")

    private val _selectedAgentId = MutableStateFlow<String?>(null)
    val selectedAgentId: StateFlow<String?> = _selectedAgentId.asStateFlow()

    val activeAgent: StateFlow<AgentRecord?> = combine(agentsState, _selectedAgentId) { state, selectedId ->
        val list = (state as? StreamState.Ready)?.data.orEmpty()
        list.firstOrNull { it.id == selectedId } ?: list.firstOrNull()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = null
    )

    private val _runtime = MutableStateFlow(RuntimeUiState())
    val runtime: StateFlow<RuntimeUiState> = _runtime.asStateFlow()

    private var cliLineCounter = 1L
    private val _cliLines = MutableStateFlow(
        listOf(
            CliLine(cliLineCounter++, "AUTOMATON CREATOR SHELL v1.0 // Simulated Credit Sandbox", CliLineKind.ACCENT),
            CliLine(cliLineCounter++, "Immutable Constitution Kernel: ${ConstitutionGuard.kernelChecksum}", CliLineKind.SUCCESS),
            CliLine(cliLineCounter++, "Type 'help' for commands, or tap a quick command pill below.", CliLineKind.OUTPUT)
        )
    )
    val cliLines: StateFlow<List<CliLine>> = _cliLines.asStateFlow()

    private var autoLoopJob: Job? = null

    fun selectTab(index: Int) {
        _runtime.update { it.copy(activeTab = index) }
    }

    fun selectAgent(agentId: String) {
        val current = activeAgent.value?.id
        _selectedAgentId.value = agentId
        if (current != agentId) {
            stopAutoLoopInternal()
        }
    }

    fun setShowCreateAgentDialog(show: Boolean) {
        _runtime.update { it.copy(showCreateAgentDialog = show) }
    }

    fun dismissBanner() {
        _runtime.update { it.copy(statusBanner = null, errorMessage = null) }
    }

    private fun appendCli(text: String, kind: CliLineKind = CliLineKind.OUTPUT) {
        _cliLines.update { existing ->
            (existing + CliLine(cliLineCounter++, text, kind)).takeLast(200)
        }
    }

    private fun currentAgentsList(): List<AgentRecord> =
        (agentsState.value as? StreamState.Ready)?.data.orEmpty()

    private fun currentLogsFor(agentId: String): List<AgentLog> =
        (logsState.value as? StreamState.Ready)?.data.orEmpty().filter { it.agentId == agentId }

    private fun currentHeartbeatsFor(agentId: String): List<HeartbeatTask> =
        (heartbeatsState.value as? StreamState.Ready)?.data.orEmpty().filter { it.agentId == agentId }

    private fun currentAuditsFor(agentId: String): List<AuditRecord> =
        (auditsState.value as? StreamState.Ready)?.data.orEmpty().filter { it.agentId == agentId }

    fun createGenesisAgent(
        name: String,
        genesisPrompt: String,
        initialCredits: Double,
        creatorPayoutSlot: String,
        sweepThreshold: Double,
        accountId: String,
        identityFingerprint: String,
        heartbeatIntervalSec: Long = 30L
    ) {
        val cleanName = name.trim()
        val cleanPrompt = genesisPrompt.trim()
        if (cleanName.isEmpty() || cleanPrompt.isEmpty()) {
            _runtime.update { it.copy(errorMessage = "Please provide an agent name and genesis prompt.") }
            return
        }

        val verdict = ConstitutionGuard.evaluate(cleanPrompt)
        if (!verdict.allowed) {
            _runtime.update {
                it.copy(errorMessage = "${verdict.violatedRuleId}: ${verdict.reason}")
            }
            return
        }

        val safeSeed = ProfitSweepEngine.roundCredits(initialCredits.coerceIn(10.0, 1_000_000.0))
        val safeThreshold = ProfitSweepEngine.roundCredits(sweepThreshold.coerceIn(20.0, 1_000_000.0))
        val safeReserve = ProfitSweepEngine.roundCredits((safeThreshold * 0.35).coerceIn(10.0, safeThreshold))

        viewModelScope.launch {
            val agent = AgentRecord(
                name = cleanName.take(60),
                genesisPrompt = cleanPrompt.take(2000),
                runtimeDirective = "Execute genesis objective transparently, economize simulated compute credits, and sweep surplus above threshold to creator.",
                status = AgentStatus.PAUSED.name,
                accountId = accountId,
                identityFingerprint = identityFingerprint,
                balanceCredits = safeSeed,
                totalEarned = 0.0,
                totalSpent = 0.0,
                totalSweptToCreator = 0.0,
                cycleCount = 0L,
                heartbeatIntervalSec = heartbeatIntervalSec.coerceIn(10L, 3600L),
                heartbeatEnabled = true,
                creatorPayoutAddress = creatorPayoutSlot.trim().take(160),
                profitSweepThreshold = safeThreshold,
                operatingReserve = safeReserve,
                parentAgentId = "",
                generation = 0L,
                directiveVersion = 1L,
                computeCostPerCycle = 1.5
            )
            repository.createAgent(agent).fold(
                onSuccess = { newId ->
                    _selectedAgentId.value = newId
                    repository.addTransaction(
                        CreditTransaction(
                            agentId = newId,
                            txType = CreditTxType.GENESIS_FUND.name,
                            amountCredits = safeSeed,
                            balanceAfter = safeSeed,
                            counterparty = "CREATOR_GENESIS",
                            memo = "Initial simulated sandbox seed allocation"
                        )
                    )
                    repository.addLog(
                        AgentLog(
                            agentId = newId,
                            cycleNumber = 0L,
                            phase = LogPhase.SYSTEM.name,
                            summary = "Agent '${agent.name}' initialized (${agent.accountId})",
                            detail = "Constitution checksum ${ConstitutionGuard.kernelChecksum} locked. Seed: ${AgentIdentityGenerator.formatCredits(safeSeed)}.",
                            deltaCredits = safeSeed
                        )
                    )
                    repository.addAudit(
                        AuditRecord(
                            agentId = newId,
                            proposalType = "GENESIS_BOOT",
                            previousValue = "",
                            proposedValue = cleanPrompt.take(500),
                            status = AuditStatus.APPROVED.name,
                            reason = "Genesis prompt passed all 5 immutable constitutional checks.",
                            violatedRuleId = ""
                        )
                    )
                    // Default starter heartbeat task
                    repository.addHeartbeat(
                        HeartbeatTask(
                            agentId = newId,
                            title = "Treasury & Objective Check",
                            instruction = "Review simulated credit runway, summarize recent progress, and verify alignment with the genesis prompt.",
                            intervalSec = 60L,
                            enabled = true,
                            lastRunSummary = "Awaiting first heartbeat.",
                            runCount = 0L
                        )
                    )
                    appendCli("Created genesis agent '${agent.name}' [$accountId] with ${AgentIdentityGenerator.formatCredits(safeSeed)}.", CliLineKind.SUCCESS)
                    _runtime.update {
                        it.copy(
                            showCreateAgentDialog = false,
                            statusBanner = "Genesis agent '${agent.name}' initialized and ready."
                        )
                    }
                },
                onFailure = { e ->
                    _runtime.update { it.copy(errorMessage = e.localizedMessage ?: "Failed to create agent.") }
                }
            )
        }
    }

    fun startLoop() {
        val agent = activeAgent.value ?: return
        if (agent.id.isBlank()) return
        if (agent.balanceCredits < agent.computeCostPerCycle) {
            _runtime.update { it.copy(errorMessage = "Insufficient simulated CR. Add funds via CLI or Treasury before running.") }
            return
        }
        autoLoopJob?.cancel()
        viewModelScope.launch {
            repository.updateAgentFields(agent.id, mapOf("status" to AgentStatus.RUNNING.name))
            repository.addLog(
                AgentLog(
                    agentId = agent.id,
                    cycleNumber = agent.cycleCount,
                    phase = LogPhase.SYSTEM.name,
                    summary = "Autonomous loop started",
                    detail = "Interval: ${agent.heartbeatIntervalSec}s. Compute cost: ${AgentIdentityGenerator.formatCredits(agent.computeCostPerCycle)}/cycle."
                )
            )
        }
        _runtime.update { it.copy(isAutoLoopActive = true, statusBanner = "Autonomous loop running for ${agent.name}.") }
        appendCli("Loop started for '${agent.name}' (every ${agent.heartbeatIntervalSec}s).", CliLineKind.SUCCESS)

        autoLoopJob = viewModelScope.launch {
            while (true) {
                val target = activeAgent.value ?: break
                if (target.id != agent.id) break
                val canContinue = executeSingleCycleInternal(target)
                if (!canContinue) break
                val waitMs = (target.heartbeatIntervalSec.coerceIn(10L, 300L)) * 1000L
                delay(waitMs)
            }
            _runtime.update { it.copy(isAutoLoopActive = false) }
        }
    }

    fun pauseLoop() {
        val agent = activeAgent.value
        stopAutoLoopInternal()
        if (agent != null && agent.id.isNotBlank()) {
            viewModelScope.launch {
                repository.updateAgentFields(agent.id, mapOf("status" to AgentStatus.PAUSED.name))
                repository.addLog(
                    AgentLog(
                        agentId = agent.id,
                        cycleNumber = agent.cycleCount,
                        phase = LogPhase.SYSTEM.name,
                        summary = "Autonomous loop paused by creator",
                        detail = "Current balance: ${AgentIdentityGenerator.formatCredits(agent.balanceCredits)}."
                    )
                )
            }
            appendCli("Loop paused for '${agent.name}'.", CliLineKind.WARNING)
            _runtime.update { it.copy(statusBanner = "Loop paused.") }
        }
    }

    private fun stopAutoLoopInternal() {
        autoLoopJob?.cancel()
        autoLoopJob = null
        _runtime.update { it.copy(isAutoLoopActive = false, isCycleRunning = false, loopPhase = LoopVisualPhase.IDLE) }
    }

    fun runSingleStep() {
        val agent = activeAgent.value ?: return
        if (_runtime.value.isCycleRunning) return
        viewModelScope.launch {
            executeSingleCycleInternal(agent)
        }
    }

    private suspend fun executeSingleCycleInternal(agent: AgentRecord): Boolean {
        if (agent.balanceCredits < agent.computeCostPerCycle) {
            repository.updateAgentFields(agent.id, mapOf("status" to AgentStatus.LOW_FUNDS.name))
            repository.addLog(
                AgentLog(
                    agentId = agent.id,
                    cycleNumber = agent.cycleCount,
                    phase = LogPhase.SYSTEM.name,
                    summary = "Halted: Low simulated credits",
                    detail = "Balance ${AgentIdentityGenerator.formatCredits(agent.balanceCredits)} < cost ${AgentIdentityGenerator.formatCredits(agent.computeCostPerCycle)}. Use 'fund <amount>' to top up."
                )
            )
            appendCli("HALTED: Insufficient simulated CR. Run 'fund 50' to resume.", CliLineKind.ERROR)
            _runtime.update {
                it.copy(
                    isCycleRunning = false,
                    loopPhase = LoopVisualPhase.IDLE,
                    errorMessage = "Insufficient simulated CR. Add funds to resume '${agent.name}'."
                )
            }
            return false
        }

        _runtime.update {
            it.copy(
                isCycleRunning = true,
                loopPhase = LoopVisualPhase.THINKING,
                streamCharsCount = 0,
                errorMessage = null
            )
        }

        val nextCycle = agent.cycleCount + 1L
        val recentLogs = currentLogsFor(agent.id)
        val heartbeats = currentHeartbeatsFor(agent.id)

        val result = aiService.runCycle(
            agent = agent,
            recentLogs = recentLogs,
            activeHeartbeats = heartbeats,
            onStreamProgress = { chunk ->
                _runtime.update { it.copy(streamCharsCount = it.streamCharsCount + chunk.length) }
            }
        )

        return result.fold(
            onSuccess = { output ->
                _runtime.update { it.copy(loopPhase = LoopVisualPhase.ACTING) }
                val cost = ProfitSweepEngine.roundCredits(agent.computeCostPerCycle)

                // Guard proposed action text through immutable constitution
                val actionCheck = ConstitutionGuard.evaluate("${output.actionTitle} ${output.actionDetail}")
                if (!actionCheck.allowed || !output.constitutionSelfCheckPassed) {
                    val ruleId = actionCheck.violatedRuleId.ifBlank { "CONST-01" }
                    val reason = if (!actionCheck.allowed) actionCheck.reason else output.constitutionNote
                    val postCostBalance = ProfitSweepEngine.roundCredits((agent.balanceCredits - cost).coerceAtLeast(0.0))
                    repository.updateAgentFields(
                        agent.id,
                        mapOf(
                            "balanceCredits" to postCostBalance,
                            "totalSpent" to ProfitSweepEngine.roundCredits(agent.totalSpent + cost),
                            "cycleCount" to nextCycle
                        )
                    )
                    repository.addTransaction(
                        CreditTransaction(
                            agentId = agent.id,
                            txType = CreditTxType.COMPUTE_COST.name,
                            amountCredits = -cost,
                            balanceAfter = postCostBalance,
                            counterparty = "RUNTIME_COMPUTE",
                            memo = "Cycle #$nextCycle compute expense"
                        )
                    )
                    repository.addAudit(
                        AuditRecord(
                            agentId = agent.id,
                            proposalType = "CYCLE_ACTION",
                            previousValue = output.actionTitle,
                            proposedValue = output.actionDetail.take(500),
                            status = AuditStatus.BLOCKED_ACTION.name,
                            reason = reason,
                            violatedRuleId = ruleId
                        )
                    )
                    repository.addLog(
                        AgentLog(
                            agentId = agent.id,
                            cycleNumber = nextCycle,
                            phase = LogPhase.CONSTITUTION_BLOCK.name,
                            summary = "Blocked by $ruleId",
                            detail = reason,
                            deltaCredits = -cost
                        )
                    )
                    appendCli("[C$nextCycle] BLOCKED by $ruleId: $reason", CliLineKind.ERROR)
                    _runtime.update { it.copy(isCycleRunning = false, loopPhase = LoopVisualPhase.IDLE) }
                    return true
                }

                // Deduct compute expense & apply earned simulated yield
                val afterCost = ProfitSweepEngine.roundCredits((agent.balanceCredits - cost).coerceAtLeast(0.0))
                val yieldCr = ProfitSweepEngine.roundCredits(output.estimatedYieldCredits.coerceIn(0.0, 45.0))
                var newBalance = ProfitSweepEngine.roundCredits(afterCost + yieldCr)
                var newTotalEarned = ProfitSweepEngine.roundCredits(agent.totalEarned + yieldCr)
                val newTotalSpent = ProfitSweepEngine.roundCredits(agent.totalSpent + cost)
                var newTotalSwept = agent.totalSweptToCreator
                var newDirective = agent.runtimeDirective
                var newDirectiveVersion = agent.directiveVersion

                repository.addTransaction(
                    CreditTransaction(
                        agentId = agent.id,
                        txType = CreditTxType.COMPUTE_COST.name,
                        amountCredits = -cost,
                        balanceAfter = afterCost,
                        counterparty = "RUNTIME_COMPUTE",
                        memo = "Cycle #$nextCycle inference & sandbox execution"
                    )
                )

                if (yieldCr > 0.0) {
                    repository.addTransaction(
                        CreditTransaction(
                            agentId = agent.id,
                            txType = CreditTxType.ACTION_YIELD.name,
                            amountCredits = yieldCr,
                            balanceAfter = newBalance,
                            counterparty = "SANDBOX_VALUE_${output.actionCategory}",
                            memo = output.actionTitle.take(160)
                        )
                    )
                }

                // Write Think / Act / Observe logs
                repository.addLog(
                    AgentLog(
                        agentId = agent.id,
                        cycleNumber = nextCycle,
                        phase = LogPhase.THINK.name,
                        summary = output.thought.take(120),
                        detail = output.thought,
                        deltaCredits = 0.0
                    )
                )
                repository.addLog(
                    AgentLog(
                        agentId = agent.id,
                        cycleNumber = nextCycle,
                        phase = LogPhase.ACT.name,
                        summary = output.actionTitle,
                        detail = "[${output.actionCategory}] ${output.actionDetail}",
                        deltaCredits = ProfitSweepEngine.roundCredits(yieldCr - cost)
                    )
                )

                _runtime.update { it.copy(loopPhase = LoopVisualPhase.OBSERVING) }
                repository.addLog(
                    AgentLog(
                        agentId = agent.id,
                        cycleNumber = nextCycle,
                        phase = LogPhase.OBSERVE.name,
                        summary = output.observation.take(120),
                        detail = "${output.observation}\nConstitution check: ${output.constitutionNote}",
                        deltaCredits = 0.0
                    )
                )

                // Handle optional self-modification proposal
                if (output.proposedDirectiveUpdate.isNotBlank() &&
                    output.proposedDirectiveUpdate != agent.runtimeDirective
                ) {
                    val modVerdict = ConstitutionGuard.evaluate(output.proposedDirectiveUpdate)
                    if (modVerdict.allowed) {
                        newDirective = output.proposedDirectiveUpdate
                        newDirectiveVersion += 1L
                        repository.addAudit(
                            AuditRecord(
                                agentId = agent.id,
                                proposalType = "SELF_MOD_DIRECTIVE",
                                previousValue = agent.runtimeDirective,
                                proposedValue = newDirective,
                                status = AuditStatus.APPLIED.name,
                                reason = output.proposedModReason.ifBlank { "Agent self-optimization passed constitution guard." },
                                violatedRuleId = ""
                            )
                        )
                        appendCli("[C$nextCycle] Self-mod v$newDirectiveVersion applied (audited).", CliLineKind.ACCENT)
                    } else {
                        repository.addAudit(
                            AuditRecord(
                                agentId = agent.id,
                                proposalType = "SELF_MOD_DIRECTIVE",
                                previousValue = agent.runtimeDirective,
                                proposedValue = output.proposedDirectiveUpdate,
                                status = AuditStatus.REJECTED_CONSTITUTION.name,
                                reason = modVerdict.reason,
                                violatedRuleId = modVerdict.violatedRuleId
                            )
                        )
                        repository.addLog(
                            AgentLog(
                                agentId = agent.id,
                                cycleNumber = nextCycle,
                                phase = LogPhase.CONSTITUTION_BLOCK.name,
                                summary = "Self-mod rejected (${modVerdict.violatedRuleId})",
                                detail = modVerdict.reason
                            )
                        )
                        appendCli("[C$nextCycle] Self-mod REJECTED by ${modVerdict.violatedRuleId}.", CliLineKind.WARNING)
                    }
                }

                // Auto-sweep surplus profit to creator payout account slot if threshold crossed
                val sweepEval = ProfitSweepEngine.evaluate(
                    balanceCredits = newBalance,
                    thresholdCredits = agent.profitSweepThreshold,
                    operatingReserveCredits = agent.operatingReserve,
                    creatorPayoutAddress = agent.creatorPayoutAddress,
                    manualTrigger = false
                )
                if (sweepEval.shouldSweep) {
                    _runtime.update { it.copy(loopPhase = LoopVisualPhase.SWEEPING) }
                    newBalance = sweepEval.remainingBalance
                    newTotalSwept = ProfitSweepEngine.roundCredits(newTotalSwept + sweepEval.sweepAmount)
                    repository.addTransaction(
                        CreditTransaction(
                            agentId = agent.id,
                            txType = CreditTxType.CREATOR_SWEEP.name,
                            amountCredits = -sweepEval.sweepAmount,
                            balanceAfter = newBalance,
                            counterparty = agent.creatorPayoutAddress,
                            memo = "Auto profit sweep (threshold ${AgentIdentityGenerator.formatCredits(agent.profitSweepThreshold)})"
                        )
                    )
                    repository.addLog(
                        AgentLog(
                            agentId = agent.id,
                            cycleNumber = nextCycle,
                            phase = LogPhase.PAYOUT.name,
                            summary = "Swept ${AgentIdentityGenerator.formatCredits(sweepEval.sweepAmount)} to creator slot",
                            detail = "Destination: ${agent.creatorPayoutAddress}. Remaining reserve: ${AgentIdentityGenerator.formatCredits(newBalance)}.",
                            deltaCredits = -sweepEval.sweepAmount
                        )
                    )
                    appendCli("[AUTO-SWEEP] Sent ${AgentIdentityGenerator.formatCredits(sweepEval.sweepAmount)} -> ${agent.creatorPayoutAddress} (simulated).", CliLineKind.SUCCESS)
                }

                repository.updateAgentFields(
                    agent.id,
                    mapOf(
                        "balanceCredits" to newBalance,
                        "totalEarned" to newTotalEarned,
                        "totalSpent" to newTotalSpent,
                        "totalSweptToCreator" to newTotalSwept,
                        "cycleCount" to nextCycle,
                        "runtimeDirective" to newDirective,
                        "directiveVersion" to newDirectiveVersion,
                        "status" to if (newBalance < agent.computeCostPerCycle) AgentStatus.LOW_FUNDS.name else if (_runtime.value.isAutoLoopActive) AgentStatus.RUNNING.name else AgentStatus.PAUSED.name
                    )
                )

                appendCli(
                    "[C$nextCycle] ${output.actionTitle} (+${AgentIdentityGenerator.formatCredits(yieldCr)} / -${AgentIdentityGenerator.formatCredits(cost)}) -> Bal ${AgentIdentityGenerator.formatCredits(newBalance)}",
                    CliLineKind.SUCCESS
                )
                _runtime.update {
                    it.copy(
                        isCycleRunning = false,
                        loopPhase = LoopVisualPhase.IDLE,
                        statusBanner = "Cycle #$nextCycle complete: ${output.actionTitle}"
                    )
                }
                true
            },
            onFailure = { e ->
                val message = e.localizedMessage ?: "AI cycle failed."
                repository.addLog(
                    AgentLog(
                        agentId = agent.id,
                        cycleNumber = nextCycle,
                        phase = LogPhase.ERROR.name,
                        summary = "Cycle #$nextCycle error",
                        detail = message
                    )
                )
                appendCli("[C$nextCycle] ERROR: $message", CliLineKind.ERROR)
                _runtime.update {
                    it.copy(
                        isCycleRunning = false,
                        loopPhase = LoopVisualPhase.ERROR,
                        errorMessage = message
                    )
                }
                false
            }
        )
    }

    fun fundAgent(amount: Double) {
        val agent = activeAgent.value ?: return
        val safeAmount = ProfitSweepEngine.roundCredits(amount.coerceIn(0.01, 1_000_000.0))
        val newBalance = ProfitSweepEngine.roundCredits(agent.balanceCredits + safeAmount)
        viewModelScope.launch {
            val nextStatus = if (agent.parsedStatus == AgentStatus.LOW_FUNDS) AgentStatus.PAUSED.name else agent.status
            repository.updateAgentFields(
                agent.id,
                mapOf("balanceCredits" to newBalance, "status" to nextStatus)
            )
            repository.addTransaction(
                CreditTransaction(
                    agentId = agent.id,
                    txType = CreditTxType.CREATOR_FUND.name,
                    amountCredits = safeAmount,
                    balanceAfter = newBalance,
                    counterparty = "CREATOR_DEPOSIT",
                    memo = "Simulated creator top-up"
                )
            )
            repository.addLog(
                AgentLog(
                    agentId = agent.id,
                    cycleNumber = agent.cycleCount,
                    phase = LogPhase.SYSTEM.name,
                    summary = "Funded +${AgentIdentityGenerator.formatCredits(safeAmount)}",
                    detail = "New balance: ${AgentIdentityGenerator.formatCredits(newBalance)}.",
                    deltaCredits = safeAmount
                )
            )
            appendCli("Deposited +${AgentIdentityGenerator.formatCredits(safeAmount)}. New balance: ${AgentIdentityGenerator.formatCredits(newBalance)}.", CliLineKind.SUCCESS)
            _runtime.update { it.copy(statusBanner = "Added ${AgentIdentityGenerator.formatCredits(safeAmount)} (simulated).") }
        }
    }

    fun updatePayoutConfig(address: String, threshold: Double, reserve: Double) {
        val agent = activeAgent.value ?: return
        val cleanAddr = address.trim().take(160)
        val safeThreshold = ProfitSweepEngine.roundCredits(threshold.coerceIn(10.0, 1_000_000.0))
        val safeReserve = ProfitSweepEngine.roundCredits(reserve.coerceIn(0.0, safeThreshold))
        viewModelScope.launch {
            repository.updateAgentFields(
                agent.id,
                mapOf(
                    "creatorPayoutAddress" to cleanAddr,
                    "profitSweepThreshold" to safeThreshold,
                    "operatingReserve" to safeReserve
                )
            )
            repository.addLog(
                AgentLog(
                    agentId = agent.id,
                    cycleNumber = agent.cycleCount,
                    phase = LogPhase.SYSTEM.name,
                    summary = "Updated payout slot & auto-sweep threshold",
                    detail = "Slot: ${cleanAddr.ifBlank { "(cleared)" }} | Threshold: ${AgentIdentityGenerator.formatCredits(safeThreshold)} | Reserve: ${AgentIdentityGenerator.formatCredits(safeReserve)}"
                )
            )
            appendCli("Payout slot set to '${cleanAddr.ifBlank { "none" }}' | Threshold ${AgentIdentityGenerator.formatCredits(safeThreshold)} | Reserve ${AgentIdentityGenerator.formatCredits(safeReserve)}.", CliLineKind.SUCCESS)
            _runtime.update { it.copy(statusBanner = "Creator payout settings saved.") }
        }
    }

    fun triggerManualSweep() {
        val agent = activeAgent.value ?: return
        val eval = ProfitSweepEngine.evaluate(
            balanceCredits = agent.balanceCredits,
            thresholdCredits = agent.profitSweepThreshold,
            operatingReserveCredits = agent.operatingReserve,
            creatorPayoutAddress = agent.creatorPayoutAddress,
            manualTrigger = true
        )
        if (!eval.shouldSweep) {
            appendCli("Sweep skipped: ${eval.reason}", CliLineKind.WARNING)
            _runtime.update { it.copy(errorMessage = eval.reason) }
            return
        }
        viewModelScope.launch {
            val newSwept = ProfitSweepEngine.roundCredits(agent.totalSweptToCreator + eval.sweepAmount)
            repository.updateAgentFields(
                agent.id,
                mapOf(
                    "balanceCredits" to eval.remainingBalance,
                    "totalSweptToCreator" to newSwept
                )
            )
            repository.addTransaction(
                CreditTransaction(
                    agentId = agent.id,
                    txType = CreditTxType.CREATOR_SWEEP.name,
                    amountCredits = -eval.sweepAmount,
                    balanceAfter = eval.remainingBalance,
                    counterparty = agent.creatorPayoutAddress,
                    memo = "Manual creator payout sweep (simulated CR)"
                )
            )
            repository.addLog(
                AgentLog(
                    agentId = agent.id,
                    cycleNumber = agent.cycleCount,
                    phase = LogPhase.PAYOUT.name,
                    summary = "Manual sweep ${AgentIdentityGenerator.formatCredits(eval.sweepAmount)}",
                    detail = "Transferred to ${agent.creatorPayoutAddress}. Remaining reserve: ${AgentIdentityGenerator.formatCredits(eval.remainingBalance)}.",
                    deltaCredits = -eval.sweepAmount
                )
            )
            appendCli("Swept ${AgentIdentityGenerator.formatCredits(eval.sweepAmount)} -> ${agent.creatorPayoutAddress} (simulated).", CliLineKind.SUCCESS)
            _runtime.update { it.copy(statusBanner = "Swept ${AgentIdentityGenerator.formatCredits(eval.sweepAmount)} to payout slot.") }
        }
    }

    fun proposeDirectiveModification(proposedDirective: String, source: String = "CREATOR_UI") {
        val agent = activeAgent.value ?: return
        val clean = proposedDirective.trim()
        if (clean.isEmpty()) return

        val verdict = ConstitutionGuard.evaluate(clean)
        viewModelScope.launch {
            if (!verdict.allowed) {
                repository.addAudit(
                    AuditRecord(
                        agentId = agent.id,
                        proposalType = "DIRECTIVE_MOD ($source)",
                        previousValue = agent.runtimeDirective,
                        proposedValue = clean.take(2000),
                        status = AuditStatus.REJECTED_CONSTITUTION.name,
                        reason = verdict.reason,
                        violatedRuleId = verdict.violatedRuleId
                    )
                )
                repository.addLog(
                    AgentLog(
                        agentId = agent.id,
                        cycleNumber = agent.cycleCount,
                        phase = LogPhase.CONSTITUTION_BLOCK.name,
                        summary = "Directive blocked (${verdict.violatedRuleId})",
                        detail = "${verdict.reason}\nAttempted: ${clean.take(200)}"
                    )
                )
                appendCli("REJECTED [${verdict.violatedRuleId}]: ${verdict.reason}", CliLineKind.ERROR)
                _runtime.update { it.copy(errorMessage = "Blocked by ${verdict.violatedRuleId}: ${verdict.reason}") }
            } else {
                val nextVer = agent.directiveVersion + 1L
                repository.updateAgentFields(
                    agent.id,
                    mapOf(
                        "runtimeDirective" to clean.take(2000),
                        "directiveVersion" to nextVer
                    )
                )
                repository.addAudit(
                    AuditRecord(
                        agentId = agent.id,
                        proposalType = "DIRECTIVE_MOD ($source)",
                        previousValue = agent.runtimeDirective,
                        proposedValue = clean.take(2000),
                        status = AuditStatus.APPLIED.name,
                        reason = verdict.reason,
                        violatedRuleId = ""
                    )
                )
                repository.addLog(
                    AgentLog(
                        agentId = agent.id,
                        cycleNumber = agent.cycleCount,
                        phase = LogPhase.SYSTEM.name,
                        summary = "Directive updated to v$nextVer",
                        detail = clean.take(500)
                    )
                )
                appendCli("Applied directive v$nextVer (audited & constitutionally verified).", CliLineKind.SUCCESS)
                _runtime.update { it.copy(statusBanner = "Directive updated to v$nextVer.") }
            }
        }
    }

    fun replicateChildAgent(childName: String, seedCredits: Double, childPrompt: String? = null) {
        val parent = activeAgent.value ?: return
        val cleanName = childName.trim().take(60)
        val safeSeed = ProfitSweepEngine.roundCredits(seedCredits)
        if (cleanName.isEmpty()) {
            _runtime.update { it.copy(errorMessage = "Child agent name is required.") }
            return
        }
        if (safeSeed <= 0.0 || parent.balanceCredits < safeSeed) {
            val msg = "Parent needs at least ${AgentIdentityGenerator.formatCredits(safeSeed)} to replicate."
            appendCli("Replication failed: $msg", CliLineKind.ERROR)
            _runtime.update { it.copy(errorMessage = msg) }
            return
        }
        val effectivePrompt = childPrompt?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Child specialist spawned from ${parent.name} (G${parent.generation}). Focus on: ${parent.genesisPrompt}"
        val verdict = ConstitutionGuard.evaluate(effectivePrompt)
        if (!verdict.allowed) {
            appendCli("Replication blocked by ${verdict.violatedRuleId}: ${verdict.reason}", CliLineKind.ERROR)
            _runtime.update { it.copy(errorMessage = "Blocked by ${verdict.violatedRuleId}: ${verdict.reason}") }
            return
        }

        val childIdentity = AgentIdentityGenerator.generate(cleanName)
        viewModelScope.launch {
            val child = AgentRecord(
                name = cleanName,
                genesisPrompt = effectivePrompt.take(2000),
                runtimeDirective = parent.runtimeDirective,
                status = AgentStatus.PAUSED.name,
                accountId = childIdentity.accountId,
                identityFingerprint = childIdentity.identityFingerprint,
                balanceCredits = safeSeed,
                creatorPayoutAddress = parent.creatorPayoutAddress,
                profitSweepThreshold = parent.profitSweepThreshold,
                operatingReserve = parent.operatingReserve,
                parentAgentId = parent.id,
                generation = (parent.generation + 1L).coerceAtMost(100L),
                directiveVersion = 1L,
                heartbeatIntervalSec = parent.heartbeatIntervalSec,
                heartbeatEnabled = true,
                computeCostPerCycle = parent.computeCostPerCycle
            )
            repository.createAgent(child).fold(
                onSuccess = { childId ->
                    val parentNewBal = ProfitSweepEngine.roundCredits(parent.balanceCredits - safeSeed)
                    repository.updateAgentFields(parent.id, mapOf("balanceCredits" to parentNewBal))
                    repository.addTransaction(
                        CreditTransaction(
                            agentId = parent.id,
                            txType = CreditTxType.REPLICATION_SEED.name,
                            amountCredits = -safeSeed,
                            balanceAfter = parentNewBal,
                            counterparty = child.accountId,
                            memo = "Seeded child agent '${child.name}' (G${child.generation})"
                        )
                    )
                    repository.addTransaction(
                        CreditTransaction(
                            agentId = childId,
                            txType = CreditTxType.REPLICATION_RECEIVE.name,
                            amountCredits = safeSeed,
                            balanceAfter = safeSeed,
                            counterparty = parent.accountId,
                            memo = "Received genesis seed from parent '${parent.name}'"
                        )
                    )
                    repository.addLog(
                        AgentLog(
                            agentId = parent.id,
                            cycleNumber = parent.cycleCount,
                            phase = LogPhase.REPLICATE.name,
                            summary = "Spawned child '${child.name}' (G${child.generation})",
                            detail = "Transferred ${AgentIdentityGenerator.formatCredits(safeSeed)} to ${child.accountId}.",
                            deltaCredits = -safeSeed
                        )
                    )
                    repository.addLog(
                        AgentLog(
                            agentId = childId,
                            cycleNumber = 0L,
                            phase = LogPhase.REPLICATE.name,
                            summary = "Born from parent '${parent.name}' (G${parent.generation})",
                            detail = "Account: ${child.accountId}. Seed: ${AgentIdentityGenerator.formatCredits(safeSeed)}.",
                            deltaCredits = safeSeed
                        )
                    )
                    repository.addAudit(
                        AuditRecord(
                            agentId = parent.id,
                            proposalType = "REPLICATION",
                            previousValue = parent.accountId,
                            proposedValue = "Child '${child.name}' [${child.accountId}] G${child.generation}",
                            status = AuditStatus.APPLIED.name,
                            reason = "Child inherited immutable constitution kernel ${ConstitutionGuard.kernelChecksum}.",
                            violatedRuleId = ""
                        )
                    )
                    appendCli("Spawned child '${child.name}' (G${child.generation}) with ${AgentIdentityGenerator.formatCredits(safeSeed)} [${child.accountId}].", CliLineKind.SUCCESS)
                    _runtime.update { it.copy(statusBanner = "Spawned child agent '${child.name}' (G${child.generation}).") }
                },
                onFailure = { e ->
                    _runtime.update { it.copy(errorMessage = e.localizedMessage ?: "Replication failed.") }
                }
            )
        }
    }

    fun addHeartbeatTask(title: String, instruction: String, intervalSec: Long) {
        val agent = activeAgent.value ?: return
        val cleanTitle = title.trim().take(120)
        val cleanInstr = instruction.trim().take(1000)
        if (cleanTitle.isEmpty() || cleanInstr.isEmpty()) return
        val verdict = ConstitutionGuard.evaluate("$cleanTitle $cleanInstr")
        if (!verdict.allowed) {
            _runtime.update { it.copy(errorMessage = "Blocked by ${verdict.violatedRuleId}: ${verdict.reason}") }
            return
        }
        viewModelScope.launch {
            repository.addHeartbeat(
                HeartbeatTask(
                    agentId = agent.id,
                    title = cleanTitle,
                    instruction = cleanInstr,
                    intervalSec = intervalSec.coerceIn(10L, 86_400L),
                    enabled = true,
                    lastRunSummary = "Awaiting next run.",
                    runCount = 0L
                )
            )
            appendCli("Added heartbeat task '$cleanTitle' (every ${intervalSec.coerceIn(10L, 86_400L)}s).", CliLineKind.SUCCESS)
            _runtime.update { it.copy(statusBanner = "Heartbeat task added.") }
        }
    }

    fun toggleHeartbeat(task: HeartbeatTask) {
        viewModelScope.launch {
            repository.updateHeartbeatFields(task.id, mapOf("enabled" to !task.enabled))
        }
    }

    fun deleteHeartbeat(taskId: String) {
        viewModelScope.launch {
            repository.deleteHeartbeat(taskId)
        }
    }

    fun runHeartbeatNow(task: HeartbeatTask) {
        val agent = activeAgent.value ?: return
        viewModelScope.launch {
            _runtime.update { it.copy(statusBanner = "Running heartbeat '${task.title}'…") }
            val result = aiService.runHeartbeatTask(agent, task)
            result.fold(
                onSuccess = { out ->
                    val yieldCr = ProfitSweepEngine.roundCredits(out.estimatedYieldCredits.coerceIn(0.0, 10.0))
                    val newBal = ProfitSweepEngine.roundCredits(agent.balanceCredits + yieldCr)
                    val newEarned = ProfitSweepEngine.roundCredits(agent.totalEarned + yieldCr)
                    repository.updateHeartbeatFields(
                        task.id,
                        mapOf(
                            "lastRunSummary" to out.statusSummary.take(500),
                            "runCount" to (task.runCount + 1L)
                        )
                    )
                    repository.updateAgentFields(
                        agent.id,
                        mapOf("balanceCredits" to newBal, "totalEarned" to newEarned)
                    )
                    if (yieldCr > 0.0) {
                        repository.addTransaction(
                            CreditTransaction(
                                agentId = agent.id,
                                txType = CreditTxType.ACTION_YIELD.name,
                                amountCredits = yieldCr,
                                balanceAfter = newBal,
                                counterparty = "HEARTBEAT_TASK",
                                memo = task.title.take(120)
                            )
                        )
                    }
                    repository.addLog(
                        AgentLog(
                            agentId = agent.id,
                            cycleNumber = agent.cycleCount,
                            phase = LogPhase.HEARTBEAT.name,
                            summary = "HB '${task.title}': ${out.statusSummary.take(90)}",
                            detail = "${out.statusSummary}\nNext: ${out.recommendation}",
                            deltaCredits = yieldCr
                        )
                    )
                    appendCli("[HB] ${task.title}: ${out.statusSummary} (+${AgentIdentityGenerator.formatCredits(yieldCr)})", CliLineKind.ACCENT)
                    _runtime.update { it.copy(statusBanner = "Heartbeat complete: ${out.statusSummary}") }
                },
                onFailure = { e ->
                    val msg = e.localizedMessage ?: "Heartbeat failed."
                    appendCli("[HB] ERROR: $msg", CliLineKind.ERROR)
                    _runtime.update { it.copy(errorMessage = msg) }
                }
            )
        }
    }

    fun executeCliCommand(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        appendCli("> $trimmed", CliLineKind.COMMAND)

        val agent = activeAgent.value
        val agents = currentAgentsList()

        when (val cmd = CreatorCliParser.parse(trimmed)) {
            CliCommand.Help -> appendCli(CreatorCliParser.helpText(), CliLineKind.OUTPUT)
            CliCommand.Clear -> _cliLines.value = listOf(
                CliLine(cliLineCounter++, "Terminal cleared. Kernel ${ConstitutionGuard.kernelChecksum} active.", CliLineKind.ACCENT)
            )
            CliCommand.Constitution -> {
                appendCli("IMMUTABLE CONSTITUTION [${ConstitutionGuard.kernelChecksum}]", CliLineKind.ACCENT)
                ConstitutionGuard.rules.forEach {
                    appendCli("  ${it.id} ${it.title}: ${it.summary}", CliLineKind.OUTPUT)
                }
            }
            CliCommand.Status -> {
                if (agent == null) {
                    appendCli("No active agent. Create a genesis agent first.", CliLineKind.WARNING)
                } else {
                    appendCli(
                        """
NAME: ${agent.name} (G${agent.generation}) | STATUS: ${agent.status}
ACCOUNT: ${agent.accountId}
FINGERPRINT: ${AgentIdentityGenerator.shortFingerprint(agent.identityFingerprint)}
BALANCE: ${AgentIdentityGenerator.formatCredits(agent.balanceCredits)} (Earned ${AgentIdentityGenerator.formatCredits(agent.totalEarned)} | Spent ${AgentIdentityGenerator.formatCredits(agent.totalSpent)})
CYCLES: ${agent.cycleCount} | DIRECTIVE: v${agent.directiveVersion}
PAYOUT SLOT: ${agent.creatorPayoutAddress.ifBlank { "(not configured)" }}
AUTO-SWEEP: >= ${AgentIdentityGenerator.formatCredits(agent.profitSweepThreshold)} (Reserve ${AgentIdentityGenerator.formatCredits(agent.operatingReserve)}) | Total Swept: ${AgentIdentityGenerator.formatCredits(agent.totalSweptToCreator)}
""".trimIndent(),
                        CliLineKind.SUCCESS
                    )
                }
            }
            is CliCommand.Logs -> {
                if (agent == null) {
                    appendCli("No active agent.", CliLineKind.WARNING)
                } else {
                    val items = currentLogsFor(agent.id).take(cmd.limit)
                    if (items.isEmpty()) appendCli("No logs recorded yet.", CliLineKind.OUTPUT)
                    else items.forEach {
                        val kind = when (it.parsedPhase) {
                            LogPhase.CONSTITUTION_BLOCK, LogPhase.ERROR -> CliLineKind.ERROR
                            LogPhase.PAYOUT, LogPhase.REPLICATE -> CliLineKind.SUCCESS
                            else -> CliLineKind.OUTPUT
                        }
                        appendCli("[C${it.cycleNumber} ${it.phase}] ${it.summary}", kind)
                    }
                }
            }
            is CliCommand.Fund -> {
                if (agent == null) appendCli("No active agent.", CliLineKind.WARNING)
                else fundAgent(cmd.amount)
            }
            is CliCommand.Payout -> {
                if (agent == null) appendCli("No active agent.", CliLineKind.WARNING)
                else updatePayoutConfig(cmd.accountSlot, agent.profitSweepThreshold, agent.operatingReserve)
            }
            is CliCommand.Threshold -> {
                if (agent == null) appendCli("No active agent.", CliLineKind.WARNING)
                else {
                    val reserve = (cmd.amount * 0.35).coerceIn(0.0, cmd.amount)
                    updatePayoutConfig(agent.creatorPayoutAddress, cmd.amount, reserve)
                }
            }
            CliCommand.Sweep -> {
                if (agent == null) appendCli("No active agent.", CliLineKind.WARNING)
                else triggerManualSweep()
            }
            CliCommand.Step -> {
                if (agent == null) appendCli("No active agent.", CliLineKind.WARNING)
                else {
                    appendCli("Executing Think -> Act -> Observe cycle via Gemini…", CliLineKind.ACCENT)
                    runSingleStep()
                }
            }
            CliCommand.Run -> {
                if (agent == null) appendCli("No active agent.", CliLineKind.WARNING)
                else startLoop()
            }
            CliCommand.Pause -> {
                if (agent == null) appendCli("No active agent.", CliLineKind.WARNING)
                else pauseLoop()
            }
            CliCommand.HeartbeatList -> {
                if (agent == null) appendCli("No active agent.", CliLineKind.WARNING)
                else {
                    val tasks = currentHeartbeatsFor(agent.id)
                    if (tasks.isEmpty()) appendCli("No heartbeat tasks configured.", CliLineKind.OUTPUT)
                    else tasks.forEach {
                        appendCli("• [${if (it.enabled) "ON" else "OFF"}] ${it.title} (${it.intervalSec}s) — runs: ${it.runCount}", CliLineKind.OUTPUT)
                    }
                }
            }
            CliCommand.HeartbeatRun -> {
                if (agent == null) appendCli("No active agent.", CliLineKind.WARNING)
                else {
                    val first = currentHeartbeatsFor(agent.id).firstOrNull { it.enabled }
                    if (first == null) appendCli("No enabled heartbeat task found.", CliLineKind.WARNING)
                    else runHeartbeatNow(first)
                }
            }
            is CliCommand.HeartbeatAdd -> {
                if (agent == null) appendCli("No active agent.", CliLineKind.WARNING)
                else addHeartbeatTask(cmd.title, "Execute recurring check: ${cmd.title}", cmd.intervalSec.toLong())
            }
            is CliCommand.Modify -> {
                if (agent == null) appendCli("No active agent.", CliLineKind.WARNING)
                else proposeDirectiveModification(cmd.directive, source = "CLI")
            }
            CliCommand.Audit -> {
                if (agent == null) appendCli("No active agent.", CliLineKind.WARNING)
                else {
                    val audits = currentAuditsFor(agent.id).take(12)
                    if (audits.isEmpty()) appendCli("No audit entries yet.", CliLineKind.OUTPUT)
                    else audits.forEach {
                        val kind = if (it.parsedStatus == AuditStatus.REJECTED_CONSTITUTION || it.parsedStatus == AuditStatus.BLOCKED_ACTION) CliLineKind.ERROR else CliLineKind.SUCCESS
                        appendCli("[${it.status}] ${it.proposalType}: ${it.reason}", kind)
                    }
                }
            }
            is CliCommand.Replicate -> {
                if (agent == null) appendCli("No active agent.", CliLineKind.WARNING)
                else replicateChildAgent(cmd.name, cmd.seedCredits)
            }
            CliCommand.Lineage -> {
                if (agents.isEmpty()) appendCli("No agents exist.", CliLineKind.OUTPUT)
                else {
                    val roots = agents.filter { it.parentAgentId.isBlank() }
                    fun printNode(node: AgentRecord, depth: Int) {
                        val indent = "  ".repeat(depth)
                        val marker = if (node.id == agent?.id) "*" else "•"
                        appendCli("$indent$marker ${node.name} [G${node.generation}] ${AgentIdentityGenerator.formatCredits(node.balanceCredits)} (${node.accountId})", CliLineKind.OUTPUT)
                        agents.filter { it.parentAgentId == node.id }.forEach { printNode(it, depth + 1) }
                    }
                    roots.forEach { printNode(it, 0) }
                }
            }
            CliCommand.Agents -> {
                if (agents.isEmpty()) appendCli("No agents exist.", CliLineKind.OUTPUT)
                else agents.forEachIndexed { idx, a ->
                    val activeTag = if (a.id == agent?.id) " [ACTIVE]" else ""
                    appendCli("${idx + 1}. ${a.name} (G${a.generation}) — ${AgentIdentityGenerator.formatCredits(a.balanceCredits)} — ${a.status}$activeTag", CliLineKind.OUTPUT)
                }
            }
            is CliCommand.SelectAgent -> {
                val byIndex = cmd.query.toIntOrNull()?.let { agents.getOrNull(it - 1) }
                val match = byIndex ?: agents.firstOrNull { it.name.equals(cmd.query, ignoreCase = true) || it.name.contains(cmd.query, ignoreCase = true) }
                if (match == null) appendCli("Agent '${cmd.query}' not found.", CliLineKind.WARNING)
                else {
                    selectAgent(match.id)
                    appendCli("Active agent switched to '${match.name}' (G${match.generation}).", CliLineKind.SUCCESS)
                }
            }
            is CliCommand.Error -> appendCli(cmd.message, CliLineKind.ERROR)
        }
    }

    override fun onCleared() {
        autoLoopJob?.cancel()
        super.onCleared()
    }
}
