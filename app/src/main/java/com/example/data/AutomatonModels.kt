package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class AgentStatus {
    RUNNING,
    PAUSED,
    LOW_FUNDS,
    STOPPED;

    companion object {
        fun safeFrom(raw: String?): AgentStatus =
            entries.firstOrNull { it.name == raw } ?: PAUSED
    }
}

enum class LogPhase {
    THINK,
    ACT,
    OBSERVE,
    SYSTEM,
    HEARTBEAT,
    PAYOUT,
    REPLICATE,
    CONSTITUTION_BLOCK,
    CLI,
    ERROR;

    companion object {
        fun safeFrom(raw: String?): LogPhase =
            entries.firstOrNull { it.name == raw } ?: SYSTEM
    }
}

enum class AuditStatus {
    APPROVED,
    REJECTED_CONSTITUTION,
    APPLIED,
    BLOCKED_ACTION;

    companion object {
        fun safeFrom(raw: String?): AuditStatus =
            entries.firstOrNull { it.name == raw } ?: APPROVED
    }
}

enum class CreditTxType {
    GENESIS_FUND,
    CREATOR_FUND,
    COMPUTE_COST,
    ACTION_YIELD,
    CREATOR_SWEEP,
    REPLICATION_SEED,
    REPLICATION_RECEIVE;

    companion object {
        fun safeFrom(raw: String?): CreditTxType =
            entries.firstOrNull { it.name == raw } ?: GENESIS_FUND
    }
}

@Keep
@IgnoreExtraProperties
data class AgentRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val name: String = "",
    val genesisPrompt: String = "",
    val runtimeDirective: String = "",
    val status: String = AgentStatus.PAUSED.name,
    val accountId: String = "",
    val identityFingerprint: String = "",
    val balanceCredits: Double = 0.0,
    val totalEarned: Double = 0.0,
    val totalSpent: Double = 0.0,
    val totalSweptToCreator: Double = 0.0,
    val cycleCount: Long = 0L,
    val heartbeatIntervalSec: Long = 30L,
    val heartbeatEnabled: Boolean = true,
    val creatorPayoutAddress: String = "",
    val profitSweepThreshold: Double = 200.0,
    val operatingReserve: Double = 60.0,
    val parentAgentId: String = "",
    val generation: Long = 0L,
    val directiveVersion: Long = 1L,
    val computeCostPerCycle: Double = 1.5,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val parsedStatus: AgentStatus get() = AgentStatus.safeFrom(status)

    fun toCreateMap(ownerUid: String): Map<String, Any> = mapOf(
        "userId" to ownerUid,
        "name" to name.take(60),
        "genesisPrompt" to genesisPrompt.take(2000),
        "runtimeDirective" to runtimeDirective.take(2000),
        "status" to parsedStatus.name,
        "accountId" to accountId.take(80),
        "identityFingerprint" to identityFingerprint.take(128),
        "balanceCredits" to balanceCredits.coerceIn(0.0, 1_000_000_000.0),
        "totalEarned" to totalEarned.coerceIn(0.0, 1_000_000_000.0),
        "totalSpent" to totalSpent.coerceIn(0.0, 1_000_000_000.0),
        "totalSweptToCreator" to totalSweptToCreator.coerceIn(0.0, 1_000_000_000.0),
        "cycleCount" to cycleCount.coerceAtLeast(0L),
        "heartbeatIntervalSec" to heartbeatIntervalSec.coerceIn(5L, 86_400L),
        "heartbeatEnabled" to heartbeatEnabled,
        "creatorPayoutAddress" to creatorPayoutAddress.take(160),
        "profitSweepThreshold" to profitSweepThreshold.coerceIn(10.0, 1_000_000_000.0),
        "operatingReserve" to operatingReserve.coerceIn(0.0, 1_000_000_000.0),
        "parentAgentId" to parentAgentId.take(128),
        "generation" to generation.coerceIn(0L, 100L),
        "directiveVersion" to directiveVersion.coerceAtLeast(1L),
        "computeCostPerCycle" to computeCostPerCycle.coerceIn(0.1, 10_000.0),
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp()
    )
}

@Keep
@IgnoreExtraProperties
data class AgentLog(
    @DocumentId val id: String = "",
    val userId: String = "",
    val agentId: String = "",
    val cycleNumber: Long = 0L,
    val phase: String = LogPhase.SYSTEM.name,
    val summary: String = "",
    val detail: String = "",
    val deltaCredits: Double = 0.0,
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    val parsedPhase: LogPhase get() = LogPhase.safeFrom(phase)

    fun toCreateMap(ownerUid: String): Map<String, Any> = mapOf(
        "userId" to ownerUid,
        "agentId" to agentId,
        "cycleNumber" to cycleNumber.coerceAtLeast(0L),
        "phase" to parsedPhase.name,
        "summary" to summary.ifBlank { "Event" }.take(240),
        "detail" to detail.take(4000),
        "deltaCredits" to deltaCredits.coerceIn(-1_000_000_000.0, 1_000_000_000.0),
        "createdAt" to FieldValue.serverTimestamp()
    )
}

@Keep
@IgnoreExtraProperties
data class AuditRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val agentId: String = "",
    val proposalType: String = "",
    val previousValue: String = "",
    val proposedValue: String = "",
    val status: String = AuditStatus.APPROVED.name,
    val reason: String = "",
    val violatedRuleId: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    val parsedStatus: AuditStatus get() = AuditStatus.safeFrom(status)

    fun toCreateMap(ownerUid: String): Map<String, Any> = mapOf(
        "userId" to ownerUid,
        "agentId" to agentId,
        "proposalType" to proposalType.ifBlank { "DIRECTIVE_CHANGE" }.take(80),
        "previousValue" to previousValue.take(2000),
        "proposedValue" to proposedValue.take(2000),
        "status" to parsedStatus.name,
        "reason" to reason.ifBlank { "Evaluated." }.take(600),
        "violatedRuleId" to violatedRuleId.take(64),
        "createdAt" to FieldValue.serverTimestamp()
    )
}

@Keep
@IgnoreExtraProperties
data class CreditTransaction(
    @DocumentId val id: String = "",
    val userId: String = "",
    val agentId: String = "",
    val txType: String = CreditTxType.GENESIS_FUND.name,
    val amountCredits: Double = 0.0,
    val balanceAfter: Double = 0.0,
    val counterparty: String = "",
    val memo: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    val parsedType: CreditTxType get() = CreditTxType.safeFrom(txType)

    fun toCreateMap(ownerUid: String): Map<String, Any> = mapOf(
        "userId" to ownerUid,
        "agentId" to agentId,
        "txType" to parsedType.name,
        "amountCredits" to amountCredits.coerceIn(-1_000_000_000.0, 1_000_000_000.0),
        "balanceAfter" to balanceAfter.coerceIn(0.0, 1_000_000_000.0),
        "counterparty" to counterparty.ifBlank { "SANDBOX" }.take(160),
        "memo" to memo.take(300),
        "createdAt" to FieldValue.serverTimestamp()
    )
}

@Keep
@IgnoreExtraProperties
data class HeartbeatTask(
    @DocumentId val id: String = "",
    val userId: String = "",
    val agentId: String = "",
    val title: String = "",
    val instruction: String = "",
    val intervalSec: Long = 60L,
    val enabled: Boolean = true,
    val lastRunSummary: String = "",
    val runCount: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun toCreateMap(ownerUid: String): Map<String, Any> = mapOf(
        "userId" to ownerUid,
        "agentId" to agentId,
        "title" to title.ifBlank { "Health Check" }.take(120),
        "instruction" to instruction.ifBlank { "Verify objectives and report status." }.take(1000),
        "intervalSec" to intervalSec.coerceIn(10L, 86_400L),
        "enabled" to enabled,
        "lastRunSummary" to lastRunSummary.take(500),
        "runCount" to runCount.coerceAtLeast(0L),
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp()
    )
}
