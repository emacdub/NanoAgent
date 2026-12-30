package com.nanoagent.app.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.nanoagent.app.ai.AiCoreStatus
import com.nanoagent.app.ai.ModelAvailability
import com.nanoagent.app.ai.SubAgentState
import com.nanoagent.app.data.attachments.AttachmentManager
import com.nanoagent.app.data.db.AttachmentRef
import com.nanoagent.app.data.db.AttachmentType
import com.nanoagent.app.data.db.ChatMessageEntity
import com.nanoagent.app.data.db.SessionType
import com.nanoagent.app.data.db.ToolTrace
import com.nanoagent.app.data.settings.ModelTierPreference
import com.nanoagent.app.ui.components.ModelSelectorDropdown
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    attachmentManager: AttachmentManager,
    onOpenVoiceMode: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenNotesAndMemories: () -> Unit,
    onOpenControlBrain: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val listState = rememberLazyListState()

    val activeSession by viewModel.activeSession.collectAsStateWithLifecycle()
    val regularConversations by viewModel.regularConversations.collectAsStateWithLifecycle()
    val runningAgents by viewModel.runningAgents.collectAsStateWithLifecycle()
    val bgMemoryStatus by viewModel.backgroundMemoryStatus.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val activeStatus by viewModel.activeModelStatus.collectAsStateWithLifecycle()
    val downloadStates by viewModel.downloadStates.collectAsStateWithLifecycle()

    var inputText by remember { mutableStateOf("") }
    var showAttachmentSheet by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showSpinOffChatDialog by remember { mutableStateOf(false) }
    var showSpawnAgentDialog by remember { mutableStateOf(false) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }

    val activeSessionType = activeSession?.sessionType ?: if (uiState.activeSessionId == SessionType.MAIN_CONTROL_SESSION_ID) {
        SessionType.MAIN_CONTROL
    } else {
        SessionType.REGULAR_CHAT
    }
    val activeSubAgent = runningAgents.firstOrNull { it.id == uiState.activeSessionId }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 4)
    ) { uris ->
        uris.forEach { viewModel.addAttachmentFromUri(it) }
    }

    val documentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.addAttachmentFromUri(uri)
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = pendingCameraUri
        pendingCameraUri = null
        if (success && uri != null) {
            viewModel.addAttachmentFromUri(uri)
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val (uri, _) = attachmentManager.createCameraOutputUri()
            pendingCameraUri = uri
            cameraLauncher.launch(uri)
        }
    }

    fun launchCamera() {
        val hasCamera = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (hasCamera) {
            val (uri, _) = attachmentManager.createCameraOutputUri()
            pendingCameraUri = uri
            cameraLauncher.launch(uri)
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    LaunchedEffect(messages.size, uiState.streamingText.length) {
        val total = messages.size + if (uiState.isGenerating) 1 else 0
        if (total > 0) {
            listState.animateScrollToItem(total - 1)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.width(316.dp)) {
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "NanoAgent",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    IconButton(onClick = {
                        scope.launch { drawerState.close() }
                        onOpenSettings()
                    }) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                }

                Spacer(Modifier.height(10.dp))

                // Pinned Persistent Main Control Agent
                NavigationDrawerItem(
                    label = {
                        Column {
                            Text(
                                text = "Main Control Agent",
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Persistent • MEMORY.md & Tools",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    icon = {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    badge = {
                        IconButton(
                            onClick = {
                                scope.launch { drawerState.close() }
                                onOpenControlBrain()
                            },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                Icons.Default.Memory,
                                contentDescription = "Edit System Prompt & MEMORY.md",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    },
                    selected = uiState.activeSessionId == SessionType.MAIN_CONTROL_SESSION_ID,
                    onClick = {
                        viewModel.openMainControlAgent()
                        scope.launch { drawerState.close() }
                    },
                    modifier = Modifier.padding(horizontal = 12.dp)
                )

                // Quick Spin-Off Buttons: Regular Model Chat OR Autonomous Sub-Agent
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            scope.launch { drawerState.close() }
                            showSpinOffChatDialog = true
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Regular Chat", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                    FilledTonalButton(
                        onClick = {
                            scope.launch { drawerState.close() }
                            showSpawnAgentDialog = true
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.SmartToy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Spawn Agent", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

                // Unified scrollable drawer list: Running Agents + All Conversations
                LazyColumn(modifier = Modifier.weight(1f)) {
                    item(key = "header_running_agents") {
                        Text(
                            text = "Running Agents",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                        )
                    }

                    // Always-present Background Memory & Context Compaction Agent
                    item(key = "bg_memory_agent") {
                        NavigationDrawerItem(
                            label = {
                                Column {
                                    Text(
                                        text = "Memory Daemon (${bgMemoryStatus.modelLabel})",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = bgMemoryStatus.statusText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            },
                            icon = {
                                if (bgMemoryStatus.isSyncing) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        Icons.Default.Memory,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.tertiary
                                    )
                                }
                            },
                            badge = {
                                IconButton(
                                    onClick = { viewModel.triggerBackgroundMemorySync() },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Refresh,
                                        contentDescription = "Compact memory now",
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            },
                            selected = false,
                            onClick = {
                                scope.launch { drawerState.close() }
                                onOpenControlBrain()
                            },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                        )
                    }

                    // Spawned Sub-Agents (live running + recent completed)
                    items(runningAgents, key = { "agent_${it.id}" }) { agent ->
                        val isActiveRun = agent.state == SubAgentState.RUNNING || agent.state == SubAgentState.QUEUED
                        NavigationDrawerItem(
                            label = {
                                Column {
                                    Text(
                                        text = agent.name,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontWeight = if (isActiveRun) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                    Text(
                                        text = "${agent.modelTier.shortName} • ${agent.liveStatus}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (agent.state == SubAgentState.FAILED) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            },
                            icon = {
                                when (agent.state) {
                                    SubAgentState.RUNNING, SubAgentState.QUEUED -> {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp
                                        )
                                    }
                                    SubAgentState.COMPLETED -> {
                                        Icon(
                                            Icons.Default.CheckCircle,
                                            contentDescription = "Completed",
                                            tint = MaterialTheme.colorScheme.tertiary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    SubAgentState.FAILED -> {
                                        Icon(
                                            Icons.Default.ErrorOutline,
                                            contentDescription = "Failed",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    SubAgentState.CANCELLED -> {
                                        Icon(
                                            Icons.Default.Cancel,
                                            contentDescription = "Cancelled",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            },
                            badge = {
                                if (isActiveRun) {
                                    IconButton(
                                        onClick = { viewModel.cancelBackgroundAgent(agent.id) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Stop,
                                            contentDescription = "Cancel agent",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                } else {
                                    IconButton(
                                        onClick = { viewModel.deleteSession(agent.id) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.DeleteOutline,
                                            contentDescription = "Delete agent thread",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            },
                            selected = agent.id == uiState.activeSessionId,
                            onClick = {
                                viewModel.selectSession(agent.id)
                                scope.launch { drawerState.close() }
                            },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                        )
                    }

                    item(key = "divider_conversations") {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                        Text(
                            text = "Regular Conversations",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                        )
                    }

                    if (regularConversations.isEmpty()) {
                        item(key = "empty_regular_chats") {
                            Text(
                                text = "Tap '+ Regular Chat' to spin off a standalone model chat without Control Agent memory.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                            )
                        }
                    } else {
                        items(regularConversations, key = { it.id }) { session ->
                            val modelTag = session.modelTierName?.let {
                                runCatching { ModelTierPreference.valueOf(it).shortName }.getOrNull()
                            }
                            NavigationDrawerItem(
                                label = {
                                    Column {
                                        Text(
                                            text = session.title,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (modelTag != null) {
                                            Text(
                                                text = modelTag,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                },
                                icon = {
                                    Icon(
                                        Icons.Default.ChatBubbleOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                selected = session.id == uiState.activeSessionId,
                                onClick = {
                                    viewModel.selectSession(session.id)
                                    scope.launch { drawerState.close() }
                                },
                                badge = {
                                    IconButton(
                                        onClick = { viewModel.deleteSession(session.id) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.DeleteOutline,
                                            contentDescription = "Delete chat",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                },
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                NavigationDrawerItem(
                    label = { Text("Control Agent Brain (Prompt & MEMORY.md)") },
                    icon = { Icon(Icons.Default.Memory, contentDescription = null) },
                    selected = false,
                    onClick = {
                        scope.launch { drawerState.close() }
                        onOpenControlBrain()
                    },
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
                NavigationDrawerItem(
                    label = { Text("Notes & Saved Memories") },
                    icon = { Icon(Icons.Default.BookmarkBorder, contentDescription = null) },
                    selected = false,
                    onClick = {
                        scope.launch { drawerState.close() }
                        onOpenNotesAndMemories()
                    },
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
                Spacer(Modifier.height(8.dp))
            }
        }
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    ),
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Default.Menu, contentDescription = "Open menu")
                        }
                    },
                    title = {
                        ModelSelectorDropdown(
                            selectedTier = settings.modelTier,
                            activeStatus = activeStatus,
                            downloadStates = downloadStates,
                            onSelectTier = viewModel::selectModelTier,
                            onOpenAdvancedSettings = onOpenSettings
                        )
                    },
                    actions = {
                        Box {
                            IconButton(onClick = { showOverflowMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More options")
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Control Agent Brain (Prompt & MEMORY.md)") },
                                    leadingIcon = { Icon(Icons.Default.Memory, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenControlBrain()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Spin Off Regular Model Chat") },
                                    leadingIcon = { Icon(Icons.Default.ChatBubbleOutline, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        showSpinOffChatDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Spawn Background Agent") },
                                    leadingIcon = { Icon(Icons.Default.SmartToy, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        showSpawnAgentDialog = true
                                    }
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Hands-Free Voice Mode") },
                                    leadingIcon = { Icon(Icons.Default.GraphicEq, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenVoiceMode()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Notes & Memories") },
                                    leadingIcon = { Icon(Icons.Default.BookmarkBorder, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenNotesAndMemories()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Advanced Settings") },
                                    leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenSettings()
                                    }
                                )
                            }
                        }
                    }
                )
            },
            bottomBar = {
                ChatComposerBar(
                    text = inputText,
                    onTextChange = { inputText = it },
                    placeholder = when (activeSessionType) {
                        SessionType.MAIN_CONTROL -> "Message Main Control Agent..."
                        SessionType.SUB_AGENT -> "Follow up with ${activeSession?.title ?: "Sub-Agent"}..."
                        else -> "Ask ${settings.modelTier.shortName} (Regular Chat)..."
                    },
                    pendingAttachments = uiState.pendingAttachments,
                    isImportingAttachment = uiState.isImportingAttachment,
                    isGenerating = uiState.isGenerating,
                    onRemoveAttachment = viewModel::removePendingAttachment,
                    onAttachClick = { showAttachmentSheet = true },
                    onVoiceClick = onOpenVoiceMode,
                    onSendClick = {
                        viewModel.sendMessage(inputText)
                        inputText = ""
                    },
                    onStopClick = viewModel::stopGeneration
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                // Context-aware strip: clearly distinguishes Main Control Agent vs Regular Model Chat vs Sub-Agent
                Surface(
                    color = when (activeSessionType) {
                        SessionType.MAIN_CONTROL -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        SessionType.SUB_AGENT -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f)
                        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = when (activeSessionType) {
                                    SessionType.MAIN_CONTROL -> Icons.Default.AutoAwesome
                                    SessionType.SUB_AGENT -> Icons.Default.SmartToy
                                    else -> Icons.Default.ChatBubbleOutline
                                },
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = when (activeSessionType) {
                                    SessionType.MAIN_CONTROL -> if (bgMemoryStatus.isSyncing) {
                                        "Main Control Agent • Syncing MEMORY.md..."
                                    } else {
                                        "Main Control Agent • Persistent Memory"
                                    }
                                    SessionType.SUB_AGENT -> {
                                        val st = activeSubAgent?.liveStatus ?: activeSession?.agentStatus ?: "Agent"
                                        "${activeSession?.title ?: "Sub-Agent"} • $st"
                                    }
                                    else -> "Regular Model Chat • No Control Memory"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (activeSessionType == SessionType.MAIN_CONTROL) {
                            TextButton(
                                onClick = onOpenControlBrain,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Icon(Icons.Default.Memory, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Brain & MEMORY.md", style = MaterialTheme.typography.labelSmall)
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (activeSubAgent != null &&
                                    (activeSubAgent.state == SubAgentState.RUNNING || activeSubAgent.state == SubAgentState.QUEUED)
                                ) {
                                    TextButton(
                                        onClick = { viewModel.cancelBackgroundAgent(activeSubAgent.id) },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                    ) {
                                        Text(
                                            "Cancel",
                                            color = MaterialTheme.colorScheme.error,
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = viewModel::openMainControlAgent,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text("Control Agent", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }

                ActiveModelStatusBanner(
                    status = activeStatus,
                    onDownloadClick = viewModel::downloadActiveModel,
                    onOpenSettings = onOpenSettings
                )

                AnimatedVisibility(visible = uiState.errorBanner != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = uiState.errorBanner.orEmpty(),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = viewModel::dismissError,
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Dismiss",
                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }

                if (messages.isEmpty() && !uiState.isGenerating) {
                    EmptyChatWelcome(
                        activeModelName = settings.modelTier.shortName,
                        onPromptSelected = { prompt -> viewModel.sendMessage(prompt) },
                        onStartVoice = onOpenVoiceMode,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(messages, key = { it.id }) { msg ->
                            ChatMessageBubble(
                                message = msg,
                                attachments = viewModel.parseAttachments(msg.attachmentsJson),
                                toolTraces = viewModel.parseToolTraces(msg.toolTracesJson),
                                showThoughts = settings.showThoughtsInChat,
                                onSpeakClick = { viewModel.speakMessage(msg.content) }
                            )
                        }

                        if (uiState.isGenerating) {
                            item(key = "streaming_turn") {
                                StreamingAssistantBubble(
                                    modelName = settings.modelTier.shortName,
                                    streamingText = uiState.streamingText,
                                    streamingThought = uiState.streamingThought,
                                    showThoughts = settings.showThoughtsInChat,
                                    activeToolStatus = uiState.activeToolStatus,
                                    toolTraces = uiState.streamingToolTraces
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAttachmentSheet) {
        ModalBottomSheet(onDismissRequest = { showAttachmentSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 24.dp)
            ) {
                Text(
                    text = "Attach to ${settings.modelTier.shortName}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
                ListItem(
                    headlineContent = { Text("Take Photo") },
                    supportingContent = { Text("Capture a photo with the camera for multimodal vision") },
                    leadingContent = { Icon(Icons.Default.CameraAlt, contentDescription = null) },
                    modifier = Modifier.clickable {
                        showAttachmentSheet = false
                        launchCamera()
                    }
                )
                ListItem(
                    headlineContent = { Text("Photo Library") },
                    supportingContent = { Text("Attach up to 4 images from your gallery") },
                    leadingContent = { Icon(Icons.Default.PhotoLibrary, contentDescription = null) },
                    modifier = Modifier.clickable {
                        showAttachmentSheet = false
                        galleryLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                )
                ListItem(
                    headlineContent = { Text("Files & PDFs") },
                    supportingContent = { Text("Attach PDFs (rendered visually), text, code, JSON, or CSV files") },
                    leadingContent = { Icon(Icons.Default.AttachFile, contentDescription = null) },
                    modifier = Modifier.clickable {
                        showAttachmentSheet = false
                        documentLauncher.launch(arrayOf("*/*"))
                    }
                )
            }
        }
    }

    if (showSpinOffChatDialog) {
        var selectedTier by remember { mutableStateOf(settings.modelTier) }
        AlertDialog(
            onDismissRequest = { showSpinOffChatDialog = false },
            title = { Text("Spin Off Regular Model Chat") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Starts a clean, standalone chat without the Main Control Agent's MEMORY.md, background memory daemon, or control-agent tools.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ModelTierPreference.entries.forEach { tier ->
                            FilterChip(
                                selected = selectedTier == tier,
                                onClick = { selectedTier = tier },
                                label = { Text(tier.shortName, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSpinOffChatDialog = false
                        viewModel.spinOffRegularModelChat(selectedTier)
                    }
                ) {
                    Text("Start Regular Chat")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSpinOffChatDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showSpawnAgentDialog) {
        var agentName by remember { mutableStateOf("") }
        var agentTask by remember { mutableStateOf("") }
        var agentModel by remember { mutableStateOf(ModelTierPreference.GEMMA4_E2B_PREVIEW) }
        AlertDialog(
            onDismissRequest = { showSpawnAgentDialog = false },
            title = { Text("Spawn Background Sub-Agent") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Runs autonomously in the background, streams live status in Running Agents, and reports its summary back to your Main Control Agent.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = agentName,
                        onValueChange = { agentName = it },
                        label = { Text("Agent Name (e.g. Researcher, Planner)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = agentTask,
                        onValueChange = { agentTask = it },
                        label = { Text("Task Instructions") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "Model",
                        style = MaterialTheme.typography.labelMedium
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            ModelTierPreference.GEMMA4_E4B_PREVIEW,
                            ModelTierPreference.GEMMA4_E2B_PREVIEW,
                            ModelTierPreference.STABLE_FAST,
                            ModelTierPreference.LITERT_GEMMA4_E2B,
                            ModelTierPreference.LITERT_QWEN3_0_6B
                        ).forEach { tier ->
                            FilterChip(
                                selected = agentModel == tier,
                                onClick = { agentModel = tier },
                                label = { Text(tier.shortName, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = agentTask.isNotBlank(),
                    onClick = {
                        showSpawnAgentDialog = false
                        viewModel.spawnBackgroundAgent(
                            name = agentName.ifBlank { "Worker Agent" },
                            taskPrompt = agentTask,
                            modelTier = agentModel,
                            openImmediately = true
                        )
                    }
                ) {
                    Text("Spawn Agent")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSpawnAgentDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun ActiveModelStatusBanner(
    status: AiCoreStatus,
    onDownloadClick: () -> Unit,
    onOpenSettings: () -> Unit
) {
    if (status.availability == ModelAvailability.AVAILABLE && !status.usedFallback) return

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = status.statusDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            when (status.availability) {
                ModelAvailability.DOWNLOADABLE -> {
                    TextButton(onClick = onDownloadClick) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Download")
                    }
                }
                ModelAvailability.DOWNLOADING, ModelAvailability.CHECKING -> {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                }
                ModelAvailability.UNAVAILABLE -> {
                    TextButton(onClick = onOpenSettings) {
                        Text("Models")
                    }
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun EmptyChatWelcome(
    activeModelName: String,
    onPromptSelected: (String) -> Unit,
    onStartVoice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val suggestions = listOf(
        "Set a 5 minute timer for coffee",
        "Remember that I prefer concise answers and metric units",
        "Calculate (249.99 * 1.13) / 3",
        "Add a to-do task to review my weekend travel checklist",
        "Search the web for the latest Android AICore updates"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp)
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "On-Device AI Agent",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "$activeModelName + Local Neural Speech & TTS",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(20.dp))

        FilledTonalButton(onClick = onStartVoice) {
            Icon(Icons.Default.GraphicEq, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Start Hands-Free Voice Conversation")
        }

        Spacer(Modifier.height(24.dp))
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            suggestions.forEach { prompt ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPromptSelected(prompt) }
                ) {
                    Text(
                        text = prompt,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatMessageBubble(
    message: ChatMessageEntity,
    attachments: List<AttachmentRef>,
    toolTraces: List<ToolTrace>,
    showThoughts: Boolean,
    onSpeakClick: () -> Unit
) {
    val isUser = message.role == "user"
    var expandThought by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        if (attachments.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                attachments.forEach { att ->
                    AttachmentCard(att = att, onRemove = null)
                }
            }
        }

        if (!isUser && showThoughts && !message.thoughtProcess.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .padding(bottom = 6.dp)
                    .clickable { expandThought = !expandThought }
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Psychology,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Reasoning",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            if (expandThought) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    AnimatedVisibility(visible = expandThought) {
                        Text(
                            text = message.thoughtProcess,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                }
            }
        }

        if (!isUser && toolTraces.isNotEmpty()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(bottom = 6.dp)
            ) {
                toolTraces.forEach { trace ->
                    ToolTraceChip(trace = trace)
                }
            }
        }

        Card(
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 18.dp
            ),
            colors = CardDefaults.cardColors(
                containerColor = if (isUser) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                }
            ),
            modifier = Modifier.widthIn(max = 330.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (isUser) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
                if (!isUser && message.content.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        IconButton(
                            onClick = onSpeakClick,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = "Read aloud",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamingAssistantBubble(
    modelName: String,
    streamingText: String,
    streamingThought: String,
    showThoughts: Boolean,
    activeToolStatus: String?,
    toolTraces: List<ToolTrace>
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (showThoughts && streamingThought.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.widthIn(max = 320.dp)
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Psychology,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Thinking...",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    Text(
                        text = streamingThought.takeLast(320),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }

        toolTraces.forEach { trace -> ToolTraceChip(trace) }

        if (activeToolStatus != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = activeToolStatus,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        Card(
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 18.dp, bottomStart = 4.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.widthIn(max = 330.dp)
        ) {
            Text(
                text = streamingText.ifEmpty { "$modelName is generating..." },
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun ToolTraceChip(trace: ToolTrace) {
    AssistChip(
        onClick = {},
        leadingIcon = {
            Icon(
                imageVector = Icons.Default.Build,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = if (trace.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
            )
        },
        label = {
            Text(
                text = "${trace.name}: ${trace.resultSummary}",
                style = MaterialTheme.typography.labelSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    )
}

@Composable
private fun AttachmentCard(
    att: AttachmentRef,
    onRemove: (() -> Unit)?
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
    ) {
        if (att.type == AttachmentType.IMAGE) {
            AsyncImage(
                model = File(att.localPath),
                contentDescription = att.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(72.dp)
            )
        } else {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (att.type == AttachmentType.PDF) Icons.Default.PictureAsPdf else Icons.Default.Description,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = att.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 120.dp)
                )
            }
        }

        if (onRemove != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.85f))
                    .clickable { onRemove() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "Remove",
                    modifier = Modifier.size(13.dp)
                )
            }
        }
    }
}

@Composable
private fun ChatComposerBar(
    text: String,
    onTextChange: (String) -> Unit,
    placeholder: String,
    pendingAttachments: List<AttachmentRef>,
    isImportingAttachment: Boolean,
    isGenerating: Boolean,
    onRemoveAttachment: (String) -> Unit,
    onAttachClick: () -> Unit,
    onVoiceClick: () -> Unit,
    onSendClick: () -> Unit,
    onStopClick: () -> Unit
) {
    Surface(
        tonalElevation = 4.dp,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            if (pendingAttachments.isNotEmpty() || isImportingAttachment) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    pendingAttachments.forEach { att ->
                        AttachmentCard(att = att, onRemove = { onRemoveAttachment(att.id) })
                    }
                    if (isImportingAttachment) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(onClick = onAttachClick) {
                    Icon(Icons.Default.Add, contentDescription = "Attach photo or file")
                }

                OutlinedTextField(
                    value = text,
                    onValueChange = onTextChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(placeholder) },
                    maxLines = 4,
                    shape = RoundedCornerShape(24.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                    )
                )

                if (isGenerating) {
                    FilledIconButton(
                        onClick = onStopClick,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.error
                        )
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = "Stop")
                    }
                } else if (text.isNotBlank() || pendingAttachments.isNotEmpty()) {
                    FilledIconButton(onClick = onSendClick) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                    }
                } else {
                    FilledIconButton(
                        onClick = onVoiceClick,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary
                        )
                    ) {
                        Icon(Icons.Default.GraphicEq, contentDescription = "Hands-free voice mode")
                    }
                }
            }
        }
    }
}
