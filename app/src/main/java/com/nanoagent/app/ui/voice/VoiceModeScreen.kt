package com.nanoagent.app.ui.voice

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nanoagent.app.ui.chat.ChatViewModel
import com.nanoagent.app.ui.components.ModelSelectorDropdown
import com.nanoagent.app.ui.theme.AmberAccent
import com.nanoagent.app.ui.theme.DeepIndigo
import com.nanoagent.app.ui.theme.ElectricCyan
import com.nanoagent.app.ui.theme.EmeraldAccent
import com.nanoagent.app.ui.theme.ObsidianBg
import com.nanoagent.app.ui.theme.RoseError
import com.nanoagent.app.voice.VoiceCoordinator
import com.nanoagent.app.voice.VoiceLoopState

@Composable
fun VoiceModeScreen(
    voiceCoordinator: VoiceCoordinator,
    chatViewModel: ChatViewModel,
    onSwitchToChat: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val voiceState by voiceCoordinator.state.collectAsStateWithLifecycle()
    val settings by chatViewModel.settings.collectAsStateWithLifecycle()
    val activeStatus by chatViewModel.activeModelStatus.collectAsStateWithLifecycle()
    val downloadStates by chatViewModel.downloadStates.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current

    var showMenu by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            voiceCoordinator.stopHandsFreeSession()
        }
    }

    val orbColor by animateColorAsState(
        targetValue = when (voiceState.loopState) {
            VoiceLoopState.LISTENING -> ElectricCyan
            VoiceLoopState.THINKING -> DeepIndigo
            VoiceLoopState.SPEAKING -> EmeraldAccent
            VoiceLoopState.MUTED -> AmberAccent
            VoiceLoopState.ERROR -> RoseError
            else -> ElectricCyan
        },
        animationSpec = tween(360),
        label = "orbColor"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        ObsidianBg,
                        orbColor.copy(alpha = 0.14f),
                        ObsidianBg
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top bar: Model Selector Dropdown + Overflow Menu with Advanced Settings
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                ModelSelectorDropdown(
                    selectedTier = settings.modelTier,
                    activeStatus = activeStatus,
                    downloadStates = downloadStates,
                    onSelectTier = chatViewModel::selectModelTier,
                    onOpenAdvancedSettings = onOpenSettings,
                    darkSurface = true
                )

                Box {
                    IconButton(onClick = { showMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Voice menu", tint = Color.White)
                    }
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Advanced Settings & Voices") },
                            leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onOpenSettings()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Switch to Text Chat") },
                            leadingIcon = { Icon(Icons.Default.ChatBubbleOutline, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onSwitchToChat()
                            }
                        )
                    }
                }
            }

            // Active local ASR & TTS engine pill
            Text(
                text = "${voiceState.activeSttLabel}  •  ${voiceState.activeTtsLabel}",
                color = Color.White.copy(alpha = 0.58f),
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp)
            )

            Spacer(Modifier.weight(0.45f))

            // Isolated animated orb: collects 30-60 Hz audioLevel/endOfSpeechProgress without recomposing the rest of the screen
            ReactiveVoiceOrb(
                voiceCoordinator = voiceCoordinator,
                loopState = voiceState.loopState,
                orbColor = orbColor,
                onTapOrb = {
                    when (voiceState.loopState) {
                        VoiceLoopState.SPEAKING,
                        VoiceLoopState.THINKING,
                        VoiceLoopState.ERROR -> {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            voiceCoordinator.interruptAndListen()
                        }
                        VoiceLoopState.MUTED -> voiceCoordinator.toggleMute()
                        else -> Unit
                    }
                }
            )

            Spacer(Modifier.height(14.dp))

            Text(
                text = voiceState.statusBanner,
                color = orbColor,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )

            if (!voiceState.activeToolStatus.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White.copy(alpha = 0.1f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Build,
                            contentDescription = null,
                            tint = EmeraldAccent,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = voiceState.activeToolStatus.orEmpty(),
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (voiceState.liveUserTranscript.isNotBlank()) {
                    Text(
                        text = "\"${voiceState.liveUserTranscript}\"",
                        color = Color.White.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center
                    )
                }

                if (voiceState.currentSpokenSentence.isNotBlank()) {
                    val sentence = voiceState.currentSpokenSentence
                    val range = voiceState.highlightedWordRange
                    val annotated = buildAnnotatedString {
                        append(sentence)
                        if (range != null && range.first >= 0 && range.last < sentence.length && range.first <= range.last) {
                            addStyle(
                                style = SpanStyle(
                                    color = ObsidianBg,
                                    background = EmeraldAccent,
                                    fontWeight = FontWeight.Bold
                                ),
                                start = range.first,
                                end = range.last + 1
                            )
                        }
                    }
                    Text(
                        text = annotated,
                        color = Color.White,
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center
                    )
                } else if (voiceState.fullAgentResponse.isNotBlank()) {
                    Text(
                        text = voiceState.fullAgentResponse,
                        color = Color.White,
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalIconButton(
                    onClick = { voiceCoordinator.toggleMute() },
                    modifier = Modifier.size(54.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = if (voiceState.loopState == VoiceLoopState.MUTED) {
                            AmberAccent.copy(alpha = 0.25f)
                        } else {
                            Color.White.copy(alpha = 0.12f)
                        },
                        contentColor = Color.White
                    )
                ) {
                    Icon(
                        imageVector = if (voiceState.loopState == VoiceLoopState.MUTED) Icons.Default.MicOff else Icons.Default.Mic,
                        contentDescription = "Mute microphone"
                    )
                }

                FilledTonalIconButton(
                    onClick = { voiceCoordinator.toggleVoiceTts() },
                    modifier = Modifier.size(54.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = if (voiceState.isTtsEnabled) {
                            EmeraldAccent.copy(alpha = 0.22f)
                        } else {
                            AmberAccent.copy(alpha = 0.25f)
                        },
                        contentColor = if (voiceState.isTtsEnabled) EmeraldAccent else AmberAccent
                    )
                ) {
                    Icon(
                        imageVector = if (voiceState.isTtsEnabled) {
                            Icons.AutoMirrored.Filled.VolumeUp
                        } else {
                            Icons.AutoMirrored.Filled.VolumeOff
                        },
                        contentDescription = if (voiceState.isTtsEnabled) "Disable spoken replies" else "Enable spoken replies"
                    )
                }

                FilledTonalIconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        voiceCoordinator.interruptAndListen()
                    },
                    modifier = Modifier.size(62.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = orbColor.copy(alpha = 0.22f),
                        contentColor = orbColor
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.PanTool,
                        contentDescription = "Interrupt and listen"
                    )
                }

                FilledIconButton(
                    onClick = onSwitchToChat,
                    modifier = Modifier.size(54.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = RoseError,
                        contentColor = Color.White
                    )
                ) {
                    Icon(Icons.Default.Close, contentDescription = "End voice mode")
                }
            }
        }
    }
}

@Composable
private fun ReactiveVoiceOrb(
    voiceCoordinator: VoiceCoordinator,
    loopState: VoiceLoopState,
    orbColor: Color,
    onTapOrb: () -> Unit
) {
    val audioLevel by voiceCoordinator.audioLevel.collectAsStateWithLifecycle()
    val endOfSpeechProgress by voiceCoordinator.endOfSpeechProgress.collectAsStateWithLifecycle()

    val animatedAmplitude by animateFloatAsState(
        targetValue = audioLevel.coerceIn(0f, 1f),
        animationSpec = tween(100),
        label = "amplitude"
    )

    val animatedEndProgress by animateFloatAsState(
        targetValue = endOfSpeechProgress.coerceIn(0f, 1f),
        animationSpec = tween(90),
        label = "endOfSpeechArc"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "breathing")
    val breathScale by infiniteTransition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breathScale"
    )

    Box(
        modifier = Modifier
            .size(250.dp)
            .clip(CircleShape)
            .clickable(onClick = onTapOrb),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val baseRadius = size.minDimension * 0.27f
            val dynamicBoost = animatedAmplitude * (size.minDimension * 0.16f)
            val outerRadius = (baseRadius + dynamicBoost) * breathScale * 1.45f
            val midRadius = (baseRadius + dynamicBoost * 0.7f) * breathScale * 1.18f
            val coreRadius = baseRadius + dynamicBoost * 0.35f

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(orbColor.copy(alpha = 0.28f), Color.Transparent),
                    radius = outerRadius
                ),
                radius = outerRadius
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(orbColor.copy(alpha = 0.5f), orbColor.copy(alpha = 0.08f)),
                    radius = midRadius
                ),
                radius = midRadius
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.92f), orbColor),
                    radius = coreRadius
                ),
                radius = coreRadius
            )

            // Smooth auto end-of-prompt countdown ring while user pauses
            if (animatedEndProgress > 0.02f) {
                val ringDiameter = size.minDimension * 0.76f
                val topLeft = Offset(
                    (size.width - ringDiameter) / 2f,
                    (size.height - ringDiameter) / 2f
                )
                drawArc(
                    color = Color.White.copy(alpha = 0.85f),
                    startAngle = -90f,
                    sweepAngle = 360f * animatedEndProgress,
                    useCenter = false,
                    topLeft = topLeft,
                    size = Size(ringDiameter, ringDiameter),
                    style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        Icon(
            imageVector = when (loopState) {
                VoiceLoopState.MUTED -> Icons.Default.MicOff
                VoiceLoopState.SPEAKING -> Icons.Default.GraphicEq
                else -> Icons.Default.Mic
            },
            contentDescription = null,
            tint = ObsidianBg,
            modifier = Modifier.size(38.dp)
        )
    }
}

