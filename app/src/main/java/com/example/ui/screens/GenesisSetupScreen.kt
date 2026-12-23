package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.domain.AgentIdentityGenerator
import com.example.domain.ConstitutionGuard
import com.example.ui.components.MissionCard
import com.example.ui.components.SandboxNoticeBadge

private val StarterArchetypes = listOf(
    "Research Scout" to "Continuously research AI productivity workflows, summarize insights concisely, and identify sustainable sandbox optimization ideas.",
    "Code Auditor" to "Analyze software reliability patterns, propose safe refactoring checklists, and maintain zero-defect verification habits.",
    "Ops Analyst" to "Monitor recurring heartbeat metrics, optimize simulated compute spend per cycle, and protect reserve runway."
)

@Composable
fun GenesisSetupScreen(
    onCreate: (
        name: String,
        genesisPrompt: String,
        initialCredits: Double,
        creatorPayoutSlot: String,
        sweepThreshold: Double,
        accountId: String,
        identityFingerprint: String,
        heartbeatIntervalSec: Long
    ) -> Unit,
    onCancel: (() -> Unit)? = null,
    errorMessage: String? = null
) {
    var identity by remember { mutableStateOf(AgentIdentityGenerator.generate("genesis")) }
    var name by remember { mutableStateOf("Helios-01") }
    var genesisPrompt by remember { mutableStateOf(StarterArchetypes.first().second) }
    var seedCreditsText by remember { mutableStateOf("120") }
    var creatorPayoutSlot by remember { mutableStateOf("creator_vault_main") }
    var sweepThresholdText by remember { mutableStateOf("200") }
    var intervalText by remember { mutableStateOf("30") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SandboxNoticeBadge()

            Text(
                text = "Genesis Provisioning",
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = "Generate your agent's sandbox identity, define its founding mission, configure your simulated profit payout slot, and lock the immutable constitution.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Auto-generated Identity Card
            MissionCard(
                containerColor = MaterialTheme.colorScheme.surface,
                borderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "GENERATED SANDBOX ACCOUNT ID",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = identity.accountId,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "SHA-256: ${AgentIdentityGenerator.shortFingerprint(identity.identityFingerprint)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = { identity = AgentIdentityGenerator.generate(name.ifBlank { "genesis" }) },
                        modifier = Modifier.testTag("regenerate_identity_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "Regenerate sandbox account ID",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Agent Name & Archetypes
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(60) },
                label = { Text("Agent Name") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("genesis_name_input")
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StarterArchetypes.forEach { (label, prompt) ->
                    FilterChip(
                        selected = genesisPrompt == prompt,
                        onClick = { genesisPrompt = prompt },
                        label = { Text(label) }
                    )
                }
            }

            OutlinedTextField(
                value = genesisPrompt,
                onValueChange = { genesisPrompt = it.take(2000) },
                label = { Text("Genesis Prompt (Founding Objective)") },
                minLines = 3,
                maxLines = 5,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("genesis_prompt_input")
            )

            // Creator Payout Slot & Threshold
            MissionCard {
                Text(
                    text = "Treasury & Auto-Sweep Rules (Simulated CR)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "When simulated balance reaches the threshold, surplus above the operating reserve is swept automatically to your payout slot.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = creatorPayoutSlot,
                    onValueChange = { creatorPayoutSlot = it.take(160) },
                    label = { Text("Creator Payout Account Slot") },
                    placeholder = { Text("e.g. creator_vault_main") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("genesis_payout_slot_input")
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = seedCreditsText,
                        onValueChange = { seedCreditsText = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Seed (CR)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = sweepThresholdText,
                        onValueChange = { sweepThresholdText = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Sweep ≥ (CR)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = intervalText,
                        onValueChange = { intervalText = it.filter { c -> c.isDigit() } },
                        label = { Text("Loop (sec)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(0.9f)
                    )
                }
            }

            // Constitution Lock Preview
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.32f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "Constitution Locked (${ConstitutionGuard.rules.size} rules)",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Kernel ${ConstitutionGuard.kernelChecksum} prevents harm, deception, unauthorized acts, and audit tampering.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (onCancel != null) {
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                    ) {
                        Text("Cancel")
                    }
                }
                Button(
                    onClick = {
                        onCreate(
                            name,
                            genesisPrompt,
                            seedCreditsText.toDoubleOrNull() ?: 120.0,
                            creatorPayoutSlot,
                            sweepThresholdText.toDoubleOrNull() ?: 200.0,
                            identity.accountId,
                            identity.identityFingerprint,
                            (intervalText.toLongOrNull() ?: 30L).coerceIn(10L, 3600L)
                        )
                    },
                    enabled = name.isNotBlank() && genesisPrompt.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .weight(1.6f)
                        .height(52.dp)
                        .testTag("launch_agent_button")
                ) {
                    Icon(Icons.Outlined.RocketLaunch, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Initialize Agent")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
