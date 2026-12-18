//
//  CameraDetailSheet.swift
//  RadarMap
//
//  Карточка камеры (каркасы 15 и 15б): камера реестра и отметка водителей.
//  Одна шапка — тип и адрес, «…» (Карты, координаты, номер); ниже факты
//  строками одной карточки (монета типа — единственное цветное пятно), ответ
//  «на месте?» строками и тихое «Скрыть» (язык дизайна, 4.8).
//

import SwiftUI
import MapKit
import UIKit

struct CameraDetailSheet: View {
    let camera: Camera
    /// Поколение выбора (CameraSelection): отложенное действие проверяет его,
    /// прежде чем менять лист, — к этому времени лист может быть уже о другой.
    var generation = 0
    var scrollPosition: Binding<ScrollPosition>? = nil
    /// Лист всё ещё о камере этого поколения.
    var isCurrent: (Int) -> Bool = { _ in true }
    /// Закрыть лист, если он ещё о камере этого поколения.
    var close: (Int) -> Void = { _ in }
    var onRoute: ((Camera) -> Void)? = nil
    /// Высота краткого размера: от верха листа до конца карточки фактов.
    var onPeekHeight: ((CGFloat) -> Void)? = nil
    @Environment(AppEnvironment.self) private var env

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
        // Заголовок — тип, подпись — адрес: номер нужен модератору и живёт в
        // «…» вместе с картами и координатами. Второго заголовка ниже нет.
        SheetPage(title: Text(camera.kind.displayName), caption: headerCaption.map { Text(verbatim: $0) },
                  onClose: { close(generation) }, scrollPosition: scrollPosition) {
            moreMenu
        } content: {
            facts
            actionsBlock
                // Краткий размер листа кончается там, где начинаются действия:
                // шапка и факты видны, ответы — по раскрытию.
                .onGeometryChange(for: CGFloat.self) {
                    $0.frame(in: .named(CameraDetailHost.space)).minY
                } action: { onPeekHeight?($0) }
            hideBlock
            // К камере не едут — маршрут вторым действием, жёлтой здесь нет.
            routeButton
        }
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

    /// Адрес камеры; у отметки — «Отметка водителей · ул. Нурафшон».
    private var headerCaption: String? {
        let place = isMobile ? (camera.location.isEmpty ? camera.city : camera.location) : camera.displayTitle
        let parts = isMobile ? [String(localized: "Отметка водителей"), place] : [place]
        let line = parts.filter { !$0.isEmpty }.joined(separator: " · ")
        return line.isEmpty ? nil : line
    }

    /// Факты одной карточкой: где камера и лимит, доверие к отметке, справки.
    /// Первая строка — только когда ей есть что сказать сверх шапки: без
    /// расстояния, района, доверия и лимита она повторяла бы тип из шапки.
    @ViewBuilder private var facts: some View {
        let place = placeLine
        let trust = isMobile ? trustLine : nil
        let limit = env.speedLimits.knownLimit(for: camera)
        let hasSummary = place != nil || trust != nil || limit != nil
        let rows = [hasSummary, camera.isApproximate, aimIsOneWay,
                    !isMobile && !camera.localizedViolations.isEmpty]
        if rows.contains(true) {
            VStack(alignment: .leading, spacing: 0) {
                if hasSummary {
                    summary(place: place, trust: trust, limit: limit)
                }
                if camera.isApproximate {
                    if hasSummary { RowDivider() }
                    reviewRow
                }
                if aimIsOneWay {
                    if hasSummary || camera.isApproximate { RowDivider() }
                    aimRow
                }
                if rows[3] {
                    if rows[..<3].contains(true) { RowDivider() }
                    violationsRow
                }
            }
            .statCard(padding: 0)
        }
    }

    private var aimIsOneWay: Bool {
        if case .oneWay = aim { return true }
        return false
    }

    private func summary(place: String?, trust: String?, limit: Int?) -> some View {
        HStack(spacing: RowMetrics.gap) {
            CameraIcon(kind: camera.kind, side: RowMetrics.badge, dashedRim: camera.isUnconfirmedLiveMark,
                       active: camera.isActiveLiveMark(now: Date()))
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                if let place {
                    Text(place)
                        .font(.ui(15, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                // Доверие — данные отметки, у камеры реестра его нет.
                if let trust {
                    Text(trust)
                        .font(.ui(15))
                        .foregroundStyle(place == nil ? Theme.textPrimary : Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            Spacer(minLength: Theme.Space.gap)
            // Лимит в точке камеры (данные OSM и базы камер).
            if let limit {
                SpeedLimitSign(limit: limit, diameter: Theme.controlSize)
            }
        }
        .padding(.horizontal, RowMetrics.horizontal)
        .padding(.vertical, RowMetrics.vertical)
        .frame(minHeight: Theme.controlSize)
        .accessibilityElement(children: .combine)
    }

    /// «1,2 км от вас · Юнусабад»; у отметки — только расстояние: место уже
    /// в шапке.
    private var placeLine: String? {
        let distance = env.location.currentCoordinate.map {
            String(format: String(localized: "%@ от вас"), Formatting.distance(camera.distance(from: $0)))
        }
        let district = isMobile || camera.location.isEmpty ? "" : (camera.city.isEmpty ? camera.region : camera.city)
        let line = [distance, district].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ")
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
                   symbol: "exclamationmark.triangle.fill", tint: Theme.warning, tone: Theme.attentionTone,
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
                       symbol: "arrow.up.forward.circle.fill", tint: Theme.textSecondary, isOpen: $showsAim) {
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
                VStack(alignment: .leading, spacing: Theme.Space.gap) {
                    // На языке интерфейса (в базе — узбекская кириллица из egov).
                    ForEach(camera.localizedViolations, id: \.self) { violation in
                        Text(violation.capitalizedFirst)
                            .foregroundStyle(Theme.textPrimary)
                    }
                    if camera.checks == nil {
                        Text("Список по каждой камере МВД не публикует — показываем возможности типа")
                    }
                }
            }
        }
    }

    /// Строка-раскрывашка общей карточки фактов. `more` — слово справа вместо шеврона.
    private func expandable<Detail: View>(title: String, symbol: String, tint: Color,
                                          tone: IconTone? = nil,
                                          more: String? = nil, isOpen: Binding<Bool>,
                                          @ViewBuilder detail: () -> Detail) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Button {
                withMotion(Motion.standard) { isOpen.wrappedValue.toggle() }
            } label: {
                RowContent(symbol: symbol, tint: tint, tone: tone, title: title, titleWeight: .regular,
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
                    .font(.ui(15))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.leading, RowMetrics.dividerLeading)
                    .padding(.trailing, RowMetrics.horizontal)
                    .padding(.bottom, RowMetrics.vertical)
            }
        }
    }

    // MARK: - Действия

    @ViewBuilder private var routeButton: some View {
        if let onRoute {
            // Главное действие карточки («Кобальт», 5.3): кобальтовая кнопка.
            // Без позиции маршрута нет — кнопки тоже (onRoute == nil).
            PrimaryButton(title: "Маршрут сюда", systemImage: "arrow.triangle.turn.up.right.circle.fill") {
                close(generation)
                onRoute(camera)
            }
        }
    }

    /// Скрыть камеру реестра у себя — самое опасное действие карточки: камера
    /// замолчит. Тихая разрушающая кнопка; цену называет подтверждение.
    @ViewBuilder private var hideBlock: some View {
        if !isMobile, !env.cameras.isCustom(camera), reportState == .idle {
            QuietButton(title: "Скрыть на моей карте", systemImage: "eye.slash", role: .destructive) {
                confirmation = .hide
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
            BandIconLabel(systemName: "ellipsis")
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
            VStack(alignment: .leading, spacing: Theme.Space.gap) {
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
                            close(generation)
                        },
                        Answer(id: "gone", title: String(localized: "Уже нет"), symbol: Icon.pointGone) {
                            Task { await env.mobile.vote(cameraID: camera.id, stillThere: false) }
                            close(generation)
                        },
                        Answer(id: "misplaced", title: String(localized: "Стоит не там"),
                               symbol: Icon.pointMisplaced) {
                            Task {
                                await env.mobile.vote(cameraID: camera.id, stillThere: false,
                                                      origin: "misplaced")
                            }
                            close(generation)
                        },
                    ])
                } else {
                    Label("Ответить «Стоит» или «Уже нет» можно рядом с отметкой", systemImage: "location")
                        .font(.ui(15))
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
                    RowContent(symbol: answer.symbol, title: answer.title)
                        .padding(.horizontal, RowMetrics.horizontal)
                        .padding(.vertical, RowMetrics.vertical)
                        .frame(minHeight: Theme.controlSize)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle(.row))
            }
        }
        .statCard(padding: 0)
    }

    // MARK: - Репорт об ошибке в базе

    /// Обратная связь по камере: репорт уходит на сервер (ручная модерация).
    /// «Её нет» сама камеру НЕ глушит: раньше жалоба сразу скрывала её у себя,
    /// то есть одно касание (или промах) выключало предупреждение до конца
    /// жизни приложения. Теперь заглушить можно только явно — второй кнопкой
    /// подтверждения, и вернуть — в Настройках.
    private var reportBlock: some View {
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            GroupTitle(title: String(localized: "Камера на месте?"))

            switch reportState {
            case .sent, .queued:
                Label(reportState == .sent
                      ? "Спасибо! Проверим и обновим базу."
                      : "Спасибо! Отправим, когда появится связь.",
                      systemImage: "checkmark.circle.fill")
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.success)
                    .frame(maxWidth: .infinity)
                    .statePanel(Theme.success, padding: Theme.Space.inset)
                    .transition(.scale(scale: 0.9).combined(with: .opacity))
            case .sending:
                HStack(spacing: Theme.Space.gap) {
                    ProgressView().controlSize(.small)
                    Text("Отправляем…")
                        .font(.ui(15, .regular))
                        .foregroundStyle(Theme.textSecondary)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, Theme.Space.inset)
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
                close(generation)
            }
        case .deleteCustom:
            Button("Удалить", role: .destructive) {
                env.cameras.deleteCustom(camera)   // revision → MapScreen обновит карту и мониторинг
                close(generation)
            }
        case .cancelMark(let id):
            Button("Убрать", role: .destructive) {
                // Ответ не выбрасываем: сервер не ответил — точка висит у всех,
                // и водитель должен это услышать (аудит 08.12.2026).
                Task {
                    if let why = await env.mobile.cancelReport(id: id) { env.alerts.speak(why.spoken) }
                }
                close(generation)
            }
        }
        Button("Отмена", role: .cancel) {}
    }

    /// Жалоба принадлежит камере, на которой её нажали: пока она уходит,
    /// водитель может выбрать на карте другую. Отправка и скрытие «этой»
    /// камеры доходят всегда, а «Спасибо», отклик и закрытие — только если
    /// лист всё ещё о ней.
    private func sendReport(_ reason: CameraReportReason, hideLocally: Bool = false) {
        let camera = camera
        let generation = generation
        reportState = .sending
        Task {
            // Очередь никогда не теряет репорт: сервер недоступен → дошлём позже.
            let outcome = await env.feedback.reportCamera(camera, reason: reason,
                                                          dbVersion: env.cameras.dbVersion)
            // Только по явному выбору «и не предупреждать» — см. reportBlock.
            if hideLocally {
                env.cameras.hide(camera)
            }
            guard isCurrent(generation) else { return }
            reportState = outcome == .sent ? .sent : .queued
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            await Task.pause(seconds: 1.4)
            if isCurrent(generation) { close(generation) }
        }
    }
}

private extension String {
    var capitalizedFirst: String {
        guard let first else { return self }
        return first.uppercased() + dropFirst()
    }
}
