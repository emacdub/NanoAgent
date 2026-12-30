package com.nanoagent.app.tools

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.Settings
import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.schema.tools.FunctionDeclaration
import com.google.mlkit.genai.schema.tools.FunctionSchema
import com.google.mlkit.genai.schema.tools.FunctionType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

fun createDeviceTools(context: Context): List<AgentTool> = listOf(
    CalculateTool(),
    GetDateTimeAndDeviceStatusTool(context),
    SetTimerTool(context),
    SetAlarmTool(context),
    OpenAppTool(context),
    OpenDeviceSettingsTool(context)
)

class CalculateTool : AgentTool {
    override val name = "calculate"
    override val category = ToolCategory.DEVICE
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Evaluate a mathematical expression locally (supports +, -, *, /, %, ^, parentheses, pi, e, sqrt, sin, cos, tan, abs, ln, log).",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "expression" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "The math expression to evaluate, e.g. '(145 * 1.13) / 4' or 'sqrt(256)'"
                )
            ),
            required = listOf("expression")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val expr = args.stringArg("expression")?.trim().orEmpty()
        if (expr.isEmpty()) {
            return ToolExecutionResult(
                payload = mapOf("error" to "Missing expression"),
                summary = "Missing expression",
                isError = true
            )
        }
        val value = MathEvaluator.evaluate(expr)
        val formatted = if (value % 1.0 == 0.0 && kotlin.math.abs(value) < 1e15) {
            value.toLong().toString()
        } else {
            BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        }
        return ToolExecutionResult(
            payload = mapOf("expression" to expr, "result" to formatted),
            summary = "$expr = $formatted"
        )
    }
}

class GetDateTimeAndDeviceStatusTool(private val context: Context) : AgentTool {
    override val name = "get_device_status"
    override val category = ToolCategory.DEVICE
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Get the current local date, time, timezone, and Android device battery percentage and charging state.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = emptyMap(),
            required = emptyList()
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val now = ZonedDateTime.now()
        val formattedTime = now.format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy 'at' h:mm a z"))
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val batteryLabel = if (pct >= 0) "$pct% (${if (charging) "charging" else "on battery"})" else "unknown"
        return ToolExecutionResult(
            payload = mapOf(
                "datetime" to formattedTime,
                "battery_percent" to pct,
                "is_charging" to charging
            ),
            summary = "$formattedTime | Battery $batteryLabel"
        )
    }
}

class SetTimerTool(private val context: Context) : AgentTool {
    override val name = "set_timer"
    override val category = ToolCategory.DEVICE
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Set a countdown timer on the Android device.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "seconds" to FunctionSchema(
                    type = FunctionType.INTEGER,
                    description = "Total duration of the timer in seconds (for example, 300 for 5 minutes)."
                ),
                "label" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Optional short label for the timer, e.g. 'Pasta' or 'Stretch break'."
                )
            ),
            required = listOf("seconds")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val seconds = args.intArg("seconds")?.coerceAtLeast(1)
            ?: return ToolExecutionResult(
                payload = mapOf("error" to "Invalid timer duration in seconds"),
                summary = "Invalid duration",
                isError = true
            )
        val label = args.stringArg("label")?.takeIf { it.isNotBlank() } ?: "NanoAgent Timer"
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return withContext(Dispatchers.Main) {
            runCatching {
                context.startActivity(intent)
                val mins = seconds / 60
                val rem = seconds % 60
                val human = if (mins > 0) "${mins}m ${rem}s" else "${rem}s"
                ToolExecutionResult(
                    payload = mapOf("status" to "timer_started", "seconds" to seconds, "label" to label),
                    summary = "Timer set: $human ($label)"
                )
            }.getOrElse { err ->
                ToolExecutionResult(
                    payload = mapOf("error" to "No clock app available to set timer: ${err.localizedMessage}"),
                    summary = "Could not launch clock timer",
                    isError = true
                )
            }
        }
    }
}

class SetAlarmTool(private val context: Context) : AgentTool {
    override val name = "set_alarm"
    override val category = ToolCategory.DEVICE
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Set an alarm on the Android device for a specific hour and minute (24-hour format).",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "hour" to FunctionSchema(
                    type = FunctionType.INTEGER,
                    description = "Hour of day in 24-hour format (0 to 23)."
                ),
                "minute" to FunctionSchema(
                    type = FunctionType.INTEGER,
                    description = "Minute of the hour (0 to 59)."
                ),
                "label" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Optional label for the alarm."
                )
            ),
            required = listOf("hour", "minute")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val hour = args.intArg("hour")?.takeIf { it in 0..23 }
            ?: return ToolExecutionResult(
                payload = mapOf("error" to "Hour must be between 0 and 23"),
                summary = "Invalid hour",
                isError = true
            )
        val minute = args.intArg("minute")?.takeIf { it in 0..59 }
            ?: return ToolExecutionResult(
                payload = mapOf("error" to "Minute must be between 0 and 59"),
                summary = "Invalid minute",
                isError = true
            )
        val label = args.stringArg("label")?.takeIf { it.isNotBlank() } ?: "NanoAgent Alarm"
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return withContext(Dispatchers.Main) {
            runCatching {
                context.startActivity(intent)
                val formatted = String.format("%02d:%02d", hour, minute)
                ToolExecutionResult(
                    payload = mapOf("status" to "alarm_set", "time" to formatted, "label" to label),
                    summary = "Alarm set for $formatted ($label)"
                )
            }.getOrElse { err ->
                ToolExecutionResult(
                    payload = mapOf("error" to "Unable to set alarm: ${err.localizedMessage}"),
                    summary = "Could not set alarm",
                    isError = true
                )
            }
        }
    }
}

class OpenAppTool(private val context: Context) : AgentTool {
    override val name = "open_app"
    override val category = ToolCategory.DEVICE
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Launch an installed Android application by its display name (for example, 'Camera', 'Calendar', 'Spotify', 'Chrome').",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "appName" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Name of the app to open."
                )
            ),
            required = listOf("appName")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val query = args.stringArg("appName")?.trim().orEmpty()
        if (query.isEmpty()) {
            return ToolExecutionResult(
                payload = mapOf("error" to "App name is required"),
                summary = "Missing app name",
                isError = true
            )
        }

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        val lowerQuery = query.lowercase()

        val match = apps.firstOrNull {
            it.loadLabel(pm).toString().equals(query, ignoreCase = true)
        } ?: apps.firstOrNull {
            it.loadLabel(pm).toString().lowercase().contains(lowerQuery)
        }

        if (match == null) {
            return ToolExecutionResult(
                payload = mapOf("error" to "Could not find an installed app matching '$query'."),
                summary = "App not found: $query",
                isError = true
            )
        }

        val packageName = match.activityInfo.packageName
        val label = match.loadLabel(pm).toString()
        val launchIntent = pm.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return ToolExecutionResult(
            payload = mapOf("error" to "App '$label' cannot be launched directly."),
            summary = "Cannot launch $label",
            isError = true
        )

        return withContext(Dispatchers.Main) {
            context.startActivity(launchIntent)
            ToolExecutionResult(
                payload = mapOf("status" to "opened", "appName" to label, "packageName" to packageName),
                summary = "Opened $label"
            )
        }
    }
}

class OpenDeviceSettingsTool(private val context: Context) : AgentTool {
    override val name = "open_device_settings"
    override val category = ToolCategory.DEVICE
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Open a specific Android system settings screen such as wifi, bluetooth, sound, display, battery, developer, or main settings.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "section" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Settings section: 'wifi', 'bluetooth', 'sound', 'display', 'battery', 'developer', or 'main'."
                )
            ),
            required = listOf("section")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val section = args.stringArg("section")?.lowercase()?.trim() ?: "main"
        val action = when (section) {
            "wifi", "wi-fi", "internet" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "sound", "volume", "audio" -> Settings.ACTION_SOUND_SETTINGS
            "display", "brightness", "screen" -> Settings.ACTION_DISPLAY_SETTINGS
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "developer", "aicore" -> Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return withContext(Dispatchers.Main) {
            runCatching {
                context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                ToolExecutionResult(
                    payload = mapOf("status" to "opened_settings", "section" to section),
                    summary = "Opened $section settings"
                )
            }.getOrElse {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                ToolExecutionResult(
                    payload = mapOf("status" to "opened_settings", "section" to "main"),
                    summary = "Opened main settings"
                )
            }
        }
    }
}
