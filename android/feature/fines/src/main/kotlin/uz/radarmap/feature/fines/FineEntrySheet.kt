package uz.radarmap.feature.fines

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import uz.radarmap.data.FineStore
import uz.radarmap.data.TripStore
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.ChoiceChipPill
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.PrimaryButton
import uz.radarmap.designsystem.QuietButton
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SheetHeader
import uz.radarmap.designsystem.SolidPanel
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
import kotlin.math.abs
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

/**
 * Полноэкранный лист внесения/редактирования штрафа:
 * - Вставка из буфера обмена + многострочное поле SMS с мгновенным `FineTextParser.parse`
 * - Пометки «проверьте» на сомнительных полях (`sure == false`)
 * - Автоматическая сверка `FineMatch.match` с историей поездок и выбором кандидата
 * - Атомарное сохранение в `FineStore` и обновление `TripStore.setFineOutcome(..., PAID, ...)` без двойного счёта.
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
    val zone = ZoneId.systemDefault()

    val history by tripStore.history.collectAsState()
    val days by tripStore.days.collectAsState()
    val allFines by fineStore.fines.collectAsState()

    val fineId = remember(request) { request.editing?.id ?: UUID.randomUUID().toString() }

    // Инициализация полей из редактируемого штрафа или выбранного проезда камеры
    val initDate = remember(request) {
        val epoch = request.editing?.violationAtEpochSec ?: request.prefilledPass?.dateEpochSec
        epoch?.let { CalendarBounds.localDate(it, zone) }
    }
    val initTime = remember(request) {
        val editingViolationAt = request.editing?.violationAtEpochSec
        when {
            editingViolationAt != null && request.editing.timeKnown == true ->
                Instant.ofEpochSecond(editingViolationAt.toLong()).atZone(zone).toLocalTime()
            request.prefilledPass != null ->
                Instant.ofEpochSecond(request.prefilledPass.dateEpochSec.toLong()).atZone(zone).toLocalTime()
            else -> null
        }
    }
    val initEstimatedAmount = remember(request) {
        request.editing?.amount ?: request.prefilledPass?.let { pass ->
            val lim = pass.limitKmh ?: return@let null
            if (!pass.limitIsCertain) return@let null
            FineSchedule.fine(pass.speedKmh - lim.toDouble()).takeIf { it > 0.0 }
        }
    }

    var smsText by remember { mutableStateOf("") }
    var parseFeedback by remember { mutableStateOf<ParseFeedback?>(null) }
    var wasPasted by remember(request) {
        mutableStateOf(request.editing?.sourceKind == FineSourceKind.PASTED)
    }

    var violationDate by remember(request) { mutableStateOf(initDate) }
    var timeKnown by remember(request) { mutableStateOf(initTime != null) }
    var timeHour by remember(request) { mutableIntStateOf(initTime?.hour ?: 12) }
    var timeMinute by remember(request) { mutableIntStateOf(initTime?.minute ?: 0) }
    var issuedDate by remember(request) {
        mutableStateOf(request.editing?.issuedAtEpochSec?.let { CalendarBounds.localDate(it, zone) })
    }
    var dueDate by remember(request) {
        mutableStateOf(request.editing?.dueAtEpochSec?.let { CalendarBounds.localDate(it, zone) })
    }
    var amountText by remember(request) {
        mutableStateOf(initEstimatedAmount?.roundToInt()?.toString().orEmpty())
    }
    var resolutionText by remember(request) {
        mutableStateOf(request.editing?.resolution.orEmpty())
    }
    var speedText by remember(request) {
        mutableStateOf(
            request.editing?.speedKmh?.toString()
                ?: request.prefilledPass?.speedKmh?.roundToInt()?.toString().orEmpty(),
        )
    }
    var limitText by remember(request) {
        mutableStateOf(
            request.editing?.limitKmh?.toString()
                ?: request.prefilledPass?.limitKmh?.toString().orEmpty(),
        )
    }
    var placeText by remember(request) {
        mutableStateOf(
            request.editing?.place
                ?: request.prefilledPass?.location.orEmpty(),
        )
    }
    var unsureFields by remember(request) { mutableStateOf<Set<FineFieldKey>>(emptySet()) }

    var manualChoice by remember(request) {
        val existingLinkKind = request.editing?.link?.kind
        mutableStateOf<ManualMatchChoice?>(
            when {
                request.prefilledPass != null && request.prefilledTripId != null ->
                    ManualMatchChoice.Pass(request.prefilledTripId, request.prefilledPass.id)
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
            amountText = f.value.roundToInt().toString()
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
            if (request.prefilledPass == null) {
                manualChoice = null
            }
        }
    }

    // Вычисляем epoch нарушения и сверку FineMatch.match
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
            lat = request.editing?.lat ?: request.prefilledPass?.lat,
            lon = request.editing?.lon ?: request.prefilledPass?.lon,
            speedKmh = parsedSpeedInt,
        )
        FineMatch.match(query = query, history = history, days = days, taken = takenPassIds, zone = zone)
    }

    // Проезды выбранного календарного дня для ручного выбора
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

    // Итоговая цель привязки: выбор человека главнее автоматической сверки
    val resolvedTarget: ResolvedFineTarget? = remember(manualChoice, matchResult) {
        when (val ch = manualChoice) {
            is ManualMatchChoice.Pass -> ResolvedFineTarget.Pass(ch.tripId, ch.passId)
            ManualMatchChoice.None -> ResolvedFineTarget.None
            null -> when (val m = matchResult) {
                is FineMatch.Result.Matched -> ResolvedFineTarget.Pass(m.candidate.tripId, m.candidate.passId)
                is FineMatch.Result.Day -> ResolvedFineTarget.Day(m.dayEpochSec)
                is FineMatch.Result.Choose -> null // Требуется явный выбор пользователя
                FineMatch.Result.None, null -> ResolvedFineTarget.None
            }
        }
    }

    val needsCandidateChoice = violationDate != null && resolvedTarget == null
    val canSave = violationDate != null && !needsCandidateChoice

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
            addedAtEpochSec = request.editing?.addedAtEpochSec ?: nowSec,
            violationAtEpochSec = violationEpochSec,
            timeKnown = timeKnown,
            place = placeText.trim().takeIf { it.isNotEmpty() } ?: linkedPass?.location?.takeIf { it.isNotBlank() },
            lat = request.editing?.lat ?: linkedPass?.lat ?: request.prefilledPass?.lat,
            lon = request.editing?.lon ?: linkedPass?.lon ?: request.prefilledPass?.lon,
            speedKmh = parsedSpeedInt,
            limitKmh = parsedLimitInt,
            amount = parsedAmountDouble,
            resolution = resolutionText.trim().takeIf { it.isNotEmpty() },
            issuedAtEpochSec = issuedDate?.let { CalendarBounds.dateToEpochSec(it, zone) },
            dueAtEpochSec = dueDate?.let { CalendarBounds.dateToEpochSec(it, zone) },
            paidAtEpochSec = request.editing?.paidAtEpochSec,
            source = if (wasPasted) FineSourceKind.PASTED.wire else FineSourceKind.MANUAL.wire,
            link = newLink,
            reminderAtEpochSec = request.editing?.reminderAtEpochSec,
        )

        val oldPassLink = request.editing?.link?.kind as? FineLink.Kind.Pass

        scope.launch {
            // Если раньше штраф был привязан к другому проезду — возвращаем прежний проезд в «Ожидается»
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
        properties = DialogProperties(usePlatformDefaultWidth = false),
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
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                // Верхняя панель формы
                Surface(
                    color = colors.surface,
                    border = BorderStroke(0.5.dp, colors.hairline),
                ) {
                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        SheetHeader(
                            title = if (request.editing == null) {
                                if (uz) "Jarima qoʻshish" else "Штраф пришёл"
                            } else {
                                if (uz) "Jarimani tahrirlash" else "Редактировать штраф"
                            },
                            subtitle = if (uz) "SMS joylang yoki qoʻlda toʻldiring" else "Вставьте SMS или заполните вручную",
                            onClose = onDismiss,
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // Блок SMS-парсера
                    SolidPanel(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (uz) "SMS yoki bildirishnoma matni" else "Текст SMS или уведомления",
                            style = RadarTypography.headline,
                            color = colors.textPrimary,
                        )
                        Spacer(Modifier.height(8.dp))

                        SecondaryButton(
                            text = if (uz) "Buferdan joylash" else "Вставить из буфера обмена",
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
                            modifier = Modifier.fillMaxWidth(),
                        )

                        if (clipboardEmptyHint) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = if (uz) "Bufer boʻsh" else "Буфер обмена пуст",
                                style = RadarTypography.caption,
                                color = colors.warning,
                            )
                        }

                        Spacer(Modifier.height(10.dp))

                        OutlinedTextField(
                            value = smsText,
                            onValueChange = { next ->
                                smsText = next
                                clipboardEmptyHint = false
                                applySmsParsing(next)
                            },
                            label = {
                                Text(
                                    if (uz) "Jarima SMS matnini shu yerga qoʻying" else "Вставьте сюда текст SMS о штрафе",
                                )
                            },
                            minLines = 3,
                            maxLines = 6,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        parseFeedback?.let { fb ->
                            Spacer(Modifier.height(10.dp))
                            ParseFeedbackBanner(feedback = fb, uz = uz)
                        }

                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = if (uz) {
                                "Matn faqat telefoningizda tahlil qilinadi va saqlanmaydi. Mashina raqami hech qayerga yuborilmaydi."
                            } else {
                                "Текст разбирается на телефоне и не сохраняется: номер машины и имя из него никуда не попадут."
                            },
                            style = RadarTypography.caption,
                            color = colors.textTertiary,
                        )
                    }

                    // Если FineMatch требует выбора между несколькими похожими проездами — показываем сверку выше!
                    val matchFirst = matchResult is FineMatch.Result.Choose
                    if (matchFirst) {
                        FineMatchSectionCard(
                            violationDate = violationDate,
                            manualChoice = manualChoice,
                            matchResult = matchResult,
                            sameDayPasses = sameDayPasses,
                            showDayPasses = showDayPasses,
                            findPass = ::findPass,
                            langCode = langCode,
                            onChoose = { manualChoice = it },
                            onToggleDayPasses = { showDayPasses = !showDayPasses },
                        )
                    }

                    // Поля постановления
                    SolidPanel(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (uz) "Qaror maʼlumotlari" else "Постановление",
                            style = RadarTypography.headline,
                            color = colors.textPrimary,
                        )
                        Spacer(Modifier.height(10.dp))

                        FieldHeaderWithCheck(
                            label = if (uz) "Summa (soʻm)" else "Сумма (сум)",
                            unsure = FineFieldKey.AMOUNT in unsureFields,
                            uz = uz,
                        )
                        OutlinedTextField(
                            value = amountText,
                            onValueChange = { next ->
                                amountText = next.filter { it.isDigit() || it == ' ' }
                                unsureFields = unsureFields - FineFieldKey.AMOUNT
                            },
                            placeholder = { Text(if (uz) "Masalan: 440000" else "Например: 440000") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Spacer(Modifier.height(10.dp))

                        FieldHeaderWithCheck(
                            label = if (uz) "Qaror raqami" else "Номер постановления",
                            unsure = FineFieldKey.RESOLUTION in unsureFields,
                            uz = uz,
                        )
                        OutlinedTextField(
                            value = resolutionText,
                            onValueChange = { next ->
                                resolutionText = next
                                unsureFields = unsureFields - FineFieldKey.RESOLUTION
                            },
                            placeholder = { Text(if (uz) "QR 7741203" else "№ постановления") },
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Spacer(Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                FieldHeaderWithCheck(
                                    label = if (uz) "Tezlik (km/s)" else "Скорость (км/ч)",
                                    unsure = FineFieldKey.SPEED in unsureFields,
                                    uz = uz,
                                )
                                OutlinedTextField(
                                    value = speedText,
                                    onValueChange = { next ->
                                        speedText = next.filter { it.isDigit() }.take(3)
                                        unsureFields = unsureFields - FineFieldKey.SPEED
                                    },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                FieldHeaderWithCheck(
                                    label = if (uz) "Cheklov (km/s)" else "Лимит (км/ч)",
                                    unsure = FineFieldKey.LIMIT in unsureFields,
                                    uz = uz,
                                )
                                OutlinedTextField(
                                    value = limitText,
                                    onValueChange = { next ->
                                        limitText = next.filter { it.isDigit() }.take(3)
                                        unsureFields = unsureFields - FineFieldKey.LIMIT
                                    },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }

                        Spacer(Modifier.height(10.dp))

                        OptionalDatePickerRow(
                            title = if (uz) "Qaror sanasi" else "Дата постановления",
                            date = issuedDate,
                            unsure = FineFieldKey.ISSUED in unsureFields,
                            langCode = langCode,
                            onPick = {
                                val base = issuedDate ?: violationDate ?: LocalDate.now(zone)
                                runCatching {
                                    DatePickerDialog(
                                        context,
                                        { _, y, m0, d ->
                                            issuedDate = LocalDate.of(y, m0 + 1, d)
                                            unsureFields = unsureFields - FineFieldKey.ISSUED
                                        },
                                        base.year,
                                        base.monthValue - 1,
                                        base.dayOfMonth,
                                    ).show()
                                }
                            },
                            onClear = {
                                issuedDate = null
                                unsureFields = unsureFields - FineFieldKey.ISSUED
                            },
                        )

                        Spacer(Modifier.height(8.dp))

                        OptionalDatePickerRow(
                            title = if (uz) "Toʻlov muddati" else "Срок оплаты",
                            date = dueDate,
                            unsure = FineFieldKey.DUE in unsureFields,
                            langCode = langCode,
                            onPick = {
                                val base = dueDate ?: issuedDate ?: violationDate ?: LocalDate.now(zone)
                                runCatching {
                                    DatePickerDialog(
                                        context,
                                        { _, y, m0, d ->
                                            dueDate = LocalDate.of(y, m0 + 1, d)
                                            unsureFields = unsureFields - FineFieldKey.DUE
                                        },
                                        base.year,
                                        base.monthValue - 1,
                                        base.dayOfMonth,
                                    ).show()
                                }
                            },
                            onClear = {
                                dueDate = null
                                unsureFields = unsureFields - FineFieldKey.DUE
                            },
                        )
                    }

                    // Когда и где
                    SolidPanel(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (uz) "Qachon va qayerda" else "Когда и где",
                            style = RadarTypography.headline,
                            color = colors.textPrimary,
                        )
                        Spacer(Modifier.height(10.dp))

                        FieldHeaderWithCheck(
                            label = if (uz) "Qoidabuzarlik sanasi *" else "Дата нарушения *",
                            unsure = FineFieldKey.DATE in unsureFields,
                            uz = uz,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            QuietButton(
                                text = violationDate?.let { formatLocalDate(it, langCode) }
                                    ?: (if (uz) "Sanani tanlash" else "Выбрать дату"),
                                onClick = {
                                    val base = violationDate ?: LocalDate.now(zone)
                                    runCatching {
                                        DatePickerDialog(
                                            context,
                                            { _, y, m0, d ->
                                                violationDate = LocalDate.of(y, m0 + 1, d)
                                                unsureFields = unsureFields - FineFieldKey.DATE
                                            },
                                            base.year,
                                            base.monthValue - 1,
                                            base.dayOfMonth,
                                        ).show()
                                    }
                                },
                                textColor = if (violationDate != null) colors.textPrimary else colors.accent,
                                modifier = Modifier.weight(1f),
                            )
                            ChoiceChipPill(
                                label = if (uz) "Bugun" else "Сегодня",
                                selected = violationDate == LocalDate.now(zone),
                                onClick = {
                                    violationDate = LocalDate.now(zone)
                                    unsureFields = unsureFields - FineFieldKey.DATE
                                },
                            )
                            ChoiceChipPill(
                                label = if (uz) "Kecha" else "Вчера",
                                selected = violationDate == LocalDate.now(zone).minusDays(1),
                                onClick = {
                                    violationDate = LocalDate.now(zone).minusDays(1)
                                    unsureFields = unsureFields - FineFieldKey.DATE
                                },
                            )
                        }

                        Spacer(Modifier.height(10.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                FieldHeaderWithCheck(
                                    label = if (uz) "Vaqti maʼlum" else "Время известно",
                                    unsure = FineFieldKey.TIME in unsureFields,
                                    uz = uz,
                                )
                            }
                            Switch(
                                checked = timeKnown,
                                onCheckedChange = {
                                    timeKnown = it
                                    unsureFields = unsureFields - FineFieldKey.TIME
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = colors.accentFill,
                                ),
                            )
                        }

                        if (timeKnown) {
                            Spacer(Modifier.height(6.dp))
                            QuietButton(
                                text = String.format(Locale.US, "%02d:%02d", timeHour, timeMinute),
                                onClick = {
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
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        Spacer(Modifier.height(10.dp))

                        FieldHeaderWithCheck(
                            label = if (uz) "Manzil / joy" else "Место / адрес",
                            unsure = FineFieldKey.PLACE in unsureFields,
                            uz = uz,
                        )
                        OutlinedTextField(
                            value = placeText,
                            onValueChange = { next ->
                                placeText = next
                                unsureFields = unsureFields - FineFieldKey.PLACE
                            },
                            placeholder = {
                                Text(if (uz) "Koʻcha, chorraha" else "Как в уведомлении: улица, перекрёсток")
                            },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    // Сверка с историей (если не была показана сверху)
                    if (!matchFirst) {
                        FineMatchSectionCard(
                            violationDate = violationDate,
                            manualChoice = manualChoice,
                            matchResult = matchResult,
                            sameDayPasses = sameDayPasses,
                            showDayPasses = showDayPasses,
                            findPass = ::findPass,
                            langCode = langCode,
                            onChoose = { manualChoice = it },
                            onToggleDayPasses = { showDayPasses = !showDayPasses },
                        )
                    }

                    if (request.editing != null) {
                        QuietButton(
                            text = if (uz) "Jarimani oʻchirish" else "Удалить штраф",
                            onClick = { confirmDelete = true },
                            textColor = colors.danger,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                }

                // Нижняя кнопка «Сохранить»
                Surface(
                    color = colors.surface,
                    border = BorderStroke(0.5.dp, colors.hairline),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        if (!canSave) {
                            Text(
                                text = if (violationDate == null) {
                                    if (uz) "Saqlash uchun qoidabuzarlik sanasini koʻrsating." else "Укажите дату нарушения, чтобы сохранить штраф."
                                } else {
                                    if (uz) "Bir nechta oʻxshash oʻtish topildi — oʻzingiznikini tanlang." else "Найдено несколько похожих проездов — выберите свой или «без поездки»."
                                },
                                style = RadarTypography.caption,
                                color = colors.warning,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                        PrimaryButton(
                            text = if (uz) "Saqlash" else "Сохранить",
                            enabled = canSave,
                            onClick = ::saveAndDismiss,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }

    if (confirmDelete && request.editing != null) {
        val editing = request.editing
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = {
                Text(
                    text = if (uz) "Jarimani oʻchirish?" else "Удалить штраф?",
                    style = RadarTypography.headline,
                )
            },
            text = {
                Text(
                    text = if (uz) {
                        "Bogʻlangan kamera oʻtishi yana «Kutilmoqda» holatiga qaytadi."
                    } else {
                        "Если штраф был связан с проездом камеры, он вернётся в статус «ожидается»."
                    },
                    style = RadarTypography.body,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        scope.launch {
                            val passLink = editing.link?.kind as? FineLink.Kind.Pass
                            if (passLink != null) {
                                tripStore.setFineOutcome(
                                    tripId = passLink.tripId,
                                    passId = passLink.passId,
                                    outcome = PassedCamera.FineOutcome.PENDING,
                                )
                            }
                            fineStore.delete(editing.id)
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
                    Text(text = if (uz) "Bekor" else "Отмена")
                }
            },
        )
    }
}

private sealed interface ResolvedFineTarget {
    data class Pass(val tripId: Double, val passId: String) : ResolvedFineTarget
    data class Day(val dayEpochSec: Double) : ResolvedFineTarget
    data object None : ResolvedFineTarget
}

@Composable
private fun ParseFeedbackBanner(feedback: ParseFeedback, uz: Boolean) {
    val colors = LocalRadarColors.current
    when (feedback) {
        ParseFeedback.NotFine -> {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.warning.copy(alpha = 0.14f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = if (uz) {
                        "Matn jarima xabariga oʻxshamaydi (masalan, bank SMS) — maydonlarni qoʻlda toʻldiring."
                    } else {
                        "Не похоже на уведомление о штрафе (например, банковское СМС) — заполните поля вручную."
                    },
                    style = RadarTypography.caption,
                    color = colors.warning,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        ParseFeedback.NothingFound -> {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.warning.copy(alpha = 0.14f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = if (uz) {
                        "Maydonlar aniqlanmadi — qoʻlda kiriting."
                    } else {
                        "Не удалось распознать ни одного поля — заполните вручную."
                    },
                    style = RadarTypography.caption,
                    color = colors.warning,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        is ParseFeedback.Parsed -> {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.success.copy(alpha = 0.12f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (uz) {
                            "Topildi: ${feedback.found.joinToString(", ") { fieldTitle(it, true) }}"
                        } else {
                            "Нашли: ${feedback.found.joinToString(", ") { fieldTitle(it, false) }}"
                        },
                        style = RadarTypography.caption,
                        color = colors.success,
                    )
                    if (feedback.unsure.isNotEmpty()) {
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
private fun FieldHeaderWithCheck(label: String, unsure: Boolean, uz: Boolean) {
    val colors = LocalRadarColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = RadarTypography.caption,
            color = colors.textSecondary,
        )
        if (unsure) {
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = colors.warning.copy(alpha = 0.18f),
            ) {
                Text(
                    text = if (uz) "tekshiring" else "проверьте",
                    style = RadarTypography.caption,
                    color = colors.warning,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun OptionalDatePickerRow(
    title: String,
    date: LocalDate?,
    unsure: Boolean,
    langCode: String,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    Column(modifier = Modifier.fillMaxWidth()) {
        FieldHeaderWithCheck(label = title, unsure = unsure, uz = uz)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QuietButton(
                text = date?.let { formatLocalDate(it, langCode) }
                    ?: (if (uz) "koʻrsatilmagan" else "не указана"),
                onClick = onPick,
                textColor = if (date != null) colors.textPrimary else colors.textTertiary,
                modifier = Modifier.weight(1f),
            )
            if (date != null) {
                QuietButton(
                    text = "✕",
                    onClick = onClear,
                    textColor = colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun FineMatchSectionCard(
    violationDate: LocalDate?,
    manualChoice: ManualMatchChoice?,
    matchResult: FineMatch.Result?,
    sameDayPasses: List<Pair<TripRecord, PassedCamera>>,
    showDayPasses: Boolean,
    findPass: (Double, String) -> PassedCamera?,
    langCode: String,
    onChoose: (ManualMatchChoice?) -> Unit,
    onToggleDayPasses: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    SolidPanel(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = if (uz) "Safar tarixi bilan solishtirish" else "Сверка с историей поездок",
            style = RadarTypography.headline,
            color = colors.textPrimary,
        )
        Spacer(Modifier.height(8.dp))

        if (violationDate == null) {
            Text(
                text = if (uz) {
                    "Sanani kiriting — oʻsha kundagi kameralar bilan solishtiramiz."
                } else {
                    "Укажите дату нарушения — сверим с проездами камер этого дня."
                },
                style = RadarTypography.body,
                color = colors.textSecondary,
            )
        } else {
            when (val ch = manualChoice) {
                is ManualMatchChoice.Pass -> {
                    val pass = findPass(ch.tripId, ch.passId)
                    if (pass != null) {
                        MatchPassCandidateRow(
                            pass = pass,
                            selected = true,
                            badge = if (uz) "Tanlangan oʻtish" else "Выбран проезд",
                            langCode = langCode,
                            onClick = {},
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    QuietButton(
                        text = if (uz) "Qayta solishtirish" else "Сверить заново",
                        onClick = { onChoose(null) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                ManualMatchChoice.None -> {
                    Text(
                        text = if (uz) "Tarixdagi safarsiz saqlanadi" else "Без привязки к поездке",
                        style = RadarTypography.bodyMedium,
                        color = colors.textSecondary,
                    )
                    Spacer(Modifier.height(8.dp))
                    QuietButton(
                        text = if (uz) "Qayta solishtirish" else "Сверить заново",
                        onClick = { onChoose(null) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                null -> {
                    when (val m = matchResult) {
                        is FineMatch.Result.Matched -> {
                            val pass = findPass(m.candidate.tripId, m.candidate.passId)
                            if (pass != null) {
                                MatchPassCandidateRow(
                                    pass = pass,
                                    selected = true,
                                    badge = if (uz) "Mos kamera topildi" else "Нашли проезд камеры",
                                    langCode = langCode,
                                    onClick = {},
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            QuietButton(
                                text = if (uz) "Bu emas — safarsiz saqlash" else "Не тот проезд — без поездки",
                                onClick = { onChoose(ManualMatchChoice.None) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        is FineMatch.Result.Choose -> {
                            Text(
                                text = if (uz) {
                                    "Bir nechta oʻxshash oʻtish topildi — keraklisini tanlang:"
                                } else {
                                    "Похоже на несколько проездов — выберите свой:"
                                },
                                style = RadarTypography.bodyMedium,
                                color = colors.warning,
                            )
                            Spacer(Modifier.height(8.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                m.candidates.forEach { cand ->
                                    val pass = findPass(cand.tripId, cand.passId)
                                    if (pass != null) {
                                        MatchPassCandidateRow(
                                            pass = pass,
                                            selected = false,
                                            badge = formatDeltaSeconds(cand.timeDelta, uz),
                                            langCode = langCode,
                                            onClick = { onChoose(ManualMatchChoice.Pass(cand.tripId, cand.passId)) },
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            QuietButton(
                                text = if (uz) "Hech biri emas — safarsiz" else "Ни один из них — без поездки",
                                onClick = { onChoose(ManualMatchChoice.None) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        is FineMatch.Result.Day -> {
                            Text(
                                text = if (uz) {
                                    "Oʻsha kuni tezlik oshirish boʻlgan, lekin batafsil safar yozuvi eskirgan — kun yakuni bilan bogʻlaymiz."
                                } else {
                                    "В этот день было превышение, но подробная запись поездки уже не хранится — сверим по сводке дня."
                                },
                                style = RadarTypography.body,
                                color = colors.textSecondary,
                            )
                        }
                        FineMatch.Result.None, null -> {
                            Text(
                                text = if (uz) {
                                    "Tarixda mos oʻtish topilmadi — safarsiz saqlaymiz."
                                } else {
                                    "Проезда в истории нет — сохраним штраф без привязки к поездке."
                                },
                                style = RadarTypography.body,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }

            if (sameDayPasses.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = colors.hairline)
                Spacer(Modifier.height(8.dp))
                QuietButton(
                    text = if (showDayPasses) {
                        if (uz) "Shu kun oʻtishlarini yashirish (${sameDayPasses.size})" else "Скрыть проезды дня (${sameDayPasses.size})"
                    } else {
                        if (uz) "Shu kunning barcha kameralari (${sameDayPasses.size})" else "Все проезды этого дня (${sameDayPasses.size})"
                    },
                    onClick = onToggleDayPasses,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (showDayPasses) {
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        sameDayPasses.forEach { (rec, p) ->
                            val isSel = manualChoice == ManualMatchChoice.Pass(rec.id, p.id)
                            MatchPassCandidateRow(
                                pass = p,
                                selected = isSel,
                                badge = null,
                                langCode = langCode,
                                onClick = { onChoose(ManualMatchChoice.Pass(rec.id, p.id)) },
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = if (uz) {
                "Bogʻlangan oʻtish «Ehtimoliy»dan «Kelgan»ga oʻtadi (ikki marta hisoblanmaydi)."
            } else {
                "Сверенный проезд перейдёт из «Возможных» в «Пришедшие» без двойного учёта. Рейтинг не меняется."
            },
            style = RadarTypography.caption,
            color = colors.textTertiary,
        )
    }
}

@Composable
private fun MatchPassCandidateRow(
    pass: PassedCamera,
    selected: Boolean,
    badge: String?,
    langCode: String,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val speedStr = "${pass.speedKmh.roundToInt()} ${RadarFormatting.speedUnit(langCode)}"
    val limitStr = pass.limitKmh?.let { if (uz) " ($it da)" else " при $it" }.orEmpty()

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) colors.success.copy(alpha = 0.12f) else colors.quietFill,
        border = BorderStroke(1.dp, if (selected) colors.success else colors.hairline),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CameraCoinIcon(type = pass.kind, size = 34.dp)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                if (!badge.isNullOrBlank()) {
                    Text(
                        text = badge,
                        style = RadarTypography.caption,
                        color = if (selected) colors.success else colors.accent,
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
                    text = "${RadarFormatting.clockTime(pass.dateEpochSec)} · $speedStr$limitStr",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(if (selected) colors.success else Color.Transparent),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (selected) "✓" else "○",
                    color = if (selected) Color.White else colors.textTertiary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

private fun fieldTitle(key: FineFieldKey, uz: Boolean): String = when (key) {
    FineFieldKey.DATE -> if (uz) "sana" else "дата"
    FineFieldKey.TIME -> if (uz) "vaqt" else "время"
    FineFieldKey.ISSUED -> if (uz) "qaror sanasi" else "дата постановления"
    FineFieldKey.DUE -> if (uz) "toʻlov muddati" else "срок оплаты"
    FineFieldKey.SPEED -> if (uz) "tezlik" else "скорость"
    FineFieldKey.LIMIT -> if (uz) "cheklov" else "лимит"
    FineFieldKey.AMOUNT -> if (uz) "summa" else "сумма"
    FineFieldKey.RESOLUTION -> if (uz) "qaror raqami" else "номер постановления"
    FineFieldKey.PLACE -> if (uz) "manzil" else "место"
}

private fun formatDeltaSeconds(deltaSec: Double, uz: Boolean): String {
    val mins = (abs(deltaSec) / 60.0).roundToInt()
    return if (mins == 0) {
        if (uz) "vaqt mos keladi" else "совпадает по времени"
    } else {
        if (uz) "farq ~$mins daq" else "разница ~$mins мин"
    }
}

internal fun formatLocalDate(date: LocalDate, langCode: String): String =
    date.format(DateTimeFormatter.ofPattern("d MMM yyyy", RadarFormatting.decimalLocale(langCode)))
