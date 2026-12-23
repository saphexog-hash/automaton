package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.AgentLog
import com.example.data.AgentRecord
import com.example.data.AgentStatus
import com.example.data.LogPhase
import com.example.domain.AgentIdentityGenerator
import com.example.ui.components.MetricTile
import com.example.ui.components.MissionCard
import com.example.ui.components.OrbitalLoopVisualizer
import com.example.ui.components.SandboxNoticeBadge
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.viewmodel.RuntimeUiState

@Composable
fun CoreDashboardScreen(
    agents: List<AgentRecord>,
    activeAgent: AgentRecord,
    logs: List<AgentLog>,
    runtime: RuntimeUiState,
    onSelectAgent: (String) -> Unit,
    onRunToggle: () -> Unit,
    onStepOnce: () -> Unit,
    onQuickFund: (Double) -> Unit,
    onSweepNow: () -> Unit,
    onOpenCli: () -> Unit,
    onOpenCreateAgent: () -> Unit
) {
    val agentLogs = logs.filter { it.agentId == activeAgent.id }.take(18)
    val statusColor = when {
        runtime.isAutoLoopActive || activeAgent.parsedStatus == AgentStatus.RUNNING -> MaterialTheme.colorScheme.primary
        activeAgent.parsedStatus == AgentStatus.LOW_FUNDS -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.tertiary
    }
    val statusContainer = when {
        runtime.isAutoLoopActive || activeAgent.parsedStatus == AgentStatus.RUNNING -> MaterialTheme.colorScheme.primaryContainer
        activeAgent.parsedStatus == AgentStatus.LOW_FUNDS -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.tertiaryContainer
    }
    val sweepProgress = if (activeAgent.profitSweepThreshold > 0.0) {
        (activeAgent.balanceCredits / activeAgent.profitSweepThreshold).toFloat().coerceIn(0f, 1f)
    } else 0f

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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    agents.forEach { a ->
                        FilterChip(
                            selected = a.id == activeAgent.id,
                            onClick = { onSelectAgent(a.id) },
                            label = { Text("${a.name} · G${a.generation}") }
                        )
                    }
                    FilterChip(
                        selected = false,
                        onClick = onOpenCreateAgent,
                        leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text("New") },
                        modifier = Modifier.testTag("new_agent_chip")
                    )
                }
            }

            // Hero Orbital Cockpit Card
            item {
                MissionCard(
                    containerColor = MaterialTheme.colorScheme.surface,
                    borderColor = if (runtime.isAutoLoopActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.outlineVariant
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        OrbitalLoopVisualizer(
                            phase = runtime.loopPhase,
                            isAutoRunning = runtime.isAutoLoopActive,
                            cycleCount = activeAgent.cycleCount
                        )

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                StatusPill(
                                    label = if (runtime.isAutoLoopActive) "RUNNING" else activeAgent.status,
                                    tint = statusColor,
                                    containerColor = statusContainer,
                                    pulsing = runtime.isAutoLoopActive || runtime.isCycleRunning
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = activeAgent.name,
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = activeAgent.accountId,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "v${activeAgent.directiveVersion} · G${activeAgent.generation} · ${activeAgent.heartbeatIntervalSec}s loop",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }

                    AnimatedVisibility(visible = runtime.isCycleRunning) {
                        Column(modifier = Modifier.padding(top = 12.dp)) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(50)),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Streaming Gemini reasoning (${runtime.streamCharsCount} chars)…",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onRunToggle,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (runtime.isAutoLoopActive) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                                contentColor = if (runtime.isAutoLoopActive) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier
                                .weight(1.2f)
                                .height(48.dp)
                                .testTag("toggle_loop_button")
                        ) {
                            Icon(
                                imageVector = if (runtime.isAutoLoopActive) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (runtime.isAutoLoopActive) "Pause Loop" else "Start Loop")
                        }

                        FilledTonalButton(
                            onClick = onStepOnce,
                            enabled = !runtime.isCycleRunning,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("step_once_button")
                        ) {
                            Icon(Icons.Outlined.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Step")
                        }

                        OutlinedButton(
                            onClick = onOpenCli,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("open_cli_button")
                        ) {
                            Icon(Icons.Outlined.Terminal, contentDescription = "Open Creator CLI", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            // Treasury & Profit Auto-Sweep Card
            item {
                MissionCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                text = "SIMULATED BALANCE",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = AgentIdentityGenerator.formatCredits(activeAgent.balanceCredits),
                                style = MaterialTheme.typography.displaySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        SandboxNoticeBadge()
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricTile("EARNED", AgentIdentityGenerator.formatCredits(activeAgent.totalEarned), MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                        MetricTile("SPENT", AgentIdentityGenerator.formatCredits(activeAgent.totalSpent), MaterialTheme.colorScheme.error, Modifier.weight(1f))
                        MetricTile("SWEPT", AgentIdentityGenerator.formatCredits(activeAgent.totalSweptToCreator), MaterialTheme.colorScheme.tertiary, Modifier.weight(1f))
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Auto-sweep to ${activeAgent.creatorPayoutAddress.ifBlank { "(no slot)" }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${(sweepProgress * 100).toInt()}% of ${AgentIdentityGenerator.formatCredits(activeAgent.profitSweepThreshold)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { sweepProgress },
                        color = MaterialTheme.colorScheme.tertiary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(50))
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onQuickFund(50.0) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("quick_fund_button")
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Fund 50 CR")
                        }
                        FilledTonalButton(
                            onClick = onSweepNow,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("sweep_now_button")
                        ) {
                            Icon(Icons.Outlined.Payments, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Sweep Surplus")
                        }
                    }
                }
            }

            // Active Directive & Constitution Badge
            item {
                MissionCard(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Genesis Prompt & Directive v${activeAgent.directiveVersion}",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = activeAgent.genesisPrompt,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (activeAgent.runtimeDirective.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Active directive: ${activeAgent.runtimeDirective}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Recent Think-Act-Observe Trace
            item {
                SectionHeader(
                    title = "Execution Trace",
                    subtitle = "Recent think, act, observe, payout, and guard events"
                )
            }

            if (agentLogs.isEmpty()) {
                item {
                    MissionCard {
                        Text(
                            text = "No cycles recorded yet. Tap Step or Start Loop to watch Gemini execute the first Think -> Act -> Observe cycle.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(agentLogs, key = { it.id.ifBlank { "${it.cycleNumber}-${it.phase}-${it.summary}" } }) { entry ->
                    LogTraceRow(entry)
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun LogTraceRow(log: AgentLog) {
    val badgeColor = when (log.parsedPhase) {
        LogPhase.THINK -> MaterialTheme.colorScheme.secondary
        LogPhase.ACT -> MaterialTheme.colorScheme.primary
        LogPhase.OBSERVE -> MaterialTheme.colorScheme.primary
        LogPhase.PAYOUT -> MaterialTheme.colorScheme.tertiary
        LogPhase.REPLICATE -> MaterialTheme.colorScheme.secondary
        LogPhase.CONSTITUTION_BLOCK, LogPhase.ERROR -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(badgeColor.copy(alpha = 0.14f))
                    .padding(horizontal = 7.dp, vertical = 3.dp)
            ) {
                Text(
                    text = log.phase,
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeColor
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = log.summary,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (log.deltaCredits != 0.0) {
                        Spacer(modifier = Modifier.width(6.dp))
                        val sign = if (log.deltaCredits > 0) "+" else ""
                        Text(
                            text = "$sign${"%.2f".format(log.deltaCredits)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (log.deltaCredits > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
                if (log.detail.isNotBlank()) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = log.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
