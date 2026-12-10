package uz.radarmap.feature.onboarding

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.MapSurface
import uz.radarmap.designsystem.MeCursorCanvas
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.SpeedLimitSign
import uz.radarmap.domain.CameraType
import kotlin.math.abs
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

/**
 * Дорожная сцена первого экрана онбординга (зеркало `OnboardingScenes.swift`):
 * 7-секундный цикл сближения с камерой: 420 м → 0 м, голос на 300 м, торможение 72 → 58,
 * «Проехали в лимите» после проезда. При «Уменьшении движения» — статичный кадр 240 м.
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
    val reduceMotion = remember(context) { isReducedMotionEnabled(context) }
    val moving = playing && !reduceMotion
    val langCode = if (isUz) "uz" else "ru"

    var seconds by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(moving) {
        if (!moving) return@LaunchedEffect
        var startNanos = -1L
        var lastFrameNanos = 0L
        val minIntervalNanos = 33_333_333L // ~30 fps, 1:1 с iOS TimelineView
        while (true) {
            withFrameNanos { frameNanos ->
                if (startNanos < 0L) {
                    startNanos = frameNanos
                    lastFrameNanos = frameNanos
                    seconds = 0.0
                } else if (frameNanos - lastFrameNanos >= minIntervalNanos) {
                    lastFrameNanos = frameNanos
                    seconds = (frameNanos - startNanos) / 1_000_000_000.0
                }
            }
        }
    }

    val progress = if (moving) (seconds / CYCLE_SECONDS) % 1.0 else STILL_PROGRESS
    val approach = (progress / PASSED_AT).coerceIn(0.0, 1.0)
    val meters = START_METERS * (1.0 - approach)
    val passed = progress >= PASSED_AT
    val voiceOn = moving && meters < 310.0 && meters > 170.0
    val braking = if (moving) smoothstep((progress - 0.26) / 0.30) else 1.0
    val speed = (72.0 - 14.0 * braking).roundToInt()
    val depth = approach.pow(1.7).toFloat()
    val cameraFade = when {
        passed -> (1.0 - (progress - PASSED_AT) / 0.08).coerceIn(0.0, 1.0).toFloat()
        moving -> (progress / 0.05).coerceIn(0.0, 1.0).toFloat()
        else -> 1f
    }
    val plateAlpha = if (moving) {
        (minOf(progress, 1.0 - progress) / 0.03).coerceIn(0.0, 1.0).toFloat()
    } else {
        1f
    }

    val voiceScale by animateFloatAsState(
        targetValue = if (voiceOn) 1f else 0.85f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 420f),
        label = "roadVoiceScale",
    )
    val voiceAlpha by animateFloatAsState(
        targetValue = if (voiceOn) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 420f),
        label = "roadVoiceAlpha",
    )

    val sceneShape = RoundedCornerShape(RadarRadius.large)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(sceneShape)
            .clearAndSetSemantics { },
    ) {
        val sceneWidth = maxWidth
        val sceneHeight = maxHeight
        val yScale = (sceneHeight / 340.dp).coerceIn(0.65f, 1.1f)

        // Трава, 8 проплывающих деревьев, перспективный асфальт, пунктир, жёлтые бордюры
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawRect(color = colors.scene.grass)

            // 8 деревьев на обочине в перспективе
            val treeColor = colors.success.copy(alpha = 0.26f)
            for (index in 0 until 8) {
                val t = ((seconds * 0.34 + index / 8.0) % 1.0).toFloat()
                val side = if (index % 2 == 0) -1f else 1f
                val diameterPx = (10f + 30f * t * t).dp.toPx()
                val edge = w * (0.30f + 0.14f * t)
                val cx = w / 2f + side * (edge + 10.dp.toPx() + diameterPx / 2f)
                val cy = h * (t * t)
                drawCircle(
                    color = treeColor,
                    radius = diameterPx / 2f,
                    center = Offset(cx, cy),
                )
            }

            // Трапеция асфальта (top 0.30w -> bottom 0.44w от центра)
            val topHalf = 0.30f
            val bottomHalf = 0.44f
            val asphaltPath = Path().apply {
                moveTo(w * (0.5f - topHalf), 0f)
                lineTo(w * (0.5f + topHalf), 0f)
                lineTo(w * (0.5f + bottomHalf), h)
                lineTo(w * (0.5f - bottomHalf), h)
                close()
            }
            drawPath(path = asphaltPath, color = colors.scene.asphalt)

            // Бегущая пунктирная осевая линия
            val dashPx = 14.dp.toPx()
            val gapPx = 12.dp.toPx()
            val periodPx = dashPx + gapPx
            val rawPhasePx = ((-seconds * 90.0).toFloat()).dp.toPx()
            val phasePx = ((rawPhasePx % periodPx) + periodPx) % periodPx
            drawLine(
                color = colors.scene.marking,
                start = Offset(w * 0.5f, 0f),
                end = Offset(w * 0.5f, h),
                strokeWidth = 3.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashPx, gapPx), phasePx),
            )

            // Левый и правый бордюры (2dp)
            val kerbWidth = 2.dp.toPx()
            drawLine(
                color = colors.scene.kerb,
                start = Offset(w * (0.5f - topHalf), 0f),
                end = Offset(w * (0.5f - bottomHalf), h),
                strokeWidth = kerbWidth,
            )
            drawLine(
                color = colors.scene.kerb,
                start = Offset(w * (0.5f + topHalf), 0f),
                end = Offset(w * (0.5f + bottomHalf), h),
                strokeWidth = kerbWidth,
            )
        }

        // Приближающаяся красная монетка камеры с пульсирующим ореолом вдоль правого бордюра
        val camBoxSize = 82.dp
        val camCenterX = sceneWidth / 2 + 34.dp + (62f * depth).dp
        val camCenterY = (96f * yScale).dp + (190f * yScale * depth).dp
        val camScale = 0.7f + 0.5f * depth
        val haloPulse = if (moving) (0.92f + 0.12f * sin(seconds * 5.2).toFloat()) else 1f

        Box(
            modifier = Modifier
                .offset(x = camCenterX - camBoxSize / 2, y = camCenterY - camBoxSize / 2)
                .size(camBoxSize)
                .graphicsLayer {
                    alpha = cameraFade
                    scaleX = camScale
                    scaleY = camScale
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(camBoxSize)
                    .graphicsLayer {
                        scaleX = haloPulse
                        scaleY = haloPulse
                    }
                    .clip(CircleShape)
                    .background(colors.cameraEmblem.alertHalo),
            )
            CameraCoinIcon(
                type = CameraType.StationaryCamera,
                size = 48.dp,
                alert = true,
                shadow = true,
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

        // Всплывающая речевая плашка (видна в окне 170..310 м)
        if (voiceAlpha > 0.01f) {
            MapSurface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = (88f * yScale).dp, start = 16.dp, end = 16.dp)
                    .graphicsLayer {
                        alpha = voiceAlpha
                        scaleX = voiceScale
                        scaleY = voiceScale
                        transformOrigin = TransformOrigin(0.5f, 1f)
                    },
                cornerRadius = RadarRadius.medium,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OnboardingVoiceBars(
                        playing = voiceOn,
                        timeSeconds = seconds,
                    )
                    Text(
                        text = if (isUz) {
                            "«Kamera, 300 metr. Tezligingiz 72, cheklov 60»"
                        } else {
                            "«Камера, 300 метров. Ваша скорость 72, лимит 60»"
                        },
                        style = RadarTypography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 18.sp),
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        // Верхняя плавающая HUD-плашка
        MapSurface(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 16.dp, start = 14.dp, end = 14.dp)
                .fillMaxWidth()
                .height(56.dp)
                .graphicsLayer { alpha = plateAlpha },
            cornerRadius = RadarRadius.medium,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (passed) {
                    RadarUiIcon(
                        name = "checkSeal",
                        tint = colors.success,
                        size = 24.dp,
                    )
                    Text(
                        text = if (isUz) "Limitda oʻtdingiz" else "Проехали в лимите",
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    CameraCoinIcon(
                        type = CameraType.StationaryCamera,
                        size = 30.dp,
                        alert = meters < 310.0,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        val roundedMeters = (meters / 10.0).roundToInt() * 10.0
                        Text(
                            text = RadarFormatting.distance(roundedMeters, langCode),
                            style = RadarTypography.headlineNumeral,
                            color = if (meters < 310.0) colors.danger else colors.textPrimary,
                            maxLines = 1,
                        )
                        Text(
                            text = if (isUz) "kameragacha" else "до камеры",
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                SpeedLimitSign(limitKmh = 60, size = 30.dp)
                Text(
                    text = speed.toString(),
                    style = RadarTypography.headlineNumeral,
                    color = if (speed > 60) colors.danger else colors.textPrimary,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 5 анимированных синих столбиков волны голоса (1:1 с `OnboardingVoiceBars` из `OnboardingSetup.swift`).
 * Высоты считаются детерминированно по времени, без случайных чисел.
 */
@Composable
internal fun OnboardingVoiceBars(
    playing: Boolean,
    modifier: Modifier = Modifier,
    timeSeconds: Double? = null,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val reduceMotion = remember(context) { isReducedMotionEnabled(context) }
    val active = playing && !reduceMotion

    var internalTime by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(active, timeSeconds == null) {
        if (!active || timeSeconds != null) return@LaunchedEffect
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
                    internalTime = (frameNanos - startNanos) / 1_000_000_000.0
                }
            }
        }
    }

    val t = if (active) (timeSeconds ?: internalTime) else 0.0
    val barColor = colors.accent

    Canvas(
        modifier = modifier
            .width(27.dp)
            .height(22.dp)
            .clearAndSetSemantics { },
    ) {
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
