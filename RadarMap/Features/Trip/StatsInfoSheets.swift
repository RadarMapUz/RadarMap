//
//  StatsInfoSheets.swift
//  RadarMap
//
//  Расшифровки Итогов: из чего складывается сумма возможных штрафов и детали
//  достижений. Открываются тапом по карточкам — цифрам можно доверять, только
//  когда понятно, откуда они берутся.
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

// MARK: - Как считаем экономию

/// «Откуда сумма», ступени штрафа и «как считаем» — раскрывашкой внутри
/// «Возможных штрафов» (6.9). Был отдельный экран с тем же заголовком и
/// своей шапкой-суммой: два «Возможных штрафа» с двумя способами посчитать
/// одно и то же, и на расхождении демо-данных они показывали разные суммы.
struct FinesExplainer: View {
    var interval: DateInterval = DateInterval(start: .distantPast, end: Date())
    @Environment(AppEnvironment.self) private var env
    @State private var sources: [FineSource] = []

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            sourcesSection
            fineTable
            method
        }
        // И на смену данных: отметка «не пришёл» на этом же экране должна
        // сразу убрать камеру из «Откуда сумма».
        .task(id: "\(interval.start.timeIntervalSince1970)|\(env.trip.dataRevision)") {
            sources = RatingBreakdown.fineSources(records: env.trip.history, in: interval)
        }
    }

    /// Откуда взялась сумма: камеры от дорогих к дешёвым. Сумма строк равна
    /// общему риску за то же окно — блок можно проверить сложением.
    /// Данные из .task, не из body: полный перебор истории со всеми проездами
    /// на каждый пересчёт вьюхи — ровно то, от чего ушёл RatingDetailSheet.
    /// Одна камера — та же сумма, что шапка листа и строка проезда над ней:
    /// «Откуда сумма» говорило её третий раз подряд (34). Список — с двух.
    @ViewBuilder private var sourcesSection: some View {
        if sources.count >= 2 {
            infoCard(title: String(localized: "Откуда сумма")) {
                ForEach(sources.prefix(AppConfig.fineSourcesVisibleRows)) { source in
                    HStack(spacing: 10) {
                        SymbolIcon(Icon.cameras, size: 15, weight: .bold)
                            .foregroundStyle(Theme.danger)
                            .frame(width: 28, height: 28)
                            .background(Theme.quietFill, in: Circle())
                        VStack(alignment: .leading, spacing: 1) {
                            Text(source.location)
                                .font(.rounded(15, .semibold))
                                .foregroundStyle(Theme.textPrimary)
                                .lineLimit(2)
                            Text(String(format: String(localized: "штрафуемых проездов: %lld"),
                                        source.times))
                                .font(.rounded(12))
                                .foregroundStyle(Theme.textTertiary)
                        }
                        Spacer(minLength: 8)
                        Text(Formatting.money(source.sum))
                            .font(.rounded(15, .bold).monospacedDigit())
                            .foregroundStyle(Theme.danger)
                    }
                    .accessibilityElement(children: .combine)
                }
                let rest = sources.dropFirst(AppConfig.fineSourcesVisibleRows)
                if !rest.isEmpty {
                    HStack {
                        Text(String(format: String(localized: "Остальные камеры: %lld"), rest.count))
                            .font(.rounded(15))
                            .foregroundStyle(Theme.textTertiary)
                        Spacer(minLength: 0)
                        Text(Formatting.money(rest.reduce(0) { $0 + $1.sum }))
                            .font(.rounded(15, .semibold).monospacedDigit())
                            .foregroundStyle(Theme.textTertiary)
                    }
                }
            }
        }
    }

    private var fineTable: some View {
        infoCard(title: String(localized: "Штрафы за превышение — ст. 128-3 КоАО")) {
            fineRow(String(localized: "+6…20 км/ч"), brv: 1)
            fineRow(String(localized: "+21…40 км/ч"), brv: 5)
            fineRow(String(localized: "свыше +40 км/ч"), brv: 9)
            Text("Первые ~\(Int(FineSchedule.toleranceKmh)) км/ч сверх лимита камеры обычно не штрафуют. Суммы — первая фиксация, повторные нарушения заметно дороже.")
                .font(.rounded(12))
                .foregroundStyle(Theme.textTertiary)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.top, 4)
        }
    }

    private func fineRow(_ range: String, brv: Double) -> some View {
        HStack {
            Text(range)
                .font(.rounded(15, .semibold).monospacedDigit())
                .foregroundStyle(Theme.textPrimary)
            Spacer()
            Text(brv == 1 ? String(localized: "1 БРВ") : String(format: String(localized: "%lld БРВ"), Int(brv)))
                .font(.rounded(15, .medium))
                .foregroundStyle(Theme.textTertiary)
            Text(Formatting.money(brv * FineSchedule.brv))
                .font(.rounded(15, .bold).monospacedDigit())
                .foregroundStyle(Theme.danger)
                .frame(width: 130, alignment: .trailing)
        }
    }

    private var method: some View {
        infoCard(title: String(localized: "Как считаем")) {
            Text("Берём каждый проезд камеры, у которой известен лимит дороги, и сравниваем с ним скорость в точке фиксации. Попал в штрафную ступень — прибавляем её сумму к риску. Проезды камер без известного лимита не считаем нарушением: выдумывать превышение мы не вправе.")
                .font(.rounded(15))
                .foregroundStyle(Theme.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
            Text("Это оценка, а не выписанные штрафы: повторность нарушений и допуски конкретных камер нам неизвестны.")
                .font(.rounded(12))
                .foregroundStyle(Theme.textTertiary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}

// MARK: - Деталь достижения

struct AchievementInfoSheet: View {
    let badge: Achievement
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss
    @State private var shareSubject: ShareSubjectBox?

    /// Лист поверх «Итогов» (каркас 08.12, окно 19): «Готово» справа,
    /// статус — серым тегом, «Поделиться» — главное действие; не полученное —
    /// прогресс без кнопки.
    var body: some View {
        NavigationStack {
            // Прокрутка обязательна: длинное описание на узбекском и крупный
            // шрифт не влезали в фиксированную высоту.
            ScrollView {
                VStack(spacing: 14) {
                    ZStack {
                        if badge.earned {
                            Circle().fill(Theme.accentFill)
                        } else {
                            Circle().fill(Theme.surface)
                            Circle()
                                .trim(from: 0, to: badge.fraction)
                                .stroke(Theme.accent.opacity(0.6),
                                        style: StrokeStyle(lineWidth: 4, lineCap: .round))
                                .rotationEffect(.degrees(-90))
                                .padding(2)
                        }
                        Image(systemName: badge.icon)
                            .font(.rounded(30, .semibold))
                            .foregroundStyle(badge.earned ? Theme.onAccentFill : Theme.textTertiary)
                    }
                    .frame(width: 84, height: 84)
                    .padding(.top, 8)
                    .accessibilityHidden(true)

                    Text(badge.detail)
                        .font(.rounded(15))
                        .foregroundStyle(Theme.textSecondary)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 28)

                    if badge.earned {
                        StatusTag(title: String(localized: "Получено"))
                        // Делиться можно только взятой планкой: полоса прогресса
                        // наружу читается как жалоба, а не как достижение.
                        PrimaryButton(title: "Поделиться", systemImage: Icon.export) {
                            shareSubject = ShareSubjectBox(
                                subject: .achievement(badge, lifetime: env.trip.lifetime))
                        }
                        .padding(.horizontal, 16)
                        .padding(.top, 8)
                    } else {
                        VStack(spacing: 6) {
                            MeterBar(value: badge.fraction)
                                .padding(.horizontal, 40)
                            Text(String(format: String(localized: "%1$@ из %2$@ · %3$@"),
                                        Self.count(badge.progress), Self.count(badge.target),
                                        Formatting.decimal(badge.fraction * 100, digits: 0) + "\u{00A0}%"))
                                .font(.rounded(15, .semibold).monospacedDigit())
                                .foregroundStyle(Theme.textSecondary)
                            Text("Поделиться можно после получения")
                                .font(.rounded(12))
                                .foregroundStyle(Theme.textTertiary)
                        }
                        .padding(.top, 2)
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.bottom, 16)
            }
            .scrollBounceBehavior(.basedOnSize)
            .background(Theme.background)
            .navigationTitle(Text(badge.title))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Готово") { dismiss() } }
            }
        }
        .sheet(item: $shareSubject) { box in
            SharePreviewSheet(subject: box.subject)
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    private static func count(_ value: Double) -> String {
        value >= 100 ? "\(Int(value.rounded()))"
            : value == value.rounded() ? "\(Int(value))" : Formatting.decimal(value)
    }
}

// MARK: - Общий каркас карточки

@ViewBuilder
private func infoCard(title: String, @ViewBuilder content: () -> some View) -> some View {
    VStack(alignment: .leading, spacing: 12) {
        SectionHeader(title)
        content()
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .statCard()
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
                VStack(alignment: .leading, spacing: 16) {
                    numbers
                    method
                    limits
                }
                .padding(20)
            }
            .background(Theme.background)
            .navigationTitle("Предупреждения")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Готово") { dismiss() } }
            }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
    }

    private var numbers: some View {
        VStack(spacing: 10) {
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
                .font(.rounded(15, .medium))
                .foregroundStyle(Theme.textSecondary)
            Spacer(minLength: 8)
            Text(value)
                .font(.rounded(19, .heavy).monospacedDigit())
                .foregroundStyle(tint)
        }
        .accessibilityElement(children: .combine)
    }

    private var method: some View {
        VStack(alignment: .leading, spacing: 8) {
            SectionHeader(String(localized: "Как считаем"))
            Text("«Проехали» — камера, мимо которой вы прошли вплотную: ближе 40 метров от неё. Это география, а не наше решение. Из доли уходят только камеры чужой дороги — встречной стороны или поперечной улицы, — и только когда фильтр доказал это по направлению, оси или ширине их дороги. Их число показано отдельно, чтобы цифру нельзя было подкрутить, ослабив собственные фильтры.")
                .font(.rounded(15))
                .foregroundStyle(Theme.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
            Text("«Названо заранее» — предупреждение прозвучало дальше 80 метров, то есть ещё было время отпустить газ. Если оно прозвучало ближе, мы считаем это отдельно: формально сказали, а по делу — нет.")
                .font(.rounded(15))
                .foregroundStyle(Theme.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
            Text("«Впустую» — сказали о камере, мимо которой вы так и не проехали. Само по себе это не ошибка: вы могли свернуть. Но если таких много, значит приложение пугает зря.")
                .font(.rounded(15))
                .foregroundStyle(Theme.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .statCard()
    }

    private var limits: some View {
        VStack(alignment: .leading, spacing: 8) {
            SectionHeader(String(localized: "Чего эта цифра не знает"))
            Text("Почему приложение промолчало об остальных, счётчик не разбирает. «Свои» камеры, о которых голос молчит намеренно, считаются названными: предупреждение о них сработало, хоть и без голоса.")
                .font(.rounded(15))
                .foregroundStyle(Theme.textTertiary)
                .fixedSize(horizontal: false, vertical: true)
            Text("Наружу уходят только эти суммы. Ни координат камер, ни времени проездов в отчёт не попадает.")
                .font(.rounded(12))
                .foregroundStyle(Theme.textTertiary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .statCard()
    }
}
