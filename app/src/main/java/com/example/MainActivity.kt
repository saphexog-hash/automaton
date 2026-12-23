package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.auth.signOut
import com.example.core.configureAppCheck
import com.example.data.AutomatonRepository
import com.example.domain.ConstitutionGuard
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.ConstitutionAuditScreen
import com.example.ui.screens.CoreDashboardScreen
import com.example.ui.screens.CreatorCliScreen
import com.example.ui.screens.GenesisSetupScreen
import com.example.ui.screens.LineageScreen
import com.example.ui.screens.TasksTreasuryScreen
import com.example.ui.theme.AutomatonTheme
import com.example.viewmodel.AutomatonViewModel
import com.example.viewmodel.StreamState
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth

private data class NavTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String
)

private val AutomatonTabs = listOf(
    NavTab("Core", Icons.Filled.Dashboard, Icons.Outlined.Dashboard, "nav_core"),
    NavTab("CLI", Icons.Filled.Terminal, Icons.Outlined.Terminal, "nav_cli"),
    NavTab("Tasks", Icons.Filled.Favorite, Icons.Outlined.FavoriteBorder, "nav_tasks"),
    NavTab("Lineage", Icons.Filled.AccountTree, Icons.Outlined.AccountTree, "nav_lineage"),
    NavTab("Rules", Icons.Filled.Shield, Icons.Outlined.Shield, "nav_rules")
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check with launch intent before any UI, ViewModels, or Firebase operations.
        configureAppCheck(this, intent)

        // STEP 2: Enable edge-to-edge display.
        enableEdgeToEdge()

        // STEP 3: Render Compose UI.
        setContent {
            AutomatonTheme(darkTheme = true) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AppContent()
                }
            }
        }
    }
}

@Composable
fun AppContent() {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }
    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    if (currentUser == null) {
        AuthScreen(onAuthSuccess = { currentUser = Firebase.auth.currentUser })
    } else {
        val uid = currentUser!!.uid
        val email = currentUser!!.email.orEmpty()
        key(uid) {
            val context = LocalContext.current
            val repository = remember(uid) { AutomatonRepository(context) }
            val vm: AutomatonViewModel = viewModel(
                key = uid,
                factory = viewModelFactory {
                    initializer { AutomatonViewModel(repository) }
                }
            )
            AutomatonShell(userEmail = email, viewModel = vm)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AutomatonShell(
    userEmail: String,
    viewModel: AutomatonViewModel
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember { CredentialManager.create(context) }

    val agentsState by viewModel.agentsState.collectAsStateWithLifecycle()
    val logsState by viewModel.logsState.collectAsStateWithLifecycle()
    val auditsState by viewModel.auditsState.collectAsStateWithLifecycle()
    val txsState by viewModel.transactionsState.collectAsStateWithLifecycle()
    val heartbeatsState by viewModel.heartbeatsState.collectAsStateWithLifecycle()
    val activeAgent by viewModel.activeAgent.collectAsStateWithLifecycle()
    val runtime by viewModel.runtime.collectAsStateWithLifecycle()
    val cliLines by viewModel.cliLines.collectAsStateWithLifecycle()

    var showProfileDialog by remember { mutableStateOf(false) }

    if (runtime.showCreateAgentDialog) {
        BackHandler { viewModel.setShowCreateAgentDialog(false) }
    } else if (runtime.activeTab != 0) {
        BackHandler { viewModel.selectTab(0) }
    }

    val agentsList = (agentsState as? StreamState.Ready)?.data.orEmpty()
    val logsList = (logsState as? StreamState.Ready)?.data.orEmpty()
    val auditsList = (auditsState as? StreamState.Ready)?.data.orEmpty()
    val txsList = (txsState as? StreamState.Ready)?.data.orEmpty()
    val heartbeatsList = (heartbeatsState as? StreamState.Ready)?.data.orEmpty()

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground
                    ),
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Automaton",
                                style = MaterialTheme.typography.headlineSmall
                            )
                            Text(
                                text = if (activeAgent != null) "• ${activeAgent!!.name}" else "• Setup",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { showProfileDialog = true },
                            modifier = Modifier.testTag("profile_menu_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AccountCircle,
                                contentDescription = "Creator account and sign out"
                            )
                        }
                    }
                )
            },
            bottomBar = {
                if (!useRail && activeAgent != null && !runtime.showCreateAgentDialog) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        windowInsets = WindowInsets.navigationBars
                    ) {
                        AutomatonTabs.forEachIndexed { index, tab ->
                            val selected = runtime.activeTab == index
                            NavigationBarItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(index) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.tag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail && activeAgent != null && !runtime.showCreateAgentDialog) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        Spacer(modifier = Modifier.height(12.dp))
                        AutomatonTabs.forEachIndexed { index, tab ->
                            val selected = runtime.activeTab == index
                            NavigationRailItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(index) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.tag)
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    // Transient Status / Error Banner
                    val bannerText = runtime.errorMessage ?: runtime.statusBanner
                    val isError = runtime.errorMessage != null
                    AnimatedVisibility(visible = !bannerText.isNullOrBlank()) {
                        Surface(
                            color = if (isError) MaterialTheme.colorScheme.errorContainer
                            else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                            border = BorderStroke(
                                1.dp,
                                (if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary).copy(alpha = 0.4f)
                            ),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = bannerText.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { viewModel.dismissBanner() }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = "Dismiss notification",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Main Content Switch
                    when (val state = agentsState) {
                        is StreamState.Loading -> {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Text(
                                        text = "Loading Automaton runtime…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        is StreamState.Error -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = state.message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        is StreamState.Ready -> {
                            val current = activeAgent
                            if (current == null || runtime.showCreateAgentDialog) {
                                GenesisSetupScreen(
                                    onCreate = { name, prompt, seed, slot, threshold, acct, fp, interval ->
                                        viewModel.createGenesisAgent(
                                            name = name,
                                            genesisPrompt = prompt,
                                            initialCredits = seed,
                                            creatorPayoutSlot = slot,
                                            sweepThreshold = threshold,
                                            accountId = acct,
                                            identityFingerprint = fp,
                                            heartbeatIntervalSec = interval
                                        )
                                    },
                                    onCancel = if (current != null) {
                                        { viewModel.setShowCreateAgentDialog(false) }
                                    } else null,
                                    errorMessage = runtime.errorMessage
                                )
                            } else {
                                when (runtime.activeTab) {
                                    0 -> CoreDashboardScreen(
                                        agents = agentsList,
                                        activeAgent = current,
                                        logs = logsList,
                                        runtime = runtime,
                                        onSelectAgent = viewModel::selectAgent,
                                        onRunToggle = {
                                            if (runtime.isAutoLoopActive) viewModel.pauseLoop()
                                            else viewModel.startLoop()
                                        },
                                        onStepOnce = viewModel::runSingleStep,
                                        onQuickFund = viewModel::fundAgent,
                                        onSweepNow = viewModel::triggerManualSweep,
                                        onOpenCli = { viewModel.selectTab(1) },
                                        onOpenCreateAgent = { viewModel.setShowCreateAgentDialog(true) }
                                    )
                                    1 -> CreatorCliScreen(
                                        activeAgent = current,
                                        lines = cliLines,
                                        onExecuteCommand = viewModel::executeCliCommand
                                    )
                                    2 -> TasksTreasuryScreen(
                                        activeAgent = current,
                                        heartbeats = heartbeatsList,
                                        transactions = txsList,
                                        onUpdatePayout = viewModel::updatePayoutConfig,
                                        onManualSweep = viewModel::triggerManualSweep,
                                        onAddFunds = viewModel::fundAgent,
                                        onAddHeartbeat = viewModel::addHeartbeatTask,
                                        onToggleHeartbeat = viewModel::toggleHeartbeat,
                                        onRunHeartbeatNow = viewModel::runHeartbeatNow,
                                        onDeleteHeartbeat = viewModel::deleteHeartbeat
                                    )
                                    3 -> LineageScreen(
                                        agents = agentsList,
                                        activeAgent = current,
                                        onSelectAgent = viewModel::selectAgent,
                                        onReplicateChild = { name, seed, prompt ->
                                            viewModel.replicateChildAgent(name, seed, prompt)
                                        }
                                    )
                                    4 -> ConstitutionAuditScreen(
                                        activeAgent = current,
                                        audits = auditsList,
                                        onProposeDirective = { viewModel.proposeDirectiveModification(it, "RULES_UI") }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showProfileDialog) {
        AlertDialog(
            onDismissRequest = { showProfileDialog = false },
            title = { Text("Creator Session") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = userEmail.ifBlank { "Signed in via Google" },
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = "Constitution Kernel: ${ConstitutionGuard.kernelChecksum}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Simulated Credit Sandbox: balances, expenses, and creator sweeps are internal non-monetary ledger credits only.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showProfileDialog = false
                        viewModel.pauseLoop()
                        signOut(credentialManager, scope)
                    },
                    modifier = Modifier.testTag("sign_out_button")
                ) {
                    Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Sign out")
                }
            },
            dismissButton = {
                TextButton(onClick = { showProfileDialog = false }) { Text("Close") }
            }
        )
    }
}
