package uz.radarmap.feature.fines

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.FineStore
import uz.radarmap.data.TripStore
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.EmptyState
import uz.radarmap.designsystem.GroupTitle
import uz.radarmap.designsystem.IconBadge
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.InlineNavBar
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.PillButton
import uz.radarmap.designsystem.PillButtonStyle
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSegmentedControl
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.SettingsExplainer
import uz.radarmap.designsystem.SpeedLimitSign
import uz.radarmap.designsystem.StatCard
import uz.radarmap.designsystem.StatusLevel
import uz.radarmap.designsystem.StatusTag
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.FineDeadline
import uz.radarmap.domain.FineLink
import uz.radarmap.domain.FineSchedule
import uz.radarmap.domain.PassedCamera
import uz.radarmap.domain.ReceivedFine
import uz.radarmap.domain.TripRecord
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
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
)

private data class MarkedPassItem(
    val trip: TripRecord,
    val pass: PassedCamera,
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

private sealed interface FinesSubPage {
    data object Explainer : FinesSubPage
    data class PassInfo(val tripId: Double, val passId: String) : FinesSubPage
}

/**
 * Экран «Штрафы» 1:1 с iOS RadarMap («Строгий навигатор» 31D):
 * единая сводная карточка без теней, сегмент «Могут прийти / Пришли»,
 * сгруппированные списки (`RowGroup`), капсулы `PillButton`, `StatusTag` и сворачиваемый `SettingsExplainer`.
 */
@Composable
fun FinesScreen(
    tripStore: TripStore,
    fineStore: FineStore,
    settings: AppSettings,
    onClose: () -> Unit,
    initialTab: FinesTab? = null,
    onOpenPass: ((tripId: Double, passId: String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()

    val history by tripStore.history.collectAsStateWithLifecycle()
    val fines by fineStore.fines.collectAsStateWithLifecycle()
    val appState by settings.state.collectAsStateWithLifecycle()

    val langCode = remember(appState.language) { resolveFinesLanguage(appState.language) }
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }
    val nowEpochSec = remember(history.size, fines.size) { System.currentTimeMillis() / 1000.0 }

    // Окно «Могут прийти» — последние AppConfig.FINE_EXPIRES_DAYS (60) дней
    val possibleItems = remember(history, nowEpochSec) {
        val cutoffEpochSec = nowEpochSec - AppConfig.FINE_EXPIRES_DAYS * 86_400.0
        history
            .filter { it.startedAtEpochSec >= cutoffEpochSec }
            .flatMap { trip ->
                trip.passed.mapNotNull { pass ->
                    val lim = pass.limitKmh ?: return@mapNotNull null
                    if (!pass.limitIsCertain) return@mapNotNull null
                    val est = FineSchedule.fine(pass.speedKmh - lim.toDouble())
                    if (est <= 0.0) return@mapNotNull null
                    PossibleFineItem(
                        trip = trip,
                        pass = pass,
                        estimatedFine = est,
                    )
                }
            }
            .sortedByDescending { it.pass.dateEpochSec }
    }

    val countedPossible = remember(possibleItems) {
        possibleItems.filter { it.pass.countsTowardFines }
    }
    val possibleSum = remember(countedPossible) {
        countedPossible.sumOf { it.estimatedFine }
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

    // Проезды, отмеченные «пришёл» вручную без привязанного постановления
    val markedWithoutReceipt = remember(history) {
        history.flatMap { trip ->
            trip.passed.mapNotNull { pass ->
                if (pass.fineOutcome == PassedCamera.FineOutcome.PAID && pass.fineReceiptId == null) {
                    MarkedPassItem(trip = trip, pass = pass)
                } else {
                    null
                }
            }
        }.sortedByDescending { it.pass.dateEpochSec }
    }

    val unpaidTotal = remember(fines) { fines.filterNot { it.isPaid }.sumOf { it.amount ?: 0.0 } }
    val unpaidUnknownCount = remember(fines) { fines.count { !it.isPaid && it.amount == null } }
    val paidTotal = remember(fines) { fines.filter { it.isPaid }.sumOf { it.amount ?: 0.0 } }
    val arrivedCount = receivedItems.size + markedWithoutReceipt.size

    var selectedTab by remember { mutableStateOf(initialTab ?: FinesTab.RECEIVED) }
    var initializedTab by remember { mutableStateOf(false) }
    LaunchedEffect(arrivedCount, possibleItems.isEmpty(), initialTab) {
        if (!initializedTab) {
            initializedTab = true
            selectedTab = initialTab ?: if (arrivedCount > 0 || possibleItems.isEmpty()) {
                FinesTab.RECEIVED
            } else {
                FinesTab.POSSIBLE
            }
        }
    }

    var entryRequest by remember { mutableStateOf<FineEntryRequest?>(null) }
    var copiedFineId by remember { mutableStateOf<String?>(null) }
    var subPage by remember { mutableStateOf<FinesSubPage?>(null) }

    BackHandler(enabled = subPage != null) { subPage = null }

    fun payFine(fine: ReceivedFine) {
        val res = fine.resolution?.takeIf { it.isNotBlank() }
        if (res != null) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("resolution", res))
            copiedFineId = fine.id
        }
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(AppConfig.FINE_CHECK_URL)).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    when (val page = subPage) {
        FinesSubPage.Explainer -> {
            FinesExplainerPage(
                countedItems = countedPossible,
                langCode = langCode,
                onBack = { subPage = null },
            )
        }

        is FinesSubPage.PassInfo -> {
            val trip = history.firstOrNull { it.id == page.tripId }
            val pass = trip?.passed?.firstOrNull { it.id == page.passId }
            if (trip == null || pass == null) {
                LaunchedEffect(Unit) { subPage = null }
            } else {
                PossiblePassInfoPage(
                    trip = trip,
                    pass = pass,
                    langCode = langCode,
                    zone = zone,
                    onBack = { subPage = null },
                    onArrived = {
                        entryRequest = FineEntryRequest(
                            prefilledPass = pass,
                            prefilledTripId = trip.id,
                        )
                    },
                    onSetOutcome = { next ->
                        scope.launch {
                            tripStore.setFineOutcome(
                                tripId = trip.id,
                                passId = pass.id,
                                outcome = next,
                            )
                        }
                    },
                )
            }
        }

        null -> {
            val showAddPlus = selectedTab == FinesTab.RECEIVED &&
                (receivedItems.isNotEmpty() || markedWithoutReceipt.isNotEmpty())

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.background),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.background)
                        .statusBarsPadding(),
                ) {
                    InlineNavBar(
                        title = if (uz) "Jarimalar" else "Штрафы",
                        trailingLabel = if (uz) "Tayyor" else "Готово",
                        onTrailing = onClose,
                        trailingContent = if (showAddPlus) {
                            {
                                Box(
                                    modifier = Modifier
                                        .size(RadarRadius.controlSize)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) {
                                            entryRequest = FineEntryRequest()
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    RadarUiIcon(
                                        name = "plus",
                                        tint = colors.accent,
                                        size = 20.dp,
                                    )
                                }
                            }
                        } else null,
                    )
                    HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .navigationBarsPadding(),
                    contentPadding = PaddingValues(16.dp),
                ) {
                    // Единая шапка на обе вкладки
                    item(key = "summary_card") {
                        Box(modifier = Modifier.padding(bottom = 16.dp)) {
                            FinesSummaryCard(
                                possibleSum = possibleSum,
                                possibleCount = countedPossible.size,
                                unpaidTotal = unpaidTotal,
                                unpaidUnknownCount = unpaidUnknownCount,
                                arrivedCount = arrivedCount,
                                paidTotal = paidTotal,
                                firstUnpaidStatus = receivedItems.firstOrNull { !it.fine.isPaid }?.status,
                                langCode = langCode,
                            )
                        }
                    }

                    // Сегмент-переключатель без счётчиков
                    item(key = "segmented") {
                        Box(modifier = Modifier.padding(bottom = 16.dp)) {
                            RadarSegmentedControl(
                                options = listOf(
                                    if (uz) "Kelishi mumkin" else "Могут прийти",
                                    if (uz) "Kelgan" else "Пришли",
                                ),
                                selectedIndex = if (selectedTab == FinesTab.POSSIBLE) 0 else 1,
                                onSelect = { idx ->
                                    selectedTab = if (idx == 0) FinesTab.POSSIBLE else FinesTab.RECEIVED
                                },
                            )
                        }
                    }

                    when (selectedTab) {
                        FinesTab.POSSIBLE -> {
                            if (possibleItems.isEmpty()) {
                                item(key = "possible_empty") {
                                    EmptyState(
                                        icon = "shieldCheck",
                                        iconTint = colors.success,
                                        iconTone = IconTone.TRIP,
                                        title = if (uz) {
                                            "Jarima xavfi bilan oʻtishlar yoʻq"
                                        } else {
                                            "Проездов с риском штрафа нет"
                                        },
                                        message = if (uz) {
                                            "«Kelmadi» deb faqat saqlangan safarlar boʻyicha belgilash mumkin — eng eskilarida faqat kun yakuni qolgan."
                                        } else {
                                            "Отмечать «не пришёл» можно только по сохранённым поездкам — у самых старых остались лишь итоги дня."
                                        },
                                        modifier = Modifier.padding(bottom = 16.dp),
                                    )
                                }
                            } else {
                                itemsIndexed(
                                    items = possibleItems,
                                    key = { index, item -> "possible_${item.trip.id}_${item.pass.id}_$index" },
                                ) { index, item ->
                                    GroupedCardItem(
                                        index = index,
                                        count = possibleItems.size,
                                        dividerInsetStart = 58.dp,
                                        bottomSpacing = 16.dp,
                                    ) {
                                        PossibleFineRow(
                                            item = item,
                                            nowEpochSec = nowEpochSec,
                                            langCode = langCode,
                                            zone = zone,
                                            onOpenPass = {
                                                if (onOpenPass != null) {
                                                    onOpenPass(item.trip.id, item.pass.id)
                                                } else {
                                                    subPage = FinesSubPage.PassInfo(item.trip.id, item.pass.id)
                                                }
                                            },
                                            onArrived = {
                                                entryRequest = FineEntryRequest(
                                                    prefilledPass = item.pass,
                                                    prefilledTripId = item.trip.id,
                                                )
                                            },
                                            onSetOutcome = { outcome ->
                                                scope.launch {
                                                    tripStore.setFineOutcome(
                                                        tripId = item.trip.id,
                                                        passId = item.pass.id,
                                                        outcome = outcome,
                                                    )
                                                }
                                            },
                                        )
                                    }
                                }
                            }

                            // Ссылка «Как считаем и ступени штрафа»
                            item(key = "explainer_link") {
                                RowGroup(modifier = Modifier.padding(bottom = 16.dp)) {
                                    RowItem(
                                        title = if (uz) {
                                            "Qanday hisoblaymiz va jarima pogʻonalari"
                                        } else {
                                            "Как считаем и ступени штрафа"
                                        },
                                        icon = "infoCircle",
                                        iconTint = colors.textSecondary,
                                        iconTone = IconTone.SYSTEM,
                                        showChevron = true,
                                        onClick = { subPage = FinesSubPage.Explainer },
                                    )
                                }
                            }
                        }

                        FinesTab.RECEIVED -> {
                            if (receivedItems.isEmpty() && markedWithoutReceipt.isEmpty()) {
                                item(key = "received_empty") {
                                    EmptyState(
                                        icon = "doc",
                                        iconTint = colors.textSecondary,
                                        iconTone = IconTone.MONEY,
                                        title = if (uz) "Kelgan jarimalar yoʻq" else "Пришедших штрафов нет",
                                        message = if (uz) {
                                            "Qaror keldimi — SMS matnini joylang yoki shaklni toʻldiring: safar bilan solishtiramiz va toʻlov muddatini eslatamiz."
                                        } else {
                                            "Пришло постановление — вставьте текст СМС или заполните форму: сверим с поездкой и напомним о сроке оплаты."
                                        },
                                        actionTitle = if (uz) "Jarima kiritish" else "Внести штраф",
                                        onAction = { entryRequest = FineEntryRequest() },
                                        modifier = Modifier.padding(bottom = 16.dp),
                                    )
                                }
                            }

                            if (receivedItems.isNotEmpty()) {
                                itemsIndexed(
                                    items = receivedItems,
                                    key = { _, item -> "received_${item.fine.id}" },
                                ) { index, item ->
                                    GroupedCardItem(
                                        index = index,
                                        count = receivedItems.size,
                                        dividerInsetStart = 58.dp,
                                        bottomSpacing = 16.dp,
                                    ) {
                                        ReceivedFineRow(
                                            item = item,
                                            nowEpochSec = nowEpochSec,
                                            resolutionCopied = copiedFineId == item.fine.id,
                                            langCode = langCode,
                                            zone = zone,
                                            onEdit = {
                                                entryRequest = FineEntryRequest(editing = item.fine)
                                            },
                                            onPay = { payFine(item.fine) },
                                            onTogglePaid = {
                                                scope.launch {
                                                    if (item.fine.isPaid) {
                                                        fineStore.addOrUpdate(item.fine.copy(paidAtEpochSec = null))
                                                    } else {
                                                        fineStore.markPaid(item.fine.id)
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }
                            }

                            if (markedWithoutReceipt.isNotEmpty()) {
                                item(key = "marked_header") {
                                    GroupTitle(
                                        text = if (uz) {
                                            "Qarorsiz «keldi» deb belgilangan"
                                        } else {
                                            "Отмечены «пришёл» без постановления"
                                        },
                                        modifier = Modifier.padding(bottom = 2.dp),
                                    )
                                }
                                itemsIndexed(
                                    items = markedWithoutReceipt,
                                    key = { index, item -> "marked_${item.trip.id}_${item.pass.id}_$index" },
                                ) { index, item ->
                                    GroupedCardItem(
                                        index = index,
                                        count = markedWithoutReceipt.size,
                                        dividerInsetStart = 58.dp,
                                        bottomSpacing = 16.dp,
                                    ) {
                                        MarkedWithoutReceiptRow(
                                            item = item,
                                            langCode = langCode,
                                            zone = zone,
                                            onAddReceipt = {
                                                entryRequest = FineEntryRequest(
                                                    prefilledPass = item.pass,
                                                    prefilledTripId = item.trip.id,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Подвал: приватность + свёрнутый «Как это работает»
                    item(key = "footnote") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = if (uz) {
                                    "Faqat telefoningizda saqlanadi"
                                } else {
                                    "Хранится только на телефоне"
                                },
                                style = RadarTypography.caption,
                                color = colors.textTertiary,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                            SettingsExplainer(
                                title = if (uz) "Bu qanday ishlaydi" else "Как это работает",
                                bullets = if (uz) {
                                    listOf(
                                        "Muddatlar va imtiyozli muddat — umumiy qoidalar boʻyicha moʻljal; aniq sana va summalar qarorda koʻrsatiladi.",
                                        "«Kelishi mumkin» — aniq cheklovli kameralardan oʻtishlar boʻyicha jarima pogʻonalari taxmini. Belgilar reytingni oʻzgartirmaydi.",
                                        "Jarimalar faqat telefoningizda saqlanadi. Mashina davlat raqami hech qayerga yuborilmaydi.",
                                    )
                                } else {
                                    listOf(
                                        "Сроки и льготный срок — ориентир по общим правилам; точные даты и суммы — в постановлении.",
                                        "«Могут прийти» — оценка по ступеням штрафа за проезды с достоверным лимитом. Рейтинг от отметок не меняется.",
                                        "Штрафы хранятся только на телефоне. Номер машины никуда не отправляется.",
                                    )
                                },
                                initiallyExpanded = false,
                            )
                        }
                    }
                }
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
}

@Composable
private fun FinesSummaryCard(
    possibleSum: Double,
    possibleCount: Int,
    unpaidTotal: Double,
    unpaidUnknownCount: Int,
    arrivedCount: Int,
    paidTotal: Double,
    firstUnpaidStatus: FineDeadline.Status?,
    langCode: String,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val owes = unpaidTotal > 0.0 || unpaidUnknownCount > 0

    StatCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.medium,
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = if (uz) "Kelishi mumkin" else "Могут прийти",
                style = RadarTypography.captionSemibold,
                color = colors.textSecondary,
            )
            Text(
                text = if (possibleSum > 0.0) {
                    "≈\u00A0${RadarFormatting.money(possibleSum, langCode)}"
                } else {
                    if (uz) "hech narsa" else "ничего"
                },
                style = RadarTypography.metric,
                color = if (possibleSum > 0.0) colors.danger else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val windowTitle = if (uz) {
                "oxirgi ${AppConfig.FINE_EXPIRES_DAYS} kun"
            } else {
                "последние ${AppConfig.FINE_EXPIRES_DAYS} дней"
            }
            val estimateText = if (possibleCount > 0) {
                if (uz) {
                    "$possibleCount ta oʻtish boʻyicha taxmin · $windowTitle"
                } else {
                    "оценка по ${passesDativeRu(possibleCount)} · $windowTitle"
                }
            } else {
                if (uz) {
                    "aniq cheklovli oʻtishlar boʻyicha taxmin · $windowTitle"
                } else {
                    "оценка по проездам с достоверным лимитом · $windowTitle"
                }
            }
            Text(
                text = estimateText,
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
            Text(
                text = if (uz) {
                    "bundan keyin jarima odatda kelmaydi"
                } else {
                    "дольше штраф обычно не приходит"
                },
                style = RadarTypography.caption,
                color = colors.textTertiary,
            )
        }

        if (owes || arrivedCount > 0) {
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Top,
            ) {
                if (owes) {
                    SummaryFigure(
                        title = if (uz) "Toʻlash kerak" else "К оплате",
                        value = if (unpaidTotal > 0.0) {
                            RadarFormatting.money(unpaidTotal, langCode)
                        } else {
                            if (uz) "summa koʻrsatilmagan" else "сумма не указана"
                        },
                        caption = buildDuesCaption(
                            firstUnpaidStatus = firstUnpaidStatus,
                            unpaidTotal = unpaidTotal,
                            unpaidUnknownCount = unpaidUnknownCount,
                            langCode = langCode,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
                SummaryFigure(
                    title = if (uz) "Kelgan" else "Пришли",
                    value = arrivedCount.toString(),
                    caption = if (paidTotal > 0.0) {
                        if (uz) {
                            "toʻlangan ${RadarFormatting.money(paidTotal, langCode)}"
                        } else {
                            "оплачено ${RadarFormatting.money(paidTotal, langCode)}"
                        }
                    } else null,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun SummaryFigure(
    title: String,
    value: String,
    caption: String?,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = title,
            style = RadarTypography.caption,
            color = colors.textTertiary,
        )
        Text(
            text = value,
            style = RadarTypography.bodyBoldNumeral,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!caption.isNullOrBlank()) {
            Text(
                text = caption,
                style = RadarTypography.caption,
                color = colors.textTertiary,
            )
        }
    }
}

@Composable
private fun GroupedCardItem(
    index: Int,
    count: Int,
    dividerInsetStart: Dp,
    bottomSpacing: Dp,
    content: @Composable () -> Unit,
) {
    val colors = LocalRadarColors.current
    val corner = 14.dp
    val shape = when {
        count <= 1 -> RoundedCornerShape(corner)
        index == 0 -> RoundedCornerShape(topStart = corner, topEnd = corner)
        index == count - 1 -> RoundedCornerShape(bottomStart = corner, bottomEnd = corner)
        else -> RectangleShape
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = if (index == count - 1) bottomSpacing else 0.dp)
            .clip(shape)
            .background(colors.surface),
    ) {
        if (index > 0) {
            RowDivider(insetStart = dividerInsetStart)
        }
        content()
    }
}

@Composable
private fun PossibleFineRow(
    item: PossibleFineItem,
    nowEpochSec: Double,
    langCode: String,
    zone: ZoneId,
    onOpenPass: () -> Unit,
    onArrived: () -> Unit,
    onSetOutcome: (PassedCamera.FineOutcome) -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val pass = item.pass
    val outcome = pass.fineOutcome
    val expired = outcome == PassedCamera.FineOutcome.PENDING &&
        (nowEpochSec - pass.dateEpochSec) > AppConfig.FINE_EXPIRES_DAYS * 86_400.0
    val receiptId = pass.fineReceiptId
    val paidAmount = pass.fineAmount

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (outcome == PassedCamera.FineOutcome.DISMISSED) 0.6f else 1f),
    ) {
        // Шапка строки (тап — проезд камеры)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = RadarRadius.controlSize)
                .clickable(role = Role.Button, onClick = onOpenPass)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CameraCoinIcon(type = pass.kind, size = 30.dp)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = pass.location.ifBlank { RadarFormatting.cameraTypeTitle(pass.kind, langCode) },
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formatPossibleCaption(pass, langCode, zone),
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            RadarUiIcon(
                name = "chevronRight",
                tint = colors.textTertiary,
                size = 13.dp,
                strokeScale = 1.2f,
            )
        }

        // Подвал с отступом 58dp (16 + 30 + 12)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 58.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val amountLabel = if (outcome == PassedCamera.FineOutcome.PAID && paidAmount != null) {
                RadarFormatting.money(paidAmount, langCode)
            } else {
                "≈\u00A0${RadarFormatting.money(item.estimatedFine, langCode)}"
            }
            val amountColor = when (outcome) {
                PassedCamera.FineOutcome.PENDING -> colors.danger
                PassedCamera.FineOutcome.PAID -> colors.textPrimary
                PassedCamera.FineOutcome.DISMISSED -> colors.textTertiary
            }
            Text(
                text = amountLabel,
                style = RadarTypography.bodyBoldNumeral.copy(
                    textDecoration = if (outcome == PassedCamera.FineOutcome.DISMISSED) {
                        TextDecoration.LineThrough
                    } else {
                        TextDecoration.None
                    },
                ),
                color = amountColor,
            )

            if (expired) {
                Text(
                    text = if (uz) {
                        "${AppConfig.FINE_EXPIRES_DAYS} kundan koʻp oʻtdi — odatda endi kelmaydi"
                    } else {
                        "Прошло больше ${AppConfig.FINE_EXPIRES_DAYS} дней — обычно уже не приходит"
                    },
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }

            if (receiptId != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RadarUiIcon(name = "doc", tint = colors.textSecondary, size = 14.dp)
                    Text(
                        text = if (uz) {
                            "Qaror kiritilgan — «Kelgan» boʻlimida"
                        } else {
                            "Постановление внесено — во вкладке «Пришли»"
                        },
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                }
            } else {
                when (outcome) {
                    PassedCamera.FineOutcome.PENDING -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PillButton(
                                text = if (uz) "Keldi" else "Пришёл",
                                onClick = onArrived,
                                style = PillButtonStyle.ACCENT,
                                modifier = Modifier.weight(1f),
                            )
                            PillButton(
                                text = if (uz) "Kelmadi" else "Не пришёл",
                                onClick = { onSetOutcome(PassedCamera.FineOutcome.DISMISSED) },
                                style = PillButtonStyle.QUIET,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    PassedCamera.FineOutcome.PAID -> {
                        Text(
                            text = if (uz) {
                                "Keldi — qaror kiritilmagan"
                            } else {
                                "Пришёл — постановление не внесено"
                            },
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                        PillButton(
                            text = if (uz) "Qaytarish" else "Вернуть",
                            onClick = { onSetOutcome(PassedCamera.FineOutcome.PENDING) },
                            style = PillButtonStyle.QUIET,
                        )
                    }

                    PassedCamera.FineOutcome.DISMISSED -> {
                        PillButton(
                            text = if (uz) "Qaytarish" else "Вернуть",
                            onClick = { onSetOutcome(PassedCamera.FineOutcome.PENDING) },
                            style = PillButtonStyle.QUIET,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReceivedFineRow(
    item: ReceivedFineItem,
    nowEpochSec: Double,
    resolutionCopied: Boolean,
    langCode: String,
    zone: ZoneId,
    onEdit: () -> Unit,
    onPay: () -> Unit,
    onTogglePaid: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val fine = item.fine
    val finePlace = fine.place?.takeIf { it.isNotBlank() }
    val fineAmount = fine.amount
    val fineViolationAt = fine.violationAtEpochSec
    val fineResolution = fine.resolution?.takeIf { it.isNotBlank() }
    val finePaidAt = fine.paidAtEpochSec
    val fineReminderAt = fine.reminderAtEpochSec?.takeIf { it > nowEpochSec }

    val metaParts = buildList {
        if (fineViolationAt != null) {
            add(
                if (fine.timeKnown == true) {
                    RadarFormatting.fullDateTime(fineViolationAt, langCode, zone)
                } else {
                    RadarFormatting.shortDate(fineViolationAt, langCode, zone)
                },
            )
        }
        if (fineResolution != null) {
            add("№ $fineResolution")
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        // Шапка строки — прямой тап открывает форму редактирования
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = RadarRadius.controlSize)
                .clickable(role = Role.Button, onClick = onEdit)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconBadge(
                icon = if (fine.isPaid) "checkSeal" else "doc",
                tint = colors.textSecondary,
                size = 30.dp,
                tone = if (fine.isPaid) IconTone.TRIP else IconTone.MONEY,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = finePlace ?: (if (uz) "Manzil koʻrsatilmagan" else "Место не указано"),
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (metaParts.isNotEmpty()) {
                    Text(
                        text = metaParts.joinToString(" · "),
                        style = RadarTypography.caption,
                        color = colors.textTertiary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text = if (fineAmount != null) {
                    RadarFormatting.money(fineAmount, langCode)
                } else {
                    if (uz) "summa koʻrsatilmagan" else "сумма не указана"
                },
                style = if (fineAmount != null) RadarTypography.bodyBoldNumeral else RadarTypography.caption,
                color = when {
                    fineAmount == null -> colors.textTertiary
                    fine.isPaid -> colors.textPrimary
                    else -> colors.danger
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            RadarUiIcon(
                name = "chevronRight",
                tint = colors.textTertiary,
                size = 13.dp,
                strokeScale = 1.2f,
            )
        }

        // Подвал с отступом 58dp
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 58.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // StatusTag скрыт для FineDeadline.Status.Unknown
            when (val status = item.status) {
                is FineDeadline.Status.Discount -> {
                    val dateStr = formatShortDay(status.until, langCode)
                    val discounted = item.terms?.discountedAmount
                    val tagText = if (discounted != null) {
                        if (uz) {
                            "Imtiyozli muddat — $dateStr gacha: ≈ ${RadarFormatting.money(discounted, langCode)}"
                        } else {
                            "Льготный срок — до $dateStr: ≈ ${RadarFormatting.money(discounted, langCode)}"
                        }
                    } else {
                        if (uz) "Imtiyozli muddat — $dateStr gacha" else "Льготный срок — до $dateStr"
                    }
                    StatusTag(text = tagText, level = StatusLevel.NEUTRAL)
                    if (fineReminderAt != null) {
                        Text(
                            text = if (uz) {
                                "${RadarFormatting.shortDate(fineReminderAt, langCode, zone)} kuni eslatamiz"
                            } else {
                                "Напомним ${RadarFormatting.shortDate(fineReminderAt, langCode, zone)}"
                            },
                            style = RadarTypography.caption,
                            color = colors.textTertiary,
                        )
                    }
                }

                is FineDeadline.Status.Due -> {
                    val dateStr = formatShortDay(status.until, langCode)
                    val official = item.terms?.dueIsOfficial == true
                    val tagText = if (official) {
                        if (uz) "$dateStr gacha toʻlash" else "Оплатить до $dateStr"
                    } else {
                        if (uz) "$dateStr gacha toʻlash — moʻljal" else "Оплатить до $dateStr — ориентир"
                    }
                    StatusTag(text = tagText, level = StatusLevel.ATTENTION)
                    if (fineReminderAt != null) {
                        Text(
                            text = if (uz) {
                                "${RadarFormatting.shortDate(fineReminderAt, langCode, zone)} kuni eslatamiz"
                            } else {
                                "Напомним ${RadarFormatting.shortDate(fineReminderAt, langCode, zone)}"
                            },
                            style = RadarTypography.caption,
                            color = colors.textTertiary,
                        )
                    }
                }

                is FineDeadline.Status.Overdue -> {
                    val dateStr = formatShortDay(status.since, langCode)
                    StatusTag(
                        text = if (uz) "Toʻlov muddati oʻtgan: $dateStr" else "Срок оплаты прошёл $dateStr",
                        level = StatusLevel.ALARM,
                    )
                }

                FineDeadline.Status.Paid -> {
                    val tagText = if (finePaidAt != null) {
                        if (uz) {
                            "Toʻlangan ${RadarFormatting.shortDate(finePaidAt, langCode, zone)}"
                        } else {
                            "Оплачен ${RadarFormatting.shortDate(finePaidAt, langCode, zone)}"
                        }
                    } else {
                        if (uz) "Toʻlangan" else "Оплачен"
                    }
                    StatusTag(text = tagText, level = StatusLevel.NORMAL)
                }

                FineDeadline.Status.Unknown -> Unit
            }

            // Строка сверки с поездкой
            val (linkIcon, linkText) = when (val link = item.linkInfo) {
                is ReceivedLinkInfo.LinkedPass -> {
                    val p = link.pass
                    val moment = RadarFormatting.fullDateTime(p.dateEpochSec, langCode, zone)
                    val speed = p.speedKmh.roundToInt()
                    val lim = p.limitKmh
                    val unit = RadarFormatting.speedUnit(langCode)
                    val text = if (lim != null) {
                        if (uz) "Oʻtish $moment · $speed $unit ($lim da)" else "Проезд $moment · $speed $unit при $lim"
                    } else {
                        if (uz) "Oʻtish $moment · $speed $unit" else "Проезд $moment · $speed $unit"
                    }
                    "routeOverview" to text
                }

                ReceivedLinkInfo.PassGone -> {
                    "routeOverview" to if (uz) {
                        "Safar bilan solishtirilgan — yozuvi endi saqlanmaydi"
                    } else {
                        "Сверен с поездкой — её запись уже не хранится"
                    }
                }

                is ReceivedLinkInfo.DaySummary -> {
                    val dStr = RadarFormatting.shortDate(link.dayEpochSec, langCode, zone)
                    "calendar" to if (uz) {
                        "$dStr kun yakuni boʻyicha: oshirish boʻlgan, safar yozuvi saqlanmaydi"
                    } else {
                        "По сводке дня $dStr: превышение было, запись поездки не хранится"
                    }
                }

                ReceivedLinkInfo.None -> {
                    "minus" to if (uz) "Tarixdagi safarsiz" else "Без поездки в истории"
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RadarUiIcon(name = linkIcon, tint = colors.textSecondary, size = 13.dp)
                Text(
                    text = linkText,
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }

            // Кнопки оплаты
            if (!fine.isPaid) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PillButton(
                        text = if (uz) "Toʻlash" else "Оплатить",
                        icon = "creditCard",
                        onClick = onPay,
                        style = PillButtonStyle.ACCENT,
                        modifier = Modifier.weight(1f),
                    )
                    PillButton(
                        text = if (uz) "Toʻlandi" else "Оплачен",
                        icon = "checkCircle",
                        onClick = onTogglePaid,
                        style = PillButtonStyle.QUIET,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (resolutionCopied) {
                    Text(
                        text = if (uz) {
                            "Qaror raqami nusxalandi — uni portalda joylashtiring."
                        } else {
                            "Номер постановления скопирован — вставьте его на портале."
                        },
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                }
            } else {
                PillButton(
                    text = if (uz) "Toʻlanmagan" else "Не оплачен",
                    icon = "undo",
                    onClick = onTogglePaid,
                    style = PillButtonStyle.QUIET,
                )
            }
        }
    }
}

@Composable
private fun MarkedWithoutReceiptRow(
    item: MarkedPassItem,
    langCode: String,
    zone: ZoneId,
    onAddReceipt: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val pass = item.pass

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CameraCoinIcon(type = pass.kind, size = 30.dp)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = pass.location.ifBlank { RadarFormatting.cameraTypeTitle(pass.kind, langCode) },
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formatPossibleCaption(pass, langCode, zone),
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 58.dp, end = 16.dp, bottom = 12.dp),
        ) {
            PillButton(
                text = if (uz) "Qaror kiritish" else "Внести постановление",
                icon = "pencil",
                onClick = onAddReceipt,
                style = PillButtonStyle.ACCENT,
            )
        }
    }
}

private data class FineSourceItem(
    val location: String,
    val kind: CameraType,
    val times: Int,
    val sum: Double,
)

/** Подстраница «Как считаем и ступени штрафа» (1:1 с `FinesExplainer` из `StatsInfoSheets.swift`). */
@Composable
private fun FinesExplainerPage(
    countedItems: List<PossibleFineItem>,
    langCode: String,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    val sources = remember(countedItems, langCode) {
        countedItems
            .groupBy { it.pass.location.ifBlank { RadarFormatting.cameraTypeTitle(it.pass.kind, langCode) } }
            .map { (loc, list) ->
                FineSourceItem(
                    location = loc,
                    kind = list.first().pass.kind,
                    times = list.size,
                    sum = list.sumOf { it.estimatedFine },
                )
            }
            .sortedByDescending { it.sum }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .statusBarsPadding(),
        ) {
            InlineNavBar(
                title = if (uz) "Qanday hisoblaymiz" else "Как считаем",
                onBack = onBack,
            )
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (sources.size >= 2) {
                StatCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = if (uz) "Summa qayerdan kelgan" else "Откуда сумма",
                        style = RadarTypography.captionSemibold,
                        color = colors.textSecondary,
                    )
                    Spacer(Modifier.height(10.dp))
                    val shown = sources.take(5)
                    shown.forEachIndexed { idx, src ->
                        if (idx > 0) {
                            Spacer(Modifier.height(8.dp))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CameraCoinIcon(type = src.kind, size = 30.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = src.location,
                                    style = RadarTypography.bodyMedium,
                                    color = colors.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (uz) "jarimali oʻtishlar: ${src.times}" else "штрафуемых проездов: ${src.times}",
                                    style = RadarTypography.caption,
                                    color = colors.textTertiary,
                                )
                            }
                            Text(
                                text = RadarFormatting.money(src.sum, langCode),
                                style = RadarTypography.bodyBoldNumeral,
                                color = colors.danger,
                            )
                        }
                    }
                    val rest = sources.drop(5)
                    if (rest.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = if (uz) "Qolgan kameralar: ${rest.size}" else "Остальные камеры: ${rest.size}",
                                style = RadarTypography.body,
                                color = colors.textTertiary,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = RadarFormatting.money(rest.sumOf { it.sum }, langCode),
                                style = RadarTypography.bodyBoldNumeral,
                                color = colors.textTertiary,
                            )
                        }
                    }
                }
            }

            StatCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (uz) {
                        "Tezlik oshirish jarimalari — MJTK 128-3-modda"
                    } else {
                        "Штрафы за превышение — ст. 128-3 КоАО"
                    },
                    style = RadarTypography.captionSemibold,
                    color = colors.textSecondary,
                )
                Spacer(Modifier.height(10.dp))
                FineTierRow(
                    range = if (uz) "+6…20 km/s" else "+6…20 км/ч",
                    brvCount = 1,
                    langCode = langCode,
                )
                Spacer(Modifier.height(8.dp))
                FineTierRow(
                    range = if (uz) "+21…40 km/s" else "+21…40 км/ч",
                    brvCount = 5,
                    langCode = langCode,
                )
                Spacer(Modifier.height(8.dp))
                FineTierRow(
                    range = if (uz) "+40 km/s dan yuqori" else "свыше +40 км/ч",
                    brvCount = 9,
                    langCode = langCode,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = if (uz) {
                        "Cheklovdan ortiq dastlabki ~${FineSchedule.TOLERANCE_KMH.roundToInt()} km/s uchun kameralar odatda jarima solmaydi. Summalar — birinchi qayd etish uchun, takroriy qoidabuzarlik sezilarli qimmatroq."
                    } else {
                        "Первые ~${FineSchedule.TOLERANCE_KMH.roundToInt()} км/ч сверх лимита камеры обычно не штрафуют. Суммы — первая фиксация, повторные нарушения заметно дороже."
                    },
                    style = RadarTypography.caption,
                    color = colors.textTertiary,
                )
            }

            StatCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (uz) "Qanday hisoblaymiz" else "Как считаем",
                    style = RadarTypography.captionSemibold,
                    color = colors.textSecondary,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (uz) {
                        "Yoʻl cheklovi maʼlum boʻlgan har bir kameradan oʻtishni olamiz va qayd etish nuqtasidagi tezlik bilan solishtiramiz. Jarima pogʻonasiga tushsa — uning summasini xavfga qoʻshamiz. Cheklovi nomaʼlum kameralarni qoidabuzarlik deb hisoblamaymiz."
                    } else {
                        "Берём каждый проезд камеры, у которой известен лимит дороги, и сравниваем с ним скорость в точке фиксации. Попал в штрафную ступень — прибавляем её сумму к риску. Проезды камер без известного лимита не считаем нарушением: выдумывать превышение мы не вправе."
                    },
                    style = RadarTypography.body,
                    color = colors.textPrimary,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (uz) {
                        "Bu taxmin, rasmiy qaror emas: takroriy qoidabuzarliklar va muayyan kameralar ruxsati bizga maʼlum emas."
                    } else {
                        "Это оценка, а не выписанные штрафы: повторность нарушений и допуски конкретных камер нам неизвестны."
                    },
                    style = RadarTypography.caption,
                    color = colors.textTertiary,
                )
            }
        }
    }
}

@Composable
private fun FineTierRow(
    range: String,
    brvCount: Int,
    langCode: String,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = range,
            style = RadarTypography.bodyMedium,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (uz) "$brvCount BHM" else "$brvCount БРВ",
            style = RadarTypography.bodyMediumRegular,
            color = colors.textTertiary,
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = RadarFormatting.money(brvCount * FineSchedule.BRV, langCode),
            style = RadarTypography.bodyBoldNumeral,
            color = colors.danger,
        )
    }
}

/** Встроенная страница проезда, если экран «Штрафы» открыт без внешнего `onOpenPass`. */
@Composable
private fun PossiblePassInfoPage(
    trip: TripRecord,
    pass: PassedCamera,
    langCode: String,
    zone: ZoneId,
    onBack: () -> Unit,
    onArrived: () -> Unit,
    onSetOutcome: (PassedCamera.FineOutcome) -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val lim = pass.limitKmh
    val over = pass.overLimitKmh
    val estFine = if (lim != null && pass.limitIsCertain) FineSchedule.fine(pass.speedKmh - lim.toDouble()) else 0.0
    val unit = RadarFormatting.speedUnit(langCode)
    val outcome = pass.fineOutcome
    val receiptId = pass.fineReceiptId

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .statusBarsPadding(),
        ) {
            InlineNavBar(
                title = if (uz) "Kamera oʻtishi" else "Проезд камеры",
                onBack = onBack,
            )
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            StatCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CameraCoinIcon(type = pass.kind, size = 36.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = pass.location.ifBlank { RadarFormatting.cameraTypeTitle(pass.kind, langCode) },
                            style = RadarTypography.bodyMedium,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = RadarFormatting.fullDateTime(pass.dateEpochSec, langCode, zone),
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                    }
                    if (lim != null) {
                        SpeedLimitSign(limitKmh = lim, size = 44.dp, isAssumed = pass.limitAssumed == true)
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "${pass.speedKmh.roundToInt()}\u00A0$unit",
                        style = RadarTypography.metric,
                        color = colors.danger,
                    )
                    if (over != null && over > 0.0) {
                        StatusTag(
                            text = "+${over.roundToInt()}\u00A0$unit",
                            level = StatusLevel.ALARM,
                        )
                    }
                }
            }

            if (estFine > 0.0) {
                StatCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = if (uz) "Taxminiy jarima" else "Оценка штрафа",
                        style = RadarTypography.captionSemibold,
                        color = colors.textSecondary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "≈\u00A0${RadarFormatting.money(estFine, langCode)}",
                        style = RadarTypography.titleNumeral,
                        color = if (outcome == PassedCamera.FineOutcome.PENDING) colors.danger else colors.textPrimary,
                    )
                    Spacer(Modifier.height(12.dp))
                    if (receiptId != null) {
                        Text(
                            text = if (uz) {
                                "Qaror kiritilgan — «Kelgan» boʻlimida"
                            } else {
                                "Постановление внесено — во вкладке «Пришли»"
                            },
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                    } else if (outcome == PassedCamera.FineOutcome.PENDING) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PillButton(
                                text = if (uz) "Keldi" else "Пришёл",
                                onClick = onArrived,
                                style = PillButtonStyle.ACCENT,
                                modifier = Modifier.weight(1f),
                            )
                            PillButton(
                                text = if (uz) "Kelmadi" else "Не пришёл",
                                onClick = { onSetOutcome(PassedCamera.FineOutcome.DISMISSED) },
                                style = PillButtonStyle.QUIET,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    } else {
                        PillButton(
                            text = if (uz) "Qaytarish" else "Вернуть",
                            onClick = { onSetOutcome(PassedCamera.FineOutcome.PENDING) },
                            style = PillButtonStyle.QUIET,
                        )
                    }
                }
            }

            Text(
                text = "${RadarFormatting.distance(trip.distanceMeters, langCode)} · ${RadarFormatting.duration(trip.movingDuration, langCode)}",
                style = RadarTypography.caption,
                color = colors.textTertiary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

private fun buildDuesCaption(
    firstUnpaidStatus: FineDeadline.Status?,
    unpaidTotal: Double,
    unpaidUnknownCount: Int,
    langCode: String,
): String? {
    val uz = RadarFormatting.isUzbek(langCode)
    val parts = ArrayList<String>(2)
    when (firstUnpaidStatus) {
        is FineDeadline.Status.Discount -> {
            val d = formatShortDay(firstUnpaidStatus.until, langCode)
            parts.add(if (uz) "imtiyozli — $d gacha" else "льготный — до $d")
        }
        is FineDeadline.Status.Due -> {
            val d = formatShortDay(firstUnpaidStatus.until, langCode)
            parts.add(if (uz) "$d gacha toʻlash" else "Оплатить до $d")
        }
        is FineDeadline.Status.Overdue -> {
            val d = formatShortDay(firstUnpaidStatus.since, langCode)
            parts.add(if (uz) "muddat oʻtgan: $d" else "Срок оплаты прошёл $d")
        }
        else -> Unit
    }
    if (unpaidUnknownCount > 0 && unpaidTotal > 0.0) {
        parts.add(if (uz) "summasiz: $unpaidUnknownCount" else "и без суммы: $unpaidUnknownCount")
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

private val FMT_POSSIBLE_RU: DateTimeFormatter =
    DateTimeFormatter.ofPattern("EEE, d MMM, HH:mm", RadarFormatting.decimalLocale("ru"))
private val FMT_POSSIBLE_UZ: DateTimeFormatter =
    DateTimeFormatter.ofPattern("EEE, d MMM, HH:mm", RadarFormatting.decimalLocale("uz"))
private val FMT_SHORT_DAY_RU: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d MMM", RadarFormatting.decimalLocale("ru"))
private val FMT_SHORT_DAY_UZ: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d MMM", RadarFormatting.decimalLocale("uz"))

private fun formatPossibleCaption(
    pass: PassedCamera,
    langCode: String,
    zone: ZoneId,
): String {
    val uz = RadarFormatting.isUzbek(langCode)
    val zdt = Instant.ofEpochSecond(pass.dateEpochSec.toLong()).atZone(zone)
    val moment = zdt.format(if (uz) FMT_POSSIBLE_UZ else FMT_POSSIBLE_RU)
        .replaceFirstChar { it.uppercaseChar() }
    val speed = pass.speedKmh.roundToInt()
    val unit = RadarFormatting.speedUnit(langCode)
    val lim = pass.limitKmh
    return if (lim != null) {
        if (uz) "$moment · $speed $unit ($lim da)" else "$moment · $speed $unit при $lim"
    } else {
        "$moment · $speed $unit"
    }
}

private fun formatShortDay(date: LocalDate, langCode: String): String =
    date.format(if (RadarFormatting.isUzbek(langCode)) FMT_SHORT_DAY_UZ else FMT_SHORT_DAY_RU)

private fun passesDativeRu(count: Int): String {
    val mod100 = count % 100
    val mod10 = count % 10
    val word = if (mod10 == 1 && mod100 != 11) "проезду" else "проездам"
    return "$count\u00A0$word"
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
