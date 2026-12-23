package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.AgentRecord
import com.example.domain.AgentIdentityGenerator
import com.example.ui.components.MissionCard
import com.example.ui.components.SectionHeader

private data class LineageNode(
    val agent: AgentRecord,
    val depth: Int
)

@Composable
fun LineageScreen(
    agents: List<AgentRecord>,
    activeAgent: AgentRecord,
    onSelectAgent: (String) -> Unit,
    onReplicateChild: (name: String, seedCredits: Double, prompt: String) -> Unit
) {
    var showSpawnDialog by remember { mutableStateOf(false) }

    val orderedNodes = remember(agents) {
        val out = mutableListOf<LineageNode>()
        fun visit(node: AgentRecord, depth: Int) {
            out += LineageNode(node, depth)
            agents.filter { it.parentAgentId == node.id }.forEach { child ->
                visit(child, (depth + 1).coerceAtMost(5))
            }
        }
        val roots = agents.filter { a -> a.parentAgentId.isBlank() || agents.none { it.id == a.parentAgentId } }
        roots.forEach { visit(it, 0) }
        out
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Spacer(modifier = Modifier.height(6.dp))
                SectionHeader(
                    title = "Replication Lineage",
                    subtitle = "${agents.size} agent(s) tracked across parent-child generations",
                    trailing = {
                        Button(
                            onClick = { showSpawnDialog = true },
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("spawn_child_button")
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Replicate")
                        }
                    }
                )
            }

            item {
                MissionCard(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AccountTree,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column {
                            Text(
                                text = "Active Parent: ${activeAgent.name} (G${activeAgent.generation})",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Available to seed child: ${AgentIdentityGenerator.formatCredits(activeAgent.balanceCredits)} (children inherit the locked constitution kernel).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            items(orderedNodes, key = { it.agent.id }) { node ->
                val isSelected = node.agent.id == activeAgent.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = (node.depth * 20).dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (node.depth > 0) {
                        Box(
                            modifier = Modifier
                                .width(14.dp)
                                .height(2.dp)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                        else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectAgent(node.agent.id) }
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(MaterialTheme.colorScheme.secondaryContainer)
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = "G${node.agent.generation}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                    }
                                    Text(
                                        text = node.agent.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = AgentIdentityGenerator.formatCredits(node.agent.balanceCredits),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "${node.agent.accountId} · Cycles: ${node.agent.cycleCount} · ${node.agent.status}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = node.agent.genesisPrompt,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!isSelected) {
                                Spacer(modifier = Modifier.height(8.dp))
                                FilledTonalButton(
                                    onClick = { onSelectAgent(node.agent.id) },
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Text("Switch to Agent")
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    if (showSpawnDialog) {
        var childName by remember { mutableStateOf("${activeAgent.name}-Child") }
        var seedText by remember { mutableStateOf("25") }
        var prompt by remember {
            mutableStateOf("Specialist child spawned from ${activeAgent.name}. Focus on parallel analysis and efficiency.")
        }
        AlertDialog(
            onDismissRequest = { showSpawnDialog = false },
            title = { Text("Spawn Child Agent") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Parent '${activeAgent.name}' transfers simulated seed credits to the new child and records lineage immutably.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = childName,
                        onValueChange = { childName = it.take(60) },
                        label = { Text("Child Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = seedText,
                        onValueChange = { seedText = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Seed Credits (CR)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = { prompt = it.take(1500) },
                        label = { Text("Child Genesis Prompt") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onReplicateChild(childName, seedText.toDoubleOrNull() ?: 25.0, prompt)
                        showSpawnDialog = false
                    },
                    enabled = childName.isNotBlank() && (seedText.toDoubleOrNull() ?: 0.0) > 0.0
                ) {
                    Text("Spawn Child")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSpawnDialog = false }) { Text("Cancel") }
            }
        )
    }
}
