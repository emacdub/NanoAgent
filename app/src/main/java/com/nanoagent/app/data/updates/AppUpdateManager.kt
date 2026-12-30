package com.nanoagent.app.data.updates

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.nanoagent.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

@Serializable
data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val releaseNotes: String = ""
)

enum class UpdateCheckStatus {
    IDLE,
    CHECKING,
    UP_TO_DATE,
    UPDATE_AVAILABLE,
    DOWNLOADING,
    READY_TO_INSTALL,
    ERROR
}

data class AppUpdateState(
    val status: UpdateCheckStatus = UpdateCheckStatus.IDLE,
    val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    val currentVersionName: String = BuildConfig.VERSION_NAME,
    val availableUpdate: UpdateManifest? = null,
    val downloadProgress: Float = 0f,
    val downloadedApkPath: String? = null,
    val message: String = "Installed: v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})"
)

/**
 * In-app Over-The-Air (OTA) APK live updater.
 * Supports both:
 * 1) Custom hosted JSON manifest (`{"versionCode": 2, "versionName": "1.0.2", "apkUrl": "...", "releaseNotes": "..."}`)
 *    such as GitHub Pages / Firebase Hosting / Cloud Run / Cloudflare Pages.
 * 2) Direct GitHub Releases API URL (`https://api.github.com/repos/<owner>/<repo>/releases/latest`).
 */
class AppUpdateManager(private val context: Context) {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow(AppUpdateState())
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    suspend fun checkForUpdates(feedUrl: String) = withContext(Dispatchers.IO) {
        val trimmed = feedUrl.trim()
        if (trimmed.isEmpty()) {
            _state.update {
                it.copy(
                    status = UpdateCheckStatus.ERROR,
                    message = "Enter your hosted latest.json or GitHub Releases API URL first."
                )
            }
            return@withContext
        }

        _state.update {
            it.copy(
                status = UpdateCheckStatus.CHECKING,
                message = "Checking $trimmed..."
            )
        }

        try {
            val req = Request.Builder()
                .url(trimmed)
                .header("Accept", "application/json")
                .header("User-Agent", "NanoAgent/${BuildConfig.VERSION_NAME}")
                .build()

            val bodyStr = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code} checking update feed")
                resp.body?.string().orEmpty()
            }

            val manifest = parseManifest(bodyStr, BuildConfig.VERSION_CODE)
            if (manifest.versionCode > BuildConfig.VERSION_CODE) {
                _state.update {
                    it.copy(
                        status = UpdateCheckStatus.UPDATE_AVAILABLE,
                        availableUpdate = manifest,
                        message = "Update v${manifest.versionName} (build ${manifest.versionCode}) available!"
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        status = UpdateCheckStatus.UP_TO_DATE,
                        availableUpdate = null,
                        message = "Up to date (v${BuildConfig.VERSION_NAME}, build ${BuildConfig.VERSION_CODE})"
                    )
                }
            }
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    status = UpdateCheckStatus.ERROR,
                    message = "Update check failed: ${e.localizedMessage ?: "network error"}"
                )
            }
        }
    }

    suspend fun downloadAndInstallUpdate() = withContext(Dispatchers.IO) {
        val manifest = _state.value.availableUpdate ?: return@withContext
        _state.update {
            it.copy(
                status = UpdateCheckStatus.DOWNLOADING,
                downloadProgress = 0f,
                message = "Downloading v${manifest.versionName}..."
            )
        }

        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val apkFile = File(updatesDir, "nanoagent-${manifest.versionCode}.apk")

        try {
            val req = Request.Builder()
                .url(manifest.apkUrl)
                .header("User-Agent", "NanoAgent/${BuildConfig.VERSION_NAME}")
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code} downloading APK")
                val body = resp.body ?: error("Empty APK download body")
                val total = body.contentLength().coerceAtLeast(1L)
                body.byteStream().use { input ->
                    FileOutputStream(apkFile).use { out ->
                        val buf = ByteArray(64 * 1024)
                        var copied = 0L
                        var lastEmit = 0L
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            copied += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 200L) {
                                lastEmit = now
                                val p = (copied.toFloat() / total.toFloat()).coerceIn(0f, 0.99f)
                                _state.update {
                                    it.copy(
                                        downloadProgress = p,
                                        message = "Downloading update (${(p * 100).toInt()}%)..."
                                    )
                                }
                            }
                        }
                    }
                }
            }

            _state.update {
                it.copy(
                    status = UpdateCheckStatus.READY_TO_INSTALL,
                    downloadProgress = 1f,
                    downloadedApkPath = apkFile.absolutePath,
                    message = "Update downloaded! Launching Android installer..."
                )
            }

            withContext(Dispatchers.Main) {
                launchApkInstaller(apkFile)
            }
        } catch (e: Exception) {
            apkFile.delete()
            _state.update {
                it.copy(
                    status = UpdateCheckStatus.ERROR,
                    message = "Download failed: ${e.localizedMessage ?: "error"}"
                )
            }
        }
    }

    fun launchApkInstaller(apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(permIntent)
            return
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parseManifest(rawJson: String, fallbackVersionCode: Int = 1): UpdateManifest {
            val root = json.parseToJsonElement(rawJson).jsonObject
            // Format 1: Direct NanoAgent latest.json manifest
            if ("apkUrl" in root && "versionCode" in root) {
                return json.decodeFromString<UpdateManifest>(rawJson)
            }
            // Format 2: GitHub Releases API `/releases/latest`
            val tagName = root["tag_name"]?.jsonPrimitive?.content.orEmpty()
            val notes = root["body"]?.jsonPrimitive?.content.orEmpty()
            val assets = root["assets"]?.jsonArray.orEmpty()
            val apkUrl = assets.firstNotNullOfOrNull { el ->
                val obj = el.jsonObject
                val name = obj["name"]?.jsonPrimitive?.content.orEmpty()
                if (name.endsWith(".apk", ignoreCase = true)) {
                    obj["browser_download_url"]?.jsonPrimitive?.content
                } else null
            } ?: error("No .apk asset found in GitHub release '$tagName'")

            val numericCode = Regex("\\d+").findAll(tagName).lastOrNull()?.value?.toIntOrNull()
                ?: (fallbackVersionCode + 1)

            return UpdateManifest(
                versionCode = numericCode,
                versionName = tagName.removePrefix("v").ifBlank { numericCode.toString() },
                apkUrl = apkUrl,
                releaseNotes = notes
            )
        }
    }
}
