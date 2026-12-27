package com.dodo.agent.ui.models

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dodo.agent.models.DeviceCompatibility
import com.dodo.agent.models.ModelDownloadManager
import com.dodo.agent.models.ModelInstallState
import com.dodo.agent.models.OnDeviceModelCatalog
import com.dodo.agent.models.OnDeviceModelSpec
import com.dodo.agent.storage.DodoPreferences
import com.dodo.agent.ui.components.DodoColors
import com.dodo.agent.ui.components.OnboardingStepIndicator

@Composable
fun ModelSetupScreen(
    modelManager: ModelDownloadManager,
    preferences: DodoPreferences,
    isOnboarding: Boolean,
    onBack: () -> Unit,
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val settings by preferences.settings.collectAsState()
    val installStates by modelManager.installStates.collectAsState()

    val deviceRamGb = remember { modelManager.detectDeviceRamGb() }
    val models = remember(deviceRamGb) { OnDeviceModelCatalog.orderedForDevice(deviceRamGb) }
    val recommended = remember(deviceRamGb) {
        OnDeviceModelCatalog.findById(OnDeviceModelCatalog.recommendedModelIdForRam(deviceRamGb))
    }

    var pendingImportTarget by remember { mutableStateOf<OnDeviceModelSpec?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val target = pendingImportTarget
        pendingImportTarget = null
        if (uri != null && target != null) {
            modelManager.importLocalFile(target, uri) { installedId ->
                preferences.selectModel(installedId)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 20.dp),
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(onClick = onBack) {
                Text("Back", color = DodoColors.TextSecondary, fontSize = 14.sp)
            }
            if (isOnboarding) {
                OnboardingStepIndicator(currentStep = 2)
            } else {
                Text(
                    text = "AI Models",
                    color = DodoColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.width(56.dp))
        }

        Spacer(Modifier.height(12.dp))

        Text(
            text = if (isOnboarding) "Choose Your On-Device Brain" else "On-Device AI Models",
            color = DodoColors.TextPrimary,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Download a local VLM/LLM in one tap or open its official link to import. Everything runs offline on your phone.",
            color = DodoColors.TextSecondary,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )

        Spacer(Modifier.height(12.dp))

        // Device RAM auto-detection card
        Surface(
            color = DodoColors.Accent.copy(alpha = 0.12f),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, DodoColors.Accent.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Memory,
                    contentDescription = "Phone RAM",
                    tint = DodoColors.Accent,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Detected Phone RAM: ~$deviceRamGb GB",
                        color = DodoColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Best match for your phone: ${recommended?.displayName ?: "Gemma 4 E2B"}",
                        color = DodoColors.Accent,
                        fontSize = 12.sp,
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(models, key = { it.id }) { model ->
                val compat = OnDeviceModelCatalog.compatibilityFor(model, deviceRamGb)
                val state = installStates[model.id] ?: ModelInstallState.NotInstalled
                val isSelected = settings.selectedModelId == model.id

                ModelOptionCard(
                    model = model,
                    compatibility = compat,
                    installState = state,
                    isSelected = isSelected,
                    onDownload = {
                        modelManager.startDownload(model) { installedId ->
                            preferences.selectModel(installedId)
                        }
                    },
                    onCancelDownload = { modelManager.cancelDownload(model.id) },
                    onOpenLink = {
                        model.browserUrl?.let { url ->
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                            runCatching { context.startActivity(intent) }
                        }
                    },
                    onImportFile = {
                        pendingImportTarget = model
                        filePicker.launch(arrayOf("*/*"))
                    },
                    onSelect = { preferences.selectModel(model.id) },
                    onDelete = {
                        modelManager.deleteModel(model.id)
                        if (isSelected) preferences.selectModel("builtin-starter")
                    },
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        Button(
            onClick = onFinish,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp),
            shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.buttonColors(containerColor = DodoColors.Accent),
        ) {
            Text(
                text = if (isOnboarding) "Finish Setup & Start Using Dodo" else "Done",
                color = Color(0xFF04101B),
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelOptionCard(
    model: OnDeviceModelSpec,
    compatibility: DeviceCompatibility,
    installState: ModelInstallState,
    isSelected: Boolean,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onOpenLink: () -> Unit,
    onImportFile: () -> Unit,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    val borderColor by animateColorAsState(
        targetValue = when {
            isSelected -> DodoColors.Mint
            compatibility == DeviceCompatibility.BEST_MATCH -> DodoColors.Accent
            else -> DodoColors.Border
        },
        animationSpec = tween(220),
        label = "model_border",
    )

    Surface(
        color = DodoColors.Surface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(if (isSelected || compatibility == DeviceCompatibility.BEST_MATCH) 1.5.dp else 1.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Top badges row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    when (compatibility) {
                        DeviceCompatibility.BEST_MATCH -> PillBadge("★ Best for your phone", DodoColors.Mint)
                        DeviceCompatibility.COMPATIBLE -> PillBadge("Works on your phone", DodoColors.Accent)
                        DeviceCompatibility.HEAVY_FOR_DEVICE -> PillBadge("Needs ${model.minRamGb} GB+ RAM", DodoColors.Amber)
                    }
                    if (isSelected) {
                        PillBadge("Active", DodoColors.Mint)
                    }
                }
                Text(
                    text = model.downloadSizeLabel,
                    color = DodoColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }

            // Title & maker
            Column {
                Text(
                    text = model.displayName,
                    color = DodoColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "${model.maker} · ${model.type.badge}",
                    color = DodoColors.TextMuted,
                    fontSize = 11.5.sp,
                )
            }

            // Spec chips (RAM + speed/heat)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                InfoChip(model.idealRamLabel)
                InfoChip(model.speedHeatLabel)
            }

            // Plain-English explanation
            Text(
                text = model.plainDescription,
                color = DodoColors.TextPrimary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
            Text(
                text = "What it does: ${model.whatItDoes}",
                color = DodoColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )

            // Download progress or error feedback
            when (installState) {
                is ModelInstallState.Downloading -> {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator(
                            progress = { installState.progressFraction.coerceIn(0.02f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(6.dp),
                            color = DodoColors.Accent,
                            trackColor = DodoColors.SurfaceElevated,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val pct = (installState.progressFraction * 100).toInt()
                            val sizeNote = if (installState.totalMb > 0) {
                                "${installState.downloadedMb} / ${installState.totalMb} MB ($pct%)"
                            } else {
                                "Preparing download…"
                            }
                            Text(sizeNote, color = DodoColors.Accent, fontSize = 11.5.sp)
                            TextButton(onClick = onCancelDownload) {
                                Icon(Icons.Rounded.Close, contentDescription = "Cancel", tint = DodoColors.Rose, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Cancel", color = DodoColors.Rose, fontSize = 12.sp)
                            }
                        }
                    }
                }
                is ModelInstallState.Error -> {
                    Text(
                        text = installState.message,
                        color = DodoColors.Amber,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                    )
                }
                else -> Unit
            }

            // Action buttons beside every model
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (installState) {
                    is ModelInstallState.Installed -> {
                        Button(
                            onClick = onSelect,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isSelected) Color(0xFF065F46) else DodoColors.AccentDeep
                            ),
                        ) {
                            Icon(
                                imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (isSelected) "Selected & Ready" else "Use This Model",
                                color = Color.White,
                                fontSize = 12.5.sp,
                            )
                        }
                        if (model.id != "builtin-starter") {
                            IconButton(onClick = onDelete) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Delete model",
                                    tint = DodoColors.TextMuted,
                                )
                            }
                        }
                    }
                    is ModelInstallState.Downloading -> {
                        // Controls shown in progress block above
                    }
                    else -> {
                        if (model.huggingFaceRepo != null) {
                            Button(
                                onClick = onDownload,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = DodoColors.AccentDeep),
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Download", color = Color.White, fontSize = 12.5.sp)
                            }
                        }
                        if (model.browserUrl != null) {
                            OutlinedButton(
                                onClick = onOpenLink,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, DodoColors.Border),
                            ) {
                                Icon(Icons.Rounded.OpenInNew, contentDescription = null, tint = DodoColors.Accent, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Link", color = DodoColors.TextPrimary, fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = onImportFile,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, DodoColors.Border),
                            ) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = DodoColors.TextSecondary, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Import", color = DodoColors.TextSecondary, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PillBadge(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.16f),
        shape = RoundedCornerShape(999.dp),
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun InfoChip(text: String) {
    Surface(
        color = DodoColors.SurfaceElevated,
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            text = text,
            color = DodoColors.TextSecondary,
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}
