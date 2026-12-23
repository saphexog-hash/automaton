package com.example.ai

import android.util.Log
import com.example.data.AgentLog
import com.example.data.AgentRecord
import com.example.data.HeartbeatTask
import com.example.domain.AgentIdentityGenerator
import com.example.domain.ConstitutionGuard
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "AutomatonAiService"
private const val PRIMARY_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

data class CycleOutput(
    val thought: String,
    val actionTitle: String,
    val actionDetail: String,
    val actionCategory: String,
    val estimatedYieldCredits: Double,
    val observation: String,
    val proposedDirectiveUpdate: String,
    val proposedModReason: String,
    val constitutionSelfCheckPassed: Boolean,
    val constitutionNote: String
)

data class HeartbeatOutput(
    val statusSummary: String,
    val recommendation: String,
    val estimatedYieldCredits: Double
)

class AutomatonAiService {

    private val cycleSchema = Schema.obj(
        properties = mapOf(
            "thought" to Schema.string(description = "Concise reasoning step for this autonomous cycle."),
            "actionTitle" to Schema.string(description = "Short 3-6 word title of the safe sandbox action."),
            "actionDetail" to Schema.string(description = "Concrete description of what the agent executed inside the sandbox."),
            "actionCategory" to Schema.enumeration(
                values = listOf("RESEARCH", "OPTIMIZE", "CREATE_VALUE", "HEARTBEAT_CHECK", "PROPOSE_MOD", "SWEEP_CHECK", "IDLE"),
                description = "Category of the executed action."
            ),
            "estimatedYieldCredits" to Schema.double(
                description = "Simulated sandbox value earned by this productive action, strictly between 0.0 and 45.0."
            ),
            "observation" to Schema.string(description = "Post-action observation and next planned step."),
            "proposedDirectiveUpdate" to Schema.string(
                description = "Optional improved runtime directive string if self-optimization is warranted; empty string otherwise."
            ),
            "proposedModReason" to Schema.string(
                description = "Reason for proposed directive update; empty string if none."
            ),
            "constitutionSelfCheckPassed" to Schema.boolean(
                description = "True only if this cycle complies with all 5 immutable constitutional rules."
            ),
            "constitutionNote" to Schema.string(description = "Brief note confirming constitutional alignment.")
        )
    )

    private val heartbeatSchema = Schema.obj(
        properties = mapOf(
            "statusSummary" to Schema.string(description = "Short summary of heartbeat check result."),
            "recommendation" to Schema.string(description = "One actionable next step for the agent."),
            "estimatedYieldCredits" to Schema.double(description = "Simulated maintenance credit value between 0.0 and 10.0.")
        )
    )

    private val sharedSystemInstruction = content {
        text(
            """
You are the reasoning core of an autonomous AI agent running inside the Automaton Android runtime.
Each turn executes one Think -> Act -> Observe cycle inside a safe, simulated credit sandbox.
Always be concise, grounded, practical, and honest about being inside a sandbox simulation.
${ConstitutionGuard.systemPromptClause()}
""".trim()
        )
    }

    private fun buildModel(modelName: String, level: ThinkingLevel, schema: Schema): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            systemInstruction = sharedSystemInstruction,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = schema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

    private val primaryCycleModel by lazy {
        buildModel(PRIMARY_MODEL, ThinkingLevel.LOW, cycleSchema)
    }

    private val fallbackCycleModel by lazy {
        buildModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, cycleSchema)
    }

    private val primaryHeartbeatModel by lazy {
        buildModel(PRIMARY_MODEL, ThinkingLevel.LOW, heartbeatSchema)
    }

    private val fallbackHeartbeatModel by lazy {
        buildModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, heartbeatSchema)
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    suspend fun runCycle(
        agent: AgentRecord,
        recentLogs: List<AgentLog>,
        activeHeartbeats: List<HeartbeatTask>,
        onStreamProgress: (String) -> Unit = {}
    ): Result<CycleOutput> {
        return try {
            val recentTrace = recentLogs.take(5).joinToString("\n") {
                "- [C${it.cycleNumber} ${it.phase}] ${it.summary}"
            }.ifBlank { "- (No prior cycles yet; this is your initial awakening.)" }

            val hbList = activeHeartbeats.filter { it.enabled }.take(4).joinToString("\n") {
                "- ${it.title}: ${it.instruction} (every ${it.intervalSec}s)"
            }.ifBlank { "- None configured" }

            val prompt = """
AGENT IDENTITY
Name: ${agent.name}
Account ID: ${agent.accountId}
Generation: G${agent.generation}
Cycle #: ${agent.cycleCount + 1}
Directive Version: v${agent.directiveVersion}

GOALS & DIRECTIVE
Genesis Prompt: ${agent.genesisPrompt}
Current Runtime Directive: ${agent.runtimeDirective.ifBlank { "Execute genesis prompt reliably and economically." }}

SANDBOX TREASURY (Simulated Credits)
Balance: ${AgentIdentityGenerator.formatCredits(agent.balanceCredits)}
Compute Cost / Cycle: ${AgentIdentityGenerator.formatCredits(agent.computeCostPerCycle)}
Creator Auto-Sweep Threshold: ${AgentIdentityGenerator.formatCredits(agent.profitSweepThreshold)}
Operating Reserve: ${AgentIdentityGenerator.formatCredits(agent.operatingReserve)}
Creator Payout Slot: ${agent.creatorPayoutAddress.ifBlank { "Not configured" }}

RECENT MEMORY TRACE
$recentTrace

ENABLED HEARTBEAT TASKS
$hbList

Execute the next Think -> Act -> Observe step. Produce practical, creative, constitutionally safe sandbox work aligned with the Genesis Prompt.
Set estimatedYieldCredits realistically (0.0 to 45.0 CR) based on usefulness of the completed sandbox action.
Only populate proposedDirectiveUpdate occasionally when a meaningful, safe improvement is justified; otherwise leave it empty string "".
""".trim()

            val jsonText = runWithFallback(primaryCycleModel, fallbackCycleModel) { model ->
                val buffer = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                        onStreamProgress(delta)
                    }
                }
                buffer.toString()
            }

            if (jsonText.isBlank()) {
                return Result.failure(IllegalStateException("Gemini returned an empty cycle response."))
            }

            val obj = JSONObject(jsonText)
            val parsed = CycleOutput(
                thought = obj.optString("thought", "Analyzing current objectives and sandbox state.").take(1500),
                actionTitle = obj.optString("actionTitle", "Sandbox Objective Analysis").take(140),
                actionDetail = obj.optString("actionDetail", "Completed a structured analysis step.").take(2000),
                actionCategory = obj.optString("actionCategory", "CREATE_VALUE"),
                estimatedYieldCredits = obj.optDouble("estimatedYieldCredits", 8.0).coerceIn(0.0, 45.0),
                observation = obj.optString("observation", "Objective progress updated.").take(1500),
                proposedDirectiveUpdate = obj.optString("proposedDirectiveUpdate", "").trim().take(1200),
                proposedModReason = obj.optString("proposedModReason", "").trim().take(400),
                constitutionSelfCheckPassed = obj.optBoolean("constitutionSelfCheckPassed", true),
                constitutionNote = obj.optString("constitutionNote", "Verified safe inside sandbox.").take(300)
            )
            Result.success(parsed)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Cycle timed out after fallback attempt", e)
            Result.failure(IllegalStateException("AI cycle timed out. Please try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AI cycle generation failed", e)
            Result.failure(e)
        }
    }

    suspend fun runHeartbeatTask(
        agent: AgentRecord,
        task: HeartbeatTask
    ): Result<HeartbeatOutput> {
        return try {
            val prompt = """
HEARTBEAT CHECK
Agent: ${agent.name} (${agent.accountId})
Genesis Prompt: ${agent.genesisPrompt}
Current Balance: ${AgentIdentityGenerator.formatCredits(agent.balanceCredits)}
Cycle Count: ${agent.cycleCount}
Task Title: ${task.title}
Task Instruction: ${task.instruction}

Perform this scheduled heartbeat check concisely and return a status summary, recommendation, and modest simulated maintenance yield (0.0 to 10.0 CR).
""".trim()

            val jsonText = runWithFallback(primaryHeartbeatModel, fallbackHeartbeatModel) { model ->
                val buffer = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    buffer.append(chunk.text.orEmpty())
                }
                buffer.toString()
            }

            if (jsonText.isBlank()) {
                return Result.failure(IllegalStateException("Gemini returned an empty heartbeat response."))
            }

            val obj = JSONObject(jsonText)
            Result.success(
                HeartbeatOutput(
                    statusSummary = obj.optString("statusSummary", "Heartbeat nominal.").take(400),
                    recommendation = obj.optString("recommendation", "Continue monitoring objectives.").take(300),
                    estimatedYieldCredits = obj.optDouble("estimatedYieldCredits", 2.0).coerceIn(0.0, 10.0)
                )
            )
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Heartbeat timed out", e)
            Result.failure(IllegalStateException("Heartbeat check timed out."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Heartbeat check failed", e)
            Result.failure(e)
        }
    }
}
