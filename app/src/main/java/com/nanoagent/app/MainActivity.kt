package com.nanoagent.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.nanoagent.app.ui.agent.ControlAgentBrainScreen
import com.nanoagent.app.ui.chat.ChatScreen
import com.nanoagent.app.ui.chat.ChatViewModel
import com.nanoagent.app.ui.notes.NotesAndMemoriesScreen
import com.nanoagent.app.ui.settings.SettingsScreen
import com.nanoagent.app.ui.settings.SettingsViewModel
import com.nanoagent.app.ui.theme.NanoAgentTheme
import com.nanoagent.app.ui.voice.VoiceModeScreen

object Routes {
    const val CHAT = "chat"
    const val VOICE = "voice"
    const val SETTINGS = "settings"
    const val NOTES_MEMORY = "notes_memory"
    const val CONTROL_BRAIN = "control_brain"
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as NanoAgentApp).container
        setContent {
            NanoAgentTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    NanoAgentNavHost(container = container)
                }
            }
        }
    }
}

@Composable
private fun NanoAgentNavHost(container: AppContainer) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val chatViewModel: ChatViewModel = viewModel(factory = ChatViewModel.factory(container))
    val activeSessionId by chatViewModel.activeSessionId.collectAsStateWithLifecycle()

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            container.voiceCoordinator.startHandsFreeSession(activeSessionId)
            navController.navigate(Routes.VOICE)
        }
    }

    fun openHandsFreeVoice() {
        val hasAudio = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasAudio) {
            container.voiceCoordinator.startHandsFreeSession(activeSessionId)
            navController.navigate(Routes.VOICE)
        } else {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    NavHost(
        navController = navController,
        startDestination = Routes.CHAT
    ) {
        composable(Routes.CHAT) {
            ChatScreen(
                viewModel = chatViewModel,
                attachmentManager = container.attachmentManager,
                onOpenVoiceMode = ::openHandsFreeVoice,
                onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                onOpenNotesAndMemories = { navController.navigate(Routes.NOTES_MEMORY) },
                onOpenControlBrain = { navController.navigate(Routes.CONTROL_BRAIN) }
            )
        }

        composable(Routes.VOICE) {
            VoiceModeScreen(
                voiceCoordinator = container.voiceCoordinator,
                chatViewModel = chatViewModel,
                onSwitchToChat = {
                    container.voiceCoordinator.stopHandsFreeSession()
                    navController.popBackStack()
                },
                onOpenSettings = {
                    container.voiceCoordinator.stopHandsFreeSession()
                    navController.navigate(Routes.SETTINGS)
                }
            )
        }

        composable(Routes.SETTINGS) {
            val settingsViewModel: SettingsViewModel = viewModel(
                factory = SettingsViewModel.factory(container)
            )
            SettingsScreen(
                viewModel = settingsViewModel,
                onBack = { navController.popBackStack() },
                onOpenNotesAndMemories = { navController.navigate(Routes.NOTES_MEMORY) },
                onOpenControlBrain = { navController.navigate(Routes.CONTROL_BRAIN) }
            )
        }

        composable(Routes.NOTES_MEMORY) {
            NotesAndMemoriesScreen(
                noteDao = container.database.noteDao(),
                memoryDao = container.database.memoryDao(),
                onBack = { navController.popBackStack() }
            )
        }

        composable(Routes.CONTROL_BRAIN) {
            ControlAgentBrainScreen(
                container = container,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
