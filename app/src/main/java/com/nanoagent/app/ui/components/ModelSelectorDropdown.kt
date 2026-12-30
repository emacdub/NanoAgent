package com.nanoagent.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nanoagent.app.ai.AiCoreStatus
import com.nanoagent.app.ai.ModelAvailability
import com.nanoagent.app.data.models.ModelDownloadState
import com.nanoagent.app.data.models.ModelInstallStatus
import com.nanoagent.app.data.models.OnDeviceModelCatalog
import com.nanoagent.app.data.settings.LlmRuntimeBackend
import com.nanoagent.app.data.settings.ModelTierPreference

@Composable
fun ModelSelectorDropdown(
    selectedTier: ModelTierPreference,
    activeStatus: AiCoreStatus,
    downloadStates: Map<String, ModelDownloadState>,
    onSelectTier: (ModelTierPreference) -> Unit,
    onOpenAdvancedSettings: () -> Unit,
    darkSurface: Boolean = false,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }

    val statusDotColor = when (activeStatus.availability) {
        ModelAvailability.AVAILABLE -> Color(0xFF34D399)
        ModelAvailability.UNAVAILABLE -> Color(0xFFFB7185)
        ModelAvailability.DOWNLOADABLE -> Color(0xFFFBBF24)
        else -> Color(0xFF38BDF8)
    }

    val containerColor = if (darkSurface) {
        Color.White.copy(alpha = 0.12f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = if (darkSurface) Color.White else MaterialTheme.colorScheme.onSurface

    Box(modifier = modifier) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = containerColor,
            modifier = Modifier
                .clip(RoundedCornerShape(20.dp))
                .clickable { expanded = true }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(statusDotColor)
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.widthIn(max = 170.dp)) {
                    Text(
                        text = selectedTier.shortName,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (selectedTier.runtime == LlmRuntimeBackend.AICORE) {
                            "AICore • ${activeStatus.baseModelName}"
                        } else {
                            "LiteRT-LM"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor.copy(alpha = 0.68f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = "Select model",
                    tint = contentColor,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(min = 270.dp, max = 320.dp)
        ) {
            Text(
                text = "ANDROID AICORE (SYSTEM SERVICE)",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
            )

            ModelTierPreference.entries
                .filter { it.runtime == LlmRuntimeBackend.AICORE }
                .forEach { tier ->
                    ModelDropdownItemRow(
                        tier = tier,
                        isSelected = tier == selectedTier,
                        badge = null,
                        onClick = {
                            expanded = false
                            onSelectTier(tier)
                        }
                    )
                }

            HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

            Text(
                text = "ON-DEVICE LITERT-LM (STANDALONE)",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
            )

            ModelTierPreference.entries
                .filter { it.runtime == LlmRuntimeBackend.LITERT_LM }
                .forEach { tier ->
                    val badge = tier.catalogModelId?.let { id ->
                        val dl = downloadStates[id]
                        when (dl?.status) {
                            ModelInstallStatus.INSTALLED -> "Ready"
                            ModelInstallStatus.DOWNLOADING -> "${(dl.progress * 100).toInt()}%"
                            else -> {
                                val mb = OnDeviceModelCatalog.findById(id)?.approxSizeMb
                                if (mb != null) "~${mb}MB" else null
                            }
                        }
                    } ?: "Import"

                    ModelDropdownItemRow(
                        tier = tier,
                        isSelected = tier == selectedTier,
                        badge = badge,
                        onClick = {
                            expanded = false
                            onSelectTier(tier)
                        }
                    )
                }

            HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

            DropdownMenuItem(
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Advanced Settings & Voice Models",
                            fontWeight = FontWeight.Medium
                        )
                    }
                },
                onClick = {
                    expanded = false
                    onOpenAdvancedSettings()
                }
            )
        }
    }
}

@Composable
private fun ModelDropdownItemRow(
    tier: ModelTierPreference,
    isSelected: Boolean,
    badge: String?,
    onClick: () -> Unit
) {
    DropdownMenuItem(
        text = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tier.label,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                    )
                    Text(
                        text = tier.subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (badge != null) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (badge == "Ready") MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        trailingIcon = if (isSelected) {
            {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
        } else null,
        onClick = onClick
    )
}
