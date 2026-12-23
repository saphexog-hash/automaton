package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.AgentRecord
import com.example.data.CreditTransaction
import com.example.data.HeartbeatTask
import com.example.domain.AgentIdentityGenerator
import com.example.ui.components.MissionCard
import com.example.ui.components.SandboxNoticeBadge
import com.example.ui.components.SectionHeader

@Composable
fun TasksTreasuryScreen(
    activeAgent: AgentRecord,
    heartbeats: List<HeartbeatTask>,
    transactions: List<CreditTransaction>,
    onUpdatePayout: (address: String, threshold: Double, reserve: Double) -> Unit,
    onManualSweep: () -> Unit,
    onAddFunds: (Double) -> Unit,
    onAddHeartbeat: (title: String, instruction: String, intervalSec: Long) -> Unit,
    onToggleHeartbeat: (HeartbeatTask) -> Unit,
    onRunHeartbeatNow: (HeartbeatTask) -> Unit,
    onDeleteHeartbeat: (String) -> Unit
) {
    val agentHeartbeats = heartbeats.filter { it.agentId == activeAgent.id }
    val agentTxs = transactions.filter { it.agentId == activeAgent.id }.take(30)

    var payoutSlot by remember(activeAgent.id, activeAgent.creatorPayoutAddress) {
        mutableStateOf(activeAgent.creatorPayoutAddress)
    }
    var thresholdText by remember(activeAgent.id, activeAgent.profitSweepThreshold) {
        mutableStateOf(activeAgent.profitSweepThreshold.toString())
    }
    var reserveText by remember(activeAgent.id, activeAgent.operatingReserve) {
        mutableStateOf(activeAgent.operatingReserve.toString())
    }
    var showAddTaskDialog by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Spacer(modifier = Modifier.height(6.dp))
                SectionHeader(
                    title = "Creator Payout Account Slot",
                    subtitle = "Simulated auto-sweep rules when agent exceeds profit threshold",
                    trailing = { SandboxNoticeBadge() }
                )
            }

            item {
                MissionCard {
                    OutlinedTextField(
                        value = payoutSlot,
                        onValueChange = { payoutSlot = it.take(160) },
                        label = { Text("Your Payout Account Slot ID") },
                        placeholder = { Text("e.g. creator_vault_main") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("payout_slot_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = thresholdText,
                            onValueChange = { thresholdText = it.filter { c -> c.isDigit() || c == '.' } },
                            label = { Text("Threshold (CR)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = reserveText,
                            onValueChange = { reserveText = it.filter { c -> c.isDigit() || c == '.' } },
                            label = { Text("Reserve (CR)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                onUpdatePayout(
                                    payoutSlot,
                                    thresholdText.toDoubleOrNull() ?: activeAgent.profitSweepThreshold,
                                    reserveText.toDoubleOrNull() ?: activeAgent.operatingReserve
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("save_payout_button")
                        ) {
                            Text("Save Slot")
                        }
                        FilledTonalButton(
                            onClick = onManualSweep,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Icon(Icons.Outlined.Payments, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sweep Now")
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(onClick = { onAddFunds(25.0) }, modifier = Modifier.weight(1f).height(48.dp)) {
                            Text("+25 CR")
                        }
                        OutlinedButton(onClick = { onAddFunds(100.0) }, modifier = Modifier.weight(1f).height(48.dp)) {
                            Text("+100 CR")
                        }
                        OutlinedButton(onClick = { onAddFunds(250.0) }, modifier = Modifier.weight(1f).height(48.dp)) {
                            Text("+250 CR")
                        }
                    }
                }
            }

            item {
                SectionHeader(
                    title = "Heartbeat Tasks",
                    subtitle = "Scheduled autonomous checks executed via Gemini",
                    trailing = {
                        FilledTonalButton(
                            onClick = { showAddTaskDialog = true },
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("add_heartbeat_button")
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Add")
                        }
                    }
                )
            }

            if (agentHeartbeats.isEmpty()) {
                item {
                    MissionCard {
                        Text(
                            text = "No heartbeat tasks configured yet. Add one to monitor goals and runway automatically.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(agentHeartbeats, key = { it.id }) { task ->
                    HeartbeatCard(
                        task = task,
                        onToggle = { onToggleHeartbeat(task) },
                        onRunNow = { onRunHeartbeatNow(task) },
                        onDelete = { onDeleteHeartbeat(task.id) }
                    )
                }
            }

            item {
                SectionHeader(
                    title = "Simulated Credit Ledger",
                    subtitle = "Append-only record of genesis seeds, compute expenses, yields, and creator sweeps"
                )
            }

            if (agentTxs.isEmpty()) {
                item {
                    MissionCard {
                        Text(
                            text = "No ledger entries yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(agentTxs, key = { it.id }) { tx ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tx.txType.replace("_", " "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                                Text(
                                    text = tx.memo.ifBlank { tx.counterparty },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Bal: ${AgentIdentityGenerator.formatCredits(tx.balanceAfter)} · ${tx.counterparty}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            val positive = tx.amountCredits >= 0
                            Text(
                                text = (if (positive) "+" else "") + AgentIdentityGenerator.formatCredits(tx.amountCredits),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (positive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    if (showAddTaskDialog) {
        var title by remember { mutableStateOf("") }
        var instruction by remember { mutableStateOf("") }
        var interval by remember { mutableStateOf("60") }
        AlertDialog(
            onDismissRequest = { showAddTaskDialog = false },
            title = { Text("New Heartbeat Task") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it.take(120) },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = instruction,
                        onValueChange = { instruction = it.take(1000) },
                        label = { Text("Instruction") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = interval,
                        onValueChange = { interval = it.filter { c -> c.isDigit() } },
                        label = { Text("Interval (seconds, min 10)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onAddHeartbeat(title, instruction, (interval.toLongOrNull() ?: 60L).coerceIn(10L, 86_400L))
                        showAddTaskDialog = false
                    },
                    enabled = title.isNotBlank() && instruction.isNotBlank()
                ) {
                    Text("Add Task")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddTaskDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun HeartbeatCard(
    task: HeartbeatTask,
    onToggle: () -> Unit,
    onRunNow: () -> Unit,
    onDelete: () -> Unit
) {
    MissionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.FavoriteBorder,
                contentDescription = null,
                tint = if (task.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = task.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Every ${task.intervalSec}s · ${task.runCount} runs",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = task.enabled,
                onCheckedChange = { onToggle() }
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = task.instruction,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (task.lastRunSummary.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Last: ${task.lastRunSummary}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = "Delete heartbeat task",
                    tint = MaterialTheme.colorScheme.error
                )
            }
            FilledTonalButton(onClick = onRunNow, modifier = Modifier.height(48.dp)) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Run Now")
            }
        }
    }
}
