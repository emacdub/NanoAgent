package com.nanoagent.app.ui.settings

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nanoagent.app.ai.ModelAvailability
import com.nanoagent.app.data.models.DownloadableModelSpec
import com.nanoagent.app.data.models.ModelDownloadState
import com.nanoagent.app.data.models.ModelInstallStatus
import com.nanoagent.app.data.models.OnDeviceModelCatalog
import com.nanoagent.app.data.settings.AgentSettings
import com.nanoagent.app.data.settings.LiteRtHardwareBackend
import com.nanoagent.app.data.settings.ModelTierPreference
import com.nanoagent.app.data.settings.SttEnginePreference
import com.nanoagent.app.data.settings.TtsEnginePreference
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    onOpenNotesAndMemories: () -> Unit,
    onOpenControlBrain: () -> Unit = {}
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val activeStatus by viewModel.activeModelStatus.collectAsStateWithLifecycle()
    val diagnostics by viewModel.diagnostics.collectAsStateWithLifecycle()
    val downloadStates by viewModel.downloadStates.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()

    var promptDraft by remember(settings.systemPrompt) { mutableStateOf(settings.systemPrompt) }
    var updateUrlDraft by remember(settings.updateManifestUrl) { mutableStateOf(settings.updateManifestUrl) }

    val customModelPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importCustomLiteRtModel(uri)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Advanced Settings & Models") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::refreshDiagnostics) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh status")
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
            // 1. Active LLM & On-Device Model Manager (AICore + LiteRT-LM)
            SectionCard(title = "On-Device LLM Models (AICore & LiteRT-LM)") {
                Text(
                    text = "Active: ${settings.modelTier.label} (${activeStatus.baseModelName})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = activeStatus.statusDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Context: ${activeStatus.tokenLimit} tokens  •  Tools: ${if (activeStatus.supportsFunctionCalling) "Enabled" else "Text-only"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (activeStatus.availability == ModelAvailability.DOWNLOADABLE) {
                        Button(onClick = viewModel::downloadActiveAiCoreModel) {
                            Icon(Icons.Default.Download, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Download")
                        }
                    } else {
                        OutlinedButton(onClick = viewModel::warmupModel) {
                            Text("Warmup")
                        }
                    }
                    OutlinedButton(onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }) {
                        Icon(Icons.Default.Tune, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("AICore Dev Options")
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                Text(
                    text = "LiteRT-LM Hardware Accelerator",
                    style = MaterialTheme.typography.labelLarge
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiteRtHardwareBackend.entries.forEach { hw ->
                        FilterChip(
                            selected = settings.liteRtBackend == hw,
                            onClick = { viewModel.updateSettings { it.copy(liteRtBackend = hw) } },
                            label = { Text(hw.label) }
                        )
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                Text(
                    text = "Downloadable LiteRT-LM Local Models",
                    style = MaterialTheme.typography.labelLarge
                )
                OnDeviceModelCatalog.LITERT_LLM_MODELS.forEach { spec ->
                    val tierForSpec = ModelTierPreference.entries.firstOrNull { it.catalogModelId == spec.id }
                    DownloadableModelRow(
                        spec = spec,
                        downloadState = downloadStates[spec.id],
                        isSelected = tierForSpec != null && settings.modelTier == tierForSpec,
                        onSelect = {
                            if (tierForSpec != null) {
                                viewModel.updateSettings { it.copy(modelTier = tierForSpec) }
                            }
                        },
                        onDownload = { viewModel.downloadCatalogModel(spec) },
                        onDelete = { viewModel.deleteCatalogModel(spec) }
                    )
                }

                OutlinedButton(
                    onClick = { customModelPicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (settings.customLiteRtModelPath.isNotBlank()) "Replace Custom .litertlm Model"
                        else "Import Custom .litertlm File from Storage"
                    )
                }
            }

            // 2. Advanced On-Device ASR (Speech-to-Text) Models
            SectionCard(title = "On-Device ASR (Speech-to-Text) Models") {
                Text(
                    text = "Active STT: ${diagnostics.sttStatus.engineName} — ${diagnostics.sttStatus.detail}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )

                SttEnginePreference.entries.forEach { sttPref ->
                    val spec = sttPref.sherpaCatalogId?.let { OnDeviceModelCatalog.findById(it) }
                    if (spec == null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.updateSettings { it.copy(sttEngine = sttPref) } }
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.sttEngine == sttPref,
                                onClick = { viewModel.updateSettings { it.copy(sttEngine = sttPref) } }
                            )
                            Column(modifier = Modifier.padding(start = 6.dp)) {
                                Text(sttPref.label, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    sttPref.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        DownloadableModelRow(
                            spec = spec,
                            downloadState = downloadStates[spec.id],
                            isSelected = settings.sttEngine == sttPref,
                            onSelect = { viewModel.updateSettings { it.copy(sttEngine = sttPref) } },
                            onDownload = { viewModel.downloadCatalogModel(spec) },
                            onDelete = { viewModel.deleteCatalogModel(spec) }
                        )
                    }
                }
            }

            // 3. Advanced On-Device Neural TTS Models & Multiple Voices
            SectionCard(title = "On-Device Neural TTS Models & Voices") {
                SettingSwitchRow(
                    title = "Speak Replies in Voice Mode (Text-to-Speech)",
                    subtitle = "Read agent responses aloud during hands-free voice conversations",
                    checked = settings.enableVoiceTts,
                    onCheckedChange = { checked -> viewModel.updateSettings { it.copy(enableVoiceTts = checked) } }
                )
                Text(
                    text = "Active TTS: ${diagnostics.ttsStatus.engineName} — ${diagnostics.ttsStatus.detail}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )

                TtsEnginePreference.entries.forEach { ttsPref ->
                    val spec = ttsPref.sherpaCatalogId?.let { OnDeviceModelCatalog.findById(it) }
                    if (spec == null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.updateSettings { it.copy(ttsEngine = ttsPref) } }
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.ttsEngine == ttsPref,
                                onClick = { viewModel.updateSettings { it.copy(ttsEngine = ttsPref) } }
                            )
                            Column(modifier = Modifier.padding(start = 6.dp)) {
                                Text(ttsPref.label, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    ttsPref.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        DownloadableModelRow(
                            spec = spec,
                            downloadState = downloadStates[spec.id],
                            isSelected = settings.ttsEngine == ttsPref,
                            onSelect = { viewModel.updateSettings { it.copy(ttsEngine = ttsPref) } },
                            onDownload = { viewModel.downloadCatalogModel(spec) },
                            onDelete = { viewModel.deleteCatalogModel(spec) }
                        )
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Voice (${diagnostics.availableVoices.size} available)",
                        style = MaterialTheme.typography.labelLarge
                    )
                    OutlinedButton(onClick = { viewModel.testVoice() }) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Preview Voice")
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    diagnostics.availableVoices.forEach { voice ->
                        FilterChip(
                            selected = settings.preferredTtsVoiceName == voice.id,
                            onClick = {
                                viewModel.updateSettings { it.copy(preferredTtsVoiceName = voice.id) }
                            },
                            label = { Text(voice.displayName) }
                        )
                    }
                }

                SettingSliderRow(
                    label = "Speech Speed (Kokoro / Piper / Kitten / Platform)",
                    valueText = String.format("%.2fx", settings.ttsSpeechRate),
                    value = settings.ttsSpeechRate,
                    range = 0.65f..1.55f,
                    onValueChange = { v -> viewModel.updateSettings { it.copy(ttsSpeechRate = (v * 20).roundToInt() / 20f) } }
                )
                SettingSwitchRow(
                    title = "Auto-Speak Chat Replies",
                    subtitle = "Automatically read assistant messages aloud in text chat",
                    checked = settings.autoSpeakInChat,
                    onCheckedChange = { checked -> viewModel.updateSettings { it.copy(autoSpeakInChat = checked) } }
                )
            }

            // 4. Natural Hands-Free Voice Mode (Auto End-of-Prompt, Silero VAD & Barge-In)
            SectionCard(title = "Natural Voice Turn-Taking & Interruption") {
                DownloadableModelRow(
                    spec = OnDeviceModelCatalog.SILERO_VAD,
                    downloadState = downloadStates[OnDeviceModelCatalog.SILERO_VAD.id],
                    isSelected = settings.useNeuralSileroVad,
                    onSelect = { viewModel.updateSettings { it.copy(useNeuralSileroVad = !it.useNeuralSileroVad) } },
                    onDownload = { viewModel.downloadCatalogModel(OnDeviceModelCatalog.SILERO_VAD) },
                    onDelete = { viewModel.deleteCatalogModel(OnDeviceModelCatalog.SILERO_VAD) }
                )

                SettingSwitchRow(
                    title = "Use Neural Silero VAD v5",
                    subtitle = "Distinguishes human voice from room noise for natural turn-taking & barge-in",
                    checked = settings.useNeuralSileroVad,
                    onCheckedChange = { checked -> viewModel.updateSettings { it.copy(useNeuralSileroVad = checked) } }
                )
                SettingSwitchRow(
                    title = "Smart Trailing-Pause Extension",
                    subtitle = "Extends pause automatically if you hesitate mid-thought ('and...', 'um...', 'so...')",
                    checked = settings.smartTrailingPauseExtension,
                    onCheckedChange = { checked -> viewModel.updateSettings { it.copy(smartTrailingPauseExtension = checked) } }
                )
                SettingSliderRow(
                    label = "Auto End-of-Prompt Silence",
                    valueText = String.format("%.2fs", settings.autoEndOfSpeechMs / 1000f),
                    value = settings.autoEndOfSpeechMs.toFloat(),
                    range = 700f..3200f,
                    onValueChange = { v -> viewModel.updateSettings { it.copy(autoEndOfSpeechMs = (v / 50).roundToInt() * 50L) } }
                )
                SettingSwitchRow(
                    title = "Natural Barge-In Interruption",
                    subtitle = "Talk anytime to cut off agent speech immediately (with hardware AEC + 480ms pre-roll)",
                    checked = settings.enableBargeIn,
                    onCheckedChange = { checked -> viewModel.updateSettings { it.copy(enableBargeIn = checked) } }
                )
                if (settings.enableBargeIn) {
                    SettingSliderRow(
                        label = "Barge-In Sensitivity",
                        valueText = "${(settings.bargeInSensitivity * 100).roundToInt()}%",
                        value = settings.bargeInSensitivity,
                        range = 0.1f..0.95f,
                        onValueChange = { v -> viewModel.updateSettings { it.copy(bargeInSensitivity = v) } }
                    )
                }
                SettingSwitchRow(
                    title = "Continuous Hands-Free Loop",
                    subtitle = "Automatically resume listening right after the agent finishes speaking",
                    checked = settings.autoRestartListening,
                    onCheckedChange = { checked -> viewModel.updateSettings { it.copy(autoRestartListening = checked) } }
                )
            }

            // 5. Reasoning & Generation Tuning
            SectionCard(title = "Reasoning & Generation Parameters") {
                SettingSwitchRow(
                    title = "Thinking Mode",
                    subtitle = "Improves tool calling and multi-step reasoning accuracy",
                    checked = settings.enableThinking,
                    onCheckedChange = { checked -> viewModel.updateSettings { it.copy(enableThinking = checked) } }
                )
                SettingSwitchRow(
                    title = "Show Thought Process in Chat",
                    subtitle = "Display collapsible reasoning cards above agent replies",
                    checked = settings.showThoughtsInChat,
                    onCheckedChange = { checked -> viewModel.updateSettings { it.copy(showThoughtsInChat = checked) } }
                )
                SettingSliderRow(
                    label = "Temperature",
                    valueText = String.format("%.2f", settings.temperature),
                    value = settings.temperature,
                    range = 0.0f..1.0f,
                    onValueChange = { v -> viewModel.updateSettings { it.copy(temperature = (v * 20).roundToInt() / 20f) } }
                )
                SettingSliderRow(
                    label = "Top-K",
                    valueText = settings.topK.toString(),
                    value = settings.topK.toFloat(),
                    range = 1f..100f,
                    onValueChange = { v -> viewModel.updateSettings { it.copy(topK = v.roundToInt()) } }
                )
                SettingSliderRow(
                    label = "Max Output Tokens",
                    valueText = settings.maxOutputTokens.toString(),
                    value = settings.maxOutputTokens.toFloat(),
                    range = 128f..2048f,
                    onValueChange = { v -> viewModel.updateSettings { it.copy(maxOutputTokens = (v / 64).roundToInt() * 64) } }
                )
                SettingSliderRow(
                    label = "Max Agent Tool Turns",
                    valueText = settings.maxAgentTurns.toString(),
                    value = settings.maxAgentTurns.toFloat(),
                    range = 1f..10f,
                    onValueChange = { v -> viewModel.updateSettings { it.copy(maxAgentTurns = v.roundToInt()) } }
                )
            }

            // 6. Agent Tools & Privacy
            SectionCard(title = "Agent Tools & Privacy") {
                SettingSwitchRow(
                    title = "Strict 100% Offline Mode",
                    subtitle = "Blocks all network tools so every interaction stays strictly on-device",
                    checked = settings.strictOfflineMode,
                    onCheckedChange = { checked -> viewModel.updateSettings { it.copy(strictOfflineMode = checked) } }
                )
                SettingSwitchRow(
                    title = "Local Device Tools",
                    subtitle = "Timers, alarms, calculator, device status, launch apps & settings",
                    checked = settings.enableDeviceTools,
                    onCheckedChange = { checked -> viewModel.updateSettings { it.copy(enableDeviceTools = checked) } }
                )
                SettingSwitchRow(
                    title = "Notes & To-Do Tasks Tools",
                    subtitle = "Create, search, complete, and delete local notes",
                    checked = settings.enableNotesTools,
                    onCheckedChange = { checked -> viewModel.updateSettings { it.copy(enableNotesTools = checked) } }
                )
                SettingSwitchRow(
                    title = "Conversational Memory",
                    subtitle = "Remember user facts & preferences across sessions locally",
                    checked = settings.enableMemoryTools,
                    onCheckedChange = { checked -> viewModel.updateSettings { it.copy(enableMemoryTools = checked) } }
                )
                SettingSwitchRow(
                    title = "Web Search & Webpage Summary",
                    subtitle = "Allow agent to fetch live web facts when not in Offline Mode",
                    checked = settings.enableWebSearchTools && !settings.strictOfflineMode,
                    enabled = !settings.strictOfflineMode,
                    onCheckedChange = { checked -> viewModel.updateSettings { it.copy(enableWebSearchTools = checked) } }
                )
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = onOpenNotesAndMemories,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.BookmarkBorder, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Manage Saved Notes & Memories")
                }
            }

            // 7. System Prompt & Storage
            SectionCard(title = "Control Agent Brain & Regular Chat Prompt") {
                Button(
                    onClick = onOpenControlBrain,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Edit Main Control Agent Prompt, MEMORY.md & Background Model")
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                OutlinedTextField(
                    value = promptDraft,
                    onValueChange = { promptDraft = it },
                    label = { Text("Regular Chat Default System Prompt") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = { viewModel.updateSettings { it.copy(systemPrompt = promptDraft.trim()) } },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Save Prompt")
                    }
                    OutlinedButton(
                        onClick = {
                            promptDraft = AgentSettings.DEFAULT_SYSTEM_PROMPT
                            viewModel.updateSettings { it.copy(systemPrompt = AgentSettings.DEFAULT_SYSTEM_PROMPT) }
                        }
                    ) {
                        Text("Reset")
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = viewModel::clearAllChats,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.DeleteForever, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Clear Chats")
                    }
                    OutlinedButton(
                        onClick = viewModel::clearAllMemories,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.DeleteForever, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Clear Memories")
                    }
                }
            }

            // 8. Live Over-The-Air App Updates (GitHub Releases / Hosted Manifest)
            SectionCard(title = "Live App Updates (OTA)") {
                Text(
                    text = updateState.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                OutlinedTextField(
                    value = updateUrlDraft,
                    onValueChange = { updateUrlDraft = it },
                    label = { Text("Update Feed URL (latest.json or GitHub Releases API)") },
                    placeholder = { Text("https://<user>.github.io/<repo>/latest.json") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (updateState.status == com.nanoagent.app.data.updates.UpdateCheckStatus.DOWNLOADING) {
                    LinearProgressIndicator(
                        progress = { updateState.downloadProgress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = { viewModel.checkForAppUpdates(updateUrlDraft) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Check Updates")
                    }
                    if (updateState.availableUpdate != null) {
                        Button(
                            onClick = viewModel::downloadAndInstallAppUpdate,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Install v${updateState.availableUpdate?.versionName}")
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DownloadableModelRow(
    spec: DownloadableModelSpec,
    downloadState: ModelDownloadState?,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit
) {
    val status = downloadState?.status ?: ModelInstallStatus.NOT_INSTALLED
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelect() }
            .padding(vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = isSelected, onClick = onSelect)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp)
            ) {
                Text(spec.displayName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(
                    text = if (downloadState?.message?.isNotBlank() == true &&
                        (status == ModelInstallStatus.DOWNLOADING || status == ModelInstallStatus.EXTRACTING || status == ModelInstallStatus.FAILED)
                    ) {
                        downloadState.message
                    } else {
                        "${spec.subtitle} (~${spec.approxSizeMb} MB)"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (status == ModelInstallStatus.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            when (status) {
                ModelInstallStatus.INSTALLED -> {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = "Installed",
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(18.dp)
                    )
                    IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Delete model", modifier = Modifier.size(18.dp))
                    }
                }
                ModelInstallStatus.DOWNLOADING, ModelInstallStatus.EXTRACTING -> {
                    Text(
                        text = "${((downloadState?.progress ?: 0f) * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                else -> {
                    IconButton(onClick = onDownload, modifier = Modifier.size(36.dp)) {
                        Icon(
                            Icons.Default.Download,
                            contentDescription = "Download ${spec.displayName}",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
        if (status == ModelInstallStatus.DOWNLOADING || status == ModelInstallStatus.EXTRACTING) {
            LinearProgressIndicator(
                progress = { (downloadState?.progress ?: 0f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 48.dp, top = 4.dp)
            )
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            content()
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun SettingSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                valueText,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range
        )
    }
}
