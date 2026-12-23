package com.example.data

import android.content.Context
import com.example.R
import com.example.core.OperationType
import com.example.core.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class AutomatonRepository(private val db: FirebaseFirestore) {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String =
        auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Please sign in with Google to access Automaton state.")

    private fun userRoot(uid: String) = db.collection("users").document(uid)

    fun observeAgents(): Flow<List<AgentRecord>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/agents"
        emitAll(
            userRoot(uid).collection("agents")
                .orderBy("createdAt", Query.Direction.ASCENDING)
                .snapshots()
                .map { snap ->
                    snap.toObjects(
                        AgentRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val fsError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsError ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeLogs(): Flow<List<AgentLog>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/logs"
        emitAll(
            userRoot(uid).collection("logs")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(120)
                .snapshots()
                .map { snap ->
                    snap.toObjects(
                        AgentLog::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val fsError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsError ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeAudits(): Flow<List<AuditRecord>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/audits"
        emitAll(
            userRoot(uid).collection("audits")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(100)
                .snapshots()
                .map { snap ->
                    snap.toObjects(
                        AuditRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val fsError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsError ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeTransactions(): Flow<List<CreditTransaction>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/transactions"
        emitAll(
            userRoot(uid).collection("transactions")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(120)
                .snapshots()
                .map { snap ->
                    snap.toObjects(
                        CreditTransaction::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val fsError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsError ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeHeartbeats(): Flow<List<HeartbeatTask>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/heartbeats"
        emitAll(
            userRoot(uid).collection("heartbeats")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snap ->
                    snap.toObjects(
                        HeartbeatTask::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val fsError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsError ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun createAgent(agent: AgentRecord): Result<String> {
        var path = "users/${auth.currentUser?.uid ?: "unauth"}/agents"
        return try {
            val uid = requireUserId()
            val ref = userRoot(uid).collection("agents").document()
            path = ref.path
            ref.set(agent.toCreateMap(uid)).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateAgentFields(agentId: String, updates: Map<String, Any>): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauth"}/agents/$agentId"
        return try {
            val uid = requireUserId()
            require(agentId.isNotBlank()) { "Agent ID must not be blank." }
            val ref = userRoot(uid).collection("agents").document(agentId)
            path = ref.path
            val payload = updates.toMutableMap().apply {
                put("updatedAt", FieldValue.serverTimestamp())
            }
            ref.update(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteAgent(agentId: String): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauth"}/agents/$agentId"
        return try {
            val uid = requireUserId()
            require(agentId.isNotBlank()) { "Agent ID must not be blank." }
            val ref = userRoot(uid).collection("agents").document(agentId)
            path = ref.path
            ref.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun addLog(log: AgentLog): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauth"}/logs"
        return try {
            val uid = requireUserId()
            val ref = userRoot(uid).collection("logs").document()
            path = ref.path
            ref.set(log.toCreateMap(uid)).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun addAudit(audit: AuditRecord): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauth"}/audits"
        return try {
            val uid = requireUserId()
            val ref = userRoot(uid).collection("audits").document()
            path = ref.path
            ref.set(audit.toCreateMap(uid)).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun addTransaction(tx: CreditTransaction): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauth"}/transactions"
        return try {
            val uid = requireUserId()
            val ref = userRoot(uid).collection("transactions").document()
            path = ref.path
            ref.set(tx.toCreateMap(uid)).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun addHeartbeat(task: HeartbeatTask): Result<String> {
        var path = "users/${auth.currentUser?.uid ?: "unauth"}/heartbeats"
        return try {
            val uid = requireUserId()
            val ref = userRoot(uid).collection("heartbeats").document()
            path = ref.path
            ref.set(task.toCreateMap(uid)).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateHeartbeatFields(heartbeatId: String, updates: Map<String, Any>): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauth"}/heartbeats/$heartbeatId"
        return try {
            val uid = requireUserId()
            require(heartbeatId.isNotBlank()) { "Heartbeat ID must not be blank." }
            val ref = userRoot(uid).collection("heartbeats").document(heartbeatId)
            path = ref.path
            val payload = updates.toMutableMap().apply {
                put("updatedAt", FieldValue.serverTimestamp())
            }
            ref.update(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteHeartbeat(heartbeatId: String): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauth"}/heartbeats/$heartbeatId"
        return try {
            val uid = requireUserId()
            require(heartbeatId.isNotBlank()) { "Heartbeat ID must not be blank." }
            val ref = userRoot(uid).collection("heartbeats").document(heartbeatId)
            path = ref.path
            ref.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }
}
