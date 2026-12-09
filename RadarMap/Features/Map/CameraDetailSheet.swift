//
//  CameraDetailSheet.swift
//  RadarMap
//
//  Карточка камеры (каркасы 15 и 15б): камера реестра и отметка водителей.
//  Шапка — тип и «…» (Карты, координаты, номер), ниже «что это и сколько
//  можно», ответ «на месте?» строками и тихое «Скрыть».
//

import SwiftUI
import MapKit
import UIKit

struct CameraDetailSheet: View {
    let camera: Camera
    var onRoute: (() -> Void)? = nil
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss

    private enum ReportState: Equatable { case idle, sending, sent, queued }
    @State private var reportState: ReportState = .idle
    /// Догадка о направлении камеры по своим проездам. Считается в .task,
    /// а не в body: разбор истории — не работа для каждого кадра.
    @State private var aim: CameraAim.Verdict = .unknown
    @State private var aimPasses = 0
    /// Действие, ждущее второго касания. Всё, что заставляет камеру замолчать
    /// или стирает данные, — только через подтверждение: «Камеры больше нет»
    /// стояла в 8 pt от «Камера на месте», и промах навсегда выключал
    /// предупреждение о камере, которая стоит (вернуть её было нечем).
    @State private var confirmation: Confirmation?

    private enum Confirmation: Equatable {
        case gone, hide, deleteCustom, cancelMark(Int)

        var title: LocalizedStringKey {
            switch self {
            case .gone:         "Камеры больше нет?"
            case .hide:         "Скрыть камеру?"
            case .deleteCustom: "Удалить камеру?"
            case .cancelMark:   "Убрать отметку?"
            }
        }

        var message: LocalizedStringKey {
            switch self {
            case .gone:
                "Сообщим модератору. Пока он не проверит, камера продолжит предупреждать: если она всё-таки стоит, молчание обойдётся дороже лишнего сигнала."
            case .hide:
                "Скрытая камера не показывается и не предупреждает. Вернуть её можно в Настройках → О приложении → База камер → Скрытые камеры."
            case .deleteCustom:
                "Своя камера исчезнет с карты и перестанет предупреждать."
            case .cancelMark:
                "Отметка исчезнет у всех водителей."
            }
        }
    }

    /// Раскрытые справки: направление, «место уточняется», возможности типа.
    @State private var showsAim = false
    @State private var showsReview = false
    @State private var showsViolations = false

    /// Отметка водителей (15б), а не камера реестра (15).
    private var isMobile: Bool { env.mobile.isMobile(camera) }

    var body: some View {
        // Заголовок — тип (или «Отметка водителей»), а не номер: номер нужен
        // модератору и живёт в «…» вместе с картами и координатами.
        SheetPage(title: Text(isMobile ? String(localized: "Отметка водителей") : camera.kind.displayName)) {
            moreMenu
        } content: {
            summary
            if camera.isApproximate { reviewRow }
            aimRow
            actionsBlock
            violationsRow
            hideBlock
            // К камере не едут — маршрут вторым действием, жёлтой здесь нет.
            routeButton
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .onAppear { env.usage.noteScreen("camera") }
        .confirmationDialog(Text(confirmation?.title ?? ""),
                            isPresented: Binding(get: { confirmation != nil },
                                                 set: { if !$0 { confirmation = nil } }),
                            titleVisibility: .visible,
                            presenting: confirmation) { pending in
            confirmationActions(pending)
        } message: { pending in
            Text(pending.message)
        }
        .task {
            let passes = env.trip.history.flatMap(\.passed)
            aimPasses = passes.count { $0.cameraID == camera.id }
            aim = CameraAim.verdict(passes: passes, cameraID: camera.id, now: Date())
        }
    }

    // MARK: - Что это и сколько можно

    private var summary: some View {
        HStack(alignment: .top, spacing: 12) {
            CameraIcon(kind: camera.kind, side: 44, dashedRim: camera.isUnconfirmedLiveMark,
                       active: camera.isActiveLiveMark(now: Date()))
            VStack(alignment: .leading, spacing: 4) {
                Text(isMobile ? camera.kind.displayName : camera.displayTitle)
                    .font(.rounded(19, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                if let place = placeLine {
                    Text(place)
                        .font(.rounded(15))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                // Доверие — данные отметки, у камеры реестра его нет.
                if isMobile, let trust = trustLine {
                    Text(trust)
                        .font(.rounded(12, .medium))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            Spacer(minLength: 8)
            // Лимит дороги, на которой стоит камера (данные OSM).
            if let limit = env.speedLimits.limit(near: camera.coordinate) {
                VStack(spacing: 2) {
                    SpeedLimitSign(limit: limit, diameter: 46)
                    Text("лимит")
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textTertiary)
                }
                .accessibilityElement(children: .combine)
            }
        }
    }

    /// «1,2 км от вас · Юнусабад» у камеры, «ул. Нурафшон · 600 м от вас» у
    /// отметки. Адрес камеры уже стоит строкой выше — второй раз его не пишем.
    private var placeLine: String? {
        let distance = env.location.currentCoordinate.map {
            String(format: String(localized: "%@ от вас"), Formatting.distance(camera.distance(from: $0)))
        }
        let parts: [String?]
        if isMobile {
            parts = [camera.location.isEmpty ? camera.city : camera.location, distance]
        } else {
            let district = camera.location.isEmpty ? "" : (camera.city.isEmpty ? camera.region : camera.city)
            parts = [distance, district]
        }
        let line = parts.compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ")
        return line.isEmpty ? nil : line
    }

    /// «Подтвердили водители: 3 · 10 мин назад». Неподтверждённую не наряжаем:
    /// точка на испытательном сроке — и карточка честно говорит, что это слух.
    /// Возраст — половина ценности отметки: тренога — это «сейчас».
    private var trustLine: String? {
        guard let trust = env.mobile.confirmation(for: camera.id) else { return nil }
        let fresh = camera.mobileFresh ?? TripodFreshness.Info(created: trust.created,
                                                               confirmed: trust.confirmed)
        let now = Date()
        var parts: [String] = []
        if trust.confirmed {
            parts.append(String(format: String(localized: "Подтвердили водители: %lld"), trust.upvotes + 1))
            if case .confirmed(let minutes)? = TripodFreshness.state(fresh, now: now) {
                parts.append(minutes < 1 ? String(localized: "только что")
                             : String(format: String(localized: "%lld мин назад"), minutes))
            } else if let age = TripodFreshness.card(fresh, now: now) {
                parts.append(age)
            }
        } else {
            parts.append(String(localized: "Ещё не подтверждена"))
            if let age = TripodFreshness.card(fresh, now: now) { parts.append(age) }
        }
        if let doubt = TripodFreshness.doubt(fresh) { parts.append(doubt) }
        return parts.joined(separator: " · ")
    }

    // MARK: - Справки строками

    /// Адрес из реестра не привязан к дороге: одна строка, абзац — по «Подробнее».
    private var reviewRow: some View {
        expandable(title: String(localized: "Место уточняется — предупреждаем с запасом"),
                   symbol: "exclamationmark.triangle.fill", tint: Theme.warning,
                   more: String(localized: "Подробнее"), isOpen: $showsReview) {
            Text("Позиция уточняется: адрес из реестра не удалось привязать к дороге. Предупреждаем о такой камере с запасом.")
        }
    }

    /// Наблюдение о направлении — тем же тоном, что хотспоты треног: догадка
    /// говорит только тогда, когда уверена, и не притворяется фактом.
    ///
    /// На оповещения это не влияет НИКАК и влиять не будет: заглушить камеру
    /// можно лишь по доказательству, что она не наша, а поведение водителей —
    /// не доказательство (см. CameraAim).
    @ViewBuilder private var aimRow: some View {
        if case .oneWay(let bearing) = aim {
            expandable(title: String(format: String(localized: "Похоже, снимает едущих %@"),
                                     CameraAim.cardinal(bearing)),
                       symbol: "arrow.up.forward.circle.fill", tint: Theme.accent, isOpen: $showsAim) {
                Text(String(localized:
                    "Вывод по вашим \(aimPasses) проездам: в эту сторону вы каждый раз сбрасываете скорость, во встречную — нет. Это наблюдение, а не данные реестра: предупреждать о камере мы продолжаем в обе стороны."))
            }
        }
    }

    /// Что умеет комплекс ТАКОГО ТИПА — не что фиксирует именно эта камера.
    /// Реестр МВД содержит всего шесть полей (регион, район, место, тип и две
    /// координаты) и списка нарушений по камере в нём нет: он выводится из типа.
    /// Поэтому заголовок не выдаёт наше предположение за проверенный факт.
    @ViewBuilder private var violationsRow: some View {
        if !isMobile, !camera.localizedViolations.isEmpty {
            expandable(title: String(localized: "Что умеет такой комплекс"),
                       symbol: "checklist", tint: Theme.textSecondary, isOpen: $showsViolations) {
                VStack(alignment: .leading, spacing: 8) {
                    // На языке интерфейса (в базе — узбекская кириллица из egov).
                    ForEach(camera.localizedViolations, id: \.self) { violation in
                        Text(violation.capitalizedFirst)
                            .foregroundStyle(Theme.textPrimary)
                    }
                    Text("Список по каждой камере МВД не публикует — показываем возможности типа")
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textTertiary)
                }
            }
        }
    }

    /// Строка-раскрывашка в карточке. `more` — слово справа вместо шеврона.
    private func expandable<Detail: View>(title: String, symbol: String, tint: Color,
                                          more: String? = nil, isOpen: Binding<Bool>,
                                          @ViewBuilder detail: () -> Detail) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Button {
                withMotion(Motion.standard) { isOpen.wrappedValue.toggle() }
            } label: {
                RowContent(symbol: symbol, tint: tint, title: title, titleWeight: .regular,
                           value: isOpen.wrappedValue ? nil : more, valueKind: .choice,
                           valueTint: Theme.accent,
                           chevron: more == nil, expanded: isOpen.wrappedValue)
                    .padding(.horizontal, RowMetrics.horizontal)
                    .padding(.vertical, RowMetrics.vertical)
                    .frame(minHeight: Theme.controlSize)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle(.row))
            .accessibilityAddTraits(isOpen.wrappedValue ? .isSelected : [])
            if isOpen.wrappedValue {
                detail()
                    .font(.rounded(15))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.leading, RowMetrics.dividerLeading)
                    .padding(.trailing, RowMetrics.horizontal)
                    .padding(.bottom, RowMetrics.vertical)
            }
        }
        .statCard(padding: 0, radius: Theme.cornerMedium)
    }

    // MARK: - Действия

    @ViewBuilder private var routeButton: some View {
        if let onRoute {
            SecondaryButton(title: "Маршрут сюда", systemImage: "arrow.triangle.turn.up.right.circle.fill") {
                dismiss()
                onRoute()
            }
        }
    }

    /// Скрыть камеру реестра у себя — самое опасное действие карточки: камера
    /// замолчит. Тихая разрушающая кнопка с ценой подписью и подтверждением.
    @ViewBuilder private var hideBlock: some View {
        if !isMobile, !env.cameras.isCustom(camera), reportState == .idle {
            VStack(spacing: 6) {
                QuietButton(title: "Скрыть на моей карте", systemImage: "eye.slash", role: .destructive) {
                    confirmation = .hide
                }
                Text("Камера замолчит. Спросим подтверждение")
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textTertiary)
                    .frame(maxWidth: .infinity)
            }
        }
    }

    /// Редкое — в «…»: Карты, координаты и номер камеры для обращения к
    /// модератору.
    private var moreMenu: some View {
        Menu {
            Button {
                let item = MKMapItem(placemark: MKPlacemark(coordinate: camera.coordinate))
                item.name = camera.displayTitle
                item.openInMaps()
            } label: {
                Label("Открыть в Картах", systemImage: "map")
            }
            Button {
                UIPasteboard.general.string = coordinatesText
            } label: {
                Label("Скопировать координаты", systemImage: "doc.on.doc")
            }
            // String(id), не интерполяция Int: та форматирует с группировкой («№2,331»).
            Section(coordinatesText) {
                Text(String(format: String(localized: "Камера №%@"), String(camera.id)))
            }
        } label: {
            Image(systemName: "ellipsis")
                .font(.rounded(15, .semibold))
                .foregroundStyle(Theme.accent)
                .frame(width: 30, height: 30)
                .background(Theme.quietFill, in: Circle())
                .tapTarget()
        }
        .accessibilityLabel(Text("Ещё"))
    }

    private var coordinatesText: String {
        String(format: "%.6f, %.6f", camera.lat, camera.lon)
    }

    /// Отвечать «Стоит»/«Уже нет» — только рядом с отметкой (82): голос с
    /// дивана портит свежесть сильнее, чем молчание.
    private var isNearMark: Bool {
        guard let coordinate = env.location.currentCoordinate else { return false }
        return camera.distance(from: coordinate) <= AppConfig.tripodCardVoteMeters
    }

    @ViewBuilder private var actionsBlock: some View {
        if isMobile {
            VStack(alignment: .leading, spacing: 16) {
                GroupTitle(title: String(localized: "Ещё стоит?"))
                if isNearMark {
                    // Краудсорсинг: подтверждение продлевает жизнь отметки,
                    // «Уже нет» — гасит. «Стоит не там» — третий ответ: отметка
                    // в двухстах метрах от истины всё равно предупреждает о
                    // засаде, и стирать её за неточность — потерять
                    // предупреждение. Сервер считает этот голос дизлайком по
                    // сроку жизни, но показывает модератору отдельно.
                    answerGroup([
                        Answer(id: "here", title: String(localized: "Стоит"), symbol: Icon.pointHere) {
                            Task { await env.mobile.vote(cameraID: camera.id, stillThere: true) }
                            dismiss()
                        },
                        Answer(id: "gone", title: String(localized: "Уже нет"), symbol: Icon.pointGone) {
                            Task { await env.mobile.vote(cameraID: camera.id, stillThere: false) }
                            dismiss()
                        },
                        Answer(id: "misplaced", title: String(localized: "Стоит не там"),
                               symbol: Icon.pointMisplaced) {
                            Task {
                                await env.mobile.vote(cameraID: camera.id, stillThere: false,
                                                      origin: "misplaced")
                            }
                            dismiss()
                        },
                    ])
                } else {
                    Label("Ответить «Стоит» или «Уже нет» можно рядом с отметкой", systemImage: "location")
                        .font(.rounded(15))
                        .foregroundStyle(Theme.textSecondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                if let mine = env.mobile.cancellableReportID(),
                   env.mobile.idOffsetApplied(mine) == camera.id {
                    QuietButton(title: "Убрать мою отметку", systemImage: "trash", role: .destructive) {
                        confirmation = .cancelMark(mine)
                    }
                }
            }
        } else if env.cameras.isCustom(camera) {
            QuietButton(title: "Удалить камеру", systemImage: "trash", role: .destructive) {
                confirmation = .deleteCustom
            }
        } else {
            reportBlock
        }
    }

    /// Ответ строкой 44: три ответа одной раскладкой, без «хорошо/плохо».
    private struct Answer: Identifiable {
        let id: String
        let title: String
        let symbol: String
        let action: () -> Void
    }

    private func answerGroup(_ answers: [Answer]) -> some View {
        VStack(spacing: 0) {
            ForEach(Array(answers.enumerated()), id: \.element.id) { index, answer in
                if index > 0 {
                    Divider().overlay(Theme.stroke)
                        .padding(.leading, RowMetrics.dividerLeading)
                }
                Button(action: answer.action) {
                    RowContent(symbol: answer.symbol, tint: Theme.accent, title: answer.title)
                        .padding(.horizontal, RowMetrics.horizontal)
                        .padding(.vertical, RowMetrics.vertical)
                        .frame(minHeight: Theme.controlSize)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle(.row))
            }
        }
        .statCard(padding: 0, radius: Theme.cornerMedium)
    }

    // MARK: - Репорт об ошибке в базе

    /// Обратная связь по камере: репорт уходит на сервер (ручная модерация).
    /// «Её нет» сама камеру НЕ глушит: раньше жалоба сразу скрывала её у себя,
    /// то есть одно касание (или промах) выключало предупреждение до конца
    /// жизни приложения. Теперь заглушить можно только явно — второй кнопкой
    /// подтверждения, и вернуть — в Настройках.
    private var reportBlock: some View {
        VStack(alignment: .leading, spacing: 16) {
            GroupTitle(title: String(localized: "Камера на месте?"))

            switch reportState {
            case .sent, .queued:
                Label(reportState == .sent
                      ? "Спасибо! Проверим и обновим базу."
                      : "Спасибо! Отправим, когда появится связь.",
                      systemImage: "checkmark.circle.fill")
                    .font(.rounded(15, .semibold))
                    .foregroundStyle(Theme.success)
                    .frame(maxWidth: .infinity)
                    .statePanel(Theme.success, radius: Theme.cornerMedium, padding: 14)
                    .transition(.scale(scale: 0.9).combined(with: .opacity))
            case .sending:
                HStack(spacing: 10) {
                    ProgressView().controlSize(.small)
                    Text("Отправляем…")
                        .font(.rounded(15, .medium))
                        .foregroundStyle(Theme.textSecondary)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 14)
            case .idle:
                // Краудсорс в обе стороны: «На месте» гасит ложные gone-репорты —
                // база чистится голосами водителей, а не только жалобами.
                answerGroup([
                    Answer(id: "here", title: String(localized: "На месте"), symbol: Icon.pointHere) {
                        sendReport(.stillHere)
                    },
                    Answer(id: "gone", title: String(localized: "Её нет"), symbol: Icon.pointGone) {
                        confirmation = .gone
                    },
                    Answer(id: "misplaced", title: String(localized: "Стоит не там"),
                           symbol: Icon.pointMisplaced) {
                        sendReport(.wrongLocation)
                    },
                ])
            }
        }
        .motionAnimation(Motion.standard, value: reportState)
    }

    /// Кнопки подтверждения. Глушащее действие — `.destructive`, и у жалобы
    /// «нет камеры» оно второе, а первое — просто сообщить.
    @ViewBuilder private func confirmationActions(_ pending: Confirmation) -> some View {
        switch pending {
        case .gone:
            Button("Сообщить") { sendReport(.gone) }
            Button("Сообщить и не предупреждать", role: .destructive) {
                sendReport(.gone, hideLocally: true)
            }
        case .hide:
            Button("Скрыть", role: .destructive) {
                env.cameras.hide(camera)
                dismiss()
            }
        case .deleteCustom:
            Button("Удалить", role: .destructive) {
                env.cameras.deleteCustom(camera)   // revision → MapScreen обновит карту и мониторинг
                dismiss()
            }
        case .cancelMark(let id):
            Button("Убрать", role: .destructive) {
                Task { await env.mobile.cancelReport(id: id) }
                dismiss()
            }
        }
        Button("Отмена", role: .cancel) {}
    }

    private func sendReport(_ reason: CameraReportReason, hideLocally: Bool = false) {
        reportState = .sending
        Task {
            // Очередь никогда не теряет репорт: сервер недоступен → дошлём позже.
            let outcome = await env.feedback.reportCamera(camera, reason: reason,
                                                          dbVersion: env.cameras.dbVersion)
            reportState = outcome == .sent ? .sent : .queued
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            // Только по явному выбору «и не предупреждать» — см. reportBlock.
            if hideLocally {
                env.cameras.hide(camera)
            }
            await Task.pause(seconds: 1.4)
            dismiss()
        }
    }
}

private extension String {
    var capitalizedFirst: String {
        guard let first else { return self }
        return first.uppercased() + dropFirst()
    }
}
