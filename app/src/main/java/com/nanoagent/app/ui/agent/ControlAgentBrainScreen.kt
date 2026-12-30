package com.nanoagent.app.ui.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nanoagent.app.AppContainer
import com.nanoagent.app.data.memory.PersistentMemoryStore
import com.nanoagent.app.data.settings.AgentSettings
import com.nanoagent.app.data.settings.ModelTierPreference
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ControlAgentBrainScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by container.settingsRepository.settings.collectAsStateWithLifecycle(initialValue = AgentSettings())
    val memoryMarkdown by container.persistentMemoryStore.memoryMarkdown.collectAsStateWithLifecycle()
    val contextDigest by container.persistentMemoryStore.contextDigest.collectAsStateWithLifecycle()
    val bgStatus by container.backgroundMemoryEngine.status.collectAsStateWithLifecycle()

    var systemPromptDraft by remember(settings.controlAgentSystemPrompt) {
        mutableStateOf(settings.controlAgentSystemPrompt)
    }
    var memoryDraft by remember(memoryMarkdown) {
        mutableStateOf(memoryMarkdown)
    }
    var digestDraft by remember(contextDigest) {
        mutableStateOf(contextDigest)
    }

    val approxMemoryTokens = (memoryDraft.length / 4).coerceAtLeast(1)
    val approxDigestTokens = (digestDraft.length / 4)

    val backgroundModelOptions = listOf(
        ModelTierPreference.GEMMA4_E2B_PREVIEW,
        ModelTierPreference.GEMMA4_E4B_PREVIEW,
        ModelTierPreference.STABLE_FAST,
        ModelTierPreference.LITERT_QWEN3_0_6B,
        ModelTierPreference.LITERT_GEMMA4_E2B
    )

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Main Control Agent Brain") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Main Control Agent System Prompt (Main Control Agent ONLY)
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "System Prompt (Main Control Agent Only)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = "Defines your Main Control Agent's persona, rules, and delegation style. Spun-off Regular Model Chats do not inherit this prompt.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = systemPromptDraft,
                        onValueChange = { systemPromptDraft = it },
                        label = { Text("Control Agent System Prompt") },
                        minLines = 5,
                        maxLines = 12,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                scope.launch {
                                    container.settingsRepository.update {
                                        it.copy(controlAgentSystemPrompt = systemPromptDraft.trim())
                                    }
                                    snackbarHostState.showSnackbar("Saved Control Agent system prompt")
                                }
                            }
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Save Prompt")
                        }
                        OutlinedButton(
                            onClick = {
                                systemPromptDraft = AgentSettings.DEFAULT_CONTROL_AGENT_SYSTEM_PROMPT
                                scope.launch {
                                    container.settingsRepository.update {
                                        it.copy(controlAgentSystemPrompt = AgentSettings.DEFAULT_CONTROL_AGENT_SYSTEM_PROMPT)
                                    }
                                    snackbarHostState.showSnackbar("Reset to default Control Agent prompt")
                                }
                            }
                        ) {
                            Text("Reset")
                        }
                    }
                }
            }

            // 2. Permanent Memory File (MEMORY.md — Main Control Agent ONLY)
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Memory,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Permanent Memory File (MEMORY.md)",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Text(
                        text = "Stored on-device at agent_workspace/MEMORY.md • ${memoryDraft.length}/${PersistentMemoryStore.MAX_MEMORY_CHARS} chars (~$approxMemoryTokens tokens). Injected ONLY into your Main Control Agent.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = memoryDraft,
                        onValueChange = { memoryDraft = it },
                        label = { Text("MEMORY.md (editable Markdown)") },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        minLines = 8,
                        maxLines = 18,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                scope.launch {
                                    container.persistentMemoryStore.saveMemoryMarkdown(memoryDraft)
                                    snackbarHostState.showSnackbar("Saved MEMORY.md")
                                }
                            }
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Save MEMORY.md")
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    container.persistentMemoryStore.resetMemoryFile()
                                    snackbarHostState.showSnackbar("Reset MEMORY.md to template")
                                }
                            }
                        ) {
                            Text("Reset Template")
                        }
                    }
                }
            }

            // 3. Background Persistent Memory Model & Rolling Context Compaction
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Background Memory & Context Compaction Model",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Runs silently after Main Control Agent turns to distill durable facts into MEMORY.md and compress older chat history into a compact digest so small on-device context windows never overflow.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto Background Compaction", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                text = bgStatus.statusText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Switch(
                            checked = settings.enableAutoBackgroundMemory,
                            onCheckedChange = { enabled ->
                                scope.launch {
                                    container.settingsRepository.update {
                                        it.copy(enableAutoBackgroundMemory = enabled)
                                    }
                                }
                            }
                        )
                    }

                    Text(
                        text = "Background Memory Model",
                        style = MaterialTheme.typography.labelLarge
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        backgroundModelOptions.forEach { tier ->
                            FilterChip(
                                selected = settings.backgroundMemoryModelTier == tier,
                                onClick = {
                                    scope.launch {
                                        container.settingsRepository.update {
                                            it.copy(backgroundMemoryModelTier = tier)
                                        }
                                    }
                                },
                                label = { Text(tier.shortName) }
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = { container.backgroundMemoryEngine.triggerManualSync() },
                            enabled = !bgStatus.isSyncing
                        ) {
                            if (bgStatus.isSyncing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(if (bgStatus.isSyncing) "Compacting..." else "Compact & Sync Now")
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text(
                        text = "Compacted Conversation Digest (~$approxDigestTokens tokens)",
                        style = MaterialTheme.typography.labelLarge
                    )
                    OutlinedTextField(
                        value = digestDraft,
                        onValueChange = { digestDraft = it },
                        label = { Text("CONTEXT_DIGEST.md (auto-updated)") },
                        placeholder = { Text("Older Main Control Agent turns will be summarized here automatically.") },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        minLines = 4,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    container.persistentMemoryStore.saveContextDigest(
                                        digestDraft,
                                        container.persistentMemoryStore.getLastCompactedMessageId()
                                    )
                                    snackbarHostState.showSnackbar("Saved compacted context digest")
                                }
                            }
                        ) {
                            Text("Save Digest")
                        }
                        OutlinedButton(
                            onClick = {
                                digestDraft = ""
                                scope.launch {
                                    container.persistentMemoryStore.clearContextDigest()
                                    snackbarHostState.showSnackbar("Cleared compacted context digest")
                                }
                            }
                        ) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Clear Digest")
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}
