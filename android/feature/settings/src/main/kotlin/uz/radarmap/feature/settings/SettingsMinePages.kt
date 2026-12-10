package uz.radarmap.feature.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import uz.radarmap.data.AppSettings
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.FineStore
import uz.radarmap.data.PlaceSlot
import uz.radarmap.data.SecretStore
import uz.radarmap.data.Storage
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.data.VehicleEnergy
import uz.radarmap.designsystem.EmptyState
import uz.radarmap.designsystem.FormNote
import uz.radarmap.designsystem.IconBadge
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.InlineNavBar
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.PillButton
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.SettingsExplainer
import uz.radarmap.designsystem.SettingsToggleRow
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.FamilyRecipient
import uz.radarmap.domain.MaintenanceItem
import uz.radarmap.network.TelemetryAndShareService
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

private const val MAX_FAMILY_RECIPIENTS = 5
private const val MAX_DRIVER_NAME_LENGTH = 32
private const val FAMILY_SECRET_PREFIX = "family_w_"

private val FAMILY_EMOJIS = listOf("👩‍🦳", "👨‍🦳", "👩", "👨", "👧", "👦", "👵", "👴", "❤️", "🏠")

// ============================================================================
// 6. Дом и работа (1:1 с PlacesSettingsPage в SettingsMinePages.swift)
// ============================================================================

@Composable
internal fun PlacesSettingsPage(
    isUz: Boolean,
    backLabel: String,
    appState: AppSettingsState,
    settings: AppSettings,
    userStore: UserPlacesAndCarStore,
    onOpenPlacePicker: (PlaceSlot) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val domainPlaces by userStore.places.collectAsStateWithLifecycle()

    val homeName = appState.homePlace?.name
        ?: domainPlaces.firstOrNull { it.kind == UserPlacesAndCarStore.KIND_HOME }?.title
    val workName = appState.workPlace?.name
        ?: domainPlaces.firstOrNull { it.kind == UserPlacesAndCarStore.KIND_WORK }?.title

    val combinedFavorites = remember(appState.favorites, domainPlaces) {
        val byId = LinkedHashMap<String, Pair<String, String>>()
        for (p in appState.favorites) byId[p.id] = p.name to p.subtitle
        for (p in domainPlaces.filter { it.kind == UserPlacesAndCarStore.KIND_FAVORITE }) {
            byId.putIfAbsent(p.id, p.title to p.subtitle)
        }
        byId.entries.map { Triple(it.key, it.value.first, it.value.second) }
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Uy va ish" else "Дом и работа",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        // Секция «Дом»
        SettingsSection(header = if (isUz) "Uy" else "Дом") {
            RowItem(
                icon = "home",
                iconTint = if (homeName != null) colors.textSecondary else colors.textTertiary,
                iconTone = if (homeName != null) IconTone.ROUTE else null,
                title = homeName ?: (if (isUz) "Belgilanmagan" else "Не задан"),
                titleRegular = true,
                trailingValue = if (homeName == null) (if (isUz) "Belgilash" else "Задать") else null,
                trailingValueColor = colors.accent,
                showChevron = homeName == null,
                trailingContent = if (homeName != null) {
                    {
                        Box(
                            modifier = Modifier
                                .size(RadarRadius.controlSize)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) { onOpenPlacePicker(PlaceSlot.HOME) },
                            contentAlignment = Alignment.Center,
                        ) {
                            RadarUiIcon(name = "pencil", tint = colors.accent, size = 18.dp)
                        }
                    }
                } else null,
                onClick = { onOpenPlacePicker(PlaceSlot.HOME) },
            )
            if (homeName != null) {
                RowDivider(insetStart = 58.dp)
                SettingsDangerRow(
                    title = if (isUz) "Uyni oʻchirish" else "Удалить",
                    onClick = {
                        scope.launch {
                            settings.setPlaceSlot(PlaceSlot.HOME, null)
                            userStore.setHome(null)
                        }
                    },
                )
            }
        }

        // Секция «Работа»
        SettingsSection(
            header = if (isUz) "Ish" else "Работа",
            footer = if (isUz) "Manzil — qidiruv yoki xaritadagi nuqta orqali."
            else "Адрес — поиском или точкой на карте.",
        ) {
            RowItem(
                icon = "work",
                iconTint = if (workName != null) colors.textSecondary else colors.textTertiary,
                iconTone = if (workName != null) IconTone.MONEY else null,
                title = workName ?: (if (isUz) "Belgilanmagan" else "Не задана"),
                titleRegular = true,
                trailingValue = if (workName == null) (if (isUz) "Belgilash" else "Задать") else null,
                trailingValueColor = colors.accent,
                showChevron = workName == null,
                trailingContent = if (workName != null) {
                    {
                        Box(
                            modifier = Modifier
                                .size(RadarRadius.controlSize)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) { onOpenPlacePicker(PlaceSlot.WORK) },
                            contentAlignment = Alignment.Center,
                        ) {
                            RadarUiIcon(name = "pencil", tint = colors.accent, size = 18.dp)
                        }
                    }
                } else null,
                onClick = { onOpenPlacePicker(PlaceSlot.WORK) },
            )
            if (workName != null) {
                RowDivider(insetStart = 58.dp)
                SettingsDangerRow(
                    title = if (isUz) "Ishni oʻchirish" else "Удалить",
                    onClick = {
                        scope.launch {
                            settings.setPlaceSlot(PlaceSlot.WORK, null)
                            userStore.setWork(null)
                        }
                    },
                )
            }
        }

        // Избранные места (если есть)
        if (combinedFavorites.isNotEmpty()) {
            SettingsSection(header = if (isUz) "Tanlanganlar" else "Избранное") {
                combinedFavorites.forEachIndexed { idx, (id, name, subtitle) ->
                    if (idx > 0) RowDivider(insetStart = 16.dp)
                    RowItem(
                        title = name,
                        subtitle = subtitle.takeIf { it.isNotBlank() },
                        titleRegular = true,
                        showChevron = false,
                        trailingContent = {
                            Box(
                                modifier = Modifier
                                    .size(RadarRadius.controlSize)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) {
                                        scope.launch {
                                            settings.setFavorites(appState.favorites.filterNot { it.id == id })
                                            userStore.removePlace(id)
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                RadarUiIcon(name = "trash", tint = colors.danger, size = 18.dp)
                            }
                        },
                    )
                }
            }
        }
    }
}

// ============================================================================
// 7. Машина + VehicleTypeSheet + MaintenancePage (1:1 с EnergySettingsPage.swift)
// ============================================================================

@Composable
internal fun EnergySettingsPage(
    isUz: Boolean,
    backLabel: String,
    appState: AppSettingsState,
    settings: AppSettings,
    fineStore: FineStore,
    userStore: UserPlacesAndCarStore,
    onOpenMaintenance: () -> Unit,
    onOpenFines: (() -> Unit)?,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val maintenance by userStore.maintenanceItems.collectAsStateWithLifecycle()
    val fines by fineStore.fines.collectAsStateWithLifecycle()

    var showVehicleTypeSheet by remember { mutableStateOf(false) }
    var plateDraft by remember(appState.licensePlate) { mutableStateOf(appState.licensePlate) }
    var plateCopied by remember { mutableStateOf(false) }

    if (showVehicleTypeSheet) {
        BackHandler { showVehicleTypeSheet = false }
        VehicleTypeSheet(
            isUz = isUz,
            selected = appState.vehicleEnergy,
            onSelect = { energy -> scope.launch { settings.setVehicleEnergy(energy) } },
            onDismiss = { showVehicleTypeSheet = false },
        )
        return
    }

    val normalizedPlate = remember(plateDraft) { normalizeUzPlate(plateDraft) }
    val unpaidFinesCount = remember(fines) { fines.count { !it.isPaid } }
    val maintenanceSummary = remember(maintenance, isUz) {
        if (maintenance.isEmpty()) {
            if (isUz) "Moy, sugʻurta va texnik koʻrik eslatmalari" else "Масло, ОСАГО и техосмотр"
        } else {
            if (isUz) "${maintenance.size} ta kuzatuvda" else "Отслеживается пунктов: ${maintenance.size}"
        }
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Mashina" else "Машина",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        // Секция 1: Тип машины + Обслуживание
        SettingsSection {
            RowItem(
                icon = vehicleEnergyIcon(appState.vehicleEnergy),
                iconTint = colors.textSecondary,
                iconTone = IconTone.ofFuel(appState.vehicleEnergy.name),
                title = if (isUz) "Mashina turi" else "Тип машины",
                titleRegular = true,
                trailingValue = vehicleEnergyLabel(appState.vehicleEnergy, isUz),
                showChevron = true,
                onClick = { showVehicleTypeSheet = true },
            )
            RowDivider(insetStart = 16.dp)
            RowItem(
                title = if (isUz) "Texnik xizmat" else "Обслуживание",
                subtitle = maintenanceSummary,
                titleRegular = true,
                showChevron = true,
                onClick = onOpenMaintenance,
            )
        }

        // Секция 2: Штрафы (Госномер + Проверить на портале + опционально Мои штрафы)
        SettingsSection(
            header = if (isUz) "Jarimalar" else "Штрафы",
            footer = if (isUz) "Raqam faqat telefonda saqlanadi; jarimalarni portal koʻrsatadi."
            else "Номер хранится только на телефоне; штрафы показывает портал.",
        ) {
            SettingsLabeledInputRow(
                label = if (isUz) "Davlat raqami" else "Госномер",
                value = plateDraft,
                placeholder = "01 A 123 BC",
                onValueChange = { raw ->
                    plateDraft = raw.uppercase(Locale.US).take(14)
                    plateCopied = false
                    scope.launch { settings.setLicensePlate(plateDraft) }
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        normalizedPlate?.let { norm ->
                            val formatted = formatUzPlate(norm)
                            plateDraft = formatted
                            scope.launch { settings.setLicensePlate(formatted) }
                        }
                    },
                ),
            )
            if (plateDraft.isNotBlank() && normalizedPlate == null) {
                RowDivider(insetStart = 16.dp)
                FormNote(
                    text = if (isUz) "Oʻzbekiston raqamiga oʻxshamaydi — harf va raqamlarni tekshiring."
                    else "Не похоже на номер Узбекистана — проверьте буквы и цифры.",
                    icon = "exclamationCircle",
                    iconTint = colors.warning,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
            RowDivider(insetStart = 16.dp)
            SettingsExternalRow(
                title = if (isUz) "Portalda tekshirish" else "Проверить на портале",
                caption = if (plateCopied) {
                    if (isUz) "Raqam nusxalandi — portalga joylang." else "Номер скопирован — вставьте его на портале."
                } else null,
                onClick = {
                    if (normalizedPlate != null) {
                        val formatted = formatUzPlate(normalizedPlate)
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("plate", formatted))
                        plateCopied = true
                    }
                    openExternalUrl(context, AppConfig.FINE_CHECK_URL)
                },
            )
            if (onOpenFines != null) {
                RowDivider(insetStart = 16.dp)
                RowItem(
                    title = if (isUz) "Mening jarimalarim" else "Мои штрафы",
                    titleRegular = true,
                    trailingValue = if (unpaidFinesCount > 0) {
                        if (isUz) "toʻlanmagan: $unpaidFinesCount" else "не оплачено: $unpaidFinesCount"
                    } else null,
                    showChevron = true,
                    onClick = onOpenFines,
                )
            }
        }

        // Секция 3: Автодневник
        SettingsSection(
            header = if (isUz) "Avtokundalik" else "Автодневник",
            footer = if (!appState.carLogEnabled) {
                if (isUz) "Oʻchirsangiz ham yozuvlar telefonda saqlanib qoladi."
                else "Выключите — записи останутся на телефоне."
            } else null,
        ) {
            SettingsToggleRow(
                title = if (isUz) "Avtokundalik yuritish" else "Вести автодневник",
                subtitle = if (isUz) "zapravkalar jurnali va haqiqiy sarf" else "журнал заправок и расход по факту",
                checked = appState.carLogEnabled,
                onCheckedChange = { v -> scope.launch { settings.setCarLogEnabled(v) } },
            )
        }
    }
}

/**
 * Лист выбора типа машины 1:1 с `VehicleTypeSheet` (`EnergyChoiceEditors.swift`):
 * 6 вариантов с `IconBadge(30dp)`, подписью «в «Куда» — …» и галочкой `check`.
 */
@Composable
internal fun VehicleTypeSheet(
    isUz: Boolean,
    selected: VehicleEnergy,
    onSelect: (VehicleEnergy) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val scrollState = rememberScrollState()
    val isScrolled by remember { derivedStateOf { scrollState.value > 0 } }
    val dividerAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 1f else 0f,
        label = "vehicleTypeNavDividerAlpha",
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        InlineNavBar(
            title = if (isUz) "Mashina turi" else "Тип машины",
            trailingLabel = if (isUz) "Tayyor" else "Готово",
            onTrailing = onDismiss,
        )
        HorizontalDivider(
            thickness = 0.75.dp,
            color = colors.stroke,
            modifier = Modifier.graphicsLayer { alpha = dividerAlpha },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SettingsSection {
                VehicleEnergy.entries.forEachIndexed { idx, energy ->
                    if (idx > 0) RowDivider(insetStart = 58.dp)
                    SettingsChoiceRow(
                        title = vehicleEnergyLabel(energy, isUz),
                        caption = vehicleEnergyCaption(energy, isUz),
                        icon = vehicleEnergyIcon(energy),
                        iconTone = IconTone.ofFuel(energy.name),
                        selected = energy == selected,
                        onClick = { onSelect(energy) },
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun vehicleEnergyCaption(energy: VehicleEnergy, isUz: Boolean): String = when (energy) {
    VehicleEnergy.FUEL -> if (isUz) "«Qayerga»da — AYOQSh" else "в «Куда» — АЗС"
    VehicleEnergy.CNG -> if (isUz) "«Qayerga»da — AGTKSh va AYOQSh" else "в «Куда» — АГНКС и АЗС"
    VehicleEnergy.LPG -> if (isUz) "«Qayerga»da — propan va AYOQSh" else "в «Куда» — пропан и АЗС"
    VehicleEnergy.HEV -> if (isUz) "«Qayerga»da — AYOQSh" else "в «Куда» — АЗС"
    VehicleEnergy.HYBRID -> if (isUz) "«Qayerga»da — zaryadkalar va AYOQSh" else "в «Куда» — зарядки и АЗС"
    VehicleEnergy.ELECTRIC -> if (isUz) "«Qayerga»da — zaryadkalar" else "в «Куда» — зарядки"
}

private val UZ_PLATE_REGEX = Regex("^\\d{2}([A-Z]\\d{3}[A-Z]{2}|\\d{3}[A-Z]{3})$")

private fun normalizeUzPlate(raw: String): String? {
    val cyrToLat = mapOf(
        'А' to 'A', 'В' to 'B', 'Е' to 'E', 'К' to 'K', 'М' to 'M',
        'Н' to 'H', 'О' to 'O', 'Р' to 'P', 'С' to 'C', 'Т' to 'T',
        'У' to 'Y', 'Х' to 'X',
    )
    val cleaned = buildString {
        for (ch in raw.uppercase(Locale.US)) {
            val mapped = cyrToLat[ch] ?: ch
            if (mapped in '0'..'9' || mapped in 'A'..'Z') append(mapped)
        }
    }
    return cleaned.takeIf { UZ_PLATE_REGEX.matches(it) }
}

private fun formatUzPlate(norm: String): String =
    if (norm.length == 8 && norm[2].isLetter()) {
        "${norm.substring(0, 2)} ${norm[2]} ${norm.substring(3, 6)} ${norm.substring(6, 8)}"
    } else if (norm.length == 8) {
        "${norm.substring(0, 2)} ${norm.substring(2, 5)} ${norm.substring(5, 8)}"
    } else norm

/**
 * Подстраница «Обслуживание» (регламент ТО и документы, 31D).
 */
@Composable
internal fun MaintenancePage(
    isUz: Boolean,
    backLabel: String,
    userStore: UserPlacesAndCarStore,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val items by userStore.maintenanceItems.collectAsStateWithLifecycle()
    val lang = if (isUz) "uz" else "ru"
    val zone = remember { ZoneId.systemDefault() }

    var newTitle by remember { mutableStateOf("") }
    var newKm by remember { mutableStateOf("") }
    var newDays by remember { mutableStateOf("") }

    SettingsSubPageScaffold(
        title = if (isUz) "Texnik xizmat" else "Обслуживание",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        if (items.isEmpty()) {
            EmptyState(
                icon = "carRepair",
                iconTone = IconTone.MONEY,
                title = if (isUz) "Eslatmalar yoʻq" else "Пунктов ТО пока нет",
                message = if (isUz) "Moy almashtirish, OSAGO yoki texnik koʻrikni quyidan qoʻshing."
                else "Добавьте замену масла, ОСАГО или техосмотр ниже.",
                inCard = false,
            )
        } else {
            SettingsSection(header = if (isUz) "Mashina va hujjatlar" else "Машина и документы") {
                items.forEachIndexed { idx, item ->
                    if (idx > 0) RowDivider(insetStart = 58.dp)
                    val ivKm = item.intervalKm
                    val ivDays = item.intervalDays
                    val doneAt = item.lastDoneEpochSec
                    val meta = buildList {
                        if (ivKm != null) add("${RadarFormatting.formatInt(ivKm.toLong(), lang)} ${if (isUz) "km" else "км"}")
                        if (ivDays != null) add("$ivDays ${if (isUz) "kun" else "дн."}")
                        if (doneAt != null) {
                            val dateStr = RadarFormatting.shortDate(doneAt, lang, zone)
                            add(if (isUz) "Bajarildi: $dateStr" else "Сделано: $dateStr")
                        }
                    }.joinToString(" · ")

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            // Тон — группа «деньги и обслуживание» (IconTone.MONEY); срочность передаёт текст/статус, НЕ красный значок.
                            IconBadge(
                                icon = "carRepair",
                                size = 30.dp,
                                tone = IconTone.MONEY,
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = item.title,
                                    style = RadarTypography.bodyMedium,
                                    color = colors.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (meta.isNotEmpty()) {
                                    Text(
                                        text = meta,
                                        style = RadarTypography.caption,
                                        color = colors.textSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .size(RadarRadius.controlSize)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) {
                                        scope.launch { userStore.removeMaintenance(item.id) }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                RadarUiIcon(name = "trash", tint = colors.danger, size = 18.dp)
                            }
                        }
                        PillButton(
                            text = if (isUz) "Bugun bajarildi" else "Выполнено сегодня",
                            icon = "check",
                            modifier = Modifier.padding(start = 42.dp),
                            onClick = {
                                val nowSec = System.currentTimeMillis() / 1000.0
                                scope.launch {
                                    userStore.addOrUpdateMaintenance(item.copy(lastDoneEpochSec = nowSec))
                                }
                            },
                        )
                    }
                }
            }
        }

        // Добавление нового пункта ТО
        SettingsSection(
            header = if (isUz) "Yangi eslatma qoʻshish" else "Добавить пункт",
            footer = if (isUz) "Barcha maʼlumotlar faqat telefoningizda saqlanadi."
            else "Всё хранится только на телефоне.",
        ) {
            SettingsLabeledInputRow(
                label = if (isUz) "Nomi" else "Название",
                value = newTitle,
                placeholder = if (isUz) "Moy almashtirish" else "Замена масла",
                onValueChange = { newTitle = it.take(64) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            RowDivider(insetStart = 16.dp)
            SettingsLabeledInputRow(
                label = if (isUz) "Interval, km" else "Интервал, км",
                value = newKm,
                placeholder = "8 000",
                onValueChange = { newKm = it.filter(Char::isDigit).take(6) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            RowDivider(insetStart = 16.dp)
            SettingsLabeledInputRow(
                label = if (isUz) "Interval, kun" else "Интервал, дн.",
                value = newDays,
                placeholder = "365",
                onValueChange = { newDays = it.filter(Char::isDigit).take(4) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            RowDivider(insetStart = 16.dp)
            SettingsActionRow(
                title = if (isUz) "Qoʻshish" else "Добавить",
                enabled = newTitle.isNotBlank(),
                onClick = {
                    val clean = newTitle.trim()
                    if (clean.isNotEmpty()) {
                        val item = MaintenanceItem(
                            id = UUID.randomUUID().toString(),
                            title = clean,
                            intervalKm = newKm.toIntOrNull(),
                            intervalDays = newDays.toIntOrNull(),
                            lastDoneEpochSec = System.currentTimeMillis() / 1000.0,
                        )
                        scope.launch { userStore.addOrUpdateMaintenance(item) }
                        newTitle = ""
                        newKm = ""
                        newDays = ""
                    }
                },
            )
        }
    }
}

// ============================================================================
// 8. Близкие видят прибытие + FamilyAvatar + FamilyRecipientPage (1:1 с iOS)
// ============================================================================

@Composable
internal fun FamilyShareSettingsPage(
    isUz: Boolean,
    backLabel: String,
    appState: AppSettingsState,
    settings: AppSettings,
    storage: Storage,
    secretStore: SecretStore,
    userStore: UserPlacesAndCarStore,
    onOpenRecipient: (String) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }
    val recipients by userStore.familyRecipients.collectAsStateWithLifecycle()

    var driverNameDraft by remember(appState.driverName) { mutableStateOf(appState.driverName) }
    var pauseUntilSec by remember { mutableLongStateOf(0L) }
    val sentMap = remember { mutableStateMapOf<String, Long?>() }
    var showAddDialog by remember { mutableStateOf(false) }
    var newNameDraft by remember { mutableStateOf("") }

    LaunchedEffect(recipients) {
        pauseUntilSec = storage.getOrDefault(SettingsStorageKeys.FAMILY_PAUSE_UNTIL, 0L)
        for (r in recipients) {
            sentMap[r.id] = storage.get(SettingsStorageKeys.familyLinkSentKey(r.id))
        }
    }

    val isPaused = pauseUntilSec > (System.currentTimeMillis() / 1000L)

    SettingsSubPageScaffold(
        title = if (isUz) "Yaqinlar yetib borishni koʻradi" else "Близкие видят прибытие",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        if (recipients.isEmpty()) {
            EmptyState(
                icon = "person2",
                iconTone = IconTone.ROUTE,
                title = if (isUz) "Hozircha yaqinlar yoʻq" else "Близких пока нет",
                message = if (isUz) "Havola orqali uyga qachon yetib borishingiz koʻrinadi."
                else "По ссылке видно, когда вы будете дома.",
                actionTitle = if (isUz) "Yaqin kishi qoʻshish" else "Добавить близкого",
                onAction = {
                    newNameDraft = ""
                    showAddDialog = true
                },
                inCard = false,
            )
        } else {
            val canAdd = recipients.size < MAX_FAMILY_RECIPIENTS
            SettingsSection(
                header = if (isUz) "Kim koʻradi" else "Кто видит",
                footer = if (!canAdd) {
                    if (isUz) "Allaqachon besh kishi — koʻproq qoʻshib boʻlmaydi."
                    else "Уже пятеро — больше нельзя."
                } else null,
            ) {
                recipients.forEachIndexed { idx, recipient ->
                    if (idx > 0) RowDivider(insetStart = 68.dp)
                    val sentAt = sentMap[recipient.id]
                    val modeText = if (recipient.everyTrip) {
                        if (isUz) "Har bir safar" else "Каждая поездка"
                    } else {
                        if (isUz) "Uyga ketganda" else "Когда еду домой"
                    }
                    val statusText = when {
                        !recipient.enabled -> if (isUz) "Oʻchirilgan" else "Выключено"
                        sentAt == null -> if (isUz) "Havola hali yuborilmagan" else "Ссылка ещё не отправлена"
                        isPaused -> if (isUz) "$modeText · ertagacha pauza" else "$modeText · пауза до завтра"
                        else -> modeText
                    }
                    val statusColor = when {
                        recipient.enabled && sentAt == null -> colors.warning
                        recipient.enabled && !isPaused && sentAt != null -> colors.success
                        else -> colors.textSecondary
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 60.dp)
                            .clickable(role = Role.Button) { onOpenRecipient(recipient.id) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        FamilyAvatar(recipient = recipient, size = 40.dp)
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = recipient.name,
                                style = RadarTypography.bodyMedium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = statusText,
                                style = RadarTypography.caption,
                                color = statusColor,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        RadarUiIcon(name = "chevronRight", tint = colors.textTertiary, size = 13.dp, strokeScale = 1.2f)
                    }
                }
                if (canAdd) {
                    RowDivider(insetStart = 16.dp)
                    SettingsActionRow(
                        title = if (isUz) "Yaqin kishi qoʻshish" else "Добавить близкого",
                        onClick = {
                            newNameDraft = ""
                            showAddDialog = true
                        },
                    )
                }
            }
        }

        // Секция «Для всех близких»
        SettingsSection(
            header = if (isUz) "Barcha yaqinlar uchun" else "Для всех близких",
            footer = if (isPaused) {
                if (isUz) "Ertagacha safarlaringizni hech kim koʻrmaydi." else "До завтра поездок не видит никто."
            } else {
                if (isUz) "Boʻsh boʻlsa — «Haydovchi»." else "Пусто — «Водитель»."
            },
        ) {
            SettingsLabeledInputRow(
                label = if (isUz) "Ismingiz" else "Ваше имя",
                value = driverNameDraft,
                placeholder = if (isUz) "Haydovchi" else "Водитель",
                onValueChange = { v ->
                    driverNameDraft = v.take(MAX_DRIVER_NAME_LENGTH)
                    scope.launch { settings.setDriverName(driverNameDraft) }
                },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            )
            if (recipients.isNotEmpty()) {
                RowDivider(insetStart = 16.dp)
                SettingsActionRow(
                    title = if (isPaused) {
                        if (isUz) "Pauzani olish" else "Снять паузу"
                    } else {
                        if (isUz) "Ertagacha pauza" else "Пауза до завтра"
                    },
                    onClick = {
                        scope.launch {
                            if (isPaused) {
                                storage.remove(SettingsStorageKeys.FAMILY_PAUSE_UNTIL)
                                pauseUntilSec = 0L
                            } else {
                                val tomorrowStart = LocalDate.now(zone)
                                    .plusDays(1)
                                    .atStartOfDay(zone)
                                    .toEpochSecond()
                                storage.set(SettingsStorageKeys.FAMILY_PAUSE_UNTIL, tomorrowStart)
                                pauseUntilSec = tomorrowStart
                            }
                        }
                    },
                )
            }
        }

        SettingsExplainer(
            title = if (isUz) "Bu qanday ishlaydi" else "Как это работает",
            bullets = if (isUz) {
                listOf(
                    "«Uyga ketganda» — ilova uyga ketayotganingizni marshrut manzili, odatiy kuningiz yoki «Uyga ketyapman» tugmasi orqali biladi.",
                    "Yaqiningiz faqat vaqt va «yoʻlda / kechikmoqda / uyda» holatini koʻradi — xarita, nuqta, marshrut va tezlik yoʻq.",
                    "Serverga faqat yetib borish vaqti, holat va ismingiz ketadi; safar tugagach oʻzi oʻchadi.",
                    "Havola doimiy. Begonaga tushib qolsa — shu kishida «Havolani almashtirish»ni bosing.",
                    "Safar vaqtida «Koʻrmoqda» va bir bosishda pauza bor. «Men yoʻlovchiman»da hech kim koʻrmaydi.",
                )
            } else {
                listOf(
                    "«Когда еду домой» — поездку домой приложение узнаёт по цели маршрута, по вашему распорядку или по кнопке «Еду домой» в поездке.",
                    "Близкий видит только время и «в пути / задерживается / дома» — ни карты, ни точки, ни маршрута, ни скорости.",
                    "На сервер уходят время, статус и ваше имя для близких. Хранятся в памяти сервера, пока идёт поездка, и гаснут сами.",
                    "Ссылка постоянная. Ушла не тому — «Сменить ссылку» у этого человека: остальные не заметят.",
                    "В поездке — пауза одним касанием. «Я пассажир» — не видит никто.",
                )
            },
        )
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = colors.surface,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = {
                Text(
                    text = if (isUz) "Uyda kim kutmoqda?" else "Кто ждёт вас дома?",
                    style = RadarTypography.headline,
                    color = colors.textPrimary,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = if (isUz) "Ism faqat sizga koʻrinadi." else "Имя видно только вам.",
                        style = RadarTypography.body,
                        color = colors.textSecondary,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.quietFill),
                    ) {
                        SettingsPlainInputRow(
                            value = newNameDraft,
                            onValueChange = { newNameDraft = it.take(MAX_DRIVER_NAME_LENGTH) },
                            placeholder = if (isUz) "Masalan, «Ona»" else "Например, «Мама»",
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newNameDraft.isNotBlank(),
                    onClick = {
                        val clean = newNameDraft.trim()
                        if (clean.isNotEmpty()) {
                            val recipient = FamilyRecipient(
                                id = UUID.randomUUID().toString(),
                                name = clean,
                                emoji = "",
                                everyTrip = false,
                                enabled = true,
                            )
                            val w = SecretStore.generateWriteKey()
                            secretStore.putSecret(FAMILY_SECRET_PREFIX + recipient.id, w)
                            showAddDialog = false
                            scope.launch {
                                userStore.addOrUpdateFamily(recipient)
                                onOpenRecipient(recipient.id)
                            }
                        }
                    },
                ) {
                    Text(
                        text = if (isUz) "Qoʻshish" else "Добавить",
                        style = RadarTypography.bodyMedium,
                        color = if (newNameDraft.isNotBlank()) colors.accent else colors.textTertiary,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text(
                        text = if (isUz) "Bekor qilish" else "Отмена",
                        style = RadarTypography.body,
                        color = colors.textSecondary,
                    )
                }
            },
        )
    }
}

/**
 * Кружок `40dp` `quietFill` со смайликом или первой буквой имени (1:1 с `FamilyAvatar`).
 */
@Composable
internal fun FamilyAvatar(
    recipient: FamilyRecipient,
    size: Dp = 40.dp,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val density = LocalDensity.current
    val initialFontSize = with(density) { (size * 0.44f).toSp() }
    val emojiFontSize = with(density) { (size * 0.54f).toSp() }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(colors.quietFill),
        contentAlignment = Alignment.Center,
    ) {
        if (recipient.emoji.isBlank()) {
            val initial = recipient.name.trim().take(1).uppercase(Locale.getDefault()).ifEmpty { "?" }
            Text(
                text = initial,
                fontSize = initialFontSize,
                lineHeight = initialFontSize,
                fontWeight = FontWeight.Bold,
                color = colors.accent,
                maxLines = 1,
                softWrap = false,
            )
        } else {
            Text(
                text = recipient.emoji,
                fontSize = emojiFontSize,
                lineHeight = emojiFontSize,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Страница одного близкого 1:1 с `FamilyRecipientPage.swift`:
 * имя, 10-эмодзи пикер `44dp` кружками, режим («Когда еду домой» / «Каждая поездка»),
 * «Отправить ссылку», тумблер «Показывать поездки», «Сменить ссылку», «Убрать».
 */
@Composable
internal fun FamilyRecipientPage(
    recipientId: String,
    backLabel: String,
    isUz: Boolean,
    storage: Storage,
    secretStore: SecretStore,
    userStore: UserPlacesAndCarStore,
    shareService: TelemetryAndShareService,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val recipients by userStore.familyRecipients.collectAsStateWithLifecycle()
    val recipient = recipients.firstOrNull { it.id == recipientId }

    if (recipient == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    val lang = if (isUz) "uz" else "ru"
    var nameDraft by remember(recipient.id, recipient.name) { mutableStateOf(recipient.name) }
    var sentAtEpochSec by remember(recipient.id) { mutableStateOf<Long?>(null) }
    var confirmChangeLink by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }

    LaunchedEffect(recipient.id) {
        sentAtEpochSec = storage.get(SettingsStorageKeys.familyLinkSentKey(recipient.id))
    }

    fun ensureWriteKey(id: String): String {
        val secretKey = FAMILY_SECRET_PREFIX + id
        return secretStore.getSecret(secretKey) ?: SecretStore.generateWriteKey().also { w ->
            secretStore.putSecret(secretKey, w)
        }
    }

    fun shareLink(target: FamilyRecipient) {
        scope.launch {
            val writeKey = ensureWriteKey(target.id)
            val publicToken = SecretStore.derivePublicToken(writeKey)
            val webUrl = "${AppConfig.SYNC_BASE_URL}/api/eta/f/$publicToken"
            val bot = storage.get(Storage.Keys.ETA_BOT_USERNAME) ?: shareService.probeEtaBot()
            val tgLine = bot?.let { "\nTelegram: https://t.me/$it?start=f_$publicToken" }.orEmpty()
            val text = if (isUz) {
                "RadarMap orqali yetib borish vaqtimni kuzating:\n$webUrl$tgLine"
            } else {
                "Следить за моим временем прибытия в RadarMap:\n$webUrl$tgLine"
            }
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            val chooser = Intent.createChooser(
                sendIntent,
                if (isUz) "Havolani yuborish (${target.name})" else "Отправить ссылку (${target.name})",
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(chooser) }.isSuccess) {
                val nowSec = System.currentTimeMillis() / 1000L
                storage.set(SettingsStorageKeys.familyLinkSentKey(target.id), nowSec)
                sentAtEpochSec = nowSec
            }
        }
    }

    fun revokeLink(target: FamilyRecipient, deleteAfter: Boolean) {
        scope.launch {
            val secretKey = FAMILY_SECRET_PREFIX + target.id
            val oldKey = secretStore.getSecret(secretKey)
            if (oldKey != null) {
                val oldToken = SecretStore.derivePublicToken(oldKey)
                runCatching {
                    shareService.pushEta(
                        writeKey = oldKey,
                        publicToken = oldToken,
                        etaEpochSec = null,
                        leftMeters = 0,
                        status = "idle",
                        driverName = null,
                        goingHome = false,
                        revoke = true,
                    )
                }
            }
            if (deleteAfter) {
                secretStore.removeSecret(secretKey)
                storage.remove(SettingsStorageKeys.familyLinkSentKey(target.id))
                userStore.removeFamily(target.id)
                onBack()
            } else {
                val freshKey = SecretStore.generateWriteKey()
                secretStore.putSecret(secretKey, freshKey)
                storage.remove(SettingsStorageKeys.familyLinkSentKey(target.id))
                sentAtEpochSec = null
            }
        }
    }

    val navTitle = "${recipient.emoji} ${recipient.name}".trim()

    SettingsSubPageScaffold(
        title = navTitle,
        backLabel = backLabel,
        onBack = onBack,
    ) {
        // Секция 1: Имя + 10-эмодзи 44dp кружки
        SettingsSection(
            footer = if (isUz) "Ism va smaylik faqat sizga koʻrinadi." else "Имя и смайлик видны только вам.",
        ) {
            SettingsPlainInputRow(
                value = nameDraft,
                onValueChange = { v ->
                    nameDraft = v.take(MAX_DRIVER_NAME_LENGTH)
                    val clean = nameDraft.trim()
                    if (clean.isNotEmpty()) {
                        scope.launch { userStore.addOrUpdateFamily(recipient.copy(name = clean)) }
                    }
                },
                placeholder = if (isUz) "Ism, masalan «Ona»" else "Имя, например «Мама»",
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            )
            RowDivider(insetStart = 16.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (emoji in FAMILY_EMOJIS) {
                    val selected = recipient.emoji == emoji
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(if (selected) colors.quietFill else Color.Transparent)
                            .then(
                                if (selected) Modifier.border(2.dp, colors.accent, CircleShape) else Modifier,
                            )
                            .clickable(role = Role.RadioButton) {
                                val nextEmoji = if (selected) "" else emoji
                                scope.launch { userStore.addOrUpdateFamily(recipient.copy(emoji = nextEmoji)) }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(text = emoji, fontSize = 24.sp)
                    }
                }
            }
        }

        // Секция 2: Когда видит
        SettingsSection(
            header = if (isUz) "Qachon koʻradi" else "Когда видит",
            footer = if (!recipient.everyTrip) {
                if (isUz) "Marshrut manzili Uy boʻlsa, yoʻl «uyga» deb tanilsa yoki «Uyga ketyapman» tugmasi bosilsa."
                else "Когда цель маршрута — Дом, дорога узнана как «домой» или вы нажали «Еду домой»."
            } else {
                if (isUz) "Yangi haydovchining ota-onalari uchun." else "Для родителей начинающего водителя."
            },
        ) {
            SettingsChoiceRow(
                title = if (isUz) "Uyga ketganda" else "Когда еду домой",
                selected = !recipient.everyTrip,
                onClick = { scope.launch { userStore.addOrUpdateFamily(recipient.copy(everyTrip = false)) } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsChoiceRow(
                title = if (isUz) "Har bir safar" else "Каждая поездка",
                selected = recipient.everyTrip,
                onClick = { scope.launch { userStore.addOrUpdateFamily(recipient.copy(everyTrip = true)) } },
            )
            if (recipient.everyTrip) {
                RowDivider(insetStart = 16.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    RadarUiIcon(
                        name = "warningTriangle",
                        tint = colors.warning,
                        size = 18.dp,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                    Text(
                        text = if (isUz) {
                            "${recipient.name} har bir safaringizni — ishga, doʻkonga, doʻstlaringizga — koʻradi: yetib borish vaqti va «yoʻlda / yetib bordi». Xarita va manzillar koʻrinmaydi."
                        } else {
                            "${recipient.name} будет видеть каждую вашу поездку — на работу, в магазин, к друзьям: время прибытия и «в пути / на месте». Карта и адреса не видны."
                        },
                        style = RadarTypography.bodyMediumRegular,
                        color = colors.warning,
                    )
                }
            }
        }

        // Секция 3: Отправить ссылку + статус + Показывать поездки
        SettingsSection(
            footer = if (isUz) "Istalgan messenjerga; havolada Telegram xabarlariga obuna ham bor."
            else "В любой мессенджер; в ссылке — подписка на сообщения в Telegram.",
        ) {
            SettingsActionRow(
                title = if (isUz) "Havolani yuborish" else "Отправить ссылку",
                icon = "share",
                onClick = { shareLink(recipient) },
            )
            RowDivider(insetStart = 16.dp)
            val sent = sentAtEpochSec
            if (sent != null) {
                val zone = remember { ZoneId.systemDefault() }
                val dateLabel = RadarFormatting.shortDate(sent.toDouble(), lang, zone)
                Text(
                    text = if (isUz) "Havola yuborilgan: $dateLabel" else "Ссылка отправлена $dateLabel",
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            } else {
                Text(
                    text = if (isUz) "Havola hali yuborilmagan — hozircha hech narsa koʻrinmaydi."
                    else "Ссылка ещё не отправлена — пока ничего не видно.",
                    style = RadarTypography.bodyMediumRegular,
                    color = colors.warning,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Safarlarni koʻrsatish" else "Показывать поездки",
                checked = recipient.enabled,
                onCheckedChange = { enabled ->
                    scope.launch { userStore.addOrUpdateFamily(recipient.copy(enabled = enabled)) }
                },
            )
        }

        // Секция 4: Сменить ссылку + Убрать
        SettingsSection(
            footer = if (isUz) "Havola begonaga tushgan boʻlsa almashtiring: eskisi ishlamay qoladi."
            else "Сменить — если ссылка ушла не тому: старая перестанет работать.",
        ) {
            SettingsActionRow(
                title = if (isUz) "Havolani almashtirish" else "Сменить ссылку",
                onClick = { confirmChangeLink = true },
            )
            RowDivider(insetStart = 16.dp)
            SettingsDangerRow(
                title = if (isUz) "Olib tashlash" else "Убрать",
                onClick = { confirmRemove = true },
            )
        }
    }

    if (confirmChangeLink) {
        SettingsConfirmDialog(
            title = if (isUz) "Havolani almashtirasizmi?" else "Сменить ссылку?",
            message = if (isUz) "Eski havola ishlamay qoladi — yangisini qayta yuborish kerak boʻladi."
            else "Старая ссылка перестанет работать — новую нужно будет отправить.",
            confirmLabel = if (isUz) "Almashtirish" else "Сменить ссылку",
            cancelLabel = if (isUz) "Bekor qilish" else "Отмена",
            destructive = true,
            onConfirm = {
                confirmChangeLink = false
                revokeLink(recipient, deleteAfter = false)
            },
            onDismiss = { confirmChangeLink = false },
        )
    }

    if (confirmRemove) {
        SettingsConfirmDialog(
            title = if (isUz) "«${recipient.name}» olib tashlansinmi?" else "Убрать «${recipient.name}»?",
            message = if (isUz) "Havola oʻchadi. Qolgan yaqinlar koʻrishda davom etadi."
            else "Ссылка погаснет. Остальные близкие продолжат видеть.",
            confirmLabel = if (isUz) "Olib tashlash" else "Убрать",
            cancelLabel = if (isUz) "Bekor qilish" else "Отмена",
            destructive = true,
            onConfirm = {
                confirmRemove = false
                revokeLink(recipient, deleteAfter = true)
            },
            onDismiss = { confirmRemove = false },
        )
    }
}

// ============================================================================
// 9. Приложение учится (1:1 с LearningSettingsPage в SettingsMinePages.swift)
// ============================================================================

@Composable
internal fun LearningSettingsPage(
    isUz: Boolean,
    backLabel: String,
    appState: AppSettingsState,
    settings: AppSettings,
    tripStore: TripStore,
    resumeTick: Int,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val permSnap = remember(resumeTick) { readPermissionSnapshot(context) }

    var pendingForgetTitle by remember { mutableStateOf<String?>(null) }
    var pendingForgetAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    SettingsSubPageScaffold(
        title = if (isUz) "Ilova oʻrganadi" else "Приложение учится",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        SettingsSection(header = if (isUz) "Kameralar va uchoyoqlar" else "Камеры и треноги") {
            SettingsToggleRow(
                title = if (isUz) "Tanish kameralarda jim turish" else "Молчать у знакомых камер",
                subtitle = if (isUz) "6 marta xotirjam oʻtish — ovozsiz" else "6 спокойных проездов — без голоса",
                checked = appState.smartSilenceEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.SMART_SILENCE] = v } } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Uchoyoq radarlar koʻp turadigan joylar" else "Частые места треног",
                subtitle = if (isUz) "xaritada chiziq bilan" else "полосой на карте",
                checked = appState.tripodHotspotsEnabled,
                onCheckedChange = { v ->
                    if (v) {
                        scope.launch { settings.update { it[SettingsPrefKeys.TRIPOD_HOTSPOTS] = true } }
                    } else {
                        pendingForgetTitle = if (isUz) {
                            "Uchoyoq radarlar joylarini unutamiz. Qayta yoqsangiz — noldan boshlanadi."
                        } else {
                            "Забудем места треног. Включите снова — начнём с нуля."
                        }
                        pendingForgetAction = {
                            scope.launch { settings.update { it[SettingsPrefKeys.TRIPOD_HOTSPOTS] = false } }
                        }
                    }
                },
            )
            RowDivider(insetStart = 16.dp)
            SettingsInlineExplainer(
                title = if (isUz) "Bu qanday ishlaydi" else "Как это работает",
                bullets = if (isUz) {
                    listOf(
                        "Oyiga 6 va undan koʻp marta tezlik oshirmay oʻtgan kamerangizni ilova ovozda aytmay qoʻyadi. Bir marta oshirsangiz — yana gapiradi.",
                        "Uchoyoq joylari — haydovchilar turli kunlarda belgilagan joylar. Bu oʻtmish xotirasi: hozir turgan-turmaganini ilova bilmaydi.",
                    )
                } else {
                    listOf(
                        "Камеру, которую вы проезжаете шесть и больше раз за месяц и ни разу с превышением, приложение перестаёт называть вслух. Одно превышение — и она снова говорит.",
                        "Места треног — где разные водители в разные дни отмечали треногу. Это память о прошлом, а не отметка: стоит ли тренога сейчас, приложение не знает.",
                    )
                },
            )
        }

        SettingsSection(header = if (isUz) "Joylar va yoʻl" else "Места и дорога") {
            SettingsToggleRow(
                title = if (isUz) "«Uyga» maslahati" else "Подсказка «Домой»",
                subtitle = if (isUz) "va kun tartibi boʻyicha «Ishga»" else "и «На работу» по распорядку",
                checked = appState.destinationSuggestionsEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.DEST_SUGGESTIONS] = v } } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Yoʻl vaqtini eslab qolish" else "Запоминать время дороги",
                subtitle = if (isUz) "«9:12 da yetib boraman» uchun" else "для «приеду в 9:12»",
                checked = appState.commuteLearningEnabled,
                onCheckedChange = { v ->
                    if (v) {
                        scope.launch { settings.update { it[SettingsPrefKeys.COMMUTE_LEARNING] = true } }
                    } else {
                        pendingForgetTitle = if (isUz) {
                            "Uy — ish yoʻli vaqtini unutamiz. Qayta yoqsangiz — noldan boshlanadi."
                        } else {
                            "Забудем время дороги дом — работа. Включите снова — начнём с нуля."
                        }
                        pendingForgetAction = {
                            scope.launch { settings.update { it[SettingsPrefKeys.COMMUTE_LEARNING] = false } }
                        }
                    }
                },
            )
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Qachon chiqishni eslatish" else "Напоминать, когда выезжать",
                subtitle = if (isUz) "ish kunlari, ertaroq chiqish foydaliroq boʻlsa" else "по будням, если выгоднее раньше",
                checked = appState.departureRemindersEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.DEPARTURE_REMINDERS] = v } } },
            )
            if (appState.departureRemindersEnabled && !permSnap.notifications) {
                NotificationsOffNoteRow(
                    isUz = isUz,
                    onOpenSettings = { openAppNotificationSettings(context) },
                )
            }
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Mashina qayerda qolganini eslab qolish" else "Запоминать, где машина",
                subtitle = if (isUz) "parkovkadan keyingi belgi" else "метка после парковки",
                checked = appState.parkedCarHintEnabled,
                onCheckedChange = { v ->
                    if (v) {
                        scope.launch { settings.update { it[SettingsPrefKeys.PARKED_CAR] = true } }
                    } else {
                        pendingForgetTitle = if (isUz) "Mashina belgisi xaritadan yoʻqoladi." else "Метка машины пропадёт с карты."
                        pendingForgetAction = {
                            scope.launch {
                                settings.update { it[SettingsPrefKeys.PARKED_CAR] = false }
                                tripStore.setParkedCar(null)
                            }
                        }
                    }
                },
            )
            RowDivider(insetStart = 16.dp)
            SettingsInlineExplainer(
                title = if (isUz) "Bu qanday ishlaydi" else "Как это работает",
                bullets = if (isUz) {
                    listOf(
                        "Uy va ish kun tartibingizga qarab aniqlanadi: kechqurun qayerga borasiz va ish kunlari ertalab qayerga.",
                        "Yoʻl vaqti uchastkalar boʻyicha eslab qolinadi — shundan «odatdagidek 9:12 da yetib boraman» chiqadi.",
                        "Mashina belgisi yoniga qaytganingizda, safar boshlaganingizda yoki uch kun oʻtgach unutiladi.",
                        "Hammasi telefonda hisoblanadi va hech qayerga yuborilmaydi.",
                    )
                } else {
                    listOf(
                        "Дом и работа определяются по распорядку: куда вы приезжаете вечером и куда утром буднего дня.",
                        "Время дороги запоминается по участкам — из него прогноз «приеду в 9:12, как обычно».",
                        "Метка машины забывается, когда вы вернулись к ней, начали поездку или прошло трое суток.",
                        "Всё считается на телефоне и никуда не отправляется.",
                    )
                },
            )
        }
    }

    val forgetMessage = pendingForgetTitle
    val forgetConfirm = pendingForgetAction
    if (forgetMessage != null && forgetConfirm != null) {
        SettingsConfirmDialog(
            title = if (isUz) "Oʻchirib unutaylikmi?" else "Выключить и забыть?",
            message = forgetMessage,
            confirmLabel = if (isUz) "Oʻchirish va unutish" else "Выключить и забыть",
            cancelLabel = if (isUz) "Bekor qilish" else "Отмена",
            destructive = true,
            onConfirm = {
                pendingForgetTitle = null
                pendingForgetAction = null
                forgetConfirm()
            },
            onDismiss = {
                pendingForgetTitle = null
                pendingForgetAction = null
            },
        )
    }
}
