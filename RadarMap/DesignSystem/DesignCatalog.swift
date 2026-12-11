//
//  DesignCatalog.swift
//  RadarMap
//
//  Каталог компонентов (задача 41) — DEBUG-экран по ключу запуска
//  `-designCatalog`: все компоненты DesignSystem и ключевые составные в обеих
//  темах, с именем и правилом применения. Правила — docs/design_catalog.md.
//
//  Подписи каталога — `verbatim`: это справочник для команды, не интерфейс,
//  и в каталог строк приложения он не попадает. Заголовки самих компонентов —
//  существующие ключи, чтобы ru/uz было видно на настоящих строках.
//

#if DEBUG
import SwiftUI
import Charts

struct DesignCatalogView: View {
    private enum Schemes: CaseIterable, Identifiable {
        case both, light, dark
        var id: Self { self }
        var title: String {
            switch self {
            case .both:  "Обе"
            case .light: "День"
            case .dark:  "Ночь"
            }
        }
        var list: [ColorScheme] {
            switch self {
            case .both:  [.light, .dark]
            case .light: [.light]
            case .dark:  [.dark]
            }
        }
    }

    @State private var schemes: Schemes = .both

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 0) {
                    Picker(selection: $schemes) {
                        ForEach(Schemes.allCases) { Text(verbatim: $0.title).tag($0) }
                    } label: {
                        Text(verbatim: "Тема")
                    }
                    .pickerStyle(.segmented)
                    .padding(Theme.Space.edge)
                    ForEach(schemes.list, id: \.self) { scheme in
                        DesignCatalogPage()
                            .environment(\.colorScheme, scheme)
                    }
                }
            }
            .background(Theme.background.ignoresSafeArea())
            .navigationTitle(Text(verbatim: "Каталог компонентов"))
            .navigationBarTitleDisplayMode(.inline)
        }
    }
}

/// Одна тема целиком: фон страницы и все секции.
struct DesignCatalogPage: View {
    @Environment(\.colorScheme) private var scheme
    @State private var showsShortSheet = false
    @State private var tilesDeadline = Date().addingTimeInterval(3)
    @State private var chip = 0
    @State private var chartDay: Date?

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.section) {
            Text(verbatim: scheme == .dark ? "Ночь" : "День")
                .font(.ui(24, .bold))
                .foregroundStyle(Theme.textPrimary)
            touchSection
            buttonsSection
            mapControlsSection
            reportSection
            panelsSection
            chipsSection
            signsSection
            markersSection
            trafficSection
            chartsSection
            paletteSection
        }
        .padding(Theme.Space.edge)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Theme.background)
        .sheet(isPresented: $showsShortSheet) {
            MapShortSheet(title: "Пробки") {
                Text(verbatim: "Короткий лист: высота по содержимому, «Готово» справа.")
                    .font(.ui(15))
                    .foregroundStyle(Theme.textSecondary)
            }
            .environment(\.colorScheme, scheme)
        }
    }

    // MARK: - Отклик касания

    private var touchSection: some View {
        CatalogSection("Отклик касания",
                       note: "PressableStyle(роль). Нажмите — почувствуете силу. Reduce Motion: без масштаба, только затемнение.") {
            ForEach(TouchRole.allCases, id: \.self) { role in
                CatalogItem(Self.title(role), when: Self.when(role)) {
                    Button {} label: {
                        Text(verbatim: Self.feel(role))
                            .font(.ui(15, .semibold))
                            .foregroundStyle(Theme.textPrimary)
                            .frame(maxWidth: .infinity, minHeight: Theme.controlSize)
                            .background(Theme.surface,
                                        in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
                            .overlay(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous)
                                .strokeBorder(Theme.stroke, lineWidth: 1))
                    }
                    .buttonStyle(PressableStyle(role))
                }
            }
        }
    }

    static func title(_ role: TouchRole) -> String {
        switch role {
        case .regular:     ".regular"
        case .primary:     ".primary"
        case .cancel:      ".cancel"
        case .choice:      ".choice"
        case .card:        ".card"
        case .row:         ".row"
        case .ownFeedback: ".ownFeedback"
        }
    }

    static func when(_ role: TouchRole) -> String {
        switch role {
        case .regular:     "Круг над картой, кнопка дока, плашка, второе действие."
        case .primary:     "Главное действие: «Поехали», «Отметить», выбор типа отметки."
        case .cancel:      "«✕», «Отмена», «Не сейчас»; Button(role: .cancel) — сам."
        case .choice:      "Чип варианта, режим, день в календаре, сегмент периода."
        case .card:        "Карточка с переходом в «Итогах»."
        case .row:         "Строка списка: без сжатия, затемнение."
        case .ownFeedback: "Действие отвечает само: «Стоп», экран оповещения, «успех»."
        }
    }

    static func feel(_ role: TouchRole) -> String {
        switch TouchResponse.of(role, reduceMotion: false).haptic {
        case .none:      "без вибрации"
        case .selection: "щелчок выбора"
        case .light:     "лёгкая"
        case .medium:    "средняя"
        case .soft:      "мягкая, глухая"
        }
    }

    // MARK: - Кнопки

    private var buttonsSection: some View {
        CatalogSection("Кнопки", note: "Высота 52, радиус cornerInner (12). Жёлтая — одна на экран.") {
            CatalogItem("PrimaryButton", when: "Единственное главное действие экрана. Вибрация средняя.") {
                PrimaryButton(title: "Поехали", systemImage: "play.fill") {}
            }
            CatalogItem("PrimaryButton(tint: dangerFill)", when: "Необратимое: удалить историю. Белый текст.") {
                PrimaryButton(title: "Удалить всю историю", systemImage: "trash", tint: Theme.dangerFill) {}
            }
            CatalogItem("QuietButton", when: "Тихий второй ответ: «Не сейчас»; .destructive — «Удалить…» перед подтверждением.") {
                VStack(spacing: Theme.Space.inset) {
                    QuietButton(title: "Не сейчас") {}
                    QuietButton(title: "Удалить", systemImage: "trash", role: .destructive) {}
                }
            }
            CatalogItem("PillButton", when: "Действие внутри карточки или строки: «Оплатить», «Поправить». Высота 44.") {
                PillButton(title: "Оплатить") {}
            }
            CatalogItem("CloseButton", when: "Единственный крестик панелей и баннеров: круг 30, мишень 44, .cancel.") {
                CloseButton {}
            }
            CatalogItem("SecondaryButton", when: "Второе действие рядом с главным; «Отмена» — touch: .cancel.") {
                HStack(spacing: Theme.Space.inset) {
                    SecondaryButton(title: "Отмена", touch: .cancel) {}
                    PrimaryButton(title: "Готово", systemImage: "checkmark") {}
                }
            }
        }
    }

    // MARK: - Над картой

    private var mapControlsSection: some View {
        CatalogSection("Над картой", note: "Сплошные поверхности: стекло над едущей картой запрещено.") {
            CatalogItem("CircleControl · controlCircle()", when: "Любой круг колонки карты, 44 pt.") {
                HStack(spacing: Theme.Space.inset) {
                    CircleControl(systemName: "location.fill", tint: Theme.accent) {}
                    CircleControl(systemName: "plus") {}
                    CircleControl(systemName: "speaker.wave.2.fill") {}
                    CircleControlFace(systemName: "ellipsis")
                }
            }
            CatalogItem("IdleDock", when: "Низ простого экрана: поле «Куда едем?» 56 pt и плитка «Итоги» с подписью, ниже чипы мест с мини-плиткой тона; места, где стоим, нет.") {
                IdleDockContent(chips: [.init(kind: .home, place: .init(lat: 41.3, lon: 69.2, title: nil),
                                              guessed: true, minutes: 54),
                                        .init(kind: .work, place: nil, guessed: false, minutes: nil)],
                                onSearch: {}, onStats: {}, onChip: { _ in },
                                onStopSuggesting: {})
            }
            CatalogItem("MapShortSheet", when: "Справка над картой на 2–5 строк: высота по содержимому.") {
                SecondaryButton(title: "Пробки", systemImage: "rectangle.bottomhalf.inset.filled") {
                    showsShortSheet = true
                }
            }
        }
    }

    // MARK: - Отметка

    private var reportSection: some View {
        CatalogSection("Отметка", note: "Крупные цели для касания вслепую; у временной плашки — видимый отсчёт.") {
            CatalogItem("RoadPromptCard · выбор типа", when: "После «Отметить»: тип — .primary, «✕» — .cancel; отсчёт — в «Тренога».") {
                RoadPromptPanel {
                    RoadPromptCard(model: RoadPromptModel(
                        glyph: .filled(Icon.reportRadar, fill: Theme.action, ink: Theme.onAction),
                        question: String(localized: "Что отметить?"),
                        silence: String(format: String(localized: "промолчите — уйдёт «%@»"),
                                        ReportWords.title(.tripod)),
                        actions: [RoadPromptModel.Action(id: "x", title: String(localized: "Не отмечать"),
                                                         symbol: "xmark", touch: .cancel, narrow: true,
                                                         perform: { tilesDeadline = Date().addingTimeInterval(3) })]
                            + ReportKind.chosenOnTheGo.map { kind in
                                RoadPromptModel.Action(id: kind.rawValue, title: ReportWords.title(kind),
                                                       cameraGlyph: kind.cameraGlyph,
                                                       style: kind == .tripod ? .agree : .quiet, touch: .primary,
                                                       pressedBySilence: kind == .tripod,
                                                       perform: { tilesDeadline = Date().addingTimeInterval(3) })
                            },
                        tiles: true,
                        timer: .init(deadline: tilesDeadline, total: 3, ownTouch: true)))
                }
            }
            CatalogItem("RoadPromptCard · вопрос", when: "Синяя — согласие, тихая — второе; без красного и зелёного; «промолчите — …» всегда.") {
                RoadPromptPanel {
                    RoadPromptCard(model: RoadPromptModel(
                        glyph: .coin(CameraType.tripod.glyph, fill: CameraType.tripod.tint,
                                     ink: CameraType.tripod.glyphTint),
                        question: String(localized: "Тренога ещё стоит?"),
                        silence: String(localized: "промолчите — ничего не отправлю"),
                        actions: [
                            .init(id: "y", title: String(localized: "Стоит"), symbol: "checkmark", style: .agree,
                                  perform: {}),
                            .init(id: "n", title: String(localized: "Убрали"), symbol: "xmark", perform: {}),
                        ],
                        timer: .init(deadline: Date().addingTimeInterval(14), total: 20)))
                }
            }
        }
    }

    // MARK: - Панели и карточки

    private var panelsSection: some View {
        CatalogSection("Панели и карточки", note: "Тень — только на фоне-форме, никогда на составном виде.") {
            CatalogItem("statCard()", when: "Карточка контента «Итогов»: заливка surface и кромка, без тени.") {
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    SectionHeader("Итоги")
                    Text(verbatim: "128 км").font(.numeral(30, .bold)).foregroundStyle(Theme.textPrimary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .statCard()
            }
            CatalogItem("ListRow · RowGroup", when: "Строка раздела: значок 30, заголовок 15, подпись 12, значение, шеврон у перехода.") {
                RowGroup(items: [
                    ListRowItem(id: "a", symbol: "road.lanes", title: "Пройдено", caption: "за неделю", value: "128 км"),
                    ListRowItem(id: "b", symbol: "gearshape", title: "Настройки", action: {}),
                ])
            }
            CatalogItem("GroupTitle", when: "Подпись группы над карточкой: 12 semibold, обычный регистр.") {
                GroupTitle(title: "Поездки")
            }
            CatalogItem("CardHeader", when: "Заголовок внутри карточки: плашка 30, заголовок 15, подпись 12, справа аксессуар.") {
                CardHeader(symbol: "clock", title: "Когда выезжать", caption: "по вашим поездкам") {
                    Text(verbatim: "7 дней").font(.ui(12)).foregroundStyle(Theme.textSecondary)
                }
                .statCard()
            }
            CatalogItem("EmptyState", when: "Пустое состояние: плашка 44, заголовок, текст до двух строк, кнопка — SecondaryButton.") {
                EmptyState(symbol: "tray", title: "Пока пусто",
                           message: "Здесь появятся поездки.", actionTitle: "Понятно", action: {})
            }
            CatalogItem("SolidPanel", when: "Панель поверх живой карты: сплошная заливка и кромка 1 pt, без тени.") {
                SolidPanel {
                    Text(verbatim: "Сплошная панель над картой")
                        .font(.ui(15, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .padding(Theme.Space.edge)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            CatalogItem("StatusBanner", when: "Состояние, требующее решения; кнопка — не подпись.") {
                StatusBanner(symbol: "wifi.slash", tint: Theme.warning,
                             title: "Карта не грузится",
                             detail: "Камеры предупреждают и без сети.",
                             action: .init(title: "Повторить") {})
            }
            CatalogItem("MapInfoCard", when: "Справка над картой в покое: одна строка, одна на экран.") {
                MapInfoCard(action: .init(title: "Скачать", perform: {}), closeLabel: "Не сейчас", onClose: {}) {
                    MapInfoGlyph(symbol: "arrow.down.circle.fill")
                } texts: {
                    MapInfoText(title: "Карта без интернета", titleLines: 2, details: ["Ташкент · 20,2 МБ"])
                }
            }
            CatalogItem("statePanel(_:)", when: "Блок состояния целиком: значок и текст несут смысл.") {
                Label {
                    Text(verbatim: "Поездка записывается").foregroundStyle(Theme.textPrimary)
                } icon: {
                    Image(systemName: "record.circle").foregroundStyle(Theme.success)
                }
                .font(.ui(15, .semibold))
                .frame(maxWidth: .infinity, alignment: .leading)
                .statePanel(Theme.success)
            }
            CatalogItem("MetricsCard · RatingRing", when: "Цифры периода; кольцо — рейтинг 0–100.") {
                HStack(spacing: Theme.Space.inset) {
                    RatingRing(rating: 86, animated: false)
                        .frame(width: 84, height: 84)
                    MetricsCard(items: [
                        .init(value: "128 км", label: "путь", icon: "road.lanes", tint: Theme.textSecondary),
                        .init(value: "3 ч", label: "за рулём", icon: "clock", tint: Theme.accent),
                    ])
                }
            }
        }
    }

    // MARK: - Чипы и значки

    private var chipsSection: some View {
        CatalogSection("Чипы и значки", note: "Выбранное — accentFill с белым; синий — не главное действие.") {
            CatalogItem("ChoiceChip", when: "Режим, формат, вариант: PressableStyle(.choice), рисунок 36, мишень 44.") {
                HStack(spacing: Theme.Space.tight) {
                    ForEach(0..<3) { index in
                        ChoiceChip(title: LocalizedStringKey("\(VoiceMode.allCases[index].title)"),
                                   isSelected: chip == index) { chip = index }
                    }
                }
            }
            CatalogItem("ChoiceChip(style: .tile)", when: "Сетка выбора: глиф над подписью, высота 56.") {
                HStack(spacing: Theme.Space.tight) {
                    ForEach(0..<3) { index in
                        ChoiceChip(title: LocalizedStringKey("\(VoiceMode.allCases[index].title)"),
                                   systemImage: VoiceMode.allCases[index].symbol,
                                   style: .tile, isSelected: chip == index) { chip = index }
                    }
                }
            }
            CatalogItem("StatusTag", when: "Состояние, не нажимается: цвет и глиф по Theme.Level.") {
                HStack(spacing: Theme.Space.gap) {
                    StatusTag(title: "Просрочено", level: .alarm)
                    StatusTag(title: "Скоро", level: .attention)
                    StatusTag(title: "В норме", level: .normal)
                }
            }
            CatalogItem("MapChip", when: "Чип над картой: нажимаемый 44 (кружок слева 8) и справочный 36 (слева 14).") {
                VStack(alignment: .leading, spacing: Theme.Space.gap) {
                    MapChip(glyph: .accent("car.fill"), title: "Машина · 350 м") {}
                    MapChip(title: "12 мин · 4 км", caption: "через 18:40") {}
                    MapChip(glyph: .quiet("eye.fill"), title: "Видят: Мама")
                    MapChip(title: "Батарея садится")
                }
            }
            CatalogItem("IconBadge / IconTile", when: "Цветная плитка — только место, топливо, камера и «требует внимания»; остальное — нейтральная. Тон задаётся явно. Выбранный чип — белая плитка; тип камеры — монета цвета типа; неприменимое — тихий круг.") {
                VStack(alignment: .leading, spacing: Theme.Space.gap) {
                    HStack(spacing: Theme.Space.gap) {
                        ForEach(IconTone.allCases, id: \.self) { tone in
                            IconTile(symbol: Self.catalogSymbol(tone), tone: tone)
                        }
                    }
                    HStack(spacing: Theme.Space.gap) {
                        IconBadge(symbol: "camera.fill", size: RowMetrics.badge)
                        IconBadge(symbol: "shield.lefthalf.filled", size: RowMetrics.badge, tone: .red)
                        IconBadge(symbol: "house.fill", tint: Theme.textTertiary, size: RowMetrics.badge)
                    }
                    HStack(spacing: Theme.Space.gap) {
                        ChoiceChip(title: "Метан", systemImage: "flame.fill", tone: Venue.Kind.cng.tone, isSelected: false) {}
                        ChoiceChip(title: "Метан", systemImage: "flame.fill", tone: Venue.Kind.cng.tone, isSelected: true) {}
                    }
                }
            }
        }
    }

    private static func catalogSymbol(_ tone: IconTone) -> String {
        switch tone {
        case .neutral: return "gearshape.fill"
        case .blue: return "house.fill"
        case .teal: return "flame.fill"
        case .green: return "bolt.car.fill"
        case .amber: return "briefcase.fill"
        case .red: return Icon.ownCamera
        }
    }

    // MARK: - Знак ограничения

    private var signsSection: some View {
        CatalogSection("Знак ограничения", note: "Кегль и обводка — от диаметра; ≈ и пунктир — лимит предположен.") {
            CatalogItem("SpeedLimitSign", when: "HUD (42), карточка проезда (44).") {
                HStack(spacing: Theme.Space.edge) {
                    SpeedLimitSign(limit: 40)
                    SpeedLimitSign(limit: 60)
                    SpeedLimitSign(limit: 100, diameter: 52)
                    SpeedLimitSign(limit: 70, isAssumed: true)
                }
            }
        }
    }

    // MARK: - Маркеры камер

    private var markersSection: some View {
        CatalogSection("Маркеры камер · «Яркие камеры»",
                       note: "Камера из базы — в цвете типа: диск вне пути, булавка на пути. Отметка водителей — ромб: свежая янтарная, погасшая серая. Тревога — красная, крупнее всех.") {
            CatalogItem("CameraMarkerLook: все облики", when: "Ни одна камера не пропадает и не бывает серой; серой бывает только погасшая отметка водителей.") {
                VStack(alignment: .leading, spacing: Theme.Space.inset) {
                    ForEach(Self.markerTypes, id: \.self) { kind in
                        HStack(alignment: .bottom, spacing: Theme.Space.inset) {
                            ForEach(CameraMarkerLook.rasters(kind.glyph), id: \.suffix) { look in
                                Image(uiImage: CameraIconArt.marker(kind.glyph, look: look))
                            }
                        }
                    }
                }
            }
        }
    }

    private static let markerTypes: [CameraType] = [.stationaryCamera, .tripod, .mobileRadar, .dpsPost, .accident]

    // MARK: - Пробки «Сигнал»

    private var trafficSection: some View {
        CatalogSection("Пробки · «Сигнал»", note: "Днём тяжелее — темнее; «обычно» — смесь с полотном дороги.") {
            CatalogItem("TrafficPalette", when: "Слой пробок и полоса маршрута; не красный камеры.") {
                VStack(alignment: .leading, spacing: Theme.Space.gap) {
                    ForEach(1...4, id: \.self) { level in
                        let pair = TrafficPalette.level(level)
                        let usual = TrafficPalette.usual(pair)
                        HStack(spacing: Theme.Space.gap) {
                            Capsule().fill(Theme.adaptive(pair.day, pair.night)).frame(width: 80, height: 8)
                            Capsule().fill(Theme.adaptive(usual.day, usual.night)).frame(width: 56, height: 6)
                            Text(verbatim: ["свободно", "медленно", "пробка", "стоят"][level - 1])
                                .font(.ui(12, .regular))
                                .foregroundStyle(Theme.textSecondary)
                        }
                    }
                }
            }
        }
    }

    // MARK: - Графики

    private static let demoBars: [DayBar] = {
        let cal = Calendar.current
        let today = cal.startOfDay(for: Date())
        let km: [Double] = [12, 0, 34, 20, 48, 9, 26]
        return km.enumerated().map { index, value in
            var bar = DayBar(day: cal.date(byAdding: .day, value: index - 6, to: today) ?? today)
            bar.km = value
            bar.trips = value > 0 ? 1 : 0
            bar.overPasses = index == 4 ? 1 : 0
            return bar
        }
    }()

    private static let demoSpeeds: [(km: Double, speed: Double)] = (0..<24).map { i in
        (Double(i), 45 + 25 * sin(Double(i) / 3.5))
    }

    private var chartsSection: some View {
        CatalogSection("Графики", note: "Облик — только ChartStyle: нейтральный столбик, синий — выбранный, состояние — точкой.") {
            CatalogItem("ItogiBarsChart", when: "Период по дням; тап выбирает столбик.") {
                ItogiBarsChart(bars: Self.demoBars, unit: .weekday, selected: $chartDay)
                    .statCard()
            }
            CatalogItem("Chart + ChartStyle", when: "Линия профиля: площадь, сетка по Y, подписи 12, выбор — выноска.") {
                VStack(alignment: .leading, spacing: Theme.Space.inset) {
                    CardHeader(title: "Скорость по маршруту") { ChartHint() }
                    Chart {
                        ForEach(Self.demoSpeeds, id: \.km) { point in
                            AreaMark(x: .value("км", point.km), y: .value("км/ч", point.speed))
                                .interpolationMethod(.monotone)
                                .foregroundStyle(ChartStyle.area)
                            LineMark(x: .value("км", point.km), y: .value("км/ч", point.speed))
                                .interpolationMethod(.monotone)
                                .lineStyle(StrokeStyle(lineWidth: ChartStyle.lineWidth, lineCap: .round))
                                .foregroundStyle(ChartStyle.line)
                        }
                        RuleMark(x: .value("км", 12))
                            .foregroundStyle(ChartStyle.reference)
                            .lineStyle(StrokeStyle(lineWidth: ChartStyle.referenceStroke, dash: ChartStyle.referenceDash))
                            .annotation(position: .top, overflowResolution: .init(x: .fit(to: .chart), y: .disabled)) {
                                ChartCallout(value: "72 км/ч", caption: "12 км")
                            }
                    }
                    .chartXAxis {
                        AxisMarks(values: .automatic(desiredCount: 5)) { value in
                            if let km = value.as(Double.self) { ChartStyle.axisLabel("\(Int(km)) км") }
                        }
                    }
                    .chartYAxis {
                        AxisMarks(position: .trailing, values: .automatic(desiredCount: 3)) { value in
                            ChartStyle.gridLine()
                            if let speed = value.as(Double.self) { ChartStyle.axisLabel("\(Int(speed)) км/ч") }
                        }
                    }
                    .chartHeight(.regular)
                }
                .statCard()
            }
            CatalogItem("ChartLegend", when: "Образец 8 pt и слово состояния; строкой, иначе столбиком.") {
                ChartLegend(items: [
                    .ring(PassVerdict.clean.mark, PassVerdict.clean.word),
                    .ring(PassVerdict.edge.mark, PassVerdict.edge.word),
                    .dot(PassVerdict.over.mark, PassVerdict.over.word),
                    .dash("обычно"),
                    .band("окно", color: ChartStyle.goodBand)
                ])
            }
            CatalogItem("MeterBar", when: "Полоса прогресса вместо ProgressView(value:).") {
                VStack(spacing: Theme.Space.inset) {
                    MeterBar(value: 0.35)
                    MeterBar(value: 0.8, tint: Theme.danger)
                }
            }
        }
    }

    // MARK: - Палитра

    private var paletteSection: some View {
        CatalogSection("Палитра Theme", note: "Цвета — только токены Theme; контраст проверяет PaletteTests.") {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 100), spacing: Theme.Space.gap)], spacing: Theme.Space.gap) {
                ForEach(Self.swatches, id: \.name) { swatch in
                    VStack(alignment: .leading, spacing: Theme.Space.tight) {
                        RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous)
                            .fill(swatch.color)
                            .frame(height: 36)
                            .overlay(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous)
                                .strokeBorder(Theme.stroke, lineWidth: 1))
                        Text(verbatim: swatch.name)
                            .font(.ui(12, .regular))
                            .foregroundStyle(Theme.textSecondary)
                    }
                }
            }
        }
    }

    private static let swatches: [(name: String, color: Color)] = [
        ("action", Theme.action), ("accent", Theme.accent), ("accentFill", Theme.accentFill),
        ("route", Theme.route), ("danger", Theme.danger), ("warning", Theme.warning),
        ("success", Theme.success), ("textPrimary", Theme.textPrimary),
        ("textSecondary", Theme.textSecondary), ("textTertiary", Theme.textTertiary),
        ("surface", Theme.surface), ("background", Theme.background), ("quietFill", Theme.quietFill),
        ("stroke", Theme.stroke),
    ]
}

/// Секция каталога: заголовок, одна строка правила, компоненты.
private struct CatalogSection<Content: View>: View {
    let title: String
    let note: String
    @ViewBuilder var content: Content

    init(_ title: String, note: String, @ViewBuilder content: () -> Content) {
        self.title = title
        self.note = note
        self.content = content()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.inset) {
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text(verbatim: title)
                    .font(.ui(19, .bold))
                    .foregroundStyle(Theme.textPrimary)
                Text(verbatim: note)
                    .font(.ui(12))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            content
        }
    }
}

/// Компонент с именем и правилом «когда применять».
private struct CatalogItem<Content: View>: View {
    let name: String
    let when: String
    @ViewBuilder var content: Content

    init(_ name: String, when: String, @ViewBuilder content: () -> Content) {
        self.name = name
        self.when = when
        self.content = content()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text(verbatim: name)
                    .font(.system(size: 13, weight: .semibold, design: .monospaced))
                    .foregroundStyle(Theme.accent)
                Text(verbatim: when)
                    .font(.ui(12))
                    .foregroundStyle(Theme.textTertiary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            content
        }
    }
}

// MARK: - Превью: SE (375 pt), ru/uz, день/ночь

private struct DesignCatalogPreview: View {
    let locale: String
    let scheme: ColorScheme

    var body: some View {
        ScrollView {
            DesignCatalogPage()
        }
        .frame(width: 375)
        .background(Theme.background)
        .environment(\.locale, Locale(identifier: locale))
        .environment(\.colorScheme, scheme)
    }
}

#Preview("SE · ru · день") { DesignCatalogPreview(locale: "ru", scheme: .light) }
#Preview("SE · ru · ночь") { DesignCatalogPreview(locale: "ru", scheme: .dark) }
#Preview("SE · uz · день") { DesignCatalogPreview(locale: "uz", scheme: .light) }
#Preview("SE · uz · ночь") { DesignCatalogPreview(locale: "uz", scheme: .dark) }
#endif
