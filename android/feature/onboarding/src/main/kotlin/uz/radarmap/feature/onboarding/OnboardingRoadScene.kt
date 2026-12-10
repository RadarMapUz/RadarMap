package uz.radarmap.feature.onboarding

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DoubleState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.MapSurface
import uz.radarmap.designsystem.MeCursorCanvas
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.SpeedLimitSign
import uz.radarmap.domain.CameraType
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private const val CYCLE_SECONDS = 7.0
private const val START_METERS = 420.0
private const val PASSED_AT = 0.82
private const val STILL_PROGRESS = (1.0 - 240.0 / START_METERS) * PASSED_AT

internal fun isReducedMotionEnabled(context: Context): Boolean =
    runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }.getOrDefault(false)

private fun smoothstep(t: Double): Double {
    val x = t.coerceIn(0.0, 1.0)
    return x * x * (3.0 - 2.0 * x)
}

private data class RoadHudSnapshot(
    val passed: Boolean,
    val roundedMeters: Int,
    val isAlerting: Boolean,
    val speed: Int,
)

private fun sceneProgress(seconds: Double, moving: Boolean): Double =
    if (moving) (seconds / CYCLE_SECONDS) % 1.0 else STILL_PROGRESS

/**
 * Дорожная сцена первого экрана онбординга (зеркало `OnboardingScenes.swift`):
 * 7-секундный цикл сближения с камерой: 420 м → 0 м, голос на 300 м, торможение 72 → 58,
 * «Проехали в лимите» после проезда. При «Уменьшении движения» — статичный кадр 240 м.
 *
 * 30 FPS-кадры читаются строго внутри `drawWithCache`/`graphicsLayer` (ноль рекомпозиций
 * и re-layout на кадре), квантованный HUD-текст изолирован через `derivedStateOf` в листовом
 * Composable, а цикл полностью ставится на паузу вне `Lifecycle.State.RESUMED` или вне страницы.
 */
@Composable
internal fun OnboardingRoadScene(
    isUz: Boolean,
    playing: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = 340.dp,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val isResumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val reduceMotion = remember(context) { isReducedMotionEnabled(context) }
    val moving = playing && isResumed && !reduceMotion
    val langCode = if (isUz) "uz" else "ru"

    val secondsState = remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(moving) {
        if (!moving) return@LaunchedEffect
        val baseSeconds = secondsState.doubleValue
        var startNanos = -1L
        var lastFrameNanos = 0L
        val minIntervalNanos = 33_333_333L // ~30 fps, 1:1 с iOS TimelineView
        while (true) {
            withFrameNanos { frameNanos ->
                if (startNanos < 0L) {
                    startNanos = frameNanos
                    lastFrameNanos = frameNanos
                } else if (frameNanos - lastFrameNanos >= minIntervalNanos) {
                    lastFrameNanos = frameNanos
                    secondsState.doubleValue = baseSeconds + (frameNanos - startNanos) / 1_000_000_000.0
                }
            }
        }
    }

    val hudState: State<RoadHudSnapshot> = remember(moving) {
        derivedStateOf {
            val progress = sceneProgress(secondsState.doubleValue, moving)
            val approach = (progress / PASSED_AT).coerceIn(0.0, 1.0)
            val meters = START_METERS * (1.0 - approach)
            val passed = progress >= PASSED_AT
            val braking = if (moving) smoothstep((progress - 0.26) / 0.30) else 1.0
            val speed = (72.0 - 14.0 * braking).roundToInt()
            val roundedMeters = ((meters / 10.0).roundToInt() * 10).coerceAtLeast(0)
            RoadHudSnapshot(
                passed = passed,
                roundedMeters = roundedMeters,
                isAlerting = meters < 310.0,
                speed = speed,
            )
        }
    }

    val voiceOnState: State<Boolean> = remember(moving) {
        derivedStateOf {
            if (!moving) return@derivedStateOf false
            val progress = sceneProgress(secondsState.doubleValue, true)
            val approach = (progress / PASSED_AT).coerceIn(0.0, 1.0)
            val meters = START_METERS * (1.0 - approach)
            meters < 310.0 && meters > 170.0
        }
    }

    val hudHeightPxState = remember { mutableIntStateOf(0) }
    val sceneShape = RoundedCornerShape(RadarRadius.cornerPanel)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(sceneShape)
            .clearAndSetSemantics { },
    ) {
        val sceneWidthPx = with(density) { maxWidth.toPx() }
        val sceneHeightPx = with(density) { maxHeight.toPx() }
        val yScale = (maxHeight / 340.dp).coerceIn(0.65f, 1.1f)

        // Трава, 8 проплывающих деревьев, перспективный асфальт, пунктир, жёлтые бордюры (только draw-фаза)
        val grassColor = colors.scene.grass
        val treeColor = colors.success.copy(alpha = 0.26f)
        val asphaltColor = colors.scene.asphalt
        val markingColor = colors.scene.marking
        val kerbColor = colors.scene.kerb
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val topHalf = 0.30f
                    val bottomHalf = 0.44f
                    val asphaltPath = Path().apply {
                        moveTo(w * (0.5f - topHalf), 0f)
                        lineTo(w * (0.5f + topHalf), 0f)
                        lineTo(w * (0.5f + bottomHalf), h)
                        lineTo(w * (0.5f - bottomHalf), h)
                        close()
                    }
                    val dashPx = 14.dp.toPx()
                    val gapPx = 12.dp.toPx()
                    val periodPx = dashPx + gapPx
                    val dashIntervals = floatArrayOf(dashPx, gapPx)
                    val markingWidth = 3.dp.toPx()
                    val kerbWidth = 2.dp.toPx()
                    val treeGapPx = 10.dp.toPx()
                    val leftTop = Offset(w * (0.5f - topHalf), 0f)
                    val leftBottom = Offset(w * (0.5f - bottomHalf), h)
                    val rightTop = Offset(w * (0.5f + topHalf), 0f)
                    val rightBottom = Offset(w * (0.5f + bottomHalf), h)
                    val centerTop = Offset(w * 0.5f, 0f)
                    val centerBottom = Offset(w * 0.5f, h)

                    onDrawBehind {
                        val s = if (moving) secondsState.doubleValue else 0.0
                        drawRect(color = grassColor)

                        // 8 деревьев на обочине в перспективе
                        for (index in 0 until 8) {
                            val t = ((s * 0.34 + index / 8.0) % 1.0).toFloat()
                            val side = if (index % 2 == 0) -1f else 1f
                            val diameterPx = (10f + 30f * t * t).dp.toPx()
                            val edge = w * (0.30f + 0.14f * t)
                            val cx = w / 2f + side * (edge + treeGapPx + diameterPx / 2f)
                            val cy = h * (t * t)
                            drawCircle(
                                color = treeColor,
                                radius = diameterPx / 2f,
                                center = Offset(cx, cy),
                            )
                        }

                        drawPath(path = asphaltPath, color = asphaltColor)

                        // Бегущая пунктирная осевая линия
                        val rawPhasePx = ((-s * 90.0).toFloat()).dp.toPx()
                        val phasePx = ((rawPhasePx % periodPx) + periodPx) % periodPx
                        drawLine(
                            color = markingColor,
                            start = centerTop,
                            end = centerBottom,
                            strokeWidth = markingWidth,
                            pathEffect = PathEffect.dashPathEffect(dashIntervals, phasePx),
                        )

                        // Левый и правый бордюры (2dp)
                        drawLine(color = kerbColor, start = leftTop, end = leftBottom, strokeWidth = kerbWidth)
                        drawLine(color = kerbColor, start = rightTop, end = rightBottom, strokeWidth = kerbWidth)
                    }
                },
        )

        // Приближающаяся красная монетка камеры с пульсирующим ореолом вдоль правого бордюра
        // Стартует строго ниже верхней HUD-плашки (roadTopY = max(hudBottomPx, h * 0.28f)) — только graphicsLayer!
        val camBoxSize = 82.dp
        val camBoxSizePx = with(density) { camBoxSize.toPx() }
        val baseXOffsetPx = with(density) { 34.dp.toPx() }
        val depthXTravelPx = with(density) { 62.dp.toPx() }
        val hudTopPadPx = with(density) { 16.dp.toPx() }
        val hudMinHeightPx = with(density) { 56.dp.toPx() }
        val hudClearancePx = with(density) { 8.dp.toPx() }
        val initialCoinHalfPx = with(density) { (24.dp * 0.7f).toPx() }

        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .size(camBoxSize)
                .graphicsLayer {
                    val s = secondsState.doubleValue
                    val progress = sceneProgress(s, moving)
                    val approach = (progress / PASSED_AT).coerceIn(0.0, 1.0)
                    val passed = progress >= PASSED_AT
                    val depth = approach.pow(1.7).toFloat()
                    val cameraFade = when {
                        passed -> (1.0 - (progress - PASSED_AT) / 0.08).coerceIn(0.0, 1.0).toFloat()
                        moving -> (progress / 0.05).coerceIn(0.0, 1.0).toFloat()
                        else -> 1f
                    }
                    val camScale = 0.7f + 0.5f * depth
                    val measuredHudHeight = max(hudMinHeightPx, hudHeightPxState.intValue.toFloat())
                    val hudBottomPx = hudTopPadPx + measuredHudHeight + hudClearancePx
                    val roadTopY = max(hudBottomPx, sceneHeightPx * 0.28f)
                    val startCenterY = roadTopY + initialCoinHalfPx
                    val endCenterY = (sceneHeightPx * 0.84f).coerceAtLeast(startCenterY + 1f)
                    val camCenterX = sceneWidthPx / 2f + baseXOffsetPx + depthXTravelPx * depth
                    val camCenterY = startCenterY + (endCenterY - startCenterY) * depth

                    translationX = camCenterX - camBoxSizePx / 2f
                    translationY = camCenterY - camBoxSizePx / 2f
                    scaleX = camScale
                    scaleY = camScale
                    alpha = cameraFade
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(camBoxSize)
                    .graphicsLayer {
                        val pulse = if (moving) {
                            (0.92f + 0.12f * sin(secondsState.doubleValue * 5.2).toFloat())
                        } else {
                            1f
                        }
                        scaleX = pulse
                        scaleY = pulse
                    }
                    .clip(CircleShape)
                    .background(colors.cameraEmblem.alertHalo),
            )
            CameraCoinIcon(
                type = CameraType.StationaryCamera,
                size = 48.dp,
                alert = true,
            )
        }

        // 3D-стрелка водителя внизу по центру
        MeCursorCanvas(
            width = 40.dp,
            height = 48.dp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = (32f * yScale).dp),
        )

        // Всплывающая речевая плашка (видна в окне 170..310 м, изолированный лист)
        RoadSceneVoiceBubble(
            voiceOnState = voiceOnState,
            secondsState = secondsState,
            isUz = isUz,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = (88f * yScale).dp, start = RadarSpace.edge, end = RadarSpace.edge),
        )

        // Верхняя плавающая HUD-плашка (квантованный изолированный лист)
        RoadSceneHudPlate(
            hudState = hudState,
            moving = moving,
            secondsState = secondsState,
            isUz = isUz,
            langCode = langCode,
            onHudHeightPx = { h ->
                if (abs(h - hudHeightPxState.intValue) > 1) {
                    hudHeightPxState.intValue = h
                }
            },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = RadarSpace.edge, start = RadarSpace.inset, end = RadarSpace.inset)
                .fillMaxWidth(),
        )
    }
}

@Composable
private fun RoadSceneVoiceBubble(
    voiceOnState: State<Boolean>,
    secondsState: DoubleState,
    isUz: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val voiceOn by voiceOnState
    androidx.compose.animation.AnimatedVisibility(
        visible = voiceOn,
        enter = fadeIn(spring(dampingRatio = 0.7f, stiffness = 420f)) +
            scaleIn(
                initialScale = 0.85f,
                transformOrigin = TransformOrigin(0.5f, 1f),
                animationSpec = spring(dampingRatio = 0.7f, stiffness = 420f),
            ),
        exit = fadeOut(spring(dampingRatio = 0.7f, stiffness = 420f)) +
            scaleOut(
                targetScale = 0.85f,
                transformOrigin = TransformOrigin(0.5f, 1f),
                animationSpec = spring(dampingRatio = 0.7f, stiffness = 420f),
            ),
        modifier = modifier,
    ) {
        MapSurface(
            cornerRadius = RadarRadius.cornerPanel,
            contentPadding = PaddingValues(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                OnboardingVoiceBars(
                    playing = voiceOn,
                    timeProvider = { secondsState.doubleValue },
                )
                Text(
                    text = if (isUz) {
                        "«Kamera, 300 metr. Tezligingiz 72, cheklov 60»"
                    } else {
                        "«Камера, 300 метров. Ваша скорость 72, лимит 60»"
                    },
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun RoadSceneHudPlate(
    hudState: State<RoadHudSnapshot>,
    moving: Boolean,
    secondsState: DoubleState,
    isUz: Boolean,
    langCode: String,
    onHudHeightPx: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val hud by hudState

    MapSurface(
        modifier = modifier
            .defaultMinSize(minHeight = 56.dp)
            .onSizeChanged { size -> onHudHeightPx(size.height) }
            .graphicsLayer {
                alpha = if (moving) {
                    val progress = sceneProgress(secondsState.doubleValue, true)
                    (minOf(progress, 1.0 - progress) / 0.03).coerceIn(0.0, 1.0).toFloat()
                } else {
                    1f
                }
            },
        cornerRadius = RadarRadius.cornerPanel,
        contentPadding = PaddingValues(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
        ) {
            if (hud.passed) {
                RadarUiIcon(
                    name = "checkSeal",
                    tint = colors.success,
                    size = 24.dp,
                )
                Text(
                    text = if (isUz) "Limitda oʻtdingiz" else "Проехали в лимите",
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                CameraCoinIcon(
                    type = CameraType.StationaryCamera,
                    size = 30.dp,
                    alert = hud.isAlerting,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    Text(
                        text = RadarFormatting.distance(hud.roundedMeters.toDouble(), langCode),
                        style = RadarTypography.headlineNumeral,
                        color = if (hud.isAlerting) colors.danger else colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (isUz) "kameragacha" else "до камеры",
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            SpeedLimitSign(limitKmh = 60, size = 30.dp)
            Text(
                text = hud.speed.toString(),
                style = RadarTypography.headlineNumeral,
                color = if (hud.speed > 60) colors.danger else colors.textPrimary,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * 5 анимированных синих столбиков волны голоса (1:1 с `OnboardingVoiceBars` из `OnboardingSetup.swift`).
 * Высоты считаются детерминированно по времени исключительно в draw-фазе `Canvas`,
 * а встроенный тикер автоматически ставится на паузу вне `Lifecycle.State.RESUMED`.
 */
@Composable
internal fun OnboardingVoiceBars(
    playing: Boolean,
    modifier: Modifier = Modifier,
    timeProvider: (() -> Double)? = null,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val isResumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val reduceMotion = remember(context) { isReducedMotionEnabled(context) }
    val active = playing && isResumed && !reduceMotion

    val internalTimeState = remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(active, timeProvider == null) {
        if (!active || timeProvider != null) return@LaunchedEffect
        val baseSeconds = internalTimeState.doubleValue
        var startNanos = -1L
        var lastFrameNanos = 0L
        val minIntervalNanos = 50_000_000L // ~20 fps, 1:1 с iOS TimelineView
        while (true) {
            withFrameNanos { frameNanos ->
                if (startNanos < 0L) {
                    startNanos = frameNanos
                    lastFrameNanos = frameNanos
                } else if (frameNanos - lastFrameNanos >= minIntervalNanos) {
                    lastFrameNanos = frameNanos
                    internalTimeState.doubleValue = baseSeconds + (frameNanos - startNanos) / 1_000_000_000.0
                }
            }
        }
    }

    val barColor = colors.accent

    Canvas(
        modifier = modifier
            .width(27.dp)
            .height(22.dp)
            .clearAndSetSemantics { },
    ) {
        val t = if (active) (timeProvider?.invoke() ?: internalTimeState.doubleValue) else 0.0
        val barWidthPx = 3.dp.toPx()
        val gapPx = 3.dp.toPx()
        val radius = CornerRadius(barWidthPx / 2f, barWidthPx / 2f)
        for (index in 0 until 5) {
            val hDp = 6f + 14f * abs(sin(t * 4.2 + index * 0.9)).toFloat()
            val hPx = hDp.dp.toPx().coerceAtMost(size.height)
            val x = index * (barWidthPx + gapPx)
            val y = (size.height - hPx) / 2f
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x, y),
                size = Size(barWidthPx, hPx),
                cornerRadius = radius,
            )
        }
    }
}
