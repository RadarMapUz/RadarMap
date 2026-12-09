package uz.radarmap.feature.fines

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.FineStore
import uz.radarmap.data.TripStore
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.ChoiceChipPill
import uz.radarmap.designsystem.CircleActionButton
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.PrimaryButton
import uz.radarmap.designsystem.QuietButton
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarGlyphIcon
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SolidPanel
import uz.radarmap.designsystem.SpeedLimitSign
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.CalendarBounds
import uz.radarmap.domain.FineDeadline
import uz.radarmap.domain.FineLink
import uz.radarmap.domain.FineSchedule
import uz.radarmap.domain.PassedCamera
import uz.radarmap.domain.ReceivedFine
import uz.radarmap.domain.TripRecord
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

enum class FinesTab {
    POSSIBLE,
    RECEIVED,
}

private data class PossibleFineItem(
    val trip: TripRecord,
    val pass: PassedCamera,
    val estimatedFine: Double,
    val brvTier: Int,
)

private sealed interface ReceivedLinkInfo {
    data class LinkedPass(val pass: PassedCamera, val tripId: Double) : ReceivedLinkInfo
    data object PassGone : ReceivedLinkInfo
    data class DaySummary(val dayEpochSec: Double) : ReceivedLinkInfo
    data object None : ReceivedLinkInfo
}

private data class ReceivedFineItem(
    val fine: ReceivedFine,
    val terms: FineDeadline.Terms?,
    val status: FineDeadline.Status,
    val linkInfo: ReceivedLinkInfo,
)

/**
 * Экран «Штрафы»: две вкладки («Возможные» и «Пришедшие»), единая шапка сумм,
 * статусы льготного срока 50% и просрочки (`FineDeadline`), вставка SMS и сверка с историей.
 */
@Composable
fun FinesScreen(
    tripStore: TripStore,
    fineStore: FineStore,
    settings: AppSettings,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()

    val history by tripStore.history.collectAsState()
    val fines by fineStore.fines.collectAsState()
    val appState by settings.state.collectAsState()

    val langCode = remember(appState.language) { resolveFinesLanguage(appState.language) }
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = ZoneId.systemDefault()
    val nowEpochSec = remember(history.size, fines.size) { System.currentTimeMillis() / 1000.0 }
    val today = remember(nowEpochSec) { CalendarBounds.localDate(nowEpochSec, zone) }

    // Построение списков «Возможные» и «Пришедшие» из одного источника правды
    val possibleItems = remember(history) {
        history.flatMap { trip ->
            trip.passed.mapNotNull { pass ->
                val lim = pass.limitKmh ?: return@mapNotNull null
                if (!pass.limitIsCertain) return@mapNotNull null
                val over = pass.speedKmh - lim.toDouble()
                val est = FineSchedule.fine(over)
                if (est <= 0.0) return@mapNotNull null
                PossibleFineItem(
                    trip = trip,
                    pass = pass,
                    estimatedFine = est,
                    brvTier = FineSchedule.brvMultiplier(over),
                )
            }
        }.sortedByDescending { it.pass.dateEpochSec }
    }

    val pendingPossible = remember(possibleItems) {
        possibleItems.filter { it.pass.countsTowardFines }
    }
    val pendingRiskSum = remember(pendingPossible) {
        pendingPossible.sumOf { it.estimatedFine }
    }

    val passLookup = remember(history) {
        buildMap<String, Pair<PassedCamera, Double>> {
            for (trip in history) {
                for (pass in trip.passed) {
                    put(pass.id, pass to trip.id)
                }
            }
        }
    }

    val receivedItems = remember(fines, passLookup, nowEpochSec) {
        fines.map { fine ->
            val terms = FineDeadline.terms(fine, zone)
            val status = FineDeadline.status(fine, nowEpochSec, zone)
            val linkInfo = when (val k = fine.link?.kind) {
                is FineLink.Kind.Pass -> {
                    val found = passLookup[k.passId]
                    if (found != null) ReceivedLinkInfo.LinkedPass(found.first, found.second) else ReceivedLinkInfo.PassGone
                }
                is FineLink.Kind.Day -> ReceivedLinkInfo.DaySummary(k.dayEpochSec)
                FineLink.Kind.Unknown, null -> ReceivedLinkInfo.None
            }
            ReceivedFineItem(fine = fine, terms = terms, status = status, linkInfo = linkInfo)
        }.sortedWith(
            compareBy<ReceivedFineItem> { if (it.fine.isPaid) 1 else 0 }
                .thenBy { urgencyRank(it.status) }
                .thenByDescending { it.fine.violationAtEpochSec ?: it.fine.addedAtEpochSec },
        )
    }

    val unpaidTotal = remember(fines) { fines.filterNot { it.isPaid }.sumOf { it.amount ?: 0.0 } }
    val unpaidUnknownCount = remember(fines) { fines.count { !it.isPaid && it.amount == null } }
    val paidTotal = remember(fines) { fines.filter { it.isPaid }.sumOf { it.amount ?: 0.0 } }

    var selectedTab by remember { mutableStateOf(FinesTab.POSSIBLE) }
    var initializedTab by remember { mutableStateOf(false) }
    LaunchedEffect(fines.isNotEmpty(), pendingPossible.isEmpty()) {
        if (!initializedTab) {
            initializedTab = true
            selectedTab = if (fines.isNotEmpty() || pendingPossible.isEmpty()) FinesTab.RECEIVED else FinesTab.POSSIBLE
        }
    }

    var entryRequest by remember { mutableStateOf<FineEntryRequest?>(null) }
    var expandedFineId by remember { mutableStateOf<String?>(null) }
    var copiedFineId by remember { mutableStateOf<String?>(null) }
    var finePendingDelete by remember { mutableStateOf<ReceivedFine?>(null) }

    fun copyResolution(fine: ReceivedFine) {
        val res = fine.resolution?.takeIf { it.isNotBlank() } ?: return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("resolution", res))
        copiedFineId = fine.id
    }

    fun openMyGov(fineToCopy: ReceivedFine? = null) {
        if (fineToCopy != null) copyResolution(fineToCopy)
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(AppConfig.FINE_CHECK_URL)).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        // Шапка экрана
        Surface(
            color = colors.surface,
            border = BorderStroke(0.5.dp, colors.hairline),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (uz) "Jarimalar" else "Штрафы",
                        style = RadarTypography.title,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = if (uz) "Ehtimoliy va kelgan qarorlar" else "Возможные и пришедшие постановления",
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                }
                SecondaryButton(
                    text = if (uz) "+ SMS" else "+ SMS",
                    onClick = { entryRequest = FineEntryRequest() },
                )
                Spacer(Modifier.width(8.dp))
                CircleActionButton(
                    onClick = onClose,
                    containerColor = colors.quietFill,
                    size = 48.dp,
                ) {
                    Text("✕", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Единая сводная карточка сумм
            item(key = "summary_header") {
                FinesSummaryCard(
                    pendingRiskSum = pendingRiskSum,
                    pendingCount = pendingPossible.size,
                    unpaidTotal = unpaidTotal,
                    unpaidUnknownCount = unpaidUnknownCount,
                    receivedCount = fines.size,
                    paidTotal = paidTotal,
                    langCode = langCode,
                )
            }

            // Двухвкладочный сегмент-контрол
            item(key = "tabs") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ChoiceChipPill(
                        label = if (uz) "Ehtimoliy (${pendingPossible.size})" else "Возможные (${pendingPossible.size})",
                        selected = selectedTab == FinesTab.POSSIBLE,
                        onClick = { selectedTab = FinesTab.POSSIBLE },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp),
                    )
                    ChoiceChipPill(
                        label = if (uz) "Kelgan (${fines.size})" else "Пришедшие (${fines.size})",
                        selected = selectedTab == FinesTab.RECEIVED,
                        onClick = { selectedTab = FinesTab.RECEIVED },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp),
                    )
                }
            }

            when (selectedTab) {
                FinesTab.POSSIBLE -> {
                    if (possibleItems.isEmpty()) {
                        item(key = "possible_empty") {
                            SolidPanel(modifier = Modifier.fillMaxWidth()) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(CircleShape)
                                            .background(colors.success.copy(alpha = 0.14f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        RadarGlyphIcon(glyph = "shield", tint = colors.success, size = 22.dp)
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (uz) "Jarima xavfi bilan oʻtishlar yoʻq" else "Проездов с риском штрафа нет",
                                            style = RadarTypography.headline,
                                            color = colors.textPrimary,
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = if (uz) {
                                                "Bu yerda aniq tezlik chekloviga ega kameralardan +${FineSchedule.TOLERANCE_KMH.roundToInt()} km/s dan yuqori oʻtishlar koʻrsatiladi."
                                            } else {
                                                "Здесь появляются проезды камер с достоверным лимитом и превышением выше +${FineSchedule.TOLERANCE_KMH.roundToInt()} км/ч."
                                            },
                                            style = RadarTypography.body,
                                            color = colors.textSecondary,
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        items(possibleItems, key = { "pos_${it.pass.id}" }) { item ->
                            PossibleFineCard(
                                item = item,
                                nowEpochSec = nowEpochSec,
                                langCode = langCode,
                                onArrived = {
                                    entryRequest = FineEntryRequest(
                                        prefilledPass = item.pass,
                                        prefilledTripId = item.trip.id,
                                    )
                                },
                                onDismissed = {
                                    scope.launch {
                                        tripStore.setFineOutcome(
                                            tripId = item.trip.id,
                                            passId = item.pass.id,
                                            outcome = PassedCamera.FineOutcome.DISMISSED,
                                        )
                                    }
                                },
                                onRestore = {
                                    scope.launch {
                                        tripStore.setFineOutcome(
                                            tripId = item.trip.id,
                                            passId = item.pass.id,
                                            outcome = PassedCamera.FineOutcome.PENDING,
                                        )
                                    }
                                },
                                onCheckMyGov = { openMyGov(null) },
                            )
                        }
                    }
                }

                FinesTab.RECEIVED -> {
                    if (receivedItems.isEmpty()) {
                        item(key = "received_empty") {
                            SolidPanel(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = if (uz) "Kelgan jarimalar yoʻq" else "Пришедших штрафов нет",
                                    style = RadarTypography.headline,
                                    color = colors.textPrimary,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = if (uz) {
                                        "SMS yoki my.gov.uz xabari kelganda matnni joylang — safar bilan solishtiramiz va 50% chegirma muddatini hisoblaymiz."
                                    } else {
                                        "Пришло постановление — вставьте текст СМС или заполните форму: сверим с историей поездок и покажем льготный срок 50%."
                                    },
                                    style = RadarTypography.body,
                                    color = colors.textSecondary,
                                )
                                Spacer(Modifier.height(14.dp))
                                PrimaryButton(
                                    text = if (uz) "+ Jarima qoʻshish / SMS joylash" else "+ Добавить штраф / Вставить SMS",
                                    onClick = { entryRequest = FineEntryRequest() },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    } else {
                        items(receivedItems, key = { "rec_${it.fine.id}" }) { item ->
                            val isExpanded = expandedFineId == item.fine.id
                            ReceivedFineCard(
                                item = item,
                                today = today,
                                expanded = isExpanded,
                                resolutionCopied = copiedFineId == item.fine.id,
                                langCode = langCode,
                                onToggleExpand = {
                                    expandedFineId = if (isExpanded) null else item.fine.id
                                },
                                onEdit = { entryRequest = FineEntryRequest(editing = item.fine) },
                                onTogglePaid = {
                                    scope.launch {
                                        if (item.fine.isPaid) {
                                            fineStore.addOrUpdate(item.fine.copy(paidAtEpochSec = null))
                                        } else {
                                            fineStore.markPaid(item.fine.id)
                                        }
                                    }
                                },
                                onCopyResolution = { copyResolution(item.fine) },
                                onOpenMyGov = { openMyGov(item.fine) },
                                onDelete = { finePendingDelete = item.fine },
                            )
                        }
                    }
                }
            }

            // Пояснение по БРВ и приватности
            item(key = "footnote") {
                SolidPanel(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = if (uz) "Hisoblash qoidalari va maxfiylik" else "Как считаем и приватность",
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (uz) {
                            "1 BHM = ${RadarFormatting.money(FineSchedule.BRV, langCode)}. Jarima pogʻonalari (+${FineSchedule.TOLERANCE_KMH.roundToInt()} km/s ruxsat): +6…20 → 1 BHM, +21…40 → 5 BHM, +41+ → 9 BHM. ${AppConfig.FINE_DISCOUNT_DAYS} kun ichida 50% chegirma moʻljali. Barcha maʼlumotlar faqat telefoningizda saqlanadi."
                        } else {
                            "1 БРВ = ${RadarFormatting.money(FineSchedule.BRV, langCode)}. Ступени КоАО (+${FineSchedule.TOLERANCE_KMH.roundToInt()} км/ч допуск): +6…20 → 1 БРВ, +21…40 → 5 БРВ, +41+ → 9 БРВ. Льготный срок 50% — ${AppConfig.FINE_DISCOUNT_DAYS} дней, общий — ${AppConfig.FINE_PAYMENT_DAYS} дней (ориентир). Штрафы и госномер хранятся только на телефоне."
                        },
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                }
            }
        }

        // Нижняя постоянная кнопка «+ Добавить штраф / Вставить SMS»
        Surface(
            color = colors.surface,
            border = BorderStroke(0.5.dp, colors.hairline),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                PrimaryButton(
                    text = if (uz) "+ Jarima qoʻshish / SMS joylash" else "+ Добавить штраф / Вставить SMS",
                    onClick = { entryRequest = FineEntryRequest() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    entryRequest?.let { req ->
        FineEntrySheet(
            request = req,
            tripStore = tripStore,
            fineStore = fineStore,
            langCode = langCode,
            onDismiss = { entryRequest = null },
        )
    }

    finePendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { finePendingDelete = null },
            title = {
                Text(
                    text = if (uz) "Jarimani oʻchirish?" else "Удалить штраф?",
                    style = RadarTypography.headline,
                )
            },
            text = {
                Text(
                    text = if (uz) {
                        "Bogʻlangan kamera oʻtishi yana «Ehtimoliy» roʻyxatiga qaytadi."
                    } else {
                        "Связанный проезд камеры вернётся в статус «ожидается» во вкладке «Возможные»."
                    },
                    style = RadarTypography.body,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        finePendingDelete = null
                        scope.launch {
                            val passLink = target.link?.kind as? FineLink.Kind.Pass
                            if (passLink != null) {
                                tripStore.setFineOutcome(
                                    tripId = passLink.tripId,
                                    passId = passLink.passId,
                                    outcome = PassedCamera.FineOutcome.PENDING,
                                )
                            }
                            fineStore.delete(target.id)
                        }
                    },
                ) {
                    Text(
                        text = if (uz) "Oʻchirish" else "Удалить",
                        color = colors.danger,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { finePendingDelete = null }) {
                    Text(text = if (uz) "Bekor" else "Отмена")
                }
            },
        )
    }
}

@Composable
private fun FinesSummaryCard(
    pendingRiskSum: Double,
    pendingCount: Int,
    unpaidTotal: Double,
    unpaidUnknownCount: Int,
    receivedCount: Int,
    paidTotal: Double,
    langCode: String,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    SolidPanel(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = if (uz) "Kelishi mumkin (taxminiy xavf)" else "Могут прийти (оценка риска)",
            style = RadarTypography.caption,
            color = colors.textSecondary,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (pendingRiskSum > 0.0) {
                "≈ ${RadarFormatting.money(pendingRiskSum, langCode)}"
            } else {
                if (uz) "Xavf yoʻq" else "Ничего"
            },
            style = RadarTypography.metric,
            color = if (pendingRiskSum > 0.0) colors.danger else colors.success,
        )
        Text(
            text = if (pendingCount > 0) {
                if (uz) "$pendingCount ta aniq cheklovli kamera oʻtishi boʻyicha" else "Оценка по $pendingCount проездам с достоверным лимитом"
            } else {
                if (uz) "Kutilayotgan oshirishlar yoʻq" else "Ожидающих превышений в истории нет"
            },
            style = RadarTypography.caption,
            color = colors.textSecondary,
        )

        if (receivedCount > 0 || unpaidTotal > 0.0 || unpaidUnknownCount > 0) {
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = colors.hairline)
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (uz) "Toʻlash kerak" else "К оплате",
                        style = RadarTypography.caption,
                        color = colors.textTertiary,
                    )
                    Text(
                        text = when {
                            unpaidTotal > 0.0 -> RadarFormatting.money(unpaidTotal, langCode)
                            unpaidUnknownCount > 0 -> if (uz) "summa kiritilmagan" else "сумма не указана"
                            else -> "0"
                        },
                        style = RadarTypography.bodyMedium,
                        color = if (unpaidTotal > 0.0 || unpaidUnknownCount > 0) colors.danger else colors.success,
                    )
                    if (unpaidUnknownCount > 0 && unpaidTotal > 0.0) {
                        Text(
                            text = if (uz) "+ summasiz: $unpaidUnknownCount" else "и без суммы: $unpaidUnknownCount",
                            style = RadarTypography.caption,
                            color = colors.textTertiary,
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (uz) "Kelgan qarorlar" else "Пришедшие",
                        style = RadarTypography.caption,
                        color = colors.textTertiary,
                    )
                    Text(
                        text = receivedCount.toString(),
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    if (paidTotal > 0.0) {
                        Text(
                            text = if (uz) {
                                "Toʻlangan: ${RadarFormatting.money(paidTotal, langCode)}"
                            } else {
                                "Оплачено: ${RadarFormatting.money(paidTotal, langCode)}"
                            },
                            style = RadarTypography.caption,
                            color = colors.success,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PossibleFineCard(
    item: PossibleFineItem,
    nowEpochSec: Double,
    langCode: String,
    onArrived: () -> Unit,
    onDismissed: () -> Unit,
    onRestore: () -> Unit,
    onCheckMyGov: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val speedUnit = RadarFormatting.speedUnit(langCode)
    val pass = item.pass
    val outcome = pass.fineOutcome
    val isExpired = outcome == PassedCamera.FineOutcome.PENDING &&
        (nowEpochSec - pass.dateEpochSec) > AppConfig.FINE_EXPIRES_DAYS * 86_400.0
    val overInt = pass.overLimitKmh?.roundToInt() ?: 0

    SolidPanel(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (outcome == PassedCamera.FineOutcome.DISMISSED) 0.65f else 1f),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CameraCoinIcon(type = pass.kind, size = 40.dp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = pass.location.ifBlank { RadarFormatting.cameraTypeTitle(pass.kind, langCode) },
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${RadarFormatting.fullDateTime(pass.dateEpochSec, langCode)} · ${pass.speedKmh.roundToInt()} $speedUnit (+$overInt)",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }
            pass.limitKmh?.let { lim ->
                Spacer(Modifier.width(8.dp))
                SpeedLimitSign(limitKmh = lim, size = 34.dp)
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (outcome == PassedCamera.FineOutcome.PAID && pass.fineAmount != null) {
                    RadarFormatting.money(pass.fineAmount!!, langCode)
                } else {
                    "≈ ${RadarFormatting.money(item.estimatedFine, langCode)}"
                },
                style = RadarTypography.headline.copy(
                    textDecoration = if (outcome == PassedCamera.FineOutcome.DISMISSED) {
                        TextDecoration.LineThrough
                    } else TextDecoration.None,
                ),
                color = when (outcome) {
                    PassedCamera.FineOutcome.PENDING -> colors.danger
                    PassedCamera.FineOutcome.PAID -> colors.warning
                    PassedCamera.FineOutcome.DISMISSED -> colors.textTertiary
                },
                modifier = Modifier.weight(1f),
            )
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = colors.danger.copy(alpha = 0.12f),
            ) {
                Text(
                    text = if (uz) "${item.brvTier} BHM" else "${item.brvTier} БРВ",
                    style = RadarTypography.caption,
                    color = colors.danger,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        if (isExpired) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (uz) {
                    "${AppConfig.FINE_EXPIRES_DAYS} kundan koʻp oʻtdi — odatda bunday jarima kelmaydi."
                } else {
                    "Прошло больше ${AppConfig.FINE_EXPIRES_DAYS} дней — обычно штраф уже не приходит."
                },
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
        }

        Spacer(Modifier.height(12.dp))

        if (pass.fineReceiptId != null) {
            Text(
                text = if (uz) {
                    "Qaror «Kelgan» boʻlimida saqlangan."
                } else {
                    "Постановление внесено — смотрите во вкладке «Пришедшие»."
                },
                style = RadarTypography.caption,
                color = colors.accent,
            )
        } else {
            when (outcome) {
                PassedCamera.FineOutcome.PENDING -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SecondaryButton(
                            text = if (uz) "Keldi" else "Пришёл",
                            onClick = onArrived,
                            modifier = Modifier.weight(1f),
                        )
                        QuietButton(
                            text = if (uz) "Kelmadi" else "Не пришёл",
                            onClick = onDismissed,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    QuietButton(
                        text = if (uz) "my.gov.uz da tekshirish ↗" else "Проверить на my.gov.uz ↗",
                        onClick = onCheckMyGov,
                        textColor = colors.accent,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                PassedCamera.FineOutcome.PAID -> {
                    Text(
                        text = if (uz) "«Keldi» deb belgilangan (qaror kiritilmagan)" else "Отмечен «пришёл» без постановления",
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SecondaryButton(
                            text = if (uz) "Qaror kiritish" else "Внести постановление",
                            onClick = onArrived,
                            modifier = Modifier.weight(1f),
                        )
                        QuietButton(
                            text = if (uz) "Qaytarish" else "Вернуть",
                            onClick = onRestore,
                            modifier = Modifier.weight(0.75f),
                        )
                    }
                }
                PassedCamera.FineOutcome.DISMISSED -> {
                    QuietButton(
                        text = if (uz) "Qaytarish" else "Вернуть в возможные",
                        onClick = onRestore,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ReceivedFineCard(
    item: ReceivedFineItem,
    today: LocalDate,
    expanded: Boolean,
    resolutionCopied: Boolean,
    langCode: String,
    onToggleExpand: () -> Unit,
    onEdit: () -> Unit,
    onTogglePaid: () -> Unit,
    onCopyResolution: () -> Unit,
    onOpenMyGov: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val fine = item.fine
    val speedUnit = RadarFormatting.speedUnit(langCode)

    SolidPanel(modifier = Modifier.fillMaxWidth()) {
        // Шапка карточки — тап раскрывает / сворачивает дополнительные действия
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(if (fine.isPaid) colors.success.copy(alpha = 0.14f) else colors.danger.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (fine.isPaid) "✓" else "!",
                    color = if (fine.isPaid) colors.success else colors.danger,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 18.sp,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = fine.place?.takeIf { it.isNotBlank() }
                        ?: (if (uz) "Manzil koʻrsatilmagan" else "Место не указано"),
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                val metaParts = buildList {
                    fine.violationAtEpochSec?.let { at ->
                        add(
                            if (fine.timeKnown == true) {
                                RadarFormatting.fullDateTime(at, langCode)
                            } else {
                                RadarFormatting.shortDate(at, langCode)
                            },
                        )
                    }
                    fine.resolution?.takeIf { it.isNotBlank() }?.let { add("№ $it") }
                    if (fine.speedKmh != null && fine.limitKmh != null) {
                        add("${fine.speedKmh}/${fine.limitKmh} $speedUnit")
                    }
                }
                if (metaParts.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = metaParts.joinToString(" · "),
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = fine.amount?.let { RadarFormatting.money(it, langCode) }
                        ?: (if (uz) "summasiz" else "без суммы"),
                    style = RadarTypography.bodyMedium,
                    color = when {
                        fine.amount == null -> colors.textTertiary
                        fine.isPaid -> colors.textPrimary
                        else -> colors.danger
                    },
                )
                Text(
                    text = if (expanded) "▴" else "▾",
                    color = colors.textTertiary,
                    fontSize = 14.sp,
                )
            }
        }

        // Бейдж статуса сроков оплаты (50% скидка / до даты / просрочен / оплачен)
        Spacer(Modifier.height(10.dp))
        DeadlineBadge(
            status = item.status,
            terms = item.terms,
            paidAtEpochSec = fine.paidAtEpochSec,
            today = today,
            langCode = langCode,
        )

        // Информация о сверке с поездкой
        Spacer(Modifier.height(8.dp))
        val linkText = when (val link = item.linkInfo) {
            is ReceivedLinkInfo.LinkedPass -> {
                val p = link.pass
                val limitStr = p.limitKmh?.let { if (uz) " ($it da)" else " при $it" }.orEmpty()
                if (uz) {
                    "Bogʻlangan oʻtish: ${RadarFormatting.fullDateTime(p.dateEpochSec, langCode)} · ${p.speedKmh.roundToInt()} $speedUnit$limitStr"
                } else {
                    "Сверен с проездом: ${RadarFormatting.fullDateTime(p.dateEpochSec, langCode)} · ${p.speedKmh.roundToInt()} $speedUnit$limitStr"
                }
            }
            ReceivedLinkInfo.PassGone -> if (uz) "Safar bilan bogʻlangan (yozuv arxivlangan)" else "Сверен с поездкой (запись поездки уже не хранится)"
            is ReceivedLinkInfo.DaySummary -> if (uz) {
                "Kun yakuni bilan bogʻlangan: ${RadarFormatting.shortDate(link.dayEpochSec, langCode)}"
            } else {
                "Сверен по сводке дня: ${RadarFormatting.shortDate(link.dayEpochSec, langCode)}"
            }
            ReceivedLinkInfo.None -> if (uz) "Tarixdagi safarga bogʻlanmagan" else "Без привязки к поездке"
        }
        Text(
            text = linkText,
            style = RadarTypography.caption,
            color = colors.textSecondary,
        )

        // Основные действия оплаты
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!fine.isPaid) {
                SecondaryButton(
                    text = if (uz) "my.gov.uz ↗" else "Оплатить ↗",
                    onClick = onOpenMyGov,
                    modifier = Modifier.weight(1f),
                )
                QuietButton(
                    text = if (uz) "Toʻlandi ✓" else "Оплачен ✓",
                    onClick = onTogglePaid,
                    textColor = colors.success,
                    modifier = Modifier.weight(1f),
                )
            } else {
                QuietButton(
                    text = if (uz) "Toʻlanmagan deb belgilash" else "Отметить неоплаченным",
                    onClick = onTogglePaid,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (resolutionCopied) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (uz) {
                    "Qaror raqami buferga nusxalandi — my.gov.uz da joylashtiring."
                } else {
                    "Номер постановления скопирован — вставьте его на портале my.gov.uz."
                },
                style = RadarTypography.caption,
                color = colors.accent,
            )
        }

        // Раскрываемые действия: копирование номера, редактирование, удаление
        if (expanded) {
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = colors.hairline)
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!fine.resolution.isNullOrBlank()) {
                    QuietButton(
                        text = if (uz) "№ nusxalash" else "Копировать №",
                        onClick = onCopyResolution,
                        textColor = colors.accent,
                        modifier = Modifier.weight(1f),
                    )
                }
                QuietButton(
                    text = if (uz) "Tahrirlash" else "Изменить",
                    onClick = onEdit,
                    modifier = Modifier.weight(1f),
                )
                QuietButton(
                    text = if (uz) "Oʻchirish" else "Удалить",
                    onClick = onDelete,
                    textColor = colors.danger,
                    modifier = Modifier.weight(0.9f),
                )
            }
        }
    }
}

@Composable
private fun DeadlineBadge(
    status: FineDeadline.Status,
    terms: FineDeadline.Terms?,
    paidAtEpochSec: Double?,
    today: LocalDate,
    langCode: String,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    val (text, tint) = when (status) {
        is FineDeadline.Status.Discount -> {
            val daysLeft = ChronoUnit.DAYS.between(today, status.until).coerceAtLeast(0)
            val dateStr = formatLocalDate(status.until, langCode)
            val discMoney = terms?.discountedAmount?.let { " · ≈ ${RadarFormatting.money(it, langCode)}" }.orEmpty()
            val label = if (uz) {
                "50% chegirma · $daysLeft kun qoldi ($dateStr gacha)$discMoney"
            } else {
                "Скидка 50% · осталось $daysLeft дн. (до $dateStr)$discMoney"
            }
            label to colors.accent
        }
        is FineDeadline.Status.Due -> {
            val daysLeft = ChronoUnit.DAYS.between(today, status.until).coerceAtLeast(0)
            val dateStr = formatLocalDate(status.until, langCode)
            val label = if (uz) {
                "Toʻlov muddati: $dateStr gacha ($daysLeft kun)"
            } else {
                "Оплатить до $dateStr (осталось $daysLeft дн.)"
            }
            label to colors.warning
        }
        is FineDeadline.Status.Overdue -> {
            val daysLate = ChronoUnit.DAYS.between(status.since, today).coerceAtLeast(1)
            val dateStr = formatLocalDate(status.since, langCode)
            val label = if (uz) {
                "Muddat oʻtgan: $dateStr ($daysLate kun)"
            } else {
                "Просрочен с $dateStr (+$daysLate дн.)"
            }
            label to colors.danger
        }
        FineDeadline.Status.Paid -> {
            val paidDate = paidAtEpochSec?.let { RadarFormatting.shortDate(it, langCode) }
            val label = if (paidDate != null) {
                if (uz) "Toʻlangan · $paidDate" else "Оплачен · $paidDate"
            } else {
                if (uz) "Toʻlangan" else "Оплачен"
            }
            label to colors.success
        }
        FineDeadline.Status.Unknown -> {
            val label = if (uz) "Muddat aniqlanmagan" else "Срок оплаты не указан"
            label to colors.textSecondary
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = tint.copy(alpha = 0.13f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.3f)),
    ) {
        Text(
            text = text,
            style = RadarTypography.caption,
            color = tint,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

private fun urgencyRank(status: FineDeadline.Status): Long = when (status) {
    is FineDeadline.Status.Overdue -> status.since.toEpochDay() - 100_000L
    is FineDeadline.Status.Discount -> status.until.toEpochDay()
    is FineDeadline.Status.Due -> status.until.toEpochDay()
    FineDeadline.Status.Unknown -> Long.MAX_VALUE - 1L
    FineDeadline.Status.Paid -> Long.MAX_VALUE
}

private fun resolveFinesLanguage(language: AppLanguage): String = when (language) {
    AppLanguage.RU -> "ru"
    AppLanguage.UZ -> "uz"
    AppLanguage.SYSTEM -> if (Locale.getDefault().language.lowercase().startsWith("uz")) "uz" else "ru"
}
