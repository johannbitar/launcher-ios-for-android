package net.adnan120hz.camera26

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val SettingsBg = Color(0xFF0B0B0D)
private val SettingsCard = Color(0xFF1C1C1F)

/**
 * Capture settings, build information, and third-party notices.
 */
@Composable
fun CameraSettingsScreen(
    state: CameraState,
    onBack: () -> Unit,
    onCopyReport: () -> Unit = {},
    onPhotoBenchmark: () -> Unit = {},
    onZoomBenchmark: () -> Unit = {}
) {
    val context = LocalContext.current
    var showLicenses by remember { mutableStateOf(false) }
    val versionName = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (e: Throwable) {
            null
        }
    } ?: "2.0.0"

    Box(Modifier.fillMaxSize().background(SettingsBg)) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "‹",
                    color = Color.White,
                    fontSize = 30.sp,
                    modifier = Modifier
                        .clickable { onBack() }
                        .padding(end = 14.dp)
                )
                Text(
                    "Camera Settings",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(22.dp))

            // ------------------------------------------------ kamera
            SettingsSectionTitle("CAPTURE")
            SettingsCardBox {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Grid", color = Color.White, fontSize = 15.sp)
                        Text(
                            "Show a 3×3 composition guide",
                            color = Color.White.copy(alpha = 0.5f), fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = state.gridOn,
                        onCheckedChange = {
                            state.gridOn = it
                            state.persistAll()
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.Black,
                            checkedTrackColor = Color(0xFFE6DFD3),
                            uncheckedThumbColor = Color.White,
                            uncheckedTrackColor = Color(0xFF3A3A3C)
                        )
                    )
                }
            }
            SettingsCardBox {
                CameraSettingSwitch(
                    "Fast shutter",
                    "Prioritize capture speed. Can select standard JPEG and zero shutter lag when flash is off. Turn off to favor quality.",
                    state.fastShutter
                ) {
                    state.fastShutter = it
                    state.persistAll()
                }
                CameraSettingSwitch(
                    "Prewarm QuickTake", "Prepare video alongside Photo. Off gives the still camera a lighter startup.",
                    state.quickTakePrewarm
                ) {
                    state.quickTakePrewarm = it
                    state.persistAll()
                }
                CameraSettingSwitch(
                    "Keep the 4:3 original", "For a cropped JPEG, save the full sensor frame alongside the crop when available.",
                    state.preserveWideOriginal
                ) {
                    state.preserveWideOriginal = it
                    state.persistAll()
                }
                if (state.dedicatedTeleAvailable) CameraSettingSwitch(
                    "Dedicated telephoto preset",
                    "Open the separately available telephoto for its Photo preset. Pinch and recording use the active session.",
                    state.preferDedicatedTele
                ) {
                    state.preferDedicatedTele = it
                    state.persistAll()
                }
                CameraSettingSwitch(
                    "Steady-scene noise reduction",
                    "Save a separate two-frame JPEG when alignment succeeds. In Photo, turn off flash and use 4:3 on the rear camera.",
                    state.steadyPhotos
                ) {
                    state.steadyPhotos = it
                    state.persistAll()
                }
                CameraSettingSwitch(
                    "Automatic tone",
                    "Save a separate, gently corrected copy of suitable backlit JPEGs.",
                    state.automaticTone
                ) {
                    state.automaticTone = it
                    state.persistAll()
                }
                CameraSettingSwitch("Live glass", "Sample the viewfinder for the glass controls", state.liveGlass) {
                    state.liveGlass = it
                    state.persistAll()
                }
                CameraSettingSwitch(
                    "Measure performance", "Start a fresh set of shutter, frame and lens timing samples.", state.measurePerformance
                ) { state.measurePerformance = it }
            }
            val canHdr = state.videoResOptions.any { it.dynamicRange != androidx.camera.core.DynamicRange.SDR }
            val canStabilize = state.caps.videoStabilization || state.hardwareVideoStabilization
            val canRaiseBitrate = state.videoResOptions.any { it.detailBitrate != null }
            val canUseLegacySizes = state.videoResOptions.any { it.qualityName in listOf("HD", "SD") }
            if (canHdr || canStabilize || canRaiseBitrate || canUseLegacySizes) {
                Spacer(Modifier.height(16.dp))
                SettingsSectionTitle("VIDEO")
                SettingsCardBox {
                    if (canUseLegacySizes) CameraSettingSwitch(
                        "Advanced video sizes",
                        "Show supported 720p and standard-definition sizes in Video.",
                        state.advancedVideoSizes
                    ) {
                        state.advancedVideoSizes = it
                        state.persistAll()
                    }
                    if (canHdr) CameraSettingSwitch(
                        "HDR video", "Use the available 10-bit profile for the selected resolution.", state.hdrVideo
                    ) {
                        state.hdrVideo = it
                        state.persistAll()
                    }
                    if (canStabilize) CameraSettingSwitch(
                        "Hardware stabilization", "Use the camera's recording stabilization when available.",
                        state.stabilizeVideo
                    ) {
                        state.stabilizeVideo = it
                        state.persistAll()
                    }
                    if (canRaiseBitrate) CameraSettingSwitch(
                        "Higher bitrate", "Request a higher bitrate for supported standard video profiles.", state.detailVideo
                    ) {
                        state.detailVideo = it
                        state.persistAll()
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            SettingsSectionTitle("DIAGNOSTICS")
            SettingsCardBox {
                SettingsLinkRow("30-photo benchmark", "Saves JPEGs", onPhotoBenchmark)
                SettingsLinkRow("Preview zoom sweep", "Use a static scene", onZoomBenchmark)
            }
            Text(
                "Copy camera and timing report",
                color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
                modifier = Modifier.clickable(onClick = onCopyReport).padding(vertical = 14.dp)
            )
            Spacer(Modifier.height(24.dp))

            SettingsSectionTitle("ABOUT")
            SettingsCardBox {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Aperture Camera", color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Text(versionName, color = Color.White.copy(alpha = 0.55f), fontSize = 14.sp)
                }
                SettingsDivider()
                SettingsLinkRow("Licenses and acknowledgments", if (showLicenses) "Hide" else "Show") {
                    showLicenses = !showLicenses
                }
                if (showLicenses) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text("Original project copyright © Adnan.120hz.", color = Color.LightGray, fontSize = 12.sp)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "CameraX, Jetpack Compose, and Kotlin are licensed under Apache License 2.0. " +
                                "Google ML Kit is subject to its own terms. iOS and iPhone are trademarks of Apple Inc.",
                            color = Color.LightGray, fontSize = 12.sp
                        )
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun SettingsSectionTitle(text: String) {
    Text(
        text,
        color = Color.White.copy(alpha = 0.45f),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 8.dp)
    )
}

@Composable
private fun SettingsCardBox(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(SettingsCard)
    ) {
        content()
    }
}

@Composable
private fun SettingsDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp)
            .height(1.dp)
            .background(Color.White.copy(alpha = 0.08f))
    )
}

@Composable
private fun SettingsLinkRow(label: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(value, color = Color.White.copy(alpha = 0.5f), fontSize = 13.sp)
        Text("  ›", color = Color.White.copy(alpha = 0.4f), fontSize = 16.sp)
    }
}


@Composable
private fun CameraSettingSwitch(label: String, description: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Color.White, fontSize = 15.sp)
            Text(description, color = Color.White.copy(alpha = 0.58f), fontSize = 11.sp)
        }
        Switch(
            checked = checked, onCheckedChange = onChecked,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black, checkedTrackColor = Color(0xFFE6DFD3),
                uncheckedTrackColor = Color(0xFF3A3A3A)
            )
        )
    }
}
