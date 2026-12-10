package uz.radarmap.feature.fines

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import uz.radarmap.data.FineStore
import uz.radarmap.data.TripStore
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.FormFooter
import uz.radarmap.designsystem.FormHeader
import uz.radarmap.designsystem.FormNote
import uz.radarmap.designsystem.IconTile
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.InlineNavBar
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.PillButton
import uz.radarmap.designsystem.PillButtonStyle
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.SettingsToggleRow
import uz.radarmap.designsystem.StatCard
import uz.radarmap.domain.CalendarBounds
import uz.radarmap.domain.FineDraft
import uz.radarmap.domain.FineLink
import uz.radarmap.domain.FineMatch
import uz.radarmap.domain.FineSchedule
import uz.radarmap.domain.FineSourceKind
import uz.radarmap.domain.FineTextParser
import uz.radarmap.domain.PassedCamera
import uz.radarmap.domain.ReceivedFine
import uz.radarmap.domain.TripRecord
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

/** Параметры открытия формы добавления / редактирования пришедшего штрафа. */
data class FineEntryRequest(
    val editing: ReceivedFine? = null,
    val prefilledPass: PassedCamera? = null,
    val prefilledTripId: Double? = null,
)

private enum class FineFieldKey {
    DATE, TIME, ISSUED, DUE, SPEED, LIMIT, AMOUNT, RESOLUTION, PLACE
}

private sealed interface ManualMatchChoice {
    data class Pass(val tripId: Double, val passId: String) : ManualMatchChoice
    data object None : ManualMatchChoice
}

private sealed interface ParseFeedback {
    data object NotFine : ParseFeedback
    data object NothingFound : ParseFeedback
    data class Parsed(val found: List<FineFieldKey>, val unsure: List<FineFieldKey>) : ParseFeedback
}

private sealed interface ResolvedFineTarget {
    data class Pass(val tripId: Double, val passId: String) : ResolvedFineTarget
    data class Day(val dayEpochSec: Double) : ResolvedFineTarget
    data object None : ResolvedFineTarget
}

/**
 * Полноэкранный лист внесения/редактирования штрафа 1:1 с iOS `FineEntrySheet`:
 * - `InlineNavBar` («Отмена» / «Штраф пришёл» / «Сохранить»), без нижней жёлтой панели;
 * - сгруппированные iOS-секции (`FormHeader` + `RowGroup` + `FormFooter`) с чистыми полями без рамок;
 * - вставка SMS из буфера + мгновенный `FineTextParser.parse` + пометки «проверьте»;
 * - автоматическая сверка `FineMatch.match` с чистыми радио-строками и ручным выбором проезда дня.
 */
@Composable
fun FineEntrySheet(
    request: FineEntryRequest,
    tripStore: TripStore,
    fineStore: FineStore,
    langCode: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }

    val history by tripStore.history.collectAsStateWithLifecycle()
    val days by tripStore.days.collectAsStateWithLifecycle()
    val allFines by fineStore.fines.collectAsStateWithLifecycle()

    val editingFine = request.editing
    val prefilledPass = request.prefilledPass
    val prefilledTripId = request.prefilledTripId
    val fineId = remember(request) { editingFine?.id ?: UUID.randomUUID().toString() }

    val initDate = remember(request) {
        val epoch = editingFine?.violationAtEpochSec ?: prefilledPass?.dateEpochSec
        epoch?.let { CalendarBounds.localDate(it, zone) }
    }
    val initTime = remember(request) {
        val editingViolationAt = editingFine?.violationAtEpochSec
        when {
            editingViolationAt != null && editingFine?.timeKnown == true ->
                Instant.ofEpochSecond(editingViolationAt.toLong()).atZone(zone).toLocalTime()
            prefilledPass != null ->
                Instant.ofEpochSecond(prefilledPass.dateEpochSec.toLong()).atZone(zone).toLocalTime()
            else -> null
        }
    }
    val initEstimatedAmount = remember(request) {
        editingFine?.amount ?: prefilledPass?.let { pass ->
            val lim = pass.limitKmh ?: return@let null
            if (!pass.limitIsCertain) return@let null
            FineSchedule.fine(pass.speedKmh - lim.toDouble()).takeIf { it > 0.0 }
        }
    }

    var smsText by remember { mutableStateOf("") }
    var parseFeedback by remember { mutableStateOf<ParseFeedback?>(null) }
    var wasPasted by remember(request) {
        mutableStateOf(editingFine?.sourceKind == FineSourceKind.PASTED)
    }

    var violationDate by remember(request) { mutableStateOf(initDate) }
    var timeKnown by remember(request) { mutableStateOf(initTime != null) }
    var timeHour by remember(request) { mutableIntStateOf(initTime?.hour ?: 12) }
    var timeMinute by remember(request) { mutableIntStateOf(initTime?.minute ?: 0) }
    var issuedDate by remember(request) {
        mutableStateOf(editingFine?.issuedAtEpochSec?.let { CalendarBounds.localDate(it, zone) })
    }
    var dueDate by remember(request) {
        mutableStateOf(editingFine?.dueAtEpochSec?.let { CalendarBounds.localDate(it, zone) })
    }
    var amountText by remember(request) {
        mutableStateOf(initEstimatedAmount?.roundToInt()?.toString()?.let(::formatGroupedDigits).orEmpty())
    }
    var resolutionText by remember(request) {
        mutableStateOf(editingFine?.resolution.orEmpty())
    }
    var speedText by remember(request) {
        mutableStateOf(
            editingFine?.speedKmh?.toString()
                ?: prefilledPass?.speedKmh?.roundToInt()?.toString().orEmpty(),
        )
    }
    var limitText by remember(request) {
        mutableStateOf(
            editingFine?.limitKmh?.toString()
                ?: prefilledPass?.limitKmh?.toString().orEmpty(),
        )
    }
    var placeText by remember(request) {
        mutableStateOf(
            editingFine?.place ?: prefilledPass?.location.orEmpty(),
        )
    }
    var unsureFields by remember(request) { mutableStateOf<Set<FineFieldKey>>(emptySet()) }

    var manualChoice by remember(request) {
        val existingLinkKind = editingFine?.link?.kind
        mutableStateOf<ManualMatchChoice?>(
            when {
                prefilledPass != null && prefilledTripId != null ->
                    ManualMatchChoice.Pass(prefilledTripId, prefilledPass.id)
                existingLinkKind is FineLink.Kind.Pass ->
                    ManualMatchChoice.Pass(existingLinkKind.tripId, existingLinkKind.passId)
                else -> null
            },
        )
    }
    var showDayPasses by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var clipboardEmptyHint by remember { mutableStateOf(false) }

    fun applySmsParsing(raw: String) {
        if (raw.isBlank()) {
            parseFeedback = null
            return
        }
        val draft: FineDraft = FineTextParser.parse(raw)
        if (!draft.looksLikeFine) {
            parseFeedback = ParseFeedback.NotFine
            return
        }
        val found = ArrayList<FineFieldKey>()
        val unsure = LinkedHashSet<FineFieldKey>()

        draft.date?.let { f ->
            violationDate = f.value.toLocalDate()
            found.add(FineFieldKey.DATE)
            if (!f.sure) unsure.add(FineFieldKey.DATE)
        }
        draft.time?.let { f ->
            timeKnown = true
            timeHour = f.value.hour
            timeMinute = f.value.minute
            found.add(FineFieldKey.TIME)
            if (!f.sure) unsure.add(FineFieldKey.TIME)
        }
        draft.issued?.let { f ->
            issuedDate = f.value.toLocalDate()
            found.add(FineFieldKey.ISSUED)
            if (!f.sure) unsure.add(FineFieldKey.ISSUED)
        }
        draft.due?.let { f ->
            dueDate = f.value.toLocalDate()
            found.add(FineFieldKey.DUE)
            if (!f.sure) unsure.add(FineFieldKey.DUE)
        }
        draft.speedKmh?.let { f ->
            speedText = f.value.toString()
            found.add(FineFieldKey.SPEED)
            if (!f.sure) unsure.add(FineFieldKey.SPEED)
        }
        draft.limitKmh?.let { f ->
            limitText = f.value.toString()
            found.add(FineFieldKey.LIMIT)
            if (!f.sure) unsure.add(FineFieldKey.LIMIT)
        }
        draft.amount?.let { f ->
            amountText = formatGroupedDigits(f.value.roundToInt().toString())
            found.add(FineFieldKey.AMOUNT)
            if (!f.sure) unsure.add(FineFieldKey.AMOUNT)
        }
        draft.resolution?.let { f ->
            resolutionText = f.value
            found.add(FineFieldKey.RESOLUTION)
            if (!f.sure) unsure.add(FineFieldKey.RESOLUTION)
        }
        draft.place?.let { f ->
            placeText = f.value
            found.add(FineFieldKey.PLACE)
            if (!f.sure) unsure.add(FineFieldKey.PLACE)
        }

        if (found.isEmpty()) {
            parseFeedback = ParseFeedback.NothingFound
        } else {
            wasPasted = true
            unsureFields = unsure
            parseFeedback = ParseFeedback.Parsed(found = found, unsure = unsure.toList())
            if (prefilledPass == null) {
                manualChoice = null
            }
        }
    }

    val violationEpochSec: Double? = remember(violationDate, timeKnown, timeHour, timeMinute) {
        val d = violationDate ?: return@remember null
        val t = if (timeKnown) LocalTime.of(timeHour.coerceIn(0, 23), timeMinute.coerceIn(0, 59)) else LocalTime.NOON
        d.atTime(t).atZone(zone).toEpochSecond().toDouble()
    }

    val takenPassIds: Set<String> = remember(allFines, fineId) {
        allFines
            .filter { it.id != fineId }
            .mapNotNull { (it.link?.kind as? FineLink.Kind.Pass)?.passId }
            .toSet()
    }

    val parsedSpeedInt = speedText.filter { it.isDigit() }.toIntOrNull()
    val parsedLimitInt = limitText.filter { it.isDigit() }.toIntOrNull()
    val parsedAmountDouble = amountText.filter { it.isDigit() }.toDoubleOrNull()

    val matchResult: FineMatch.Result? = remember(
        violationEpochSec,
        timeKnown,
        placeText,
        parsedSpeedInt,
        history,
        days,
        takenPassIds,
    ) {
        val at = violationEpochSec ?: return@remember null
        val query = FineMatch.Query(
            atEpochSec = at,
            timeKnown = timeKnown,
            place = placeText.trim().takeIf { it.isNotEmpty() },
            lat = editingFine?.lat ?: prefilledPass?.lat,
            lon = editingFine?.lon ?: prefilledPass?.lon,
            speedKmh = parsedSpeedInt,
        )
        FineMatch.match(query = query, history = history, days = days, taken = takenPassIds, zone = zone)
    }

    val sameDayPasses: List<Pair<TripRecord, PassedCamera>> = remember(violationDate, history, takenPassIds) {
        val d = violationDate ?: return@remember emptyList()
        val dayEpoch = CalendarBounds.dateToEpochSec(d, zone)
        history.flatMap { rec ->
            rec.passed.mapNotNull { p ->
                if (p.id in takenPassIds) return@mapNotNull null
                if (CalendarBounds.isSameDay(p.dateEpochSec, dayEpoch, zone)) rec to p else null
            }
        }.sortedByDescending { it.second.dateEpochSec }
    }

    val resolvedTarget: ResolvedFineTarget? = remember(manualChoice, matchResult) {
        when (val ch = manualChoice) {
            is ManualMatchChoice.Pass -> ResolvedFineTarget.Pass(ch.tripId, ch.passId)
            ManualMatchChoice.None -> ResolvedFineTarget.None
            null -> when (val m = matchResult) {
                is FineMatch.Result.Matched -> ResolvedFineTarget.Pass(m.candidate.tripId, m.candidate.passId)
                is FineMatch.Result.Day -> ResolvedFineTarget.Day(m.dayEpochSec)
                is FineMatch.Result.Choose -> null
                FineMatch.Result.None, null -> ResolvedFineTarget.None
            }
        }
    }

    val needsCandidateChoice = violationDate != null && resolvedTarget == null
    val canSave = violationDate != null && !needsCandidateChoice
    val matchFirst = matchResult is FineMatch.Result.Choose

    fun findPass(tripId: Double, passId: String): PassedCamera? =
        history.firstOrNull { it.id == tripId }?.passed?.firstOrNull { it.id == passId }

    fun saveAndDismiss() {
        val target = resolvedTarget ?: return
        val nowSec = System.currentTimeMillis() / 1000.0
        val linkedPass = (target as? ResolvedFineTarget.Pass)?.let { findPass(it.tripId, it.passId) }

        val newLink: FineLink? = when (target) {
            is ResolvedFineTarget.Pass -> {
                val riskMoved = linkedPass?.let { p ->
                    val lim = p.limitKmh
                    if (lim != null && p.limitIsCertain) FineSchedule.fine(p.speedKmh - lim.toDouble()) else null
                }
                FineLink(
                    tripId = target.tripId,
                    passId = target.passId,
                    riskMoved = riskMoved,
                    paidAdded = parsedAmountDouble,
                )
            }
            is ResolvedFineTarget.Day -> FineLink(dayEpochSec = target.dayEpochSec, paidAdded = parsedAmountDouble)
            ResolvedFineTarget.None -> null
        }

        val fine = ReceivedFine(
            id = fineId,
            addedAtEpochSec = editingFine?.addedAtEpochSec ?: nowSec,
            violationAtEpochSec = violationEpochSec,
            timeKnown = timeKnown,
            place = placeText.trim().takeIf { it.isNotEmpty() } ?: linkedPass?.location?.takeIf { it.isNotBlank() },
            lat = editingFine?.lat ?: linkedPass?.lat ?: prefilledPass?.lat,
            lon = editingFine?.lon ?: linkedPass?.lon ?: prefilledPass?.lon,
            speedKmh = parsedSpeedInt,
            limitKmh = parsedLimitInt,
            amount = parsedAmountDouble,
            resolution = resolutionText.trim().takeIf { it.isNotEmpty() },
            issuedAtEpochSec = issuedDate?.let { CalendarBounds.dateToEpochSec(it, zone) },
            dueAtEpochSec = dueDate?.let { CalendarBounds.dateToEpochSec(it, zone) },
            paidAtEpochSec = editingFine?.paidAtEpochSec,
            source = if (wasPasted) FineSourceKind.PASTED.wire else FineSourceKind.MANUAL.wire,
            link = newLink,
            reminderAtEpochSec = editingFine?.reminderAtEpochSec,
        )

        val oldPassLink = editingFine?.link?.kind as? FineLink.Kind.Pass

        scope.launch {
            if (oldPassLink != null && (target !is ResolvedFineTarget.Pass ||
                    target.tripId != oldPassLink.tripId || target.passId != oldPassLink.passId)
            ) {
                tripStore.setFineOutcome(
                    tripId = oldPassLink.tripId,
                    passId = oldPassLink.passId,
                    outcome = PassedCamera.FineOutcome.PENDING,
                )
            }
            fineStore.addOrUpdate(fine)
            if (target is ResolvedFineTarget.Pass) {
                tripStore.setFineOutcome(
                    tripId = target.tripId,
                    passId = target.passId,
                    outcome = PassedCamera.FineOutcome.PAID,
                    receiptId = fine.id,
                    amount = fine.amount,
                )
            }
            onDismiss()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background),
            color = colors.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.background)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                // Навбар: «Отмена» · «Штраф пришёл / Штраф» · «Сохранить»
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.background),
                ) {
                    InlineNavBar(
                        title = if (editingFine == null) {
                            if (uz) "Jarima keldi" else "Штраф пришёл"
                        } else {
                            if (uz) "Jarima" else "Штраф"
                        },
                        leadingLabel = if (uz) "Bekor" else "Отмена",
                        onLeading = onDismiss,
                        trailingLabel = if (uz) "Saqlash" else "Сохранить",
                        trailingEnabled = canSave,
                        onTrailing = ::saveAndDismiss,
                    )
                    HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    // Причина, почему «Сохранить» недоступна — сразу под навбаром
                    if (!canSave) {
                        StatCard(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        ) {
                            FormNote(
                                text = if (violationDate == null) {
                                    if (uz) {
                                        "Saqlash uchun qoidabuzarlik sanasini koʻrsating."
                                    } else {
                                        "Укажите дату нарушения, чтобы сохранить."
                                    }
                                } else {
                                    if (uz) {
                                        "Bir nechta oʻxshash oʻtish topildi — oʻzingiznikini yoki «safarsiz»ni tanlang."
                                    } else {
                                        "Найдено несколько похожих проездов — выберите свой или «без поездки»."
                                    }
                                },
                                icon = "infoCircle",
                                iconTint = colors.textSecondary,
                            )
                        }
                    }

                    // Если нужно выбрать один из нескольких проездов — секция сверки сверху
                    if (matchFirst) {
                        FineMatchSection(
                            violationDate = violationDate,
                            manualChoice = manualChoice,
                            matchResult = matchResult,
                            sameDayPasses = sameDayPasses,
                            showDayPasses = showDayPasses,
                            findPass = ::findPass,
                            langCode = langCode,
                            zone = zone,
                            onChoose = { manualChoice = it },
                            onToggleDayPasses = { showDayPasses = !showDayPasses },
                        )
                    }

                    // 1. Текст уведомления
                    Column(modifier = Modifier.fillMaxWidth()) {
                        FormHeader(if (uz) "Bildirishnoma matni" else "Текст уведомления")
                        RowGroup {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 96.dp)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                            ) {
                                if (smsText.isEmpty()) {
                                    Text(
                                        text = if (uz) {
                                            "Jarima haqidagi SMS yoki bildirishnoma matnini shu yerga qoʻying"
                                        } else {
                                            "Вставьте сюда текст СМС или уведомления о штрафе"
                                        },
                                        style = RadarTypography.body,
                                        color = colors.textTertiary,
                                    )
                                }
                                BasicTextField(
                                    value = smsText,
                                    onValueChange = { next ->
                                        smsText = next
                                        clipboardEmptyHint = false
                                    },
                                    textStyle = RadarTypography.body.copy(color = colors.textPrimary),
                                    cursorBrush = SolidColor(colors.accent),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 76.dp),
                                )
                            }

                            RowDivider(insetStart = 16.dp)

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                PillButton(
                                    text = if (uz) "Buferdan joylash" else "Вставить из буфера",
                                    icon = "paste",
                                    style = PillButtonStyle.ACCENT,
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        val clipText = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                                            ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                        if (clipText.isBlank()) {
                                            clipboardEmptyHint = true
                                        } else {
                                            clipboardEmptyHint = false
                                            smsText = clipText
                                            applySmsParsing(clipText)
                                        }
                                    },
                                )
                                if (smsText.isNotBlank()) {
                                    PillButton(
                                        text = if (uz) "Tahlil qilish" else "Разобрать",
                                        style = PillButtonStyle.QUIET,
                                        onClick = { applySmsParsing(smsText) },
                                    )
                                }
                            }

                            if (clipboardEmptyHint) {
                                RowDivider(insetStart = 16.dp)
                                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                                    FormNote(
                                        text = if (uz) "Bufer boʻsh" else "Буфер обмена пуст",
                                        icon = "questionCircle",
                                        iconTint = colors.warning,
                                    )
                                }
                            }

                            parseFeedback?.let { fb ->
                                RowDivider(insetStart = 16.dp)
                                ParseFeedbackRow(
                                    feedback = fb,
                                    uz = uz,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                )
                            }
                        }
                        FormFooter(
                            if (uz) {
                                "Matn faqat telefonda tahlil qilinadi va saqlanmaydi: mashina raqami va ism hech qayerga tushmaydi."
                            } else {
                                "Текст разбирается на телефоне и не сохраняется: номер машины и имя из него никуда не попадут."
                            },
                        )
                    }

                    // 2. Постановление
                    Column(modifier = Modifier.fillMaxWidth()) {
                        FormHeader(if (uz) "Qaror" else "Постановление")
                        RowGroup {
                            BorderlessInputRow(
                                title = if (uz) "Summa, soʻm" else "Сумма, сум",
                                value = amountText,
                                placeholder = if (uz) "koʻrsatilmagan" else "не указано",
                                unsure = FineFieldKey.AMOUNT in unsureFields,
                                uz = uz,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                onValueChange = { next ->
                                    amountText = formatGroupedDigits(next)
                                    unsureFields = unsureFields - FineFieldKey.AMOUNT
                                },
                            )
                            RowDivider(insetStart = 16.dp)
                            BorderlessInputRow(
                                title = if (uz) "Raqam" else "Номер",
                                value = resolutionText,
                                placeholder = if (uz) "koʻrsatilmagan" else "не указан",
                                unsure = FineFieldKey.RESOLUTION in unsureFields,
                                uz = uz,
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Characters,
                                    autoCorrectEnabled = false,
                                ),
                                onValueChange = { next ->
                                    resolutionText = next
                                    unsureFields = unsureFields - FineFieldKey.RESOLUTION
                                },
                            )
                            RowDivider(insetStart = 16.dp)
                            BorderlessInputRow(
                                title = if (uz) "Tezlik, km/s" else "Скорость, км/ч",
                                value = speedText,
                                placeholder = if (uz) "koʻrsatilmagan" else "не указано",
                                unsure = FineFieldKey.SPEED in unsureFields,
                                uz = uz,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                onValueChange = { next ->
                                    speedText = next.filter { it.isDigit() }.take(3)
                                    unsureFields = unsureFields - FineFieldKey.SPEED
                                },
                            )
                            RowDivider(insetStart = 16.dp)
                            BorderlessInputRow(
                                title = if (uz) "Cheklov, km/s" else "Ограничение, км/ч",
                                value = limitText,
                                placeholder = if (uz) "koʻrsatilmagan" else "не указано",
                                unsure = FineFieldKey.LIMIT in unsureFields,
                                uz = uz,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                onValueChange = { next ->
                                    limitText = next.filter { it.isDigit() }.take(3)
                                    unsureFields = unsureFields - FineFieldKey.LIMIT
                                },
                            )
                            RowDivider(insetStart = 16.dp)
                            OptionalDateRow(
                                title = if (uz) "Qaror sanasi" else "Дата постановления",
                                date = issuedDate,
                                unsure = FineFieldKey.ISSUED in unsureFields,
                                langCode = langCode,
                                onPick = {
                                    val base = issuedDate ?: violationDate ?: LocalDate.now(zone)
                                    openDatePicker(context, base) { picked ->
                                        issuedDate = picked
                                        unsureFields = unsureFields - FineFieldKey.ISSUED
                                    }
                                },
                                onClear = {
                                    issuedDate = null
                                    unsureFields = unsureFields - FineFieldKey.ISSUED
                                },
                            )
                            RowDivider(insetStart = 16.dp)
                            OptionalDateRow(
                                title = if (uz) "Toʻlov muddati" else "Срок оплаты",
                                date = dueDate,
                                unsure = FineFieldKey.DUE in unsureFields,
                                langCode = langCode,
                                onPick = {
                                    val base = dueDate ?: issuedDate ?: violationDate ?: LocalDate.now(zone)
                                    openDatePicker(context, base) { picked ->
                                        dueDate = picked
                                        unsureFields = unsureFields - FineFieldKey.DUE
                                    }
                                },
                                onClear = {
                                    dueDate = null
                                    unsureFields = unsureFields - FineFieldKey.DUE
                                },
                            )
                        }
                        FormFooter(
                            if (uz) {
                                "Boʻsh maydon — qarorda u yoʻq. Toʻlov muddati koʻrsatilmasa — qaror sanasidan moʻljal hisoblaymiz."
                            } else {
                                "Пустое поле — в постановлении его нет. Срок оплаты не указан — посчитаем ориентир от даты постановления."
                            },
                        )
                    }

                    // 3. Когда и где
                    Column(modifier = Modifier.fillMaxWidth()) {
                        FormHeader(if (uz) "Qachon va qayerda" else "Когда и где")
                        RowGroup {
                            val currentViolationDate = violationDate
                            if (currentViolationDate != null) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) {
                                            openDatePicker(context, currentViolationDate) { picked ->
                                                violationDate = picked
                                                unsureFields = unsureFields - FineFieldKey.DATE
                                            }
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    FieldLabelWithUnsure(
                                        title = if (uz) "Qoidabuzarlik sanasi" else "Дата нарушения",
                                        unsure = FineFieldKey.DATE in unsureFields,
                                        uz = uz,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = formatLocalDate(currentViolationDate, langCode),
                                        style = RadarTypography.bodyMedium,
                                        color = colors.accent,
                                    )
                                }
                                RowDivider(insetStart = 16.dp)
                                SettingsToggleRow(
                                    title = if (uz) "Vaqti maʼlum" else "Время известно",
                                    checked = timeKnown,
                                    onCheckedChange = {
                                        timeKnown = it
                                        unsureFields = unsureFields - FineFieldKey.TIME
                                    },
                                )
                                if (timeKnown) {
                                    RowDivider(insetStart = 16.dp)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .clickable(role = Role.Button) {
                                                runCatching {
                                                    TimePickerDialog(
                                                        context,
                                                        { _, h, m ->
                                                            timeHour = h
                                                            timeMinute = m
                                                            unsureFields = unsureFields - FineFieldKey.TIME
                                                        },
                                                        timeHour,
                                                        timeMinute,
                                                        true,
                                                    ).show()
                                                }
                                            }
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        FieldLabelWithUnsure(
                                            title = if (uz) "Vaqt" else "Время",
                                            unsure = FineFieldKey.TIME in unsureFields,
                                            uz = uz,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = String.format(Locale.US, "%02d:%02d", timeHour, timeMinute),
                                            style = RadarTypography.bodyMedium,
                                            color = colors.accent,
                                        )
                                    }
                                }
                            } else {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) {
                                            val today = LocalDate.now(zone)
                                            violationDate = today
                                            openDatePicker(context, today) { picked ->
                                                violationDate = picked
                                                unsureFields = unsureFields - FineFieldKey.DATE
                                            }
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    RadarUiIcon(name = "calendar", tint = colors.accent, size = 18.dp)
                                    Text(
                                        text = if (uz) "Qoidabuzarlik sanasini koʻrsatish" else "Указать дату нарушения",
                                        style = RadarTypography.bodyMedium,
                                        color = colors.accent,
                                    )
                                }
                            }

                            RowDivider(insetStart = 16.dp)

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                FieldLabelWithUnsure(
                                    title = if (uz) "Manzil" else "Место",
                                    unsure = FineFieldKey.PLACE in unsureFields,
                                    uz = uz,
                                    isCaption = true,
                                )
                                Box(modifier = Modifier.fillMaxWidth()) {
                                    if (placeText.isEmpty()) {
                                        Text(
                                            text = if (uz) {
                                                "Bildirishnomadagidek: koʻcha, chorraha"
                                            } else {
                                                "Как в уведомлении: улица, перекрёсток"
                                            },
                                            style = RadarTypography.body,
                                            color = colors.textTertiary,
                                        )
                                    }
                                    BasicTextField(
                                        value = placeText,
                                        onValueChange = { next ->
                                            placeText = next
                                            unsureFields = unsureFields - FineFieldKey.PLACE
                                        },
                                        textStyle = RadarTypography.body.copy(color = colors.textPrimary),
                                        cursorBrush = SolidColor(colors.accent),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }

                    // 4. Сверка с поездкой (если не показана первой)
                    if (!matchFirst) {
                        FineMatchSection(
                            violationDate = violationDate,
                            manualChoice = manualChoice,
                            matchResult = matchResult,
                            sameDayPasses = sameDayPasses,
                            showDayPasses = showDayPasses,
                            findPass = ::findPass,
                            langCode = langCode,
                            zone = zone,
                            onChoose = { manualChoice = it },
                            onToggleDayPasses = { showDayPasses = !showDayPasses },
                        )
                    }

                    // 5. Удалить штраф (только при редактировании)
                    if (editingFine != null) {
                        RowGroup {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable(role = Role.Button) { confirmDelete = true }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                IconTile(icon = "trash", tone = IconTone.CAMERA, size = 30.dp)
                                Text(
                                    text = if (uz) "Jarimani oʻchirish" else "Удалить штраф",
                                    style = RadarTypography.bodyMedium,
                                    color = colors.danger,
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }

    if (confirmDelete && editingFine != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = colors.surface,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = {
                Text(
                    text = if (uz) "Jarimani oʻchirish?" else "Удалить штраф?",
                    style = RadarTypography.headline,
                )
            },
            text = {
                Text(
                    text = if (uz) {
                        "Oʻtish yana «kutilmoqda» holatiga qaytadi, eslatma olib tashlanadi."
                    } else {
                        "Проезд снова станет «ожидается», напоминание снимется."
                    },
                    style = RadarTypography.body,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        scope.launch {
                            val passLink = editingFine.link?.kind as? FineLink.Kind.Pass
                            if (passLink != null) {
                                tripStore.setFineOutcome(
                                    tripId = passLink.tripId,
                                    passId = passLink.passId,
                                    outcome = PassedCamera.FineOutcome.PENDING,
                                )
                            }
                            fineStore.delete(editingFine.id)
                            onDismiss()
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
                TextButton(onClick = { confirmDelete = false }) {
                    Text(
                        text = if (uz) "Bekor" else "Отмена",
                        color = colors.textSecondary,
                    )
                }
            },
        )
    }
}

@Composable
private fun BorderlessInputRow(
    title: String,
    value: String,
    placeholder: String,
    unsure: Boolean,
    uz: Boolean,
    keyboardOptions: KeyboardOptions,
    onValueChange: (String) -> Unit,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FieldLabelWithUnsure(
            title = title,
            unsure = unsure,
            uz = uz,
        )
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterEnd,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = RadarTypography.body,
                    color = colors.textTertiary,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                keyboardOptions = keyboardOptions,
                textStyle = RadarTypography.body.copy(
                    color = colors.textPrimary,
                    textAlign = TextAlign.End,
                ),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun OptionalDateRow(
    title: String,
    date: LocalDate?,
    unsure: Boolean,
    langCode: String,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable(role = Role.Button, onClick = onPick)
            .padding(start = 16.dp, end = if (date != null) 8.dp else 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FieldLabelWithUnsure(
            title = title,
            unsure = unsure,
            uz = uz,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = date?.let { formatLocalDate(it, langCode) }
                ?: (if (uz) "koʻrsatilmagan" else "не указан"),
            style = if (date != null) RadarTypography.bodyMedium else RadarTypography.body,
            color = if (date != null) colors.accent else colors.textTertiary,
        )
        if (date != null) {
            Box(
                modifier = Modifier
                    .size(RadarRadius.controlSize)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onClear),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(colors.quietFill),
                    contentAlignment = Alignment.Center,
                ) {
                    RadarUiIcon(
                        name = "xmark",
                        tint = colors.textTertiary,
                        size = 10.dp,
                        strokeScale = 1.25f,
                    )
                }
            }
        }
    }
}

@Composable
private fun FieldLabelWithUnsure(
    title: String,
    unsure: Boolean,
    uz: Boolean,
    modifier: Modifier = Modifier,
    isCaption: Boolean = false,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = if (isCaption) RadarTypography.caption else RadarTypography.body,
            color = if (isCaption) colors.textSecondary else colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (unsure) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                RadarUiIcon(
                    name = "warningTriangle",
                    tint = colors.warning,
                    size = 12.dp,
                )
                Text(
                    text = if (uz) "tekshiring" else "проверьте",
                    style = RadarTypography.captionSemibold,
                    color = colors.warning,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ParseFeedbackRow(
    feedback: ParseFeedback,
    uz: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    when (feedback) {
        ParseFeedback.NotFine -> {
            Row(
                modifier = modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RadarUiIcon(
                    name = "questionCircle",
                    tint = colors.warning,
                    size = 15.dp,
                    modifier = Modifier.padding(top = 1.dp),
                )
                Text(
                    text = if (uz) {
                        "Jarima bildirishnomasiga oʻxshamaydi — maydonlarni qoʻlda toʻldiring"
                    } else {
                        "Не похоже на уведомление о штрафе — заполните поля вручную"
                    },
                    style = RadarTypography.caption,
                    color = colors.warning,
                )
            }
        }

        ParseFeedback.NothingFound -> {
            Row(
                modifier = modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RadarUiIcon(
                    name = "questionCircle",
                    tint = colors.warning,
                    size = 15.dp,
                    modifier = Modifier.padding(top = 1.dp),
                )
                Text(
                    text = if (uz) {
                        "Birorta ham maydon aniqlanmadi — qoʻlda toʻldiring"
                    } else {
                        "Не распознали ни одного поля — заполните вручную"
                    },
                    style = RadarTypography.caption,
                    color = colors.warning,
                )
            }
        }

        is ParseFeedback.Parsed -> {
            Column(
                modifier = modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RadarUiIcon(
                        name = "checkCircle",
                        tint = colors.success,
                        size = 15.dp,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                    Text(
                        text = if (uz) {
                            "Topildi: ${feedback.found.joinToString(", ") { fieldTitle(it, true) }}"
                        } else {
                            "Нашли: ${feedback.found.joinToString(", ") { fieldTitle(it, false) }}"
                        },
                        style = RadarTypography.caption,
                        color = colors.success,
                    )
                }
                if (feedback.unsure.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RadarUiIcon(
                            name = "warningTriangle",
                            tint = colors.warning,
                            size = 15.dp,
                            modifier = Modifier.padding(top = 1.dp),
                        )
                        Text(
                            text = if (uz) {
                                "Tekshiring: ${feedback.unsure.joinToString(", ") { fieldTitle(it, true) }}"
                            } else {
                                "Проверьте: ${feedback.unsure.joinToString(", ") { fieldTitle(it, false) }}"
                            },
                            style = RadarTypography.caption,
                            color = colors.warning,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FineMatchSection(
    violationDate: LocalDate?,
    manualChoice: ManualMatchChoice?,
    matchResult: FineMatch.Result?,
    sameDayPasses: List<Pair<TripRecord, PassedCamera>>,
    showDayPasses: Boolean,
    findPass: (Double, String) -> PassedCamera?,
    langCode: String,
    zone: ZoneId,
    onChoose: (ManualMatchChoice?) -> Unit,
    onToggleDayPasses: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    Column(modifier = Modifier.fillMaxWidth()) {
        FormHeader(if (uz) "Safar bilan solishtirish" else "Сверка с поездкой")
        RowGroup {
            if (violationDate == null) {
                Text(
                    text = if (uz) {
                        "Sanani koʻrsating — shu kun safarlari bilan solishtiramiz."
                    } else {
                        "Укажите дату — сверим с поездками этого дня."
                    },
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                )
            } else {
                when (val ch = manualChoice) {
                    is ManualMatchChoice.Pass -> {
                        val pass = findPass(ch.tripId, ch.passId)
                        if (pass != null) {
                            RadioPassRow(
                                pass = pass,
                                selected = true,
                                label = if (uz) "Tanlangan oʻtish" else "Выбран проезд",
                                langCode = langCode,
                                zone = zone,
                                onClick = null,
                            )
                            RowDivider(insetStart = 16.dp)
                        }
                        ActionTextRow(
                            text = if (uz) "Qayta solishtirish" else "Сверить заново",
                            onClick = { onChoose(null) },
                        )
                    }

                    ManualMatchChoice.None -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            RadarUiIcon(name = "minus", tint = colors.textSecondary, size = 16.dp)
                            Text(
                                text = if (uz) "Tarixdagi safarsiz" else "Без поездки в истории",
                                style = RadarTypography.body,
                                color = colors.textSecondary,
                            )
                        }
                        RowDivider(insetStart = 16.dp)
                        ActionTextRow(
                            text = if (uz) "Qayta solishtirish" else "Сверить заново",
                            onClick = { onChoose(null) },
                        )
                    }

                    null -> {
                        when (val m = matchResult) {
                            is FineMatch.Result.Matched -> {
                                val pass = findPass(m.candidate.tripId, m.candidate.passId)
                                if (pass != null) {
                                    RadioPassRow(
                                        pass = pass,
                                        selected = true,
                                        label = if (uz) "Oʻtish topildi" else "Нашли проезд",
                                        langCode = langCode,
                                        zone = zone,
                                        onClick = null,
                                    )
                                    RowDivider(insetStart = 16.dp)
                                }
                                ActionTextRow(
                                    text = if (uz) "Bu emas — safarsiz" else "Не тот проезд — без поездки",
                                    onClick = { onChoose(ManualMatchChoice.None) },
                                )
                            }

                            is FineMatch.Result.Choose -> {
                                Text(
                                    text = if (uz) {
                                        "Bir nechta oʻxshash oʻtish bor — oʻzingiznikini tanlang"
                                    } else {
                                        "Похоже на несколько проездов — выберите свой"
                                    },
                                    style = RadarTypography.bodyMedium,
                                    color = colors.textPrimary,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                )
                                m.candidates.forEach { cand ->
                                    val pass = findPass(cand.tripId, cand.passId)
                                    if (pass != null) {
                                        RowDivider(insetStart = 46.dp)
                                        RadioPassRow(
                                            pass = pass,
                                            selected = false,
                                            label = null,
                                            langCode = langCode,
                                            zone = zone,
                                            onClick = {
                                                onChoose(ManualMatchChoice.Pass(cand.tripId, cand.passId))
                                            },
                                        )
                                    }
                                }
                                RowDivider(insetStart = 16.dp)
                                ActionTextRow(
                                    text = if (uz) "Hech biri emas — safarsiz" else "Ни один из них — без поездки",
                                    onClick = { onChoose(ManualMatchChoice.None) },
                                )
                            }

                            is FineMatch.Result.Day -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    RadarUiIcon(
                                        name = "calendar",
                                        tint = colors.textSecondary,
                                        size = 16.dp,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                    Text(
                                        text = if (uz) {
                                            "Shu kuni tezlik oshirish boʻlgan, lekin safar yozuvi endi saqlanmaydi — kun yakuni bilan solishtiramiz."
                                        } else {
                                            "В этот день было превышение, но запись поездки уже не хранится — сверим по сводке дня."
                                        },
                                        style = RadarTypography.body,
                                        color = colors.textSecondary,
                                    )
                                }
                            }

                            FineMatch.Result.None, null -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    RadarUiIcon(
                                        name = "minus",
                                        tint = colors.textSecondary,
                                        size = 16.dp,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                    Text(
                                        text = if (uz) {
                                            "Tarixda oʻtish yoʻq — jarimani safarsiz saqlaymiz."
                                        } else {
                                            "Проезда в истории нет — сохраним штраф без поездки."
                                        },
                                        style = RadarTypography.body,
                                        color = colors.textSecondary,
                                    )
                                }
                            }
                        }
                    }
                }

                if (sameDayPasses.isNotEmpty()) {
                    RowDivider(insetStart = 16.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(role = Role.Button, onClick = onToggleDayPasses)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (uz) {
                                "Shu kun oʻtishlari: ${sameDayPasses.size}"
                            } else {
                                "Проезды этого дня: ${sameDayPasses.size}"
                            },
                            style = RadarTypography.body,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        RadarUiIcon(
                            name = if (showDayPasses) "chevronUp" else "chevronDown",
                            tint = colors.textTertiary,
                            size = 13.dp,
                        )
                    }
                    AnimatedVisibility(visible = showDayPasses) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            sameDayPasses.forEach { (rec, p) ->
                                RowDivider(insetStart = 46.dp)
                                val isSelected = manualChoice == ManualMatchChoice.Pass(rec.id, p.id)
                                RadioPassRow(
                                    pass = p,
                                    selected = isSelected,
                                    label = null,
                                    langCode = langCode,
                                    zone = zone,
                                    onClick = { onChoose(ManualMatchChoice.Pass(rec.id, p.id)) },
                                )
                            }
                        }
                    }
                }
            }
        }
        FormFooter(
            if (uz) {
                "Solishtirilgan oʻtishga «jarima keldi» belgilanadi: summa «kelishi mumkin»dan «kelgan»ga oʻtadi. Reyting oʻzgarmaydi."
            } else {
                "Сверенный проезд получит «штраф пришёл»: сумма уйдёт из «возможных» в «пришло». Рейтинг не меняется."
            },
        )
    }
}

@Composable
private fun RadioPassRow(
    pass: PassedCamera,
    selected: Boolean,
    label: String?,
    langCode: String,
    zone: ZoneId,
    onClick: (() -> Unit)?,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val speed = pass.speedKmh.roundToInt()
    val unit = RadarFormatting.speedUnit(langCode)
    val lim = pass.limitKmh
    val clock = RadarFormatting.clockTime(pass.dateEpochSec, zone)
    val caption = if (lim != null) {
        if (uz) {
            "$clock · $speed $unit ($lim da)"
        } else {
            "$clock · $speed $unit при $lim"
        }
    } else {
        "$clock · $speed $unit"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .then(if (onClick != null) Modifier.clickable(role = Role.RadioButton, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RadarUiIcon(
            name = if (selected) "checkCircle" else "circle",
            tint = if (selected) colors.success else colors.textTertiary,
            size = 20.dp,
        )
        CameraCoinIcon(type = pass.kind, size = 26.dp)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (!label.isNullOrBlank()) {
                Text(
                    text = label,
                    style = RadarTypography.captionMedium,
                    color = colors.textTertiary,
                )
            }
            Text(
                text = pass.location.ifBlank { RadarFormatting.cameraTypeTitle(pass.kind, langCode) },
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = caption,
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun ActionTextRow(
    text: String,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 46.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = text,
            style = RadarTypography.bodyMedium,
            color = colors.accent,
        )
    }
}

private fun openDatePicker(
    context: Context,
    initial: LocalDate,
    onPicked: (LocalDate) -> Unit,
) {
    runCatching {
        DatePickerDialog(
            context,
            { _, y, m0, d -> onPicked(LocalDate.of(y, m0 + 1, d)) },
            initial.year,
            initial.monthValue - 1,
            initial.dayOfMonth,
        ).show()
    }
}

private fun formatGroupedDigits(raw: String): String {
    val digits = raw.filter { it.isDigit() }.take(10)
    if (digits.isEmpty()) return ""
    val sb = StringBuilder(digits.length + 3)
    val len = digits.length
    for (i in 0 until len) {
        if (i > 0 && (len - i) % 3 == 0) sb.append('\u00A0')
        sb.append(digits[i])
    }
    return sb.toString()
}

private fun fieldTitle(key: FineFieldKey, uz: Boolean): String = when (key) {
    FineFieldKey.DATE -> if (uz) "sana" else "дата"
    FineFieldKey.TIME -> if (uz) "vaqt" else "время"
    FineFieldKey.ISSUED -> if (uz) "qaror sanasi" else "дата постановления"
    FineFieldKey.DUE -> if (uz) "toʻlov muddati" else "срок оплаты"
    FineFieldKey.SPEED -> if (uz) "tezlik" else "скорость"
    FineFieldKey.LIMIT -> if (uz) "cheklov" else "ограничение"
    FineFieldKey.AMOUNT -> if (uz) "summa" else "сумма"
    FineFieldKey.RESOLUTION -> if (uz) "qaror raqami" else "номер постановления"
    FineFieldKey.PLACE -> if (uz) "manzil" else "место"
}

internal fun formatLocalDate(date: LocalDate, langCode: String): String =
    date.format(DateTimeFormatter.ofPattern("d MMM yyyy", RadarFormatting.decimalLocale(langCode)))
