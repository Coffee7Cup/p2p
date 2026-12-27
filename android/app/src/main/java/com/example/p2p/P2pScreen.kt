package com.example.p2p

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.p2p.ui.theme.LocalP2pExtraColors
import com.example.p2p.ui.theme.P2pTheme
import kotlinx.coroutines.launch
import uniffi.backend.TorStatus

private val Tabs = listOf("Setup", "Messages")

@Composable
fun P2pScreen(
    state: P2pUiState,
    onStartEngine: (String) -> Unit,
    onShutdownEngine: () -> Unit,
    onConnectTor: () -> Unit,
    onDisconnectTor: () -> Unit,
    onRefreshStatus: () -> Unit,
    onStartListening: (String) -> Unit,
    onRefreshOnionAddress: () -> Unit,
    onSendMessage: (
        recipient: String,
        text: String,
        useKnownIdentity: Boolean,
        knownIdentity: String,
        isEncrypted: Boolean,
        isCompressed: Boolean,
    ) -> Unit,
    onClearMessages: () -> Unit,
    onRefreshLog: () -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { Tabs.size })
    val scope = rememberCoroutineScope()

    var recipient by rememberSaveable { mutableStateOf("") }
    var showRecipientDialog by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        floatingActionButton = {
            if (pagerState.currentPage == 1) {
                ExtendedFloatingActionButton(
                    onClick = { showRecipientDialog = true },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Text(if (recipient.isBlank()) "Set Onion" else "Edit Onion")
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "P2P Tor",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (state.statusMessage != null) {
                    Text(
                        text = state.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (state.errorMessage != null) {
                    Text(
                        text = state.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            PrimaryTabRow(selectedTabIndex = pagerState.currentPage) {
                Tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = pagerState.currentPage == index,
                        onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                        text = { Text(title) },
                    )
                }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) { page ->
                when (page) {
                    0 -> SetupPage(
                        state = state,
                        onStartEngine = onStartEngine,
                        onShutdownEngine = onShutdownEngine,
                        onConnectTor = onConnectTor,
                        onDisconnectTor = onDisconnectTor,
                        onRefreshStatus = onRefreshStatus,
                        onStartListening = onStartListening,
                        onRefreshOnionAddress = onRefreshOnionAddress,
                        onRefreshLog = onRefreshLog,
                    )
                    1 -> MessagesPage(
                        state = state,
                        recipient = recipient,
                        onSendMessage = onSendMessage,
                        onClearMessages = onClearMessages,
                    )
                }
            }
        }
    }

    if (showRecipientDialog) {
        RecipientDialog(
            initialAddress = recipient,
            onDismiss = { showRecipientDialog = false },
            onSave = {
                recipient = it.trim()
                showRecipientDialog = false
            },
        )
    }
}

@Composable
private fun SetupPage(
    state: P2pUiState,
    onStartEngine: (String) -> Unit,
    onShutdownEngine: () -> Unit,
    onConnectTor: () -> Unit,
    onDisconnectTor: () -> Unit,
    onRefreshStatus: () -> Unit,
    onStartListening: (String) -> Unit,
    onRefreshOnionAddress: () -> Unit,
    onRefreshLog: () -> Unit,
) {
    var threads by rememberSaveable { mutableStateOf("2") }
    var nickname by rememberSaveable { mutableStateOf("p2p-app") }
    var showLog by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard(title = "Engine & Tor") {
            Text(
                text = "Engine: ${if (state.engineRunning) "Running" else "Stopped"}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "Tor: ${formatTorStatus(state.torStatus)}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = torStatusColor(state.torStatus),
            )

            OutlinedTextField(
                value = threads,
                onValueChange = { threads = it },
                label = { Text("Worker threads") },
                singleLine = true,
                enabled = !state.engineRunning && !state.isBusy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!state.engineRunning) {
                    Button(
                        onClick = { onStartEngine(threads) },
                        enabled = !state.isBusy,
                    ) {
                        Text("Start Engine")
                    }
                } else {
                    OutlinedButton(
                        onClick = onShutdownEngine,
                        enabled = !state.isBusy,
                    ) {
                        Text("Shutdown")
                    }
                    OutlinedButton(
                        onClick = onRefreshStatus,
                        enabled = !state.isBusy,
                    ) {
                        Text("Refresh")
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onConnectTor,
                    enabled = state.engineRunning && !state.isBusy,
                ) {
                    Text("Connect Tor")
                }
                OutlinedButton(
                    onClick = onDisconnectTor,
                    enabled = state.engineRunning && !state.isBusy,
                ) {
                    Text("Disconnect Tor")
                }
            }
        }

        SectionCard(title = "Listen for Messages") {
            Text(
                text = if (state.isListening) {
                    "Listening for '${state.listenNickname}'"
                } else {
                    "Not listening"
                },
                style = MaterialTheme.typography.bodyMedium,
            )

            OutlinedTextField(
                value = nickname,
                onValueChange = { nickname = it },
                label = { Text("Onion service nickname") },
                singleLine = true,
                enabled = state.engineRunning && !state.isBusy,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onStartListening(nickname) },
                    enabled = state.engineRunning && !state.isBusy,
                ) {
                    Text(if (state.isListening) "Ensure Listening" else "Start Listening")
                }
                OutlinedButton(
                    onClick = onRefreshOnionAddress,
                    enabled = state.engineRunning && !state.isBusy,
                ) {
                    Text("Get Address")
                }
            }

            if (state.onionAddress != null) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SelectionContainer {
                        Text(
                            text = state.onionAddress,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
            }
        }

        SectionCard(title = "Debug & Logs") {
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "stateDir: ${state.stateDir}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "cacheDir: ${state.cacheDir}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "logFile: ${state.logFile}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        showLog = !showLog
                        if (showLog) onRefreshLog()
                    },
                ) {
                    Text(if (showLog) "Hide Logs" else "Show Logs")
                }
                if (showLog) {
                    OutlinedButton(onClick = onRefreshLog) {
                        Text("Refresh Logs")
                    }
                }
            }

            if (showLog) {
                LogViewer(logTail = state.logTail)
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun MessagesPage(
    state: P2pUiState,
    recipient: String,
    onSendMessage: (
        recipient: String,
        text: String,
        useKnownIdentity: Boolean,
        knownIdentity: String,
        isEncrypted: Boolean,
        isCompressed: Boolean,
    ) -> Unit,
    onClearMessages: () -> Unit,
) {
    var messageText by rememberSaveable { mutableStateOf("") }
    var useKnownIdentity by rememberSaveable { mutableStateOf(false) }
    var customIdentity by rememberSaveable { mutableStateOf("") }
    var isEncrypted by rememberSaveable { mutableStateOf(false) }
    var isCompressed by rememberSaveable { mutableStateOf(false) }

    val effectiveIdentity = customIdentity.ifBlank { state.onionAddress.orEmpty() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (recipient.isBlank()) "No recipient set" else "To: $recipient",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (recipient.isBlank()) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (recipient.isBlank()) {
                    Text(
                        text = "Tap 'Set Onion' to enter a peer address.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TextButton(
                onClick = onClearMessages,
                enabled = state.messages.isNotEmpty(),
            ) {
                Text("Clear")
            }
        }

        HorizontalDivider()

        if (state.messages.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "No messages yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                items(state.messages, key = { it.id }) { msg ->
                    MessageItem(msg)
                }
            }
        }

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 72.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
            ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    CompactCheckItem(
                        label = "Use identity",
                        checked = useKnownIdentity,
                        onCheckedChange = { useKnownIdentity = it },
                    )
                    CompactCheckItem(
                        label = "Enc",
                        checked = isEncrypted,
                        onCheckedChange = { isEncrypted = it },
                    )
                    CompactCheckItem(
                        label = "Cmp",
                        checked = isCompressed,
                        onCheckedChange = { isCompressed = it },
                    )
                }

                if (useKnownIdentity) {
                    OutlinedTextField(
                        value = effectiveIdentity,
                        onValueChange = { customIdentity = it },
                        label = { Text("Identity (56 or 62 chars)") },
                        singleLine = true,
                        enabled = state.engineRunning && !state.isSending,
                        supportingText = { Text("${effectiveIdentity.trim().length} chars") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = messageText,
                        onValueChange = { messageText = it },
                        label = { Text("Message") },
                        maxLines = 4,
                        enabled = state.engineRunning && !state.isSending,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            onSendMessage(
                                recipient,
                                messageText,
                                useKnownIdentity,
                                effectiveIdentity,
                                isEncrypted,
                                isCompressed,
                            )
                        },
                        enabled = state.engineRunning && !state.isBusy && !state.isSending,
                    ) {
                        Text(if (state.isSending) "..." else "Send")
                    }
                }
            }
        }
    }
}

@Composable
private fun RecipientDialog(
    initialAddress: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf(initialAddress) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Recipient Onion Address") },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text("peer.onion:80") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(onClick = { onSave(draft) }) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun LogViewer(logTail: String) {
    val lines = logTail.ifEmpty { "Tap Refresh Logs to load." }.lines()

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth(),
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                lines.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = logLevelColor(parseLogLevel(line)),
                        softWrap = false,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun logLevelColor(level: LogLevel): Color {
    val extra = LocalP2pExtraColors.current
    return when (level) {
        LogLevel.ERROR -> MaterialTheme.colorScheme.error
        LogLevel.WARN -> extra.warning
        LogLevel.INFO -> extra.info
        LogLevel.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
        LogLevel.TRACE -> MaterialTheme.colorScheme.outline
        LogLevel.OTHER -> MaterialTheme.colorScheme.onSurface
    }
}

@Composable
private fun torStatusColor(status: TorStatus): Color {
    val extra = LocalP2pExtraColors.current
    return when (status) {
        is TorStatus.Connected -> extra.success
        is TorStatus.Connecting, is TorStatus.Disconnecting -> extra.warning
        is TorStatus.Failed -> MaterialTheme.colorScheme.error
        is TorStatus.NotConnected -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

@Composable
private fun CompactCheckItem(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            content()
        }
    }
}

@Composable
private fun MessageItem(msg: ChatMessage) {
    val isOutgoing = msg.direction == MessageDirection.OUTGOING
    val containerColor = if (isOutgoing) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (isOutgoing) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    val flags = buildList {
        add("v${msg.protocolVersion}")
        if (msg.isEncrypted) add("enc")
        if (msg.isCompressed) add("cmp")
    }.joinToString(", ")

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isOutgoing) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = containerColor,
            contentColor = contentColor,
            modifier = Modifier.fillMaxWidth(0.88f),
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "${if (isOutgoing) "OUT" else "IN"} • ${msg.timestamp} • ${msg.identity} ($flags)",
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor.copy(alpha = 0.78f),
                )
                Text(
                    text = msg.text,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun P2pScreenPreview() {
    P2pTheme {
        P2pScreen(
            state = P2pUiState(
                stateDir = "/data/user/0/com.example.p2p/files/tor/state",
                cacheDir = "/data/user/0/com.example.p2p/cache/tor/cache",
                logFile = "/data/user/0/com.example.p2p/files/logs/app.log",
            ),
            onStartEngine = {},
            onShutdownEngine = {},
            onConnectTor = {},
            onDisconnectTor = {},
            onRefreshStatus = {},
            onStartListening = {},
            onRefreshOnionAddress = {},
            onSendMessage = { _, _, _, _, _, _ -> },
            onClearMessages = {},
            onRefreshLog = {},
        )
    }
}
