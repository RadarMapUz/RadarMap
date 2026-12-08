//
//  PlacePickerMap.swift
//  RadarMap
//
//  «Выбрать на карте» — Дом и Работа пальцем, а не словами.
//
//  Поиск по адресу покрывает не всё: дом в махалле без номера в OSM, новый
//  квартал, дача — словами их не найти, а показать на карте можно. Просьба
//  владельца была прямой: «мои места — там выбор по карте нет».
//
//  Жест — как у навигаторов: булавка стоит в центре, двигается карта. Целиться
//  пальцем в точку, которую этот же палец и закрывает, на телефоне неудобно,
//  а на iPhone SE — тем более.
//
//  Подпись под булавкой — сначала из своего индекса адресов (без сети и
//  мгновенно), и только если там пусто — у Apple. Ни Яндекса, ни Google: чужих
//  источников в приложении нет и ради подписи не появится. Не нашлось ничего —
//  «Точка на карте»; координаты названием не становятся никогда (PlaceName).
//
//  Два режима: Дом/Работа (сохраняет сама, «Сохранить как Дом») и просто
//  точка для поиска и «Избранного» (отдаёт точку и имя хозяину).
//
//  Карта — наша (7.3), та же, что на главном экране: Apple-карта здесь была
//  единственным местом с чужими подписями, домами и цветами, и дом,
//  найденный на главной карте, выглядел тут иначе. Apple-карта осталась
//  запасной — для сборки без движка.
//

import CoreLocation
import MapKit
import SwiftUI

struct PlacePickerMap: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss
    private enum Target {
        case slot(PlaceSlot)
        case point((CLLocationCoordinate2D, String) -> Void)
    }

    private let target: Target
    /// Место сохранено (не «Отмена»): прежнее и новое — хозяину экрана, которому
    /// после этого есть что закрыть и что предложить отменить.
    private var onSaved: ((SavedPlace?, SavedPlace) -> Void)?

    /// С чего начать и что уже известно о стартовой точке.
    struct Start {
        let coordinate: CLLocationCoordinate2D
        /// Подпись сохранённого места: правим его — она и стоит под булавкой,
        /// пока карту не сдвинули.
        let title: String?

        init(coordinate: CLLocationCoordinate2D, title: String? = nil) {
            self.coordinate = coordinate
            self.title = title
        }

        /// Заданное место — его и правим; иначе выученное по поездкам (скорее
        /// всего, это оно и есть — остаётся нажать «Готово»); иначе где стоим;
        /// иначе центр Ташкента, как у поиска.
        init(for slot: PlaceSlot, env: AppEnvironment) {
            if let place = env.settings.place(for: slot) {
                coordinate = place.coordinate
                title = PlaceName.isPlaceholder(place.title) ? nil : place.title
            } else if let learned = env.learnedPlaces.first(where: { $0.kind.rawValue == slot.rawValue }) {
                coordinate = learned.coordinate
                title = nil
            } else {
                coordinate = env.location.currentCoordinate ?? AppConfig.searchFallbackCenter
                title = nil
            }
        }
    }

    /// Подпись точки — вместе с точкой, для которой она найдена: карту могли
    /// сдвинуть, пока искали, и чужая подпись не должна уехать в «Мои места».
    private struct PinTitle {
        enum Source { case saved, own, apple }
        let coordinate: CLLocationCoordinate2D
        let text: String
        let source: Source
    }

    private enum Caption {
        case searching
        case found(PinTitle)
        /// Искали и не нашли — «Точка на карте».
        case nothing
    }

    @State private var position: MapCameraPosition
    /// Точка под булавкой — центр карты на последней остановке.
    @State private var center: CLLocationCoordinate2D
    /// Карта в движении: булавка приподнята, подпись ждёт остановки.
    @State private var isMoving = false
    @State private var caption: Caption
    @State private var lookupTask: Task<Void, Never>?
    /// Клетка адресов в памяти: соседние остановки карты почти всегда в ней же.
    @State private var book: AddressBook?
    @State private var bookKey: String?
    /// Один геокодер на экран: CLGeocoder не любит параллельные запросы, и
    /// прежний запрос снимается, как только карту сдвинули снова.
    @State private var geocoder = CLGeocoder()
    /// Куда смотрит наша карта, пока её не тронули, — стартовая точка.
    /// «К себе» снимает его: камера встаёт на «я», булавка — туда, где стоим.
    @State private var lookAt: CLLocationCoordinate2D?
    @State private var recenterToken = 0
    /// «+ / −»: охват, пока карта следит за точкой, и шаг — когда её уже тянули.
    @State private var span = AppConfig.placePickerSpanMeters
    @State private var zoomCommand = 0
    @State private var zoomDelta = 0.0
    /// «Сохранить» нажато, ждём адрес (не дольше секунды).
    @State private var isSaving = false

    /// Диаметр головки булавки и длина её ножки, пт.
    private static let pinHead: CGFloat = 44
    private static let pinStem: CGFloat = 14
    /// На сколько булавка приподнимается, пока карту тянут.
    private static let pinLift: CGFloat = 10

    init(slot: PlaceSlot, start: Start, onSaved: ((SavedPlace?, SavedPlace) -> Void)? = nil) {
        self.init(target: .slot(slot), start: start)
        self.onSaved = onSaved
    }

    /// Просто точка: поиск («Выбрать на карте») и «Избранное».
    init(start: Start, onPick: @escaping (CLLocationCoordinate2D, String) -> Void) {
        self.init(target: .point(onPick), start: start)
    }

    private init(target: Target, start: Start) {
        self.target = target
        _position = State(initialValue: .region(MKCoordinateRegion(
            center: start.coordinate,
            latitudinalMeters: AppConfig.placePickerSpanMeters,
            longitudinalMeters: AppConfig.placePickerSpanMeters)))
        _center = State(initialValue: start.coordinate)
        _lookAt = State(initialValue: start.coordinate)
        _caption = State(initialValue: start.title.map {
            Caption.found(PinTitle(coordinate: start.coordinate, text: $0, source: .saved))
        } ?? .searching)
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                // Булавка — в той же стопке, что и карта: её остриё обязано
                // совпадать с центром именно карты, а не экрана с панелью.
                ZStack {
                    map
                    pin
                }
                panel
            }
            .background(Theme.surface.ignoresSafeArea())
            .navigationTitle(navigationTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Отмена") { dismiss() }
                        .disabled(isSaving)
                }
            }
        }
        .onAppear {
            env.usage.noteScreen("placePicker")
            if case .searching = caption { scheduleLookup(delay: 0) }
        }
        .onDisappear {
            lookupTask?.cancel()
            geocoder.cancelGeocode()
        }
    }

    private var navigationTitle: Text {
        switch target {
        case .slot(let slot): return Text(String(format: String(localized: "%@ на карте"), slot.name))
        case .point: return Text("Выбрать на карте")
        }
    }

    private var pinSymbol: String {
        if case .slot(let slot) = target { return slot.symbol }
        return "mappin"
    }

    // MARK: - Карта и булавка

    @ViewBuilder private var map: some View {
        #if canImport(MapLibre)
        engineMap
        #else
        appleMap
        #endif
    }

    #if canImport(MapLibre)
    /// Наша карта: север вверху, без наклона, «я» — настоящее положение, а
    /// не стартовая точка (её держит `lookAt`). Камер нет — здесь выбирают
    /// дом, а не смотрят радары.
    private var engineMap: some View {
        let me = env.location.currentCoordinate
        return EngineMapView(
            coordinate: me ?? center,
            courseDegrees: env.location.displayCourse,
            spanMeters: span,
            anchorY: 0.5,
            pitchDegrees: 0,
            daylight: env.interfaceIsDaylight,
            houses: env.settings.mapHouses,
            cameras: [],
            route: [],
            recenterToken: recenterToken,
            modernStyle: true,
            performance: env.thermal.mode,
            lowPower: ProcessInfo.processInfo.isLowPowerModeEnabled,
            northUp: true,
            zoomCommand: zoomCommand,
            zoomDelta: zoomDelta,
            offline: env.network.isMapOnline ? nil : env.offlineMaps.offlineFiles(at: center),
            places: env.settings.mapPlaces,
            labelLanguage: env.settings.appLanguage.mapCode,
            cursorStyle: env.settings.cursorStyle,
            onRegion: { settle(at: $0.center) },
            onGesture: { if !isMoving { isMoving = true } },
            lookAt: lookAt,
            showsPosition: me != nil)
            .overlay(alignment: .bottomTrailing) { controls }
    }

    /// Столбик «+ / − / к себе» 44 pt: дом выбирают на крупном масштабе, а
    /// щипок одной рукой неудобен. «К себе» — камера встаёт на «я», булавка —
    /// туда, где стоим; без положения этой кнопки нет.
    private var controls: some View {
        VStack(spacing: 8) {
            mapButton("plus", label: "Приблизить") { zoom(by: AppConfig.placePickerZoomStep) }
            mapButton("minus", label: "Отдалить") { zoom(by: -AppConfig.placePickerZoomStep) }
            if env.location.currentCoordinate != nil {
                mapButton("location.fill", label: "Моё местоположение") {
                    lookAt = nil
                    recenterToken += 1
                }
            }
        }
        .padding(16)
    }

    private func mapButton(_ symbol: String, label: LocalizedStringKey, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.rounded(19, .semibold))
                .foregroundStyle(Theme.accent)
                .controlCircle()
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(Text(label))
    }

    /// Пока карту не трогали, масштаб задаёт охват вокруг булавки; после
    /// жеста карта свободна, и шаг масштаба применяет она сама.
    private func zoom(by levels: Double) {
        lookAt = center
        span = min(20_000, max(120, span / pow(2, levels)))
        zoomDelta = levels
        zoomCommand += 1
    }
    #else
    private var appleMap: some View {
        Map(position: $position) {
            UserAnnotation()
        }
        .mapStyle(.standard(elevation: .flat))
        .mapControls {
            MapUserLocationButton()
            MapCompass()
        }
        .onMapCameraChange(frequency: .continuous) { _ in
            if !isMoving { isMoving = true }
        }
        .onMapCameraChange(frequency: .onEnd) { context in
            settle(at: context.region.center)
        }
    }
    #endif

    /// Карта остановилась: булавка опускается, подпись ищется для новой точки.
    private func settle(at point: CLLocationCoordinate2D) {
        isMoving = false
        // Карта отдаёт остановку и на первой раскладке — с той же точкой.
        // Подпись для неё уже есть (или ищется), второй запрос не нужен.
        if GeoMath.fastDistance(point.latitude, point.longitude,
                                center.latitude, center.longitude) < 1 { return }
        center = point
        scheduleLookup(delay: AppConfig.placePickerLookupDelay)
    }

    private var pin: some View {
        ZStack {
            // Тень на земле остаётся в центре и тогда, когда булавку подняли:
            // видно, куда она опустится.
            Ellipse()
                .fill(.black.opacity(0.25)) // lint:allow тень булавки на земле
                .frame(width: 12, height: 5)
            VStack(spacing: 0) {
                Image(systemName: pinSymbol)
                    .font(.rounded(19, .bold))
                    .foregroundStyle(Theme.onAccentFill)
                    .frame(width: Self.pinHead, height: Self.pinHead)
                    .background(Theme.accentFill, in: Circle())
                    .overlay(Circle().strokeBorder(Theme.onAccentFill, lineWidth: 2))
                Rectangle()
                    .fill(Theme.accentFill)
                    .frame(width: 3, height: Self.pinStem)
            }
            // Одна тень на всю булавку: без группы `.shadow` ложился на
            // каждую часть (глиф, круг, ножку) и пересчитывался при каждом
            // сдвиге карты (4.3).
            .compositingGroup()
            .shadow(color: .black.opacity(0.25), radius: 6, y: 3) // lint:allow тень булавки
            // Остриё — ровно в центре карты: фигура поднята на полувысоту.
            .offset(y: -(Self.pinHead + Self.pinStem) / 2 - (isMoving ? Self.pinLift : 0))
        }
        .motionAnimation(Motion.quick, value: isMoving)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    // MARK: - Панель

    /// Крупно — адрес под булавкой, мелко — подсказка; кнопка ждёт адрес до
    /// секунды, а не пишет координаты.
    private var panel: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(titleText)
                        .font(.rounded(19, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                    Text("Сдвиньте карту, чтобы поправить")
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textSecondary)
                }
                Spacer(minLength: 8)
                if isBusy || isSaving {
                    ProgressView().controlSize(.small)
                }
            }
            .frame(minHeight: Theme.controlSize)
            .accessibilityElement(children: .combine)

            // Отклик — «успех» в confirm(): место сохранено.
            PrimaryButton(title: confirmTitle, touch: .ownFeedback) { confirm() }
                .disabled(isSaving)
        }
        .padding(16)
    }

    private var confirmTitle: LocalizedStringKey {
        if case .slot(let slot) = target { return slot.saveTitle }
        return "Выбрать эту точку"
    }

    private var isBusy: Bool {
        if isMoving { return true }
        if case .searching = caption { return true }
        return false
    }

    private var titleText: String {
        if isBusy { return String(localized: "Ищу адрес…") }
        if case .found(let found) = caption { return found.text }
        return PlaceName.placeholder
    }

    // MARK: - Подпись под булавкой

    private func scheduleLookup(delay: Double) {
        lookupTask?.cancel()
        geocoder.cancelGeocode()
        let point = center
        caption = .searching
        lookupTask = Task {
            if delay > 0 {
                do {
                    try await Task.sleep(for: .seconds(delay))
                } catch {
                    return   // карту сдвинули снова — искать надо уже другую точку
                }
            }
            let found = await resolve(point)
            guard !Task.isCancelled else { return }
            caption = found.map(Caption.found) ?? .nothing
        }
    }

    private func resolve(_ point: CLLocationCoordinate2D) async -> PinTitle? {
        let key = AddressBook.key(for: point)
        if key != bookKey {
            // Ключ — после загрузки: снятая на полпути задача всё равно
            // кладёт клетку в память, и следующая остановка её не грузит.
            book = await env.roads.addressBook(for: point)
            bookKey = key
        }
        if let own = ownTitle(at: point) {
            return PinTitle(coordinate: point, text: own, source: .own)
        }
        guard env.network.isOnline, !Task.isCancelled else { return nil }
        // Отмена (карту сдвинули), нет ответа, лимит геокодера — под булавкой
        // останется «Точка на карте»: точка от этого не хуже.
        guard let name = await PlaceTitle.geocoded(point, geocoder: geocoder) else { return nil }
        return PinTitle(coordinate: point, text: name, source: .apple)
    }

    /// Дом из своего индекса — названием на языке приложения, как в поиске.
    private func ownTitle(at point: CLLocationCoordinate2D) -> String? {
        guard let book else { return nil }
        return PlaceTitle.ownAddress(point, in: book, env: env)
    }

    // MARK: - Готово

    private func confirm() {
        let point = center
        var known: String?
        if case .found(let found) = caption,
           GeoMath.fastDistance(found.coordinate.latitude, found.coordinate.longitude,
                                point.latitude, point.longitude) < 1 {
            known = found.text
        } else {
            known = ownTitle(at: point)
        }
        isSaving = true
        Task {
            switch target {
            case .slot(let slot):
                // Подпись не пришла — ждём её до секунды, потом «Точка на
                // карте» и дописываем имя, когда придёт (PlaceTitle.assign).
                let previous = env.settings.place(for: slot)
                if let saved = await PlaceTitle.assign(slot, point: point, env: env, known: known) {
                    onSaved?(previous, saved)
                }
            case .point(let onPick):
                var title = known
                if title == nil { title = await PlaceTitle.resolve(point, env: env) }
                onPick(point, title ?? PlaceName.placeholder)
            }
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            dismiss()
        }
    }
}
