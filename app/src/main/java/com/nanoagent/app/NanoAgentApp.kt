package com.nanoagent.app

import android.app.Application
import com.nanoagent.app.ai.AgentOrchestrator
import com.nanoagent.app.ai.AiCoreModelManager
import com.nanoagent.app.ai.LiteRtModelManager
import com.nanoagent.app.data.attachments.AttachmentManager
import com.nanoagent.app.data.db.NanoAgentDatabase
import com.nanoagent.app.data.models.ModelDownloadManager
import com.nanoagent.app.data.settings.SettingsRepository
import com.nanoagent.app.data.updates.AppUpdateManager
import com.nanoagent.app.tools.ToolRegistry
import com.nanoagent.app.tools.createDeviceTools
import com.nanoagent.app.tools.createMemoryTools
import com.nanoagent.app.tools.createNotesTools
import com.nanoagent.app.tools.createWebSearchTools
import com.nanoagent.app.voice.BargeInMonitor
import com.nanoagent.app.voice.MlKitSttEngine
import com.nanoagent.app.voice.MlKitTtsEngine
import com.nanoagent.app.voice.PlatformSttEngine
import com.nanoagent.app.voice.PlatformTtsEngine
import com.nanoagent.app.voice.SherpaAsrEngine
import com.nanoagent.app.voice.SherpaTtsEngine
import com.nanoagent.app.voice.SileroVadHelper
import com.nanoagent.app.voice.VoiceCoordinator

class AppContainer(application: Application) {
    val database: NanoAgentDatabase = NanoAgentDatabase.build(application)
    val settingsRepository: SettingsRepository = SettingsRepository(application)
    val attachmentManager: AttachmentManager = AttachmentManager(application)
    val modelDownloadManager: ModelDownloadManager = ModelDownloadManager(application)
    val appUpdateManager: AppUpdateManager = AppUpdateManager(application)

    val modelManager: AiCoreModelManager = AiCoreModelManager()
    val liteRtModelManager: LiteRtModelManager = LiteRtModelManager(application, modelDownloadManager)

    val toolRegistry: ToolRegistry = ToolRegistry(
        tools = createDeviceTools(application) +
            createNotesTools(database.noteDao()) +
            createMemoryTools(database.memoryDao()) +
            createWebSearchTools()
    )

    val orchestrator: AgentOrchestrator = AgentOrchestrator(
        modelManager = modelManager,
        liteRtModelManager = liteRtModelManager,
        toolRegistry = toolRegistry,
        memoryDao = database.memoryDao(),
        attachmentManager = attachmentManager
    )

    val sileroVadHelper: SileroVadHelper = SileroVadHelper(modelDownloadManager)
    val mlKitSttEngine: MlKitSttEngine = MlKitSttEngine()
    val sherpaAsrEngine: SherpaAsrEngine = SherpaAsrEngine(modelDownloadManager, sileroVadHelper)
    val platformSttEngine: PlatformSttEngine = PlatformSttEngine(application)

    val mlKitTtsEngine: MlKitTtsEngine = MlKitTtsEngine()
    val sherpaTtsEngine: SherpaTtsEngine = SherpaTtsEngine(modelDownloadManager)
    val platformTtsEngine: PlatformTtsEngine = PlatformTtsEngine(application)

    val bargeInMonitor: BargeInMonitor = BargeInMonitor(sileroVadHelper)

    val voiceCoordinator: VoiceCoordinator = VoiceCoordinator(
        context = application,
        mlKitStt = mlKitSttEngine,
        sherpaAsr = sherpaAsrEngine,
        platformStt = platformSttEngine,
        mlKitTts = mlKitTtsEngine,
        sherpaTts = sherpaTtsEngine,
        platformTts = platformTtsEngine,
        bargeInMonitor = bargeInMonitor,
        orchestrator = orchestrator,
        chatDao = database.chatDao(),
        settingsRepository = settingsRepository
    )
}

class NanoAgentApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun onTerminate() {
        super.onTerminate()
        container.voiceCoordinator.close()
        container.sileroVadHelper.close()
        container.modelManager.close()
        container.liteRtModelManager.close()
    }
}
