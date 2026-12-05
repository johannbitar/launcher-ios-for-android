package net.adnan120hz.camera26

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Content height (dp) of the solid-black control strip at the bottom
 * (shutter row + mode row + margins, excluding the navigation-bar inset).
 * The live preview always ends at the top of this strip; CameraScreen
 * reserves exactly this much room so shutter and pills sit on black.
 */
internal const val BOTTOM_STRIP_HEIGHT_DP = 136f

/** Extra strip height while the PORTRAIT lighting wheel rides the strip. */
internal const val PORTRAIT_BAR_HEIGHT_DP = 80f

/**
 * Real height (dp, excluding nav inset) of the bottom control strip for
 * the current state. The preview region must be computed from THIS (not
 * the bare constant) or the preview creeps up behind the top pill band
 * whenever the strip grows (Portrait wheel) — the missing top black band.
 */
internal fun bottomStripHeightDp(state: CameraState): Float =
    BOTTOM_STRIP_HEIGHT_DP + if (
        state.mode == CamMode.PORTRAIT && state.sheet == SheetKind.NONE
    ) PORTRAIT_BAR_HEIGHT_DP else 0f

@Composable
private fun GlassPill(
    modifier: Modifier = Modifier,
    hPad: androidx.compose.ui.unit.Dp = 14.dp,
    vPad: androidx.compose.ui.unit.Dp = 8.dp,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .previewGlass(60.dp)
            .padding(horizontal = hPad, vertical = vPad),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
fun Controls26(state: CameraState, actions: CameraActions) {
    val inspection = LocalInspectionMode.current
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // Preview region: the top bar floats over the preview, and
            // the zoom row rides the preview's bottom edge (iOS-style).
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                // Anchor controls to the visible scene so glass can sample a real backdrop.
                val letterboxedMode = state.mode == CamMode.PHOTO ||
                    state.mode == CamMode.PORTRAIT || state.mode == CamMode.TIME_LAPSE
                val previewArea = previewAreaDp(
                    aspect = state.aspect,
                    filled = state.previewFilled,
                    letterboxedMode = letterboxedMode,
                    screenW = maxWidth.value,
                    screenH = maxHeight.value
                )
                val imageTopDp = (maxHeight.value - previewArea.second).coerceAtLeast(0f).dp
                val density = LocalDensity.current
                val statusTopDp = with(density) {
                    WindowInsets.statusBars.getTop(density).toDp()
                }
                val pillExtraTop = (imageTopDp - statusTopDp).coerceAtLeast(0.dp)
                Column {
                    // ---------------------------------------------- top bar
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(start = 16.dp, end = 16.dp, top = 8.dp + pillExtraTop, bottom = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top
                    ) {
                        // Format pill for the video family: "HD RES  30 FPS"
                        // (SLO-MO shows its real frame rate, e.g. 240 FPS).
                        val videoFamily = state.mode == CamMode.VIDEO ||
                            state.mode == CamMode.TIME_LAPSE
                        Column {
                            if (videoFamily && !state.isRecording && !state.timelapseRunning &&
                                !state.videoPreparing
                            ) {
                                val timeLapse = state.mode == CamMode.TIME_LAPSE
                                val label = if (timeLapse) state.timeLapseFormat?.label else state.videoRes?.label
                                GlassPill(Modifier.height(42.dp).clickable { actions.onOpenSheet(SheetKind.RESOLUTION) }) {
                                    Text(
                                        label ?: "Formats", color = Color.White,
                                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
                                    )
                                    if (label != null) {
                                        Spacer(Modifier.width(8.dp))
                                        val fps = if (timeLapse) 30 else state.fps
                                        Text(if (fps == 0) "Auto fps" else "$fps fps",
                                            color = CameraAccent, fontSize = 11.sp, maxLines = 1)
                                    }
                                }
                            } else if (state.mode == CamMode.PHOTO) {
                                val qualityLabel = when {
                                    !state.sessionBound -> null
                                    state.rawRequested && state.rawAvailable && state.uneditedPhoto -> "RAW DNG"
                                    state.useMaxPhotoDetail -> "Max detail"
                                    state.ultraHdrActive -> "Ultra HDR"
                                    state.fastShutterActive || state.lowLatencyPhoto -> "Fast JPEG"
                                    state.computationalPhoto -> "Downsampled"
                                    state.appliedExtension == androidx.camera.extensions.ExtensionMode.AUTO -> "Auto scene"
                                    state.appliedExtension == androidx.camera.extensions.ExtensionMode.HDR -> "HDR"
                                    else -> null
                                }
                                val measured = state.boundPhotoSize
                                val resolutionLabel = if (state.sessionBound && state.computationalPhoto) {
                                    "24 MP"
                                } else if (state.sessionBound && measured != null) {
                                    "${(measured.width.toLong() * measured.height / 1e6).roundToInt()} MP"
                                } else "Photo"
                                GlassPill(
                                    Modifier.height(42.dp).clickable { actions.onOpenSheet(SheetKind.PHOTO_RESOLUTION) },
                                    hPad = 12.dp
                                ) {
                                    val label = when {
                                        resolutionLabel == "Photo" -> qualityLabel ?: resolutionLabel
                                        qualityLabel == "RAW DNG" -> "$resolutionLabel RAW"
                                        else -> resolutionLabel
                                    }
                                    Text(label, color = Color.White,
                                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                }
                            } else {
                                Spacer(Modifier.width(1.dp))
                            }
                            if (state.mode == CamMode.VIDEO && !state.isRecording &&
                                (state.eisActive || state.hardwareVideoStabilization)
                            ) {
                                Spacer(Modifier.height(6.dp))
                                GlassPill(hPad = 10.dp, vPad = 5.dp) {
                                    RunnerGlyph(CameraAccent, Modifier.size(13.dp), off = false)
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (state.eisActive) "Gyro stabilization" else "Stabilization",
                                        color = CameraAccent, fontSize = 10.sp, fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }

                        Column(horizontalAlignment = Alignment.End) {
                            GlassPill(hPad = 6.dp, vPad = 1.dp) {
                                val videoFamilyPill = state.mode == CamMode.VIDEO ||
                                    state.mode == CamMode.TIME_LAPSE
                                if (!videoFamilyPill && state.nightExtAvailable) {
                                    Box(
                                        Modifier
                                            .size(40.dp)
                                            .clickable {
                                                val wasOn = state.nightOn
                                                actions.onToggleNight()
                                                state.showBanner(
                                                    if (wasOn) "NIGHT MODE OFF" else "NIGHT MODE ON"
                                                )
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        NightGlyph(
                                            if (state.nightOn) CameraAccent else Color.White,
                                            Color(0xFF4C4C50),
                                            Modifier.size(19.dp)
                                        )
                                    }
                                }
                                run {
                                    val flashColor = when {
                                        state.mode == CamMode.VIDEO ->
                                            if (state.videoTorch) CameraAccent else Color.White
                                        state.flash == FlashSetting.OFF -> Color.White
                                        else -> CameraAccent
                                    }
                                    Box(
                                        Modifier
                                            .size(40.dp)
                                            .clickable {
                                                if (state.mode == CamMode.VIDEO) {
                                                    val wasOn = state.videoTorch
                                                    actions.onToggleTorch()
                                                    state.showBanner(
                                                        if (wasOn) "FLASH OFF" else "FLASH ON"
                                                    )
                                                } else {
                                                    actions.onOpenSheet(SheetKind.FLASH)
                                                }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        FlashGlyph(
                                            flashColor,
                                            Modifier.size(20.dp),
                                            off = state.mode != CamMode.VIDEO && state.flash == FlashSetting.OFF,
                                            auto = state.mode != CamMode.VIDEO && state.flash == FlashSetting.AUTO
                                        )
                                    }
                                }
                                if (!videoFamilyPill && !state.facingFront && !state.hdrExtAvailable) {
                                    Box(
                                        Modifier
                                            .size(40.dp)
                                            .clickable { actions.onOpenSheet(SheetKind.STYLES) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        StylesGlyph(
                                            if (state.styleId != null) CameraAccent else Color.White,
                                            Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Box(
                                    Modifier
                                        .size(40.dp)
                                        .clickable { actions.onOpenSheet(SheetKind.GRID) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    SixDotsGlyph(Color.White, Modifier.size(20.dp))
                                }
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = state.sheet == SheetKind.PHOTO_RESOLUTION,
                        enter = if (inspection) EnterTransition.None else fadeIn(),
                        exit = if (inspection) ExitTransition.None else fadeOut()
                    ) {
                        PhotoResolutionCard(state, actions, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    }

                    AnimatedVisibility(
                        visible = state.sheet == SheetKind.RESOLUTION,
                        enter = if (inspection) EnterTransition.None
                        else slideInVertically(SheetEnterSpec) { -it } + fadeIn(),
                        exit = if (inspection) ExitTransition.None
                        else slideOutVertically(SheetExitSpec) { -it } + fadeOut()
                    ) {
                        ResolutionCard(
                            state, actions,
                            Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                        )
                    }

                }

                // Zoom stops / arc dial ride the preview's bottom edge.
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    ZoomControls(state, actions)
                    // Expand (⤢): front camera only (user rule) — never on
                    // the back camera's zoom row. Flips the letterboxed
                    // preview to full-bleed; capture is unaffected.
                    if (state.facingFront && !state.dialVisible) {
                        Box(
                            Modifier
                                .align(Alignment.CenterEnd)
                                .padding(end = 18.dp)
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(GlassPillBrush)
                                .border(1.dp, GlassRim, CircleShape)
                                .clickable { state.previewFilled = !state.previewFilled },
                            contentAlignment = Alignment.Center
                        ) {
                            ExpandGlyph(Color.White, Modifier.size(19.dp))
                        }
                    }
                }
                // PANO: the iOS-style sweep guide rides the preview centre.
                if (state.mode == CamMode.PANO) {
                    PanoGuide(state, actions)
                }
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .background(ControlDeckBrush)
                    .navigationBarsPadding()
                    .padding(bottom = 8.dp)
            ) {
                if (state.mode == CamMode.PORTRAIT && state.sheet == SheetKind.NONE) {
                    PortraitLightBar(state)
                }
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 28.dp).padding(top = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    ThumbnailButton(state, actions, Modifier.align(Alignment.CenterStart))
                    ShutterButton(
                        state, actions,
                        dottedRing = state.mode == CamMode.TIME_LAPSE && !state.timelapseRunning
                    )
                    if (state.quickTake) {
                        Text(
                            when {
                                state.quickTakeLocked -> "Locked"
                                state.quickTakeLockArmed -> "Release to lock"
                                else -> "Slide to lock"
                            },
                            modifier = Modifier.align(Alignment.CenterEnd).width(66.dp),
                            color = if (state.quickTakeLockArmed) Color.White else Color.LightGray,
                            fontSize = 11.sp
                        )
                    } else {
                        FlipButton(actions, Modifier.align(Alignment.CenterEnd))
                    }
                }
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    ModeRail(state, actions)
                }
            }
        }

        // iOS-style transient status banner at the top centre ("FLASH ON",
        // "NIGHT MODE OFF", "LIVE OFF" …): yellow pill for on-states, white
        // otherwise; springs in and auto-dismisses (CameraScreen timer).
        Box(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 54.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            AnimatedVisibility(
                visible = state.bannerText != null,
                enter = if (inspection) EnterTransition.None
                else slideInVertically(
                    spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium)
                ) { -it } + fadeIn(),
                exit = if (inspection) ExitTransition.None
                else slideOutVertically { -it / 2 } + fadeOut()
            ) {
                val t = state.bannerText ?: ""
                val yellow = t.contains("ON") || t.contains("AUTO")
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background((if (yellow) CameraAccent else Color.White).copy(alpha = 0.96f))
                        .padding(horizontal = 14.dp, vertical = 5.dp)
                ) {
                    Text(t, color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Sheet26(state, actions, Modifier.align(Alignment.BottomCenter))
    }
}

/**
 * PANO sweep guide (iOS-style): a centre track with a progress fill, a
 * travelling frame window carrying the direction chevron, captured-frame
 * ticks, a hint pill and — while sweeping — a ✕ cancel button. Idle text
 * tells the user to tap the shutter and pan slowly; during the sweep it
 * warns (yellow) when the pan is too fast for clean stitching.
 */
@Composable
private fun PanoGuide(state: CameraState, actions: CameraActions) {
    val hint = when {
        state.panoStitching -> "Menyimpan panorama…"
        state.panoSweeping && state.panoTooFast -> "Pan more slowly."
        state.panoSweeping -> "Keep panning slowly…"
        else -> "Tap the shutter and pan slowly."
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth().height(34.dp)) {
                val progress = state.panoProgress.coerceIn(0f, 1f)
                val progressW = maxWidth * progress
                // Track.
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth()
                        .height(2.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(Color.White.copy(alpha = 0.35f))
                )
                // Progress fill.
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .width(progressW)
                        .height(2.dp)
                        .background(
                            if (state.panoTooFast) CameraAccent else Color.White
                        )
                )
                // Captured-frame ticks along the completed stretch.
                for (i in 0 until state.panoFrameCount) {
                    val frac = (i * PANO_STEP_DEG / PANO_TARGET_DEG).coerceIn(0f, 1f)
                    Box(
                        Modifier
                            .align(Alignment.CenterStart)
                            .offset(x = maxWidth * frac - 2.dp, y = 7.dp)
                            .size(4.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.75f))
                    )
                }
                // Travelling frame window with the direction chevron.
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .offset(x = progressW - 15.dp)
                        .size(width = 30.dp, height = 20.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.35f))
                        .border(1.5.dp, Color.White, RoundedCornerShape(4.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(Modifier.size(width = 12.dp, height = 10.dp)) {
                        val dir = if (state.panoDirRight) 1f else -1f
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val armX = size.width * 0.28f
                        val armY = size.height * 0.34f
                        drawLine(
                            Color.White,
                            Offset(cx - dir * armX, cy - armY),
                            Offset(cx + dir * armX, cy),
                            strokeWidth = 2.2f
                        )
                        drawLine(
                            Color.White,
                            Offset(cx + dir * armX, cy),
                            Offset(cx - dir * armX, cy + armY),
                            strokeWidth = 2.2f
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.45f))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    hint,
                    color = if (state.panoSweeping && state.panoTooFast) CameraAccent else Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            if (state.panoSweeping) {
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f))
                        .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                        .clickable { actions.onPanoCancel() },
                    contentAlignment = Alignment.Center
                ) {
                    Text("✕", color = Color.White, fontSize = 15.sp)
                }
            }
        }
    }
}

/**
 * The iOS 26 mode picker: a wide glass pill below the shutter that IS the
 * carousel. The selected mode sits in the bright capsule at the centre
 * (yellow label); neighbouring mode labels peek from inside the same pill.
 * Drag horizontally on the pill to rotate modes; tap a neighbour to jump.
 * Modes this device cannot really run are dimmed and cannot be selected.
 */
/**
 * fix8 — the ONE carousel settle rule, shared by the pill drag below and
 * the preview swipe (CameraScreen.swipeMode): the index exactly one hop
 * from [from] in [dir] that names an AVAILABLE mode (unavailable modes
 * are skipped, never landed on), or [from] itself when no available mode
 * lies that way. A released gesture can therefore never overshoot by a
 * mode, and both gesture paths always agree.
 */
internal fun nextAvailableModeIndex(
    modes: List<CamMode>,
    from: Int,
    dir: Int,
    available: (CamMode) -> Boolean
): Int {
    var i = from + dir
    while (i in modes.indices) {
        if (available(modes[i])) return i
        i += dir
    }
    return from
}

@Composable
private fun ModeRail(state: CameraState, actions: CameraActions) {
    val modes = CamMode.entries
    val latestActions by rememberUpdatedState(actions)
    val scope = rememberCoroutineScope()
    var settleJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(40.dp)
            .pointerInput(state) {
                var swipe = 0f
                fun finish() {
                    state.carouselPressed = false
                    settleJob = scope.launch {
                        Animatable(state.carouselDragPx).animateTo(
                            0f, spring(dampingRatio = 1f, stiffness = Spring.StiffnessMedium)
                        ) { state.carouselDragPx = value }
                    }
                }
                detectHorizontalDragGestures(
                    onDragStart = {
                        settleJob?.cancel()
                        swipe = 0f
                        state.carouselPressed = true
                    },
                    onHorizontalDrag = { change, amount ->
                        change.consume()
                        swipe += amount
                        state.carouselDragPx = swipe
                    },
                    onDragEnd = {
                        if (abs(swipe) >= 24.dp.toPx()) {
                            val from = modes.indexOf(state.mode)
                            val target = nextAvailableModeIndex(modes, from, if (swipe < 0) 1 else -1) {
                                state.modeAvailable(it)
                            }
                            if (target != from) latestActions.onModeSelect(modes[target])
                        }
                        finish()
                    },
                    onDragCancel = { finish() }
                )
            }
    ) {
        val width = maxWidth / modes.size
        val indicatorWidth = width - 6.dp
        val position by animateDpAsState(
            targetValue = width * modes.indexOf(state.mode) + 3.dp,
            animationSpec = spring(dampingRatio = 0.92f, stiffness = Spring.StiffnessMedium),
            label = "selected mode"
        )
        val pressScale by animateFloatAsState(
            targetValue = if (state.carouselPressed) 0.96f else 1f,
            animationSpec = spring(dampingRatio = 0.9f),
            label = "mode press"
        )
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset {
                    val max = (maxWidth - indicatorWidth).roundToPx().coerceAtLeast(0)
                    IntOffset((position.roundToPx() + state.carouselDragPx * 0.16f).roundToInt().coerceIn(0, max), 0)
                }
                .size(indicatorWidth, 30.dp)
                .graphicsLayer { scaleX = pressScale; scaleY = pressScale }
                .background(Color.White.copy(alpha = 0.13f), CircleShape)
        )
        Row(Modifier.fillMaxSize()) {
            modes.forEach { mode ->
                val active = state.mode == mode
                val available = state.modeAvailable(mode)
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(enabled = available) {
                            if (active) actions.onOpenSheet(SheetKind.GRID) else actions.onModeSelect(mode)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (mode == CamMode.TIME_LAPSE) "Lapse" else mode.label.lowercase().replaceFirstChar { it.uppercase() },
                        color = when {
                            active -> CameraAccent
                            !available -> Color.White.copy(alpha = 0.35f)
                            else -> Color.White.copy(alpha = 0.76f)
                        },
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

private data class SheetItem(
    val label: String,
    val active: Boolean,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val glyph: @Composable (Color) -> Unit
)

@Composable
private fun Sheet26(state: CameraState, actions: CameraActions, modifier: Modifier = Modifier) {
    val inspection = LocalInspectionMode.current
    val visible = state.sheet != SheetKind.NONE && state.sheet != SheetKind.RESOLUTION &&
        state.sheet != SheetKind.PHOTO_RESOLUTION
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = if (inspection) EnterTransition.None
        else slideInVertically(SheetEnterSpec) { it } + fadeIn(),
        exit = if (inspection) ExitTransition.None
        else slideOutVertically(SheetExitSpec) { it } + fadeOut()
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 10.dp, vertical = 10.dp)
                .clip(RoundedCornerShape(34.dp))
                .background(GlassPanelBrush)
                .border(1.dp, GlassRim, RoundedCornerShape(34.dp))
                .pointerInput(Unit) {
                    // Swipe-down-to-close must accumulate: a single move
                    // event's delta is only a few px, so the old
                    // per-event threshold almost never fired.
                    var dragTotal = 0f
                    detectVerticalDragGestures(
                        onDragStart = { dragTotal = 0f },
                        onDragEnd = { dragTotal = 0f },
                        onDragCancel = { dragTotal = 0f }
                    ) { _, dragAmount ->
                        dragTotal += dragAmount
                        if (dragTotal > 90f) {
                            dragTotal = 0f
                            actions.onCloseSheet()
                        }
                    }
                }
                // 2.0.0 item 5: the sheet swallows taps everywhere on its
                // surface (gaps between tiles included) — a tap meant for a
                // dimmed/unsupported control must never fall through the
                // translucent card onto the shutter or carousel beneath,
                // and no control may trap navigation gestures.
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { }
                .padding(vertical = 14.dp)
        ) {
            // Tapping a grid item shrinks the card into its sub-panel with
            // the same spring language; STYLES / FILTER / EXPOSURE get the
            // iOS adjustment bar (✕ + tick scales / swatches).
            AnimatedContent(
                targetState = state.sheet,
                transitionSpec = {
                    (slideInVertically(SheetEnterSpec) { it / 3 } + fadeIn()) togetherWith
                        (fadeOut(tween(120)) + slideOutVertically(SheetExitSpec) { it / 3 })
                },
                label = "sheetContent"
            ) { kind ->
                when (kind) {
                    SheetKind.GRID -> SheetGrid26(state, actions)
                    SheetKind.STYLES, SheetKind.FILTER, SheetKind.EXPOSURE ->
                        IosAdjustBar(kind, state, actions)
                    SheetKind.FLASH, SheetKind.TIMER, SheetKind.ASPECT,
                    SheetKind.APERTURE, SheetKind.ACTION, SheetKind.CONFIG -> {
                        Column {
                            Text(
                                "‹  Kontrol",
                                color = Color.White.copy(alpha = 0.65f),
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .clickable { actions.onOpenSheet(SheetKind.GRID) }
                                    .padding(horizontal = 22.dp, vertical = 2.dp)
                            )
                            SubPanelContent(kind, state, actions)
                        }
                    }
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun SheetGrid26(state: CameraState, actions: CameraActions) {
    val aspectLabel = when (state.aspect) {
        PhotoAspect.RATIO_4_3 -> "4:3"
        PhotoAspect.RATIO_16_9 -> "16:9"
        PhotoAspect.SQUARE -> "1:1"
    }
    val items = mutableListOf<SheetItem>()
    val flashItem = SheetItem("FLASH", state.flash != FlashSetting.OFF,
        { actions.onOpenSheet(SheetKind.FLASH) }) { c ->
        FlashGlyph(c, Modifier.size(28.dp), off = state.flash == FlashSetting.OFF, auto = state.flash == FlashSetting.AUTO)
    }
    val exposureItem = SheetItem("EXPOSURE", state.exposureIndex != 0,
        { actions.onOpenSheet(SheetKind.EXPOSURE) }) { c -> ExposureGlyph(c, Modifier.size(28.dp)) }
    when (state.mode) {
        CamMode.PHOTO -> {
            items += flashItem
            if (state.rawAvailable && state.uneditedPhoto) {
                items += SheetItem("RAW", state.rawRequested, actions.onToggleRaw) { c ->
                    AspectGlyph(c, "DNG", Modifier.size(28.dp))
                }
            }
            if (state.caps.highDetailPhoto && !state.facingFront && state.desiredSessionId == null) {
                items += SheetItem("MAX DETAIL", state.useMaxPhotoDetail, actions.onToggleMaxDetail) { c ->
                    AspectGlyph(c, "HQ", Modifier.size(28.dp))
                }
            }
            if (state.hdrExtAvailable) {
                items += SheetItem("HDR", state.hdrOn, actions.onToggleHdr) { c ->
                    AspectGlyph(c, "HDR", Modifier.size(28.dp))
                }
            }
            if (state.autoExtAvailable) {
                items += SheetItem("AUTO SCENE", state.autoEnhance, actions.onToggleAutoEnhance) { c ->
                    ApertureGlyph(c, Modifier.size(28.dp))
                }
            }
            items += SheetItem("TIMER", state.timerSec > 0,
                { actions.onOpenSheet(SheetKind.TIMER) }) { c -> TimerGlyph(c, Modifier.size(28.dp)) }
            items += exposureItem
            items += SheetItem("STYLES", state.styleId != null,
                { actions.onOpenSheet(SheetKind.STYLES) }) { c ->
                StylesGlyph(c, Modifier.size(28.dp))
            }
            items += SheetItem("FILTER", state.filterId != null,
                { actions.onOpenSheet(SheetKind.FILTER) }) { c ->
                FilterGlyph(c, Modifier.size(28.dp))
            }
            items += SheetItem("ASPECT", false,
                { actions.onOpenSheet(SheetKind.ASPECT) }) { c -> AspectGlyph(c, aspectLabel, Modifier.size(28.dp)) }
            // CONFIG: this app's own photo-quality configuration
            // (presets + sharpness/saturation/contrast/gamma/denoise,
            // applied for real at capture — see PhotoConfig.kt).
            items += SheetItem("ADJUSTMENTS", !state.photoConfig().isNeutral,
                { actions.onOpenSheet(SheetKind.CONFIG) }) { c ->
                ConfigGlyph(c, Modifier.size(28.dp))
            }
            if (state.nightExtAvailable) {
                items += SheetItem("NIGHT", state.nightOn, actions.onToggleNight) { c ->
                    NightGlyph(c, Color(0xFF4C4C50), Modifier.size(28.dp))
                }
            }
        }
        CamMode.VIDEO -> {
            items += SheetItem("FLASH", state.videoTorch,
                { actions.onToggleTorch() }) { c -> FlashGlyph(c, Modifier.size(28.dp)) }
            items += exposureItem
            // ACTION opens its own panel: master toggle + the software
            // gyro-EIS toggle. Available when this device can stabilize
            // for real (restored 80dcd84 selection): a gyroscope for the
            // software pipeline, or hardware stabilization behind ACTION.
            val actionSupported = state.caps.gyroAvailable ||
                state.caps.videoStabilization || state.caps.oisAvailable
            items += if (actionSupported) {
                SheetItem("ACTION", state.actionOn,
                    { actions.onOpenSheet(SheetKind.ACTION) }) { c ->
                    RunnerGlyph(c, Modifier.size(28.dp), off = !state.actionOn)
                }
            } else {
                SheetItem("ACTION", false,
                    { state.toast = "Action stabilization is unavailable on this device." },
                    enabled = false) { c -> RunnerGlyph(c, Modifier.size(28.dp), off = true) }
            }
        }
        CamMode.PORTRAIT -> {
            items += flashItem
            // The ƒ item only exists where it truly controls the blur:
            // the segmentation pipeline. With an OEM BOKEH extension the
            // strength is the OEM's, so no fake control is shown.
            if (state.appliedExtension != androidx.camera.extensions.ExtensionMode.BOKEH) {
                items += SheetItem("APERTURE", true,
                    { actions.onOpenSheet(SheetKind.APERTURE) }) { c ->
                    ApertureGlyph(c, Modifier.size(28.dp))
                }
            }
            items += exposureItem
        }
        CamMode.TIME_LAPSE -> {
            items += exposureItem
            items += SheetItem("ASPECT", false,
                { actions.onOpenSheet(SheetKind.ASPECT) }) { c -> AspectGlyph(c, aspectLabel, Modifier.size(28.dp)) }
        }
        else -> Unit
    }

    // fix8: Pengaturan & Grid are tiles in the SAME grid, same glass
    // circles as FLASH/EXPOSURE/ACTION (the iPhone sheet does exactly
    // this). The old footer row — small gear + "Pengaturan & Info" text
    // on the left, Grid label on the right, under a divider — collided
    // with the FLASH/ACTION tiles on the narrow beta device. There is no
    // header/footer row left to collide with anything.
    items += SheetItem("SETTINGS", false,
        {
            actions.onCloseSheet()
            state.settingsOpen = true
        }) { c -> GearGlyph(c, Modifier.size(28.dp)) }
    items += SheetItem("GRID", state.gridOn,
        { actions.onToggleGrid() }) { c -> GridGlyph(c, Modifier.size(28.dp)) }

    // ONE root inside the AnimatedContent slot: AnimatedContent stacks
    // multiple emitted roots on top of each other, so emitting the grid
    // rows directly made every row render at the SAME position — tiles,
    // labels and the old footer all overlapping (the beta device photo,
    // and visible in the old screenshot goldens too). The bottom padding
    // keeps the last row's labels clear of the card edge.
    Column(Modifier.padding(bottom = 10.dp)) {
        items.chunked(3).forEach { rowItems ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                rowItems.forEach { item ->
                    ControlButton(item.label, item.active, item.onClick, item.glyph, item.enabled)
                }
                repeat(3 - rowItems.size) { Spacer(Modifier.width(86.dp)) }
            }
            Spacer(Modifier.height(8.dp))
        }

        // PORTRAIT extras (reference sheet): NATURAL LIGHT chip + the
        // lighting control simplified to the one control that is real
        // here — the ƒ slider, which literally sets the segmentation
        // blur strength.
        if (state.mode == CamMode.PORTRAIT &&
            state.appliedExtension != androidx.camera.extensions.ExtensionMode.BOKEH
        ) {
            Box(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp)
                    .height(1.dp).background(Color.White.copy(alpha = 0.10f))
            )
            Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 10.dp)) {
                Text(
                    "Intensitas blur latar",
                    color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp
                )
                Spacer(Modifier.height(8.dp))
                ApertureSlider(state)
            }
        }
    }
}

/**
 * PORTRAIT lighting wheel: a curved arc of dots over the shutter with the
 * cube glyph at the selected effect and the yellow effect-name label above
 * (iOS 26 reference). Effects that truly grade the capture (Natural /
 * Studio / Contour) are selectable; Stage looks need real relighting and
 * stay honestly dimmed.
 */
@Composable
private fun PortraitLightBar(state: CameraState) {
    val lights = PortraitLights
    val selIdx = lights.indexOfFirst { it.preset.id == state.portraitLightId }
        .coerceAtLeast(0)
    Column(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(CameraAccent)
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            Text(
                lights[selIdx].preset.label.uppercase(),
                color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold
            )
        }
        Box(Modifier.width(240.dp).height(52.dp)) {
            lights.forEachIndexed { i, light ->
                val frac = if (lights.size > 1) i / (lights.size - 1f) else 0.5f
                val xDp = (14 + frac * 196).dp
                val yDp = (30 - kotlin.math.sin(Math.PI * frac).toFloat() * 20).dp
                val selected = i == selIdx
                Box(
                    Modifier
                        .offset(x = xDp, y = yDp)
                        .size(if (selected) 34.dp else 22.dp)
                        .clip(CircleShape)
                        .background(
                            if (selected) Color(0xFF3A3A3E) else Color.Transparent
                        )
                        .border(
                            if (selected) 1.dp else 0.dp,
                            if (selected) CameraAccent.copy(alpha = 0.8f) else Color.Transparent,
                            CircleShape
                        )
                        .clickable {
                            if (light.real) {
                                state.portraitLightId = light.preset.id
                                state.persistAll()
                                // 2.0.0 item 8: no status banner here —
                                // the wheel's own yellow label already names
                                // the selected light; the banner duplicated
                                // it ("CONTOUR LIGHT" twice on screen).
                            } else {
                                state.toast =
                                    "${light.preset.label} is unavailable on this device."
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (selected) {
                        CubeGlyph(CameraAccent, Modifier.size(19.dp))
                    } else {
                        Box(
                            Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(
                                    if (light.real) Color.White.copy(alpha = 0.85f)
                                    else Color.White.copy(alpha = 0.30f)
                                )
                        )
                    }
                }
            }
        }
    }
}
