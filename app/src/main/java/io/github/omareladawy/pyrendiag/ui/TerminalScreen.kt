package io.github.omareladawy.pyrendiag.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.omareladawy.pyrendiag.di.SessionUiState
import io.github.omareladawy.pyrendiag.di.TranscriptEntry
import io.github.omareladawy.pyrendiag.di.TranscriptEntryKind
import io.github.omareladawy.pyrendiag.ui.theme.MonospaceTerminalStyle
import io.github.omareladawy.pyrendiag.ui.theme.TerminalErrorColor
import io.github.omareladawy.pyrendiag.ui.theme.TerminalRxColor
import io.github.omareladawy.pyrendiag.ui.theme.TerminalSystemColor
import io.github.omareladawy.pyrendiag.ui.theme.TerminalTxColor

private val QUICK_COMMANDS = listOf("ATZ", "ATI", "ATRV", "010C", "03")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(
    uiState: SessionUiState,
    onNavigateBack: () -> Unit,
    onSendCommand: (String) -> Unit,
    onResetAdapter: () -> Unit,
    onCancelCommand: () -> Unit,
    onDisconnect: () -> Unit,
    onClearTranscript: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var commandInput by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.transcript.size) {
        if (uiState.transcript.isNotEmpty()) {
            listState.animateScrollToItem(uiState.transcript.lastIndex)
        }
    }

    val submitCurrentInput = {
        val trimmed = commandInput.trim()
        if (trimmed.isNotEmpty() && uiState.isConnected && !uiState.isBusy) {
            onSendCommand(trimmed)
            commandInput = ""
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.semantics { contentDescription = "Back" },
                    ) {
                        Text("←", style = MaterialTheme.typography.titleLarge, maxLines = 1)
                    }
                },
                title = {
                    Text(
                        text = "Terminal",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    TextButton(
                        onClick = onClearTranscript,
                        enabled = uiState.transcript.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) {
                        Text("Clear", maxLines = 1)
                    }
                    TextButton(
                        onClick = onResetAdapter,
                        enabled = uiState.isConnected && !uiState.isBusy,
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) {
                        Text("Reset", maxLines = 1)
                    }
                    TextButton(
                        onClick = {
                            onDisconnect()
                            onNavigateBack()
                        },
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) {
                        Text(
                            text = "End",
                            color = TerminalErrorColor,
                            maxLines = 1,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 840.dp)
                    .fillMaxSize(),
            ) {
                // Transcript area
                SelectionContainer(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .background(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(12.dp),
                        ),
                ) {
                    if (uiState.transcript.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Tap a quick-command chip or enter an AT / OBD-II command below.",
                                style = MonospaceTerminalStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(
                                items = uiState.transcript,
                                key = { it.id },
                            ) { entry ->
                                TranscriptRow(entry = entry)
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)

                // Quick-command chips + input bar
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(horizontal = 2.dp),
                        ) {
                            items(QUICK_COMMANDS) { quickCmd ->
                                AssistChip(
                                    onClick = { onSendCommand(quickCmd) },
                                    enabled = uiState.isConnected && !uiState.isBusy,
                                    label = {
                                        Text(
                                            text = quickCmd,
                                            fontFamily = FontFamily.Monospace,
                                        )
                                    },
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = commandInput,
                                onValueChange = { commandInput = it },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                enabled = uiState.isConnected,
                                textStyle = MonospaceTerminalStyle.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                                placeholder = {
                                    Text(
                                        text = "ATZ, ATI, ATRV, 010C...",
                                        style = MonospaceTerminalStyle,
                                    )
                                },
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Characters,
                                    autoCorrectEnabled = false,
                                    imeAction = ImeAction.Send,
                                ),
                                keyboardActions = KeyboardActions(
                                    onSend = { submitCurrentInput() },
                                ),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            if (uiState.isBusy) {
                                OutlinedButton(onClick = onCancelCommand) {
                                    Text("Cancel")
                                }
                            } else {
                                Button(
                                    onClick = submitCurrentInput,
                                    enabled = uiState.isConnected && commandInput.isNotBlank(),
                                ) {
                                    Text("Send")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TranscriptRow(entry: TranscriptEntry) {
    val textColor = when (entry.kind) {
        TranscriptEntryKind.TX -> TerminalTxColor
        TranscriptEntryKind.RX -> TerminalRxColor
        TranscriptEntryKind.SYSTEM -> TerminalSystemColor
        TranscriptEntryKind.ERROR -> TerminalErrorColor
    }
    val prefix = when (entry.kind) {
        TranscriptEntryKind.TX -> "TX"
        TranscriptEntryKind.RX -> "RX"
        TranscriptEntryKind.SYSTEM -> "--"
        TranscriptEntryKind.ERROR -> "!!"
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = "${entry.timestampUtc} [$prefix] ",
            style = MonospaceTerminalStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = entry.text,
            style = MonospaceTerminalStyle,
            color = textColor,
            modifier = Modifier.weight(1f),
        )
    }
}
