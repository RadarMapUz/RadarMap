package uz.radarmap.feature.map

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.CameraFilter
import uz.radarmap.data.MapAppearance
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.ChoiceChipPill
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.PrimaryButton
import uz.radarmap.designsystem.QuietButton
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SettingsRow
import uz.radarmap.designsystem.SettingsToggleRow
import uz.radarmap.designsystem.SheetHeader
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.Camera
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import java.util.Locale

private object TrafficLegendColors {
    // Точное соответствие палитре «Сигнал» из EngineModernStyle.RoutePalette
    val FreeDay = Color(0xFF7BAC89)
    val FreeNight = Color(0xFF8ED3A0)
    val SlowDay = Color(0xFFBB731E)
    val SlowNight = Color(0xFFFCBE62)
    val JamDay = Color(0xFF993357)
    val JamNight = Color(0xFFD86691)
    val StandDay = Color(0xFF562353)
    val StandNight = Color(0xFFB06AAD)

    val UsualFreeDay = Color(0xFFB6D1BE)
    val UsualFreeNight = Color(0xFF648C73)
    val UsualSlowDay = Color(0xFFDAB283)
    val UsualSlowNight = Color(0xFFA08051)
    val UsualJamDay = Color(0xFFC78FA3)
    val UsualJamNight = Color(0xFF8C4F6A)
    val UsualStandDay = Color(0xFFA286A0)
    val UsualStandNight = Color(0xFF765279)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RadarModalSheet(
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = LocalRadarColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        contentColor = colors.textPrimary,
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.hairline) },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .padding(bottom = 16.dp),
        ) {
            content()
        }
    }
}

// ==================== 1. CameraDetailSheet ====================

/**
 * Детальная карточка камеры: тип, локация, направление, нарушения, расстояние,
 * голосование для мобильных отметок, скрытие/удаление и «Маршрут сюда».
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CameraDetailSheet(
    camera: Camera,
    userPosition: GeoPoint?,
    isUz: Boolean,
    onRouteHere: (Camera) -> Unit,
    onVoteMobile: (camera: Camera, value: Int) -> Unit,
    onHideCamera: (Camera) -> Unit,
    onDeleteCustomCamera: (Camera) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"
    val isCustom = camera.id < 0
    val isMobile = camera.id >= AppConfig.MOBILE_CAMERA_ID_OFFSET || camera.mobileConfirmed != null
    val distMeters = userPosition?.let { GeoMath.fastDistance(it, camera.coordinate) }
    var votedValue by remember(camera.id) { mutableIntStateOf(0) }

    RadarModalSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Заголовок с монеткой камеры
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CameraCoinIcon(type = camera.kind, size = 46.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = RadarFormatting.cameraTypeTitle(camera.kind, lang),
                        style = RadarTypography.headline,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = when {
                        isCustom -> if (isUz) "Sizning kamerangiz" else "Ваша камера"
                        camera.isUnconfirmedMobile -> if (isUz) "Haydovchilar belgisi · tasdiqlanmagan" else "Отметка водителей · не подтверждена"
                        isMobile -> if (isUz) "Haydovchilar belgisi · tasdiqlangan" else "Отметка водителей · подтверждена"
                        camera.subtitle.isNotBlank() -> camera.subtitle
                        else -> null
                    }
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = RadarTypography.caption,
                            color = if (camera.isUnconfirmedMobile) colors.warning else colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Surface(
                    onClick = onDismiss,
                    modifier = Modifier.size(44.dp),
                    shape = CircleShape,
                    color = colors.quietFill,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("✕", color = colors.textPrimary, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Адрес / точка + метрики расстояния и направления
            if (camera.displayTitle.isNotBlank()) {
                Text(
                    text = camera.displayTitle,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (distMeters != null) {
                    DetailFactChip(
                        label = if (isUz) "Masofa" else "Расстояние",
                        value = RadarFormatting.distance(distMeters, lang),
                        modifier = Modifier.weight(1f),
                    )
                }
                DetailFactChip(
                    label = if (isUz) "Yoʻnalish" else "Направление",
                    value = camera.dir?.let { formatCompassHeading(it, isUz) }
                        ?: if (isUz) "Barcha tomonga" else "Все направления",
                    modifier = Modifier.weight(1f),
                )
            }

            if (camera.isApproximate) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = colors.warning.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = if (isUz) {
                            "Kamera koordinatasi taxminiy"
                        } else {
                            "Координата камеры приблизительная"
                        },
                        style = RadarTypography.caption,
                        color = colors.warning,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            // Нарушения, которые фиксирует камера
            val violations = camera.effectiveViolations
            if (violations.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (isUz) "Qayd etiladigan qoidabuzarliklar" else "Фиксируемые нарушения",
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (v in violations) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = colors.quietFill,
                                border = BorderStroke(1.dp, colors.hairline),
                            ) {
                                Text(
                                    text = v,
                                    style = RadarTypography.caption,
                                    color = colors.textPrimary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Голосование для мобильных/краудсорсинговых отметок
            if (isMobile) {
                HorizontalDivider(color = colors.hairline)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (isUz) "Hali ham shu yerdami?" else "Ещё на месте?",
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    if (votedValue != 0) {
                        Text(
                            text = if (isUz) "Rahmat, ovozingiz hisobga olindi" else "Спасибо, голос учтён",
                            style = RadarTypography.caption,
                            color = colors.success,
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SecondaryButton(
                                text = if (isUz) "Ha, shu yerda" else "Есть здесь",
                                onClick = {
                                    votedValue = 1
                                    onVoteMobile(camera, 1)
                                },
                                modifier = Modifier.weight(1f),
                            )
                            QuietButton(
                                text = if (isUz) "Endi yoʻq" else "Уже нет",
                                onClick = {
                                    votedValue = -1
                                    onVoteMobile(camera, -1)
                                },
                                textColor = colors.danger,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = colors.hairline)

            // Главные действия: Маршрут сюда + Скрыть / Удалить
            PrimaryButton(
                text = if (isUz) "Bu yerga yoʻnalish" else "Маршрут сюда",
                onClick = {
                    onRouteHere(camera)
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            )

            if (isCustom) {
                SecondaryButton(
                    text = if (isUz) "Oʻz kameramni oʻchirish" else "Удалить свою камеру",
                    onClick = {
                        onDeleteCustomCamera(camera)
                        onDismiss()
                    },
                    destructive = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                QuietButton(
                    text = if (isUz) "Kamerani xaritadan yashirish" else "Скрыть камеру",
                    onClick = {
                        onHideCamera(camera)
                        onDismiss()
                    },
                    textColor = colors.danger,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun DetailFactChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = colors.quietFill,
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = label,
                style = RadarTypography.caption,
                color = colors.textSecondary,
                maxLines = 1,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ==================== 2. NearbyCamerasSheet ====================

/** Список 25 ближайших камер, отсортированных по расстоянию; нажатие фокусирует карту. */
@Composable
fun NearbyCamerasSheet(
    cameras: List<Camera>,
    origin: GeoPoint,
    isUz: Boolean,
    onSelectCamera: (Camera) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"
    val ranked = remember(cameras, origin.lat, origin.lon) {
        cameras.map { cam -> cam to GeoMath.fastDistance(origin, cam.coordinate) }
            .sortedBy { it.second }
            .take(NEARBY_CAMERAS_LIMIT)
    }

    RadarModalSheet(onDismiss = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SheetHeader(
                title = if (isUz) "Yaqin kameralar" else "Ближайшие камеры",
                subtitle = if (isUz) "Eng yaqin ${ranked.size} ta" else "Ближайшие ${ranked.size}",
                onClose = onDismiss,
            )
            if (ranked.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isUz) "Yaqin atrofda kameralar topilmadi" else "Поблизости камер не найдено",
                        style = RadarTypography.body,
                        color = colors.textSecondary,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 440.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                ) {
                    items(ranked, key = { it.first.id }) { (cam, dist) ->
                        CameraListRow(
                            camera = cam,
                            distanceText = RadarFormatting.distance(dist, lang),
                            lang = lang,
                            onClick = { onSelectCamera(cam) },
                        )
                    }
                }
            }
        }
    }
}

// ==================== 3. RouteCamerasSheet ====================

/** Список камер вдоль активного или просматриваемого маршрута с количеством и фокусом по клику. */
@Composable
fun RouteCamerasSheet(
    entries: List<RouteCameraEntry>,
    currentAlongMeters: Double,
    isUz: Boolean,
    onSelectCamera: (Camera) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"
    val upcoming = remember(entries, currentAlongMeters) {
        entries.filter { it.alongMeters >= currentAlongMeters - AppConfig.ROUTE_PASSED_TOLERANCE_METERS }
            .ifEmpty { entries }
    }

    RadarModalSheet(onDismiss = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SheetHeader(
                title = if (isUz) "Yoʻldagi kameralar" else "Камеры на пути",
                subtitle = if (isUz) "Jami: ${entries.size}" else "Всего на маршруте: ${entries.size}",
                onClose = onDismiss,
            )
            if (upcoming.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isUz) "Bu yoʻnalishda kameralar yoʻq" else "На этом маршруте камер нет",
                        style = RadarTypography.body,
                        color = colors.success,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 440.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                ) {
                    items(upcoming, key = { it.camera.id }) { entry ->
                        val ahead = (entry.alongMeters - currentAlongMeters).coerceAtLeast(0.0)
                        val distLabel = if (currentAlongMeters > 0.0) {
                            if (isUz) "${RadarFormatting.distance(ahead, lang)} dan keyin"
                            else "через ${RadarFormatting.distance(ahead, lang)}"
                        } else {
                            RadarFormatting.distance(entry.alongMeters, lang)
                        }
                        CameraListRow(
                            camera = entry.camera,
                            distanceText = distLabel,
                            lang = lang,
                            onClick = { onSelectCamera(entry.camera) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraListRow(
    camera: Camera,
    distanceText: String,
    lang: String,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CameraCoinIcon(type = camera.kind, size = 38.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = RadarFormatting.cameraTypeTitle(camera.kind, lang),
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val loc = camera.displayTitle.ifBlank { camera.subtitle }
            if (loc.isNotBlank()) {
                Text(
                    text = loc,
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            text = distanceText,
            style = RadarTypography.bodyMedium,
            color = colors.accent,
            maxLines = 1,
        )
    }
}

// ==================== 4. MapLayersSheet ====================

/** Настройки слоёв карты, фильтра камер, темы оформления и перехода к легенде пробок. */
@Composable
fun MapLayersSheet(
    appState: AppSettingsState,
    isUz: Boolean,
    onToggleTraffic: (Boolean) -> Unit,
    onTogglePlaces: (Boolean) -> Unit,
    onToggleBuildings3d: (Boolean) -> Unit,
    onToggleDrive3d: (Boolean) -> Unit,
    onSelectCameraFilter: (CameraFilter) -> Unit,
    onSelectAppearance: (MapAppearance) -> Unit,
    onOpenTrafficLegend: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalRadarColors.current

    RadarModalSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SheetHeader(
                title = if (isUz) "Xarita qatlamlari" else "Слои карты",
                onClose = onDismiss,
            )

            SettingsToggleRow(
                title = if (isUz) "Tirbandlik" else "Пробки",
                subtitle = if (isUz) "Yoʻllardagi jonli harakat" else "Живая загрузка дорог",
                checked = appState.trafficLayerEnabled,
                onCheckedChange = onToggleTraffic,
            )
            SettingsToggleRow(
                title = if (isUz) "Joylar va obyektlar" else "Места и объекты",
                subtitle = if (isUz) "AYOQSH, AGTKSh va muhim nuqtalar" else "АЗС, АГНКС и ориентиры на карте",
                checked = appState.placesLayerEnabled,
                onCheckedChange = onTogglePlaces,
            )
            SettingsToggleRow(
                title = if (isUz) "3D binolar" else "3D-здания",
                checked = appState.buildingsLayerEnabled,
                onCheckedChange = onToggleBuildings3d,
            )
            SettingsToggleRow(
                title = if (isUz) "Safarda 3D rejim" else "3D-режим в поездке",
                subtitle = if (isUz) "Qiya kamera va hajmli yoʻl" else "Наклон камеры и объёмный асфальт",
                checked = appState.drive3DEnabled,
                onCheckedChange = onToggleDrive3d,
            )

            HorizontalDivider(color = colors.hairline, modifier = Modifier.padding(vertical = 6.dp))

            // Фильтр камер
            Text(
                text = if (isUz) "Xaritadagi kameralar" else "Фильтр камер",
                style = RadarTypography.caption,
                color = colors.textSecondary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ChoiceChipPill(
                    label = if (isUz) "Barchasi" else "Все",
                    selected = appState.cameraFilter == CameraFilter.ALL,
                    onClick = { onSelectCameraFilter(CameraFilter.ALL) },
                    modifier = Modifier.weight(1f),
                )
                ChoiceChipPill(
                    label = if (isUz) "Kameralar" else "Камеры",
                    selected = appState.cameraFilter == CameraFilter.CAMERAS,
                    onClick = { onSelectCameraFilter(CameraFilter.CAMERAS) },
                    modifier = Modifier.weight(1f),
                )
                ChoiceChipPill(
                    label = if (isUz) "Radarlar" else "Радары",
                    selected = appState.cameraFilter == CameraFilter.RADARS,
                    onClick = { onSelectCameraFilter(CameraFilter.RADARS) },
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(6.dp))

            // Тема карты (Авто / Светлая / Тёмная)
            Text(
                text = if (isUz) "Xarita koʻrinishi" else "Тема карты",
                style = RadarTypography.caption,
                color = colors.textSecondary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ChoiceChipPill(
                    label = if (isUz) "Avto" else "Авто",
                    selected = appState.mapAppearance == MapAppearance.AUTO,
                    onClick = { onSelectAppearance(MapAppearance.AUTO) },
                    modifier = Modifier.weight(1f),
                )
                ChoiceChipPill(
                    label = if (isUz) "Yorugʻ" else "Светлая",
                    selected = appState.mapAppearance == MapAppearance.LIGHT,
                    onClick = { onSelectAppearance(MapAppearance.LIGHT) },
                    modifier = Modifier.weight(1f),
                )
                ChoiceChipPill(
                    label = if (isUz) "Qorongʻi" else "Тёмная",
                    selected = appState.mapAppearance == MapAppearance.DARK,
                    onClick = { onSelectAppearance(MapAppearance.DARK) },
                    modifier = Modifier.weight(1f),
                )
            }

            HorizontalDivider(color = colors.hairline, modifier = Modifier.padding(vertical = 6.dp))

            SettingsRow(
                title = if (isUz) "Tirbandlik belgilari" else "Обозначения пробок",
                subtitle = if (isUz) "Ranglar nimani anglatadi" else "Что означают цвета линий на дорогах",
                onClick = onOpenTrafficLegend,
            )
        }
    }
}

// ==================== 5. TrafficLegendSheet ====================

/** Легенда цветов живых и обычных пробок (палитра «Сигнал»). */
@Composable
fun TrafficLegendSheet(
    isDark: Boolean,
    isUz: Boolean,
    onDismiss: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val freeLive = if (isDark) TrafficLegendColors.FreeNight else TrafficLegendColors.FreeDay
    val slowLive = if (isDark) TrafficLegendColors.SlowNight else TrafficLegendColors.SlowDay
    val jamLive = if (isDark) TrafficLegendColors.JamNight else TrafficLegendColors.JamDay
    val standLive = if (isDark) TrafficLegendColors.StandNight else TrafficLegendColors.StandDay

    val freeUsual = if (isDark) TrafficLegendColors.UsualFreeNight else TrafficLegendColors.UsualFreeDay
    val slowUsual = if (isDark) TrafficLegendColors.UsualSlowNight else TrafficLegendColors.UsualSlowDay
    val jamUsual = if (isDark) TrafficLegendColors.UsualJamNight else TrafficLegendColors.UsualJamDay
    val standUsual = if (isDark) TrafficLegendColors.UsualStandNight else TrafficLegendColors.UsualStandDay

    RadarModalSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeader(
                title = if (isUz) "Tirbandlik belgilari" else "Обозначения пробок",
                subtitle = if (isUz) "Jonli va odatiy harakat ranglari" else "Цвета живых и обычных пробок",
                onClose = onDismiss,
            )

            Text(
                text = if (isUz) "Hozirgi harakat" else "Сейчас на дорогах",
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
            )
            LegendSwatchRow(
                color = freeLive,
                title = if (isUz) "Erkin" else "Свободно",
                subtitle = if (isUz) "Harakat toʻsiqsiz, odatiy tezlik" else "Дорога свободна, движение без задержек",
            )
            LegendSwatchRow(
                color = slowLive,
                title = if (isUz) "Sekinlashuv" else "Затруднение",
                subtitle = if (isUz) "Zich oqim, tezlik pasaygan" else "Плотный поток, скорость ниже обычной",
            )
            LegendSwatchRow(
                color = jamLive,
                title = if (isUz) "Tirbandlik" else "Пробка",
                subtitle = if (isUz) "Uzoq toʻxtab qolish va sekin siljish" else "Сильная задержка, поток почти стоит",
            )
            LegendSwatchRow(
                color = standLive,
                title = if (isUz) "Turib qolgan" else "Стоит намертво",
                subtitle = if (isUz) "Harakat deyarli yoʻq" else "Движение практически остановлено",
            )

            HorizontalDivider(color = colors.hairline)

            Text(
                text = if (isUz) "Odatiy tirbandlik" else "Обычные пробки",
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
            )
            Text(
                text = if (isUz) {
                    "Jonli maʼlumot boʻlmagan koʻchalarda shu soat uchun odatiy holat yumshoqroq ranglarda koʻrsatiladi."
                } else {
                    "На участках без свежих замеров показывается типичная картина для этого часа — приглушёнными линиями."
                },
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                UsualSwatchPill(freeUsual, if (isUz) "Erkin" else "Свободно", Modifier.weight(1f))
                UsualSwatchPill(slowUsual, if (isUz) "Sekin" else "Медленно", Modifier.weight(1f))
                UsualSwatchPill(jamUsual, if (isUz) "Tirband" else "Пробка", Modifier.weight(1f))
                UsualSwatchPill(standUsual, if (isUz) "Turibdi" else "Стоит", Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun LegendSwatchRow(
    color: Color,
    title: String,
    subtitle: String,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .width(34.dp)
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(color),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = RadarTypography.bodyMedium, color = colors.textPrimary)
            Text(text = subtitle, style = RadarTypography.caption, color = colors.textSecondary)
        }
    }
}

@Composable
private fun UsualSwatchPill(
    color: Color,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(color),
        )
        Text(
            text = label,
            style = RadarTypography.caption,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ==================== 6. MapPointSheet (долгое нажатие по карте) ====================

/** Действия по долгому нажатию на произвольную точку карты. */
@Composable
fun MapPointSheet(
    point: GeoPoint,
    userPosition: GeoPoint?,
    isUz: Boolean,
    onRouteHere: (GeoPoint) -> Unit,
    onAddCustomCamera: (GeoPoint) -> Unit,
    onSaveHome: (GeoPoint) -> Unit,
    onSaveWork: (GeoPoint) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"
    val coordLabel = String.format(Locale.US, "%.5f, %.5f", point.lat, point.lon)
    val distSubtitle = userPosition?.let {
        val d = RadarFormatting.distance(GeoMath.fastDistance(it, point), lang)
        if (isUz) "$coordLabel · sizdan $d" else "$coordLabel · $d от вас"
    } ?: coordLabel

    RadarModalSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SheetHeader(
                title = if (isUz) "Xaritadagi nuqta" else "Точка на карте",
                subtitle = distSubtitle,
                onClose = onDismiss,
            )

            PrimaryButton(
                text = if (isUz) "Bu yerga yoʻnalish" else "Маршрут сюда",
                onClick = {
                    onRouteHere(point)
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            )

            SecondaryButton(
                text = if (isUz) "Oʻz kameramni qoʻshish" else "Добавить свою камеру",
                onClick = {
                    onAddCustomCamera(point)
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            )

            HorizontalDivider(color = colors.hairline, modifier = Modifier.padding(vertical = 2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuietButton(
                    text = if (isUz) "Uy deb saqlash" else "Сохранить как Дом",
                    onClick = {
                        onSaveHome(point)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                )
                QuietButton(
                    text = if (isUz) "Ish deb saqlash" else "Сохранить как Работу",
                    onClick = {
                        onSaveWork(point)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private const val NEARBY_CAMERAS_LIMIT = 25
