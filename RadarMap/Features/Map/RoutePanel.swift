//
//  RoutePanel.swift
//  RadarMap
//
//  Панель активного маршрута: варианты, цель, время/расстояние, камеры по пути,
//  «Поехали». Плюс баннер манёвра (turn-by-turn). Панель поездки — TripLiveBar.swift.
//

import SwiftUI
import CoreLocation

struct RoutePanel: View {
    @Environment(AppEnvironment.self) private var env
    let onShowCameras: () -> Void
    let onTripToggle: () -> Void
    /// Убрать заезд, оставив цель.
    var onRemoveStop: () -> Void = {}
    /// «Перед дальней дорогой» (12.4): маршрут длиннее 100 км — карта по
    /// пути, камеры и посты по порядку, где заправиться.
    var onShowLongTrip: (() -> Void)?
    /// Выбран вариант карточкой: хозяин экрана выбирает его и возвращает кадр
    /// «весь маршрут» (27.D) — карточка говорит «покажи этот», и карту, которую
    /// человек перед этим отодвинул, надо вернуть.
    var onSelectVariant: ((Int) -> Void)?

    var body: some View {
        summaryCard
            .motionAnimation(Motion.standard, value: env.route.selectedID)
            .motionAnimation(Motion.standard, value: env.location.isTripActive)
            .motionAnimation(Motion.standard, value: env.route.departureLine)
    }

    // MARK: - Карточка выбора (каркасы 4, 4б)

    /// Цель первой строкой («туда ли построил» проверяют первым), варианты
    /// плитками — время, км и камеры только в них; ниже причина ярлыка и
    /// прибытие одной строкой; «Через» и «Выезд в» — строки с «Убрать»;
    /// одна жёлтая «Поехали». Всё в одной сплошной карточке: капсулы третьим
    /// слоем над ней пропускали подписи улиц и спорили за взгляд.
    private var summaryCard: some View {
        let route = env.route
        let shape = RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
        let choosing = route.variants.count > 1 && !env.location.isTripActive
        return VStack(alignment: .leading, spacing: Theme.Space.gap) {
            HStack(alignment: .center, spacing: Theme.Space.gap) {
                Text(route.destinationName)
                    .font(.dense(19, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(1)
                Spacer(minLength: 0)
                CloseButton(label: "Сбросить маршрут") { route.clear() }
            }
            .padding(.trailing, -Theme.Space.gap)
            if choosing {
                variantChips
                if let selected = route.selected {
                    Text(verbatim: Self.choiceLine(selected, among: route.variants, arrival: route.arrivalText))
                        .font(.dense(12, .regular))
                        .foregroundStyle(Theme.textSecondary)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                        .contentTransition(.opacity)
                }
            } else {
                singleSummary
            }
            // Маршрут по своему графу трасс (12б.10): без запретов поворотов и
            // без подсказок манёвров — так и сказать (4б). Связь вернётся —
            // его молча заменит серверный.
            if route.selected?.isOffline == true {
                offlineNote
            }
            if let stop = route.stop {
                optionRow(symbol: "mappin.circle.fill",
                          title: String(format: String(localized: "Через: %@"), stop.name),
                          removeLabel: "Убрать заезд", action: onRemoveStop)
                    .disabled(env.route.isBuilding)
            }
            if !env.location.isTripActive {
                if let line = route.departureLine {
                    optionRow(symbol: "clock", title: line, removeLabel: "Убрать время выезда") {
                        env.route.planDeparture(inMinutes: nil)
                    }
                    .transition(.opacity)
                } else if !route.variants.isEmpty {
                    departureMenu
                }
            }
            if let onShowLongTrip, let selected = route.selected, RouteCorridor.isLong(selected.distance) {
                longTripRow(onShowLongTrip)
            }
            // В поездке панель заменяется компактной TripLiveBar — здесь всегда «до старта».
            HStack(spacing: Theme.Space.gap) {
                PrimaryButton(title: "Поехали", systemImage: "play.fill", action: onTripToggle)
                    .typeDensity(.dense)
                camerasPlate
            }
        }
        .padding(Theme.Space.inset)
        .mapSurface(shape)
    }

    /// Один вариант (без выбора или без сети): время один раз крупно, под
    /// ним путь, камеры и прибытие; пробки — словами, без красного.
    private var singleSummary: some View {
        let route = env.route
        return VStack(alignment: .leading, spacing: Theme.Space.tight) {
            Text(verbatim: route.etaText)
                .font(.denseNumeral(30, .bold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(1)
                .contentTransition(.numericText())
            Text(verbatim: [route.distanceText,
                            Self.camerasText(route.ourCameraCount),
                            String(format: String(localized: "прибытие %@"), route.arrivalText)]
                .joined(separator: " · "))
                .font(.dense(15, .regular).monospacedDigit())
                .foregroundStyle(Theme.textSecondary)
                .lineLimit(1)
                .minimumScaleFactor(0.85)
            if let note = route.trafficNote, route.selected?.isOffline != true {
                Text(verbatim: note)
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Self.trafficTint(route.trafficTintDelay))
                    .lineLimit(1)
            }
            // Один вариант (без выбора, 3.1): откуда он — одной строкой.
            if !env.location.isTripActive, let line = Self.builtLine(route.selected) {
                Text(line)
                    .font(.dense(12, .regular))
                    .foregroundStyle(Theme.textSecondary)
                    .lineLimit(2)
            }
        }
    }

    /// «Маршрут без сети, приблизительно» — янтарём, с пояснением одной фразой.
    private var offlineNote: some View {
        HStack(alignment: .top, spacing: Theme.Space.gap) {
            Image(systemName: "wifi.slash")
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.warning)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text("Маршрут без сети, приблизительно")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.warning)
                Text("Без запретов поворотов и подсказок манёвров. Появится связь — заменю точным")
                    .font(.dense(12))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .accessibilityElement(children: .combine)
    }

    /// Строка «Через: Заправка» / «Выезд в 18:00 · в пути 42 мин» с «Убрать» 44.
    private func optionRow(symbol: String, title: String, removeLabel: LocalizedStringKey,
                           action: @escaping () -> Void) -> some View {
        HStack(spacing: Theme.Space.gap) {
            Image(systemName: symbol)
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.textSecondary)
                .accessibilityHidden(true)
            Text(verbatim: title)
                .font(.dense(15, .semibold).monospacedDigit())
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
            Spacer(minLength: Theme.Space.tight)
            PillButton(title: String(localized: "Убрать"), style: .quiet, touch: .cancel, action: action)
                .accessibilityLabel(Text(removeLabel))
        }
    }

    /// Время выезда не задано — строка «Выехать позже ›»: решение про этот
    /// маршрут, поэтому в его карточке, а не в общем «…».
    private var departureMenu: some View {
        Menu {
            ForEach(AppConfig.departureOffsetsMinutes, id: \.self) { minutes in
                Button(DepartureTime.offsetTitle(minutes)) {
                    env.route.planDeparture(inMinutes: minutes)
                }
            }
        } label: {
            HStack(spacing: Theme.Space.gap) {
                Image(systemName: "clock")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                    .accessibilityHidden(true)
                Text("Выехать позже")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.accent)
                Spacer(minLength: 0)
                Image(systemName: "chevron.right")
                    .font(.dense(12, .bold))
                    .foregroundStyle(Theme.textTertiary)
                    .accessibilityHidden(true)
            }
            .frame(minHeight: Theme.controlSize)
            .contentShape(Rectangle())
        }
    }

    /// «3 камеры» — числом со словом (плюральная форма каталога).
    static func camerasText(_ count: Int) -> String {
        String(localized: "\(count) камер")
    }

    /// Причина ярлыка и прибытие одной строкой под плитками.
    static func choiceLine(_ variant: RouteService.Variant, among all: [RouteService.Variant],
                           arrival: String) -> String {
        choiceLine(reason: reason(variant, among: all), arrival: arrival)
    }

    /// «Знакомый · поездок этим путём: 12 · прибытие 19:38»; причины нет —
    /// только прибытие.
    nonisolated static func choiceLine(reason: String?, arrival: String) -> String {
        let tail = String(format: String(localized: "прибытие %@"), arrival)
        guard let reason, !reason.isEmpty else { return tail }
        return reason + " · " + tail
    }

    /// Строка «Перед дальней дорогой» — видна сразу, а не в «…»: на трассе без
    /// связи её содержимое уже не узнать, и спрашивать надо до «Поехали».
    private func longTripRow(_ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: Theme.Space.gap) {
                Image(systemName: "road.lanes")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                    .accessibilityHidden(true)
                Text("Перед дальней дорогой")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.accent)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                Spacer(minLength: 0)
                Image(systemName: "chevron.right")
                    .font(.dense(12, .bold))
                    .foregroundStyle(Theme.textTertiary)
                    .accessibilityHidden(true)
            }
            .frame(minHeight: Theme.controlSize)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle(.row))
        .accessibilityHint(Text("Карта по пути, камеры и посты, где заправиться"))
    }

    /// Камеры на маршруте — числом под значком, высотой с «Поехали». Нет
    /// камер — значок и 0.
    private var camerasPlate: some View {
        let route = env.route
        return Button(action: onShowCameras) {
            VStack(spacing: 0) {
                SymbolIcon(Icon.cameras, size: 15, weight: .bold)
                    .foregroundStyle(route.ourCameraCount == 0 ? Theme.textSecondary : Theme.Types.camera)
                Text(verbatim: "\(route.ourCameraCount)")
                    .font(.dense(15, .bold).monospacedDigit())
                    .foregroundStyle(Theme.textPrimary)
            }
            .frame(width: 56, height: 54)
            .background(Theme.quietFill, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        }
        .buttonStyle(PressableStyle())
        .disabled(route.camerasOnRoute.isEmpty)
        .accessibilityLabel(Text("Камеры на маршруте"))
        .accessibilityValue(Text("\(route.ourCameraCount) камер"))
    }

    // MARK: - Варианты маршрута

    private var variantChips: some View {
        // Строка ярлыка и строка пробок есть у всех карточек, если они есть
        // хоть у одной, — иначе карточки разной высоты прыгают.
        let variants = env.route.variants
        let labeled = variants.contains { !$0.assessment.labels.isEmpty }
        let traffic = variants.contains { Self.trafficLine($0) != nil }
        return HStack(spacing: Theme.Space.gap) {
            ForEach(variants) { variant in
                variantChip(variant, labeled: labeled, traffic: traffic)
            }
        }
        // Любое касание карточек (и жест мимо кнопки) — выбор начался: ярлыки
        // по поздним пробкам больше не двигаются (ChoiceRelabelGate, 28.10).
        // Одновременный жест кнопкам не мешает; повтор — без записи.
        .simultaneousGesture(DragGesture(minimumDistance: 0).onChanged { _ in env.route.noteChoiceTouched() })
    }

    /// Карточка варианта (27.D — крупнее и яснее): ярлык, время с пробками
    /// крупно, путь и камеры, задержка пробками; снизу полоска цвета его линии
    /// на карте — по ней карточку и линию связывает глаз.
    private func variantChip(_ variant: RouteService.Variant, labeled: Bool, traffic: Bool) -> some View {
        let isSelected = variant.id == env.route.selectedID
        let line = Self.trafficLine(variant)
        return Button {
            if let onSelectVariant {
                onSelectVariant(variant.id)
            } else {
                env.route.selectVariant(variant.id)
            }
        } label: {
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                if labeled {
                    Text(variant.assessment.labels.first.map { Self.title($0, variant) } ?? " ")
                        .font(.dense(12, .bold))
                        // «Перекрытие» — предупреждение, а не достоинство: янтарём.
                        .foregroundStyle(isSelected ? Theme.onAccentFill
                                         : variant.assessment.closures > 0 ? Theme.warning : Theme.accent)
                        .lineLimit(1)
                        .minimumScaleFactor(0.75)
                }
                // Время — цифрой интерфейса: пробки сказаны словами ниже,
                // красный в приложении — только камеры и штрафы.
                Text(variant.etaText)
                    .font(.denseNumeral(19, .bold))
                    .foregroundStyle(isSelected ? Theme.onAccentFill : Theme.textPrimary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
                Text(verbatim: "\(variant.distanceText) · \(Self.camerasText(variant.ourCameraCount))")
                .font(.dense(12, .semibold))
                .foregroundStyle(isSelected ? Theme.onAccentFillSecondary : Theme.textSecondary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                if traffic {
                    Label(line ?? " ", systemImage: "car.2.fill")
                        .labelStyle(.titleAndIcon)
                        .font(.dense(12, .bold))
                        .foregroundStyle(isSelected ? Theme.onAccentFillSecondary
                                         : Self.trafficTint(variant.trafficTintDelay))
                        .lineLimit(1)
                        .minimumScaleFactor(0.75)
                        .opacity(line == nil ? 0 : 1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, Theme.Space.inset)
            .padding(.top, Theme.Space.gap)
            .padding(.bottom, Theme.Space.inset)
            .background(isSelected ? Theme.accentFill : Theme.surface,
                        in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
            .overlay(alignment: .bottom) {
                // Цвет линии этого варианта на карте. У выбранного линия того
                // же синего, что заливка карточки, — полоска не нужна.
                if !isSelected {
                    Capsule()
                        .fill(Theme.routeAlternative)
                        .frame(height: 4)
                        .padding(.horizontal, Theme.Space.inset)
                        .padding(.bottom, Theme.Space.tight)
                }
            }
            .overlay(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous)
                .stroke(isSelected ? .clear : Theme.stroke, lineWidth: 1))
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        }
        .buttonStyle(PressableStyle(.choice))
        .accessibilityElement(children: .combine)
        // Выбор закодирован только цветом — VoiceOver должен его слышать (4.6).
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    /// Строка пробок на карточке: «+7 мин», «без пробок»; данных нет — nil.
    /// Короче строки карточки маршрута: на SE три карточки по 110 pt.
    static func trafficLine(_ variant: RouteService.Variant) -> String? {
        guard let delay = variant.shownTrafficDelay else { return nil }
        if delay < 60 { return variant.trafficNote }
        // Знак и число одинаковы в обоих языках; единица — из Formatting.
        return "+" + Formatting.unbreakable(Formatting.duration(delay))
    }

    /// Цвет пробки на маршруте: задержка — янтарь (и большая тоже: красный
    /// в приложении — только камеры и штрафы), без пробок — зелёный, данных
    /// нет — нейтральный (зелёный утверждал бы «свободно»). Пороги — общие с
    /// машиной (RoutePreview.trafficTone).
    static func trafficTint(_ delay: TimeInterval?) -> Color {
        switch RoutePreview.trafficTone(delay: delay) {
        case .heavy, .slow: return Theme.warning
        case .free:     return Theme.success
        case .unknown:  return Theme.textSecondary
        }
    }

    // MARK: - Ярлыки вариантов (RouteChoice)

    static func title(_ label: RouteChoice.Label, _ variant: RouteService.Variant) -> String {
        switch label {
        case .blocked:         return String(localized: "Перекрытие")
        case .myRoad:          return String(localized: "Моя дорога")
        case .familiar:        return String(localized: "Знакомый")
        case .fastest:         return String(localized: "Быстрый")
        case .fewerCameras:    return variant.ourCameraCount == 0
                                   ? String(localized: "Без камер") : String(localized: "Меньше камер")
        case .avoidsOverspeed: return String(localized: "Спокойнее")
        case .simpler:         return String(localized: "Проще")
        case .shortest:        return String(localized: "Короткий")
        }
    }

    /// Почему вариант такой — одной строкой под плашками. Числа рядом с
    /// ярлыком: «Знакомый» без «поездок этим путём: 12» — просто слово.
    static func reason(_ variant: RouteService.Variant, among all: [RouteService.Variant]) -> String? {
        // Быстрый — тот, кого так назвал выбор (по времени с пробками); его
        // нет — меньшее время с пробками.
        guard let fastest = all.first(where: { $0.assessment.labels.contains(.fastest) })
                ?? all.min(by: { $0.expectedTime < $1.expectedTime }) else { return nil }
        let a = variant.assessment
        var parts: [String] = []
        for label in a.labels {
            switch label {
            case .myRoad:
                if let mine = a.myRoad { parts.append(myRoadReason(mine)) }
            case .familiar where a.myRoad != nil:
                break   // своя дорога и так знакома — второе слово лишнее
            case .blocked:
                parts.append(a.closures == 1
                             ? String(localized: "на пути перекрытие — отметка водителей")
                             : String(format: String(localized: "на пути перекрытий: %lld — отметки водителей"),
                                      a.closures))
            case .familiar:
                parts.append(String(format: String(localized: "поездок этим путём: %lld"), a.familiarTrips))
            case .fewerCameras:
                parts.append(String(format: String(localized: "камер: %1$lld вместо %2$lld"),
                                    variant.ourCameraCount, fastest.ourCameraCount))
            case .avoidsOverspeed:
                parts.append(String(format: String(localized: "без камер, где вы превышали (на быстром: %lld)"),
                                    fastest.assessment.overspeedCameras))
            case .simpler:
                if let mine = a.hardManeuvers, let base = fastest.assessment.hardManeuvers {
                    parts.append(String(format: String(localized: "сложных манёвров: %1$lld вместо %2$lld"),
                                        mine, base))
                }
            case .shortest:
                parts.append(String(format: String(localized: "на %@ короче"),
                                    Formatting.distance(fastest.distance - variant.distance)))
            case .fastest:
                break
            }
        }
        // Своя дорога уступила из-за пробки на ней (3.3) — так и сказать.
        if let jam = a.ownRoadJam { parts.append(ownRoadJamText(jam)) }
        // Разница тех чисел, что на карточках (с личным темпом).
        let extra = variant.shownTime - fastest.shownTime
        if variant.id != fastest.id, extra >= 60 {
            parts.append(Formatting.unbreakable(String(format: String(localized: "+%@ к быстрому"), Formatting.duration(extra))))
        }
        guard !parts.isEmpty else { return nil }
        let head = a.labels.first.map { label in
            label == .myRoad ? a.myRoad.map(myRoadTitle) ?? title(label, variant) : title(label, variant)
        }
        return ([head].compactMap { $0 } + parts).joined(separator: " · ")
    }

    /// «Моя дорога · 12 поездок» (3.9): откуда ярлык — числом.
    static func myRoadTitle(_ mine: RouteChoice.Personal) -> String {
        String(localized: "Моя дорога · \(mine.trips) поездок")
    }

    /// «На вашей дороге пробка: +12 мин» (3.3).
    static func ownRoadJamText(_ jam: TimeInterval) -> String {
        String(format: String(localized: "На вашей дороге пробка: +%@"),
               Formatting.unbreakable(Formatting.duration(jam)))
    }

    /// Одна строка после построения без выбора (кнопки Дом/Работа в машине,
    /// «Куда едем?», 3.9): своя дорога — откуда она, быстрый вместо неё —
    /// почему. nil — сказать нечего.
    static func builtLine(_ variant: RouteService.Variant?) -> String? {
        guard let variant else { return nil }
        if let jam = variant.assessment.ownRoadJam { return ownRoadJamText(jam) }
        guard variant.assessment.labels.contains(.myRoad), let mine = variant.assessment.myRoad else { return nil }
        return myRoadTitle(mine)
    }

    /// «Так вы ездите домой — обычно 39 мин»: время по своим поездкам этого
    /// часа без сегодняшних пробок (они — отдельной строкой в карточке).
    /// Своих поездок в этот час мало — без минут, только откуда ярлык.
    static func myRoadReason(_ mine: RouteChoice.Personal) -> String {
        guard let seconds = mine.seconds else {
            return mine.direction == .toHome ? String(localized: "так вы ездите домой")
                                             : String(localized: "так вы ездите на работу")
        }
        let usual = Formatting.unbreakable(Formatting.duration(max(0, seconds - mine.jamSeconds)))
        return mine.direction == .toHome
            ? String(format: String(localized: "так вы ездите домой — обычно %@"), usual)
            : String(format: String(localized: "так вы ездите на работу — обычно %@"), usual)
    }

}

/// Карточка ближайшего манёвра (каркасы 3, 3б): стрелка 38 в плашке 56 и
/// «300 м» 38 — главное число навигации; ниже улица и «затем ↰» одной
/// строкой; ряд полос — внутри карточки. Ряд на прямом проезде (`notice`)
/// показывается этим же рядом: отдельной плашки под карточкой больше нет —
/// верх в навигации доходил до 330 pt из 667 на SE.
struct ManeuverBanner: View {
    let step: RouteStep
    let distance: CLLocationDistance
    /// Скорость — только для того, когда показать ряд полос (на трассе раньше).
    var speedKmh: Double = 0
    /// Второй манёвр сразу за этим (ManeuverThen, 29.G); nil — далеко или нет.
    var then: RouteStep? = nil
    /// Ограничение полос на перекрёстке, который проезжаем прямо, и до него.
    var notice: (lanes: [LaneHint], distance: CLLocationDistance)? = nil
    /// Ряд полос этого манёвра уже нарисован на схеме развязки — второй не нужен.
    var lanesInInset = false
    /// Манёвр, для которого ряд полос уже показан: дальше он не прячется.
    /// Порог зависит от скорости, и на 68–72 км/ч между 600 и 1000 м ряд
    /// мигал бы — появился, исчез, появился.
    @State private var lanesShownFor: CLLocationDistance?
    /// Плавный манёвр, уже показанный крупно: к «Прямо» карточка не возвращается.
    @State private var maneuverShownFor: CLLocationDistance?
    /// Карточка манёвра — синяя заливка с белым текстом (вариант А, 10.10):
    /// главный предмет экрана в поездке, и он должен отделяться от белых
    /// панелей и от карты одним взглядом, как у Amap.
    private let fill = Theme.accentFill
    private let ink = Theme.onAccentFill

    /// Фраза над рядом — только при 5+ полосах: меньше считается взглядом.
    nonisolated static func showsLanePhrase(laneCount: Int) -> Bool { laneCount >= 5 }

    private var stage: ManeuverPresentation.Stage {
        ManeuverPresentation.stage(kind: step.kind, isFork: step.isFork, distance: distance,
                                   speedKmh: speedKmh, shownBefore: maneuverShownFor == step.distanceAlong)
    }

    var body: some View {
        let _ = Perf.event(Perf.Name.maneuver)
        let ahead = stage == .ahead
        VStack(spacing: 0) {
            // Одной строкой, как у Amap и Baidu (11.12): значок, расстояние и
            // куда — рядом. Две строки «расстояние / фраза» съедали высоту, и
            // в навигации верх доходил до 45 % экрана; дорога впереди важнее.
            HStack(alignment: .center, spacing: Theme.Space.inset) {
                // Стрелка без подложки: синяя часть сама и есть фон (принцип 3).
                Group {
                    if ahead {
                        Image(systemName: "arrow.up")
                            .font(.dense(30, .bold))
                    } else {
                        maneuverGlyph(step, size: 48)
                    }
                }
                .foregroundStyle(ink)
                .frame(width: 48, height: 48)
                .contentTransition(.symbolEffect(.replace))
                .accessibilityHidden(true)
                // Моноширинные цифры — как у CarPlay: дистанция тает
                // каждый тик, и без них карточка дрожала шириной.
                Text(Formatting.distance(ManeuverCallout.rounded(distance)))
                    .font(.denseNumeral(38, .bold).monospacedDigit())
                    .foregroundStyle(ink)
                    .lineLimit(1)
                    .fixedSize()
                    .liveNumber()
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    // Фраза — до двух строк (4.2): она же называет улицу,
                    // отдельной строки улицы в навигации нет.
                    Text(ahead ? String(localized: "Прямо") : ManeuverPresentation.cardText(step))
                        .font(.dense(19, .semibold))
                        .foregroundStyle(ink)
                        .lineLimit(2)
                        .minimumScaleFactor(0.8)
                        .fixedSize(horizontal: false, vertical: true)
                    // «улица Навои — левее»: на развилке называем и ту ветку,
                    // по которой НЕ едем — её водитель видит перед собой.
                    if !ahead, let caption = step.forkCaption {
                        Text(caption)
                            .font(.dense(15, .semibold))
                            .foregroundStyle(Theme.onAccentFillSecondary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if !ahead, let then, distance <= AppConfig.maneuverThenShowMeters {
                    // «Затем ↰» — как у Яндекса: второй поворот близко,
                    // и ряд под него выбирают ещё до первого.
                    VStack(spacing: 0) {
                        Text("затем")
                            .font(.dense(12, .semibold))
                            .foregroundStyle(Theme.onAccentFillSecondary)
                        Image(systemName: then.icon)
                            .font(.dense(19, .bold))
                            .foregroundStyle(ink)
                    }
                    .fixedSize()
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(Text(String(format: String(localized: "Затем: %@"), then.text)))
                }
            }
            .padding(Theme.Space.inset)
            if ahead {
                aheadLine
            }
            laneSection
        }
        // Синяя часть верхней карточки поездки (TripTopCard): форму, кромку и
        // скругление даёт карточка — своих здесь нет.
        .background(fill)
        .motionAnimation(Motion.standard, value: ahead)
        .onChange(of: distance <= LaneAdvice.showDistance(speedKmh: speedKmh,
                                                          advice: step.laneAdvice,
                                                          clearApproachMeters: step.clearApproachMeters),
                  initial: true) { _, near in
            if near { lanesShownFor = step.distanceAlong }
        }
        .onChange(of: ahead, initial: true) { _, isAhead in
            if !isAhead, ManeuverPresentation.isGentle(kind: step.kind, isFork: step.isFork) {
                maneuverShownFor = step.distanceAlong
            }
        }
    }

    /// «затем ⑂ держитесь правее на улицу Беруни» под «Прямо»: что будет и
    /// где — без требования действовать сейчас.
    private var aheadLine: some View {
        HStack(spacing: Theme.Space.gap) {
            Text("затем")
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.onAccentFillSecondary)
            maneuverGlyph(step, size: 24)
                .foregroundStyle(ink)
                .frame(width: 24, height: 24)
            Text(step.text)
                .font(.dense(15, .semibold))
                .foregroundStyle(ink)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, Theme.Space.inset)
        .padding(.vertical, Theme.Space.gap)
        .background(ink.opacity(0.12))
    }

    /// Значок манёвра: на развилке — развилка с нашей веткой, иначе — стрелка.
    @ViewBuilder private func maneuverGlyph(_ step: RouteStep, size: CGFloat) -> some View {
        if step.isFork, let side = step.kind?.side {
            ForkGlyph(side: side, color: ink, size: size)
        } else {
            Image(systemName: step.icon)
                .font(size >= 56 ? .dense(38, .bold) : size >= 48 ? .dense(30, .bold) : .dense(19, .bold))
        }
    }

    /// Ряд под карточкой манёвра: стрелки полос, край словами или ряд
    /// прямого проезда — не больше одного. Ряд прямого проезда ближе манёвра —
    /// он первым: ближнее событие важнее.
    @ViewBuilder private var laneSection: some View {
        if let notice, Self.noticeFirst(noticeDistance: notice.distance, maneuverDistance: distance),
           !notice.lanes.isEmpty, notice.lanes.count <= 8 {
            LaneRowView(lanes: notice.lanes, kind: .straight,
                        phrase: ManeuverPresentation.noticePhrase(LaneAdvice.phrase(notice.lanes)),
                        distance: notice.distance)
        } else if stage == .ahead {
            EmptyView()
        } else if step.isFork, step.lanes.isEmpty, let side = step.kind?.side {
            // Развилка без полос OSRM: куда перестроиться до раздвоения — сразу,
            // вместе с фразой: схема под карточкой показывает, где оно.
            forkLaneRow(side)
        } else if lanesInInset {
            EmptyView()
        } else if showsLaneRow, !step.lanes.isEmpty, step.lanes.count <= 8, step.lanes.contains(where: \.isValid) {
            LaneRowView(lanes: step.lanes, kind: step.kind,
                        phrase: Self.showsLanePhrase(laneCount: step.lanes.count) ? LaneAdvice.phrase(step.lanes) : nil)
        } else if showsLaneRow, let edge = step.laneEdge {
            // Полос от OSRM нет — край словами и значком «к кромке»: ряд
            // стрелок по догадке рисовать нельзя, а «перестройтесь в левый
            // ряд» — правило ПДД для многополосного подъезда (20.3).
            HStack(spacing: Theme.Space.gap) {
                Image(systemName: LaneAdvice.symbol(edge))
                    .font(.dense(19, .bold))
                    .foregroundStyle(fill)
                    .frame(width: 44, height: 32)
                    .background(ink, in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
                Text(LaneAdvice.spoken(edge))
                    .font(.dense(15, .semibold))
                    .foregroundStyle(ink)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, Theme.Space.inset)
            .padding(.bottom, Theme.Space.gap)
            .accessibilityElement(children: .combine)
        }
    }

    private func forkLaneRow(_ side: ManeuverKind.Side) -> some View {
        HStack(spacing: Theme.Space.gap) {
            Image(systemName: side == .right ? "arrow.right.to.line" : "arrow.left.to.line")
                .font(.dense(19, .bold))
                .foregroundStyle(fill)
                .frame(width: 44, height: 32)
                .background(ink, in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
            Text(side == .right ? "Перестройтесь правее до развилки" : "Перестройтесь левее до развилки")
                .font(.dense(15, .semibold))
                .foregroundStyle(ink)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, Theme.Space.inset)
        .padding(.bottom, Theme.Space.gap)
        .accessibilityElement(children: .combine)
    }

    /// Ряд прямого проезда показывается вместо ряда манёвра, пока он ближе.
    nonisolated static func noticeFirst(noticeDistance: Double, maneuverDistance: Double) -> Bool {
        noticeDistance < maneuverDistance
    }

    /// Ряд (стрелки или край) — на подходе, и раз показанный уже не прячется.
    private var showsLaneRow: Bool {
        lanesShownFor == step.distanceAlong
            || distance <= LaneAdvice.showDistance(speedKmh: speedKmh,
                                                   advice: step.laneAdvice,
                                                   clearApproachMeters: step.clearApproachMeters)
    }
}

/// Ряд полос (как у Amap): сама дорога, полосы разделены разметкой, нужные —
/// залиты белым. Высота ряда 32 (3б: карточка с полосами 150 pt). Живёт в
/// карточке манёвра и сам по себе — ряд прямого проезда без манёвра впереди.
struct LaneRowView: View {
    let lanes: [LaneHint]
    let kind: ManeuverKind?
    var phrase: String? = nil
    var distance: CLLocationDistance? = nil
    private let fill = Theme.accentFill
    private let ink = Theme.onAccentFill

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.tight) {
            if phrase != nil || distance != nil {
                HStack(alignment: .firstTextBaseline, spacing: Theme.Space.tight) {
                    if let distance {
                        Text(Formatting.distance(distance))
                            .font(.dense(15, .semibold).monospacedDigit())
                            .fixedSize()
                            .liveNumber()
                    }
                    if let phrase {
                        Text(phrase)
                            .font(.dense(15, .semibold))
                            .lineLimit(2)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .foregroundStyle(ink)
            }
            HStack(spacing: 0) {
                ForEach(Array(lanes.enumerated()), id: \.offset) { index, lane in
                    if index > 0 {
                        // Высота разделителя — своя: прямоугольник без высоты
                        // растягивал весь ряд на высоту экрана (снимок 21.10).
                        Rectangle()
                            .fill(ink.opacity(0.3))
                            .frame(width: 1.5, height: 24)
                    }
                    // Все стрелки полосы (общий рисунок, LaneGlyph): нужная —
                    // полным цветом, прочие ветки — приглушённо.
                    let tone = lane.isValid ? fill : ink
                    LaneGlyphView(code: lane.glyph(for: kind), lit: tone, dim: tone.opacity(0.45))
                        .frame(width: 24, height: 24)
                        .frame(maxWidth: .infinity, minHeight: 32)
                        .background(lane.isValid ? ink : .clear,
                                    in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
                        .padding(.horizontal, Theme.Space.tight)
                        .accessibilityElement()
                        .accessibilityLabel(Text("Полоса \(index + 1)"))
                        .accessibilityValue(lane.isValid ? Text("Подходит для манёвра") : Text("Не подходит для манёвра"))
                }
            }
            .padding(Theme.Space.tight)
            .background(ink.opacity(0.12),
                        in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        }
        .padding(.horizontal, Theme.Space.inset)
        .padding(.bottom, Theme.Space.gap)
        .accessibilityElement(children: .contain)
    }
}

/// Ряд прямого проезда, когда манёвра впереди нет (`nextStep == nil`):
/// та же синяя часть верхней карточки, только с рядом.
struct LaneNoticeCard: View {
    let lanes: [LaneHint]
    let distance: CLLocationDistance

    var body: some View {
        LaneRowView(lanes: lanes, kind: .straight,
                    phrase: ManeuverPresentation.noticePhrase(LaneAdvice.phrase(lanes)),
                    distance: distance)
            .padding(.top, Theme.Space.inset)
            .background(Theme.accentFill)
    }
}
