//
//  StatsInfoSheets.swift
//  RadarMap
//
//  Расшифровки Итогов: единственная страница «Как считаем», детали
//  достижений и охват предупреждений. Цифрам можно доверять, только когда
//  понятно, откуда они берутся, — но объяснение одно, а не по странице на число.
//
//  Разбор рейтинга здесь больше не живёт: он вырос из расшифровки в отдельный
//  экран со своим стеком — RatingDetailSheet.
//
//  Шиты получают ТУ ЖЕ сводку, которую показала карточка, и подпись её окна.
//  Раньше они читали собственные агрегаты с зашитыми 30 днями: в шапке было
//  «85 за неделю», по тапу открывалось «82 за 30 дней» — пользователь нажимал
//  на цифру и получал другую.
//

import SwiftUI

// MARK: - Как считаем — одна страница на раздел

/// Единственная страница «Как считаем» в «Итогах» (docs/design_language.md,
/// 4.9): рейтинг, скорость у камер, штрафы, предупреждения, пробки и скорость
/// вне камер. Раньше своя страница была у рейтинга, проезда, штрафов, дороги
/// и предупреждений — шесть объяснений одного счёта разными словами.
/// Открывается из любого раздела уровнем его стека.
struct ItogiMethodPage: View {
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Theme.Space.edge) {
                ItogiMethodSections()
            }
            .padding(Theme.Space.edge)
        }
        .bandChrome(Text("Как считаем"))
    }
}

/// Строка-вход на страницу «Как считаем» — одна на раздел.
struct ItogiMethodLink: View {
    var title: String = String(localized: "Как считаем")

    var body: some View {
        NavigationLink {
            ItogiMethodPage()
        } label: {
            RowContent(symbol: Icon.method, title: title, chevron: true)
                .padding(.horizontal, RowMetrics.horizontal)
                .padding(.vertical, RowMetrics.vertical)
                .frame(minHeight: Theme.controlSize)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle(.row))
        .statCard(padding: 0)
    }
}

/// Тексты страницы — отдельно: разбор рейтинга ставит их под свои числа.
struct ItogiMethodSections: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        section(String(localized: "Шкала")) {
            ForEach(ItogiRating.Level.allCases.reversed(), id: \.self) { level in
                HStack(spacing: Theme.Space.gap) {
                    Circle().fill(Theme.scoreMark(level.range.lowerBound)).frame(width: 10, height: 10)
                    Text(verbatim: "\(level.range.lowerBound)–\(level.range.upperBound)")
                        .font(.ui(15, .semibold).monospacedDigit())
                        .foregroundStyle(Theme.textPrimary)
                        .frame(width: 72, alignment: .leading)
                    Text(level.title)
                        .font(.ui(15))
                        .foregroundStyle(Theme.textSecondary)
                    Spacer(minLength: 0)
                }
            }
        }
        section(String(localized: "Из чего складывается")) {
            paragraph(String(localized: "Каждый проезд камеры с известным лимитом: берём минимальную скорость в 80 м перед камерой — разгон после проезда не считается. От +2 км/ч балл снимается («на грани»), со штрафной ступени — сильнее всего."))
            paragraph(String(localized: "Резкие разгоны и торможения по треку поездки снижают балл."))
            paragraph(String(localized: "Рейтинг периода — среднее баллов, взвешенное по километрам: длинная трасса влияет на него сильнее, чем поездка до магазина."))
            paragraph(String(localized: "Лимит дороги — из OpenStreetMap, но ниже 60 км/ч мы по нему не судим: камеры в городе с меньшей скорости не фиксируют. Штраф — оценка первой фиксации: повторность нарушений и допуски конкретной камеры нам неизвестны."),
                      secondary: true)
        }
        section(String(localized: "Штрафы за превышение — ст. 128-3 КоАО")) {
            ForEach(FineSchedule.steps.indices, id: \.self) { index in
                fineRow(stepRange(index), brv: FineSchedule.steps[index].brvCount)
            }
            paragraph(String(format: String(localized: "Из замеренной скорости закон вычитает %lld км/ч, и только потом выбирается ступень; в таблице вычет уже учтён. Отдельной ступени за повтор в статье нет, но при повторе в течение года не действует скидка за быструю оплату. Суммы — без скидки."), Int(FineSchedule.toleranceKmh)),
                      secondary: true)
            paragraph(String(localized: "Берём каждый проезд камеры, у которой известен лимит дороги, и сравниваем с ним скорость в точке фиксации. Попал в штрафную ступень — прибавляем её сумму к риску. Проезды камер без известного лимита не считаем нарушением: выдумывать превышение мы не вправе."))
            if env.trip.hasPreviousFineScale {
                paragraph(String(localized: "Часть суммы за прошлые дни посчитана по прежней шкале: их проезды не сохранились."),
                          secondary: true)
            }
        }
        section(String(localized: "Штрафные баллы ГАИ — ст. 34-1 КоАО")) {
            ForEach(FineSchedule.steps.indices, id: \.self) { index in
                HStack(spacing: Theme.Space.gap) {
                    Text(stepRange(index))
                        .font(.ui(15, .semibold).monospacedDigit())
                        .foregroundStyle(Theme.textPrimary)
                    Spacer(minLength: Theme.Space.gap)
                    Text(Formatting.lawPoints(FineSchedule.steps[index].lawPoints))
                        .font(.ui(15, .bold).monospacedDigit())
                        .foregroundStyle(Theme.textSecondary)
                }
            }
            paragraph(String(localized: "Это не баллы рейтинга: их начисляет ГАИ в системе E-jarimaball, настоящий счёт — там. Мы оцениваем по проездам камер и внесённым постановлениям; нарушения, которых приложение не видело, в оценку не входят. Счёт идёт год с первого нарушения, полгода без нарушений снимают 2 балла. С 1 апреля 2026 баллы идут и за нарушения с камер — владельцу машины, если другой водитель не подтверждён в личном кабинете. Больше 12 за год — материалы уходят в суд, лишение прав от полугода."),
                      secondary: true)
        }
        section(String(localized: "Предупреждения")) {
            paragraph(String(localized: "«Проехали» — камера, мимо которой вы прошли вплотную: ближе 40 метров от неё. Это география, а не наше решение. Из доли уходят только камеры чужой дороги — встречной стороны или поперечной улицы, — и только когда фильтр доказал это по направлению, оси или ширине их дороги. Их число показано отдельно, чтобы цифру нельзя было подкрутить, ослабив собственные фильтры."))
            paragraph(String(localized: "«Названо заранее» — предупреждение прозвучало дальше 80 метров, то есть ещё было время отпустить газ. Если оно прозвучало ближе, мы считаем это отдельно: формально сказали, а по делу — нет."))
            paragraph(String(localized: "«Впустую» — сказали о камере, мимо которой вы так и не проехали. Само по себе это не ошибка: вы могли свернуть. Но если таких много, значит приложение пугает зря."))
        }
        section(String(localized: "Пробки")) {
            paragraph(String(localized: "Считаем по вашим трекам на телефоне: три минуты подряд медленнее 10 км/ч — пробка, короткий светофор — нет. Заезды по пути (магазин, заправка) не входят. Места и часы — по поездкам этого периода."))
        }
        section(String(localized: "Скорость вне камер")) {
            paragraph(String(localized: "Это не про штрафы: путь у камер сюда не входит, у них своя карточка. Считаем по лимиту дороги из OpenStreetMap, когда он известен, и только заметные превышения — на 10 км/ч и больше. С телефона ничего не уходит."))
        }
    }

    /// Диапазон ступени в СЫРОМ превышении — как его показывает приложение:
    /// «+6…25 км/ч» при границе закона «до 20» и вычете 5.
    private func stepRange(_ index: Int) -> String {
        let tolerance = Int(FineSchedule.toleranceKmh)
        let lower = index > 0 ? Int(FineSchedule.steps[index - 1].upToKmh ?? 0) : 0
        guard let upper = FineSchedule.steps[index].upToKmh else {
            return String(format: String(localized: "свыше +%lld км/ч"), lower + tolerance)
        }
        return String(format: String(localized: "+%1$lld…%2$lld км/ч"), lower + tolerance + 1, Int(upper) + tolerance)
    }

    private func section(_ title: String, @ViewBuilder content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            GroupTitle(title: title)
            VStack(alignment: .leading, spacing: Theme.Space.inset) {
                content()
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .statCard()
        }
    }

    private func paragraph(_ text: String, secondary: Bool = false) -> some View {
        Text(text)
            .font(.ui(15))
            .foregroundStyle(secondary ? Theme.textSecondary : Theme.textPrimary)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func fineRow(_ range: String, brv: Double) -> some View {
        HStack(spacing: Theme.Space.gap) {
            Text(range)
                .font(.ui(15, .semibold).monospacedDigit())
                .foregroundStyle(Theme.textPrimary)
            Spacer(minLength: Theme.Space.gap)
            Text(brv == 1 ? String(localized: "1 БРВ") : String(format: String(localized: "%lld БРВ"), Int(brv)))
                .font(.ui(15))
                .foregroundStyle(Theme.textSecondary)
            Text(Formatting.money(brv * FineSchedule.brv))
                .font(.ui(15, .bold).monospacedDigit())
                .foregroundStyle(Theme.danger)
                .frame(width: 130, alignment: .trailing)
        }
    }
}

// MARK: - Деталь достижения

struct AchievementInfoSheet: View {
    let badge: Achievement
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss
    @State private var shareSubject: ShareSubjectBox?
    /// Полученный значок встречает вспышкой искр, не полученный — кольцо дорастает до прогресса.
    @State private var celebrate = 0
    @State private var shown = false

    /// Лист поверх «Итогов» (каркас 08.12, окно 19): «Готово» справа,
    /// статус — серым тегом, «Поделиться» — главное действие; не полученное —
    /// прогресс без кнопки.
    var body: some View {
        SheetPage(title: Text(badge.title), scrolls: false) {
            // Прокрутка обязательна: длинное описание на узбекском и крупный
            // шрифт не влезали в фиксированную высоту.
            ScrollView {
                VStack(spacing: Theme.Space.inset) {
                    ZStack {
                        if badge.earned {
                            Circle().fill(Theme.accentFill)
                        } else {
                            Circle().fill(Theme.surface)
                            Circle()
                                .trim(from: 0, to: shown ? badge.fraction : 0)
                                .stroke(Theme.accent.opacity(0.6),
                                        style: StrokeStyle(lineWidth: 4, lineCap: .round))
                                .rotationEffect(.degrees(-90))
                                .padding(Theme.Space.tight)
                        }
                        Image(systemName: badge.icon)
                            .font(.ui(30, .semibold))
                            .foregroundStyle(badge.earned ? Theme.onAccentFill : Theme.textTertiary)
                            .symbolEffect(.bounce, options: .nonRepeating, value: celebrate)
                    }
                    .frame(width: 84, height: 84)
                    .scaleEffect(shown || !badge.earned ? 1 : 0.7)
                    .overlay {
                        if badge.earned, !Motion.isReduced {
                            SparkBurst(trigger: celebrate, reach: 64)
                        }
                    }
                    .sensoryFeedback(.success, trigger: celebrate)
                    .task {
                        guard !Motion.isReduced else {
                            shown = true
                            return
                        }
                        do {
                            try await Task.sleep(for: .milliseconds(250))
                        } catch {
                            return
                        }
                        withMotion(Motion.release) { shown = true }
                        if badge.earned { celebrate += 1 }
                    }
                    .padding(.top, Theme.Space.gap)
                    .accessibilityHidden(true)

                    Text(badge.detail)
                        .font(.ui(15))
                        .foregroundStyle(Theme.textSecondary)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, Theme.Space.section)

                    if badge.earned {
                        StatusTag(title: String(localized: "Получено"))
                        // Делиться можно только взятой планкой: полоса прогресса
                        // наружу читается как жалоба, а не как достижение.
                        PrimaryButton(title: "Поделиться", systemImage: Icon.export) {
                            shareSubject = ShareSubjectBox(
                                subject: .achievement(badge, lifetime: env.trip.lifetime))
                        }
                        .padding(.horizontal, Theme.Space.edge)
                        .padding(.top, Theme.Space.gap)
                    } else {
                        VStack(spacing: Theme.Space.tight) {
                            MeterBar(value: badge.fraction)
                                .padding(.horizontal, Theme.Space.section)
                            Text(String(format: String(localized: "%1$@ из %2$@ · %3$@"),
                                        Self.count(badge.progress), Self.count(badge.target),
                                        Formatting.decimal(badge.fraction * 100, digits: 0) + "\u{00A0}%"))
                                .font(.ui(15, .semibold).monospacedDigit())
                                .foregroundStyle(Theme.textSecondary)
                            Text("Поделиться можно после получения")
                                .font(.ui(15))
                                .foregroundStyle(Theme.textSecondary)
                        }
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.bottom, Theme.Space.edge)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .sheet(item: $shareSubject) { box in
            SharePreviewSheet(subject: box.subject)
        }
        .presentationDetents([.medium, .large])
    }

    private static func count(_ value: Double) -> String {
        value >= 100 ? "\(Int(value.rounded()))"
            : value == value.rounded() ? "\(Int(value))" : Formatting.decimal(value)
    }
}

// MARK: - Как считаем охват предупреждений

/// Расшифровка карточки «Предупреждения».
///
/// Цифра, которой приложение оценивает само себя, обязана объяснять свой
/// метод — иначе это не измерение, а самореклама. Здесь честно сказано и про
/// знаменатель, и про то, чего метрика НЕ умеет.
struct AlertRecallInfoSheet: View {
    let tally: AlertRecall.Tally
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: Theme.Space.edge) {
                    numbers
                    limits
                    ItogiMethodLink()
                }
                .padding(Theme.Space.edge)
            }
            .bandChrome(Text("Предупреждения"), nav: .done({ dismiss() }))
        }
        .presentationDetents([.large])
        .sheetChrome()
    }

    private var numbers: some View {
        VStack(spacing: Theme.Space.gap) {
            row(String(localized: "камер проехали"), "\(tally.passed)", Theme.textPrimary)
            row(String(localized: "из них на чужой дороге"), "\(tally.notOurs)", Theme.textTertiary)
            row(String(localized: "названо заранее"), "\(tally.warned)", Theme.success)
            row(String(localized: "названо вплотную"), "\(tally.late)", Theme.warning)
            row(String(localized: "без предупреждения"), "\(tally.silent)", Theme.danger)
            row(String(localized: "предупреждений впустую"), "\(tally.unused)", Theme.textTertiary)
        }
        .statCard()
    }

    private func row(_ title: String, _ value: String, _ tint: Color) -> some View {
        HStack {
            Text(title)
                .font(.ui(15, .regular))
                .foregroundStyle(Theme.textSecondary)
            Spacer(minLength: Theme.Space.gap)
            Text(value)
                .font(.ui(19, .bold).monospacedDigit())
                .foregroundStyle(tint)
        }
        .accessibilityElement(children: .combine)
    }

    private var limits: some View {
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            Text("Чего эта цифра не знает")
                .font(.ui(TypeRole.heading, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .accessibilityAddTraits(.isHeader)
            Text("Почему приложение промолчало об остальных, счётчик не разбирает. «Свои» камеры, о которых голос молчит намеренно, считаются названными: предупреждение о них сработало, хоть и без голоса.")
                .font(.ui(15))
                .foregroundStyle(Theme.textTertiary)
                .fixedSize(horizontal: false, vertical: true)
            Text("Наружу уходят только эти суммы. Ни координат камер, ни времени проездов в отчёт не попадает.")
                .font(.ui(15))
                .foregroundStyle(Theme.textTertiary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .statCard()
    }
}
