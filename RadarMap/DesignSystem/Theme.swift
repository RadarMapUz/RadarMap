//
//  Theme.swift
//  RadarMap
//
//  Палитра и метрики интерфейса: светлые панели днём, графит ночью.
//
//  ПЕРЕСМОТР 7 октября: тёмный неоновый «радар-детектор» (циан на почти
//  чёрном синем) владелец назвал неприятным. Новая палитра — в духе
//  Яндекс Навигатора: белые панели днём, графитовые ночью, один жёлтый
//  акцент только на главном действии. Каждый токен проверен расчётом:
//  текстовые — не ниже 4,5:1 и на фоне, и на карточке, в обеих темах;
//  маркеры типов — различимы при дейтеранопии/протанопии/тританопии.
//  Макет: https://claude.ai/artifact/KVGkR4VWkSTneGn4SZHhbs.
//
//  ПЕРЕСМОТР 10 октября — вариант А «Синий навигатор» из трёх на том же
//  макете (второй ряд): холодные светлые панели, нейтральный графит ночью
//  без синевы (тёмно-синий неон отвергнут 7-го), синяя карточка манёвра с
//  белым текстом и один синий маршрут на всех картах. Жёлтый — по-прежнему
//  только главное действие, один на экран.
//
//  ПЕРЕСМОТР 27 октября (31D, владелец: «паллитра какой то ии ный») —
//  «Строгий навигатор». Токены были почти дословно Tailwind (accent #2563D9
//  ≈ blue-600, текст #111827 = gray-900, холодный slate-фон #F1F4F9), кнопки
//  и фон в градиентах, плашки — пастель цвета смысла с цветным текстом
//  поверх, SF Pro Rounded на всём тексте, мягкая тень у каждой карточки. Так
//  выглядит сгенерированный интерфейс, а не навигатор. Теперь как у Яндекса и
//  Apple Maps: тёплые нейтральные поверхности (бумага, а не slate), свой
//  азурный синий (#0B62D0, тон 213° вместо фиолетовых 221° blue-600), ни
//  одного градиента, плашки нейтральные — цвет только у значка и текста,
//  карточку от фона отделяют светлота и волосяная кромка, а не тень. Текст —
//  SF Pro; Rounded остался только у крупных цифр (`Font.numeral`). Смысл
//  цветов прежний: синий — своё и маршрут, жёлтый — одно главное действие,
//  красный — камера и штраф. Выбран из трёх направлений (лист 31D).
//
//  ПЕРЕСМОТР 18 декабря — «Кобальт» (docs/cobalt_ux_plan_2026-12-18.md,
//  раздел 3; выбран владельцем): холодные светлые поверхности днём,
//  тёмно-синие ночью, главное действие кобальтовое (днём белый текст, ночью
//  светло-синяя кнопка с тёмным текстом) — жёлтое действие ушло; жёлтый
//  остался у радара, треноги и разметки. Маршрут #1866E3 — синее кнопки и
//  дальше от фиолетового «умного радара» (ΔE 29 против 21 у прежнего).
//
//  Токены АДАПТИВНЫЕ: один и тот же `Theme.textPrimary` чёрный днём и
//  светлый ночью, решает схема окружения (AppEnvironment.interfaceScheme;
//  приборка и экран тревоги всегда тёмные — они задают схему себе сами).
//
//  ГЛАВНОЕ ПРАВИЛО: цветом кодируется СОСТОЯНИЕ (норма → внимание → опасность),
//  а тип объекта различается глифом и формой. До этого цвет значил и то и
//  другое сразу: `camera` был побайтово равен `danger` (красный означал и «тип
//  камеры», и «ты нарушаешь»), `radar` — и тип, и «внимание», плюс мимо темы
//  жили .orange, .yellow и захардкоженные Color(red:) — до десяти оттенков на
//  экране. Когда цвет значит всё, он не значит ничего: в момент тревоги
//  водитель не должен разбирать, этот красный про штраф или про модель камеры.
//
//  ПЕРЕСМОТР 10 ноября («палитру единую красивую»): палитра та же, но всё
//  приложение теперь на ней — сырые цвета экранов, значков карты, виджетов и
//  часов сведены к токенам (docs/palette_audit_2026-11-10.md). Числа общих
//  токенов — в Shared/WidgetPalette (одни и те же для приложения, виджетов и
//  часов), сырой цвет вне DesignSystem/ ловит RawColorLintTests.
//
//  Отсюда три слоя:
//   • состояния  — accent / warning / danger / success, выдаются через role(_:);
//   • типы камер — приглушённое семейство `Types`, оно не спорит с состояниями;
//   • поверхности и текст — фон, карточка, обводка, три уровня контраста.
//

// lint:allow-file источник токенов

import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

enum Theme {

    /// Цвет по теме: `light` днём, `dark` ночью. Решает схема окружения
    /// SwiftUI, а не системная настройка iOS.
    /// nonisolated: чистая сборка цвета, её зовут и nonisolated-палитры
    /// карты (MapPalette) при ленивой инициализации своих констант.
    nonisolated static func adaptive(_ light: UInt32, _ dark: UInt32,
                         lightAlpha: CGFloat = 1, darkAlpha: CGFloat = 1) -> Color {
        Color(uiColor: adaptiveUIColor(light, dark, lightAlpha: lightAlpha, darkAlpha: darkAlpha))
    }

    /// То же для UIKit: динамический UIColor с вариантами светлой и тёмной
    /// темы. CarPlay (карточка манёвра, CPRouteDetail) принимает только
    /// динамический цвет — статичный он молча заменяет системным.
    nonisolated static func adaptiveUIColor(_ light: UInt32, _ dark: UInt32,
                                            lightAlpha: CGFloat = 1, darkAlpha: CGFloat = 1) -> UIColor {
        UIColor { traits in
            traits.userInterfaceStyle == .dark ? rgb(dark, darkAlpha) : rgb(light, lightAlpha)
        }
    }

    /// Пара «день / ночь» из общего числового источника (Shared/WidgetPalette):
    /// приложение, виджеты и часы берут состояния, текст и подложку из одних чисел.
    nonisolated static func adaptive(_ pair: WidgetPalette.Pair) -> Color {
        adaptive(pair.light, pair.dark)
    }

    nonisolated static func adaptiveUIColor(_ pair: WidgetPalette.Pair) -> UIColor {
        adaptiveUIColor(pair.light, pair.dark)
    }

    nonisolated static func rgb(_ hex: UInt32, _ alpha: CGFloat = 1) -> UIColor {
        UIColor(red: CGFloat((hex >> 16) & 0xFF) / 255, green: CGFloat((hex >> 8) & 0xFF) / 255,
                blue: CGFloat(hex & 0xFF) / 255, alpha: alpha)
    }

    // MARK: - Состояния (единственные «громкие» цвета интерфейса)

    /// Выделение и всё «своё»: маршрут, выбранное, ссылки, значки активного.
    /// Синий, а не жёлтый: этот цвет бывает ТЕКСТОМ, а жёлтый текст на белой
    /// панели не читается (1,3:1). 5,1:1 днём на фоне, 7,2:1 ночью.
    static let accent  = adaptive(WidgetPalette.accent)
    /// Главное действие — заливка кнопки («Радар!», «Поехали»). Один на экран.
    /// С 18.12 («Кобальт») — кобальт с белым текстом днём, светло-синий с
    /// тёмно-синим ночью: `onAction` ≥ 7:1 в обеих темах.
    static let action  = Color(uiColor: actionUIColor)
    /// `action` и `onAction` для UIKit (динамические, по теме окна).
    nonisolated static let actionUIColor = adaptiveUIColor(WidgetPalette.action)
    nonisolated static let onActionUIColor = adaptiveUIColor(WidgetPalette.onAction)
    static let onAction = Color(uiColor: onActionUIColor)
    /// Нажатое главное действие; текст на нём — тот же `onAction`.
    static let actionPressed = adaptive(WidgetPalette.actionPressed)
    /// Выбранная строка, фильтр или сегмент и текст на ней. Выбор несёт и
    /// второй признак — галочку или форму, не только заливку.
    static let selectedSurface = adaptive(WidgetPalette.selectedSurface)
    static let onSelected = adaptive(WidgetPalette.onSelected)
    /// Значимый контур поля или кнопки (≥ 3:1). Декоративный разделитель —
    /// по-прежнему `stroke`: каждую карточку контрастной линией не обводим.
    static let outline = adaptive(WidgetPalette.outline)
    /// Внимание: приближение к камере, превышение в допуске, «на грани».
    static let warning = adaptive(WidgetPalette.warning)
    /// «Внимание» формой, не текстом: кольцо, полоса, точка легенды, столбик.
    /// Графике нужно 3:1, а не 4,5:1 — днём светлее `warning`, ночью равен ему.
    static let warningMark = adaptive(WidgetPalette.warningMark)
    /// Опасность: штрафуемое превышение, камера вплотную, ошибка.
    /// nonisolated — читается кольцом камеры в MapPalette (nonisolated).
    nonisolated static let danger  = Color(uiColor: dangerUIColor)
    /// `danger` для UIKit (значок камеры в CPRouteDetail).
    nonisolated static let dangerUIColor = adaptiveUIColor(WidgetPalette.danger)
    /// Норма: в лимите, чисто, выполнено.
    static let success = adaptive(WidgetPalette.success)
    /// Погода-холод (гололёд, снег, мороз): бирюзово-голубой, не синий
    /// интерфейса и не красный камеры; ≥ 4,5:1 и на поверхности, и на своей плашке.
    static let weatherCold = adaptive(WidgetPalette.weatherCold)
    /// Плашка под значком погоды — тон значка на поверхности (днём 14 %, ночью 18 %).
    static func weatherPlate(_ tone: Color) -> Color {
        Color(uiColor: UIColor { traits in
            UIColor(tone).resolvedColor(with: traits).withAlphaComponent(traits.userInterfaceStyle == .dark ? 0.18 : 0.14)
        })
    }

    // MARK: - Маршрут и манёвр
    //
    // Вариант А «Синий навигатор» (10 октября, выбран владельцем из трёх на
    // макете): маршрут, карточка манёвра и всё «куда я еду» — один синий.
    // До этого у маршрута было ТРИ цвета на трёх картах: зелёный на движке
    // (остаток неоновой темы 8 сентября), зелёный `success` на схеме и
    // градиент синий→индиго на карте Apple. Зелёный маршрут к тому же спорил
    // с `success` — «в лимите» и «твой путь» красились одним цветом.

    /// Заливка под БЕЛЫМ текстом: карточка манёвра, синяя кнопка. Ночью
    /// `accent` светлый (он бывает текстом на графите), и белое на нём не
    /// читается (2,4:1) — поэтому заливка отдельным токеном: 5,7:1 / 6,1:1.
    static let accentFill = Color(uiColor: accentFillUIColor)
    /// `accentFill` для UIKit.
    nonisolated static let accentFillUIColor = adaptiveUIColor(WidgetPalette.accentFill)
    /// Карточка манёвра CarPlay (CPManeuver.cardBackgroundColor) — синий
    /// ТЕМНЕЕ `accentFill`. CarPlay принимает фон карточки только при
    /// контрасте с белым не ниже 7:1 (замер 21.10: сеттер CPManeuver отдаёт
    /// назад системный белый/чёрный для 6,96:1 и принимает 7,07:1), а у
    /// `accentFill` 5,4:1 — отсюда чёрная карточка в машине. 7,2:1; по
    /// оттенку — как у карточки Яндекса (снимок 65). Один цвет на обе темы:
    /// сеттер CarPlay динамический цвет не хранит, а замораживает в одном
    /// варианте (замер: светлый вариант читался назад тёмным) — второй
    /// вариант всё равно не доехал бы до машины. С 18.12 — дневной кобальт
    /// главного действия (#194BC7, 7,3:1): кнопка и манёвр одного синего.
    nonisolated static let carPlayCardFillUIColor = adaptiveUIColor(WidgetPalette.action.light, WidgetPalette.action.light)
    /// «Выбрано» у кнопки баннера CarPlay (CPAlertAction): один цвет на обе
    /// темы машины — сеттер замораживает динамический цвет в одном варианте,
    /// а кобальт на ночном баннере читался бы 2:1. Сигнальный жёлтый прежнего
    /// главного действия виден и днём, и ночью.
    nonisolated static let carPlaySelectionUIColor = rgb(0xFFD43B)
    static let onAccentFill = Color(uiColor: rgb(0xFFFFFF))
    /// Вторая строка на синей заливке (улица под расстоянием) — ≥ 4,5:1.
    static let onAccentFillSecondary = adaptive(0xEAF0FD, 0xEEF3FD)

    /// Заливки состояний под БЕЛЫМ текстом — по той же причине, что
    /// `accentFill`: ночные `danger`/`success` светлые (они бывают текстом на
    /// графите), и белое на них читалось 2,2–2,6:1 — «Стоп», «Завершить
    /// поездку», «Да»/«Нет» на приборке. Белый на заливке ≥ 4,9:1 в обеих темах.
    static let dangerFill = adaptive(WidgetPalette.dangerFill)
    static let successFill = adaptive(WidgetPalette.successFill)

    /// Линия маршрута — одна на движке (телефон и машина) и на картинках
    /// «Итогов». Числа — в `RouteColors`: стиль движка — JSON и берёт их
    /// строкой оттуда же, второго списка цветов нет.
    /// Ночью (и на тёмном асфальте машины днём) с 09.12 — #709DFF: синее
    /// прежнего голубого #66A3FF, ≥ 3:1 к тёмному асфальту машины и ночи.
    nonisolated static let route = adaptive(RouteColors.body.day, RouteColors.body.night)
    /// Кайма линии: тёмно-синяя днём (с 21.10; белая сливалась со светло-
    /// серым полотном — 1,4–2,1:1) и тёмно-синяя ночью.
    static let routeCasing = adaptive(RouteColors.casing.day, RouteColors.casing.night)
    /// Пройденная часть маршрута — бледнее: она уже не решение, а память.
    static let routeTraveled = adaptive(RouteColors.traveled.day, RouteColors.traveled.night)
    /// Пробка и «медленно» на линии маршрута (те же, что слой пробок).
    static let routeSlow = adaptive(RouteColors.slow.day, RouteColors.slow.night)
    static let routeJam = adaptive(RouteColors.jam.day, RouteColors.jam.night)
    /// Пробки на улицах (33H): четыре уровня выбранной палитры.
    static let trafficFree = adaptive(TrafficPalette.active.free.day, TrafficPalette.active.free.night)
    static let trafficSlow = adaptive(TrafficPalette.active.slow.day, TrafficPalette.active.slow.night)
    static let trafficJam = adaptive(TrafficPalette.active.jam.day, TrafficPalette.active.jam.night)
    static let trafficStand = adaptive(TrafficPalette.active.stand.day, TrafficPalette.active.stand.night)
    /// Другой вариант маршрута при выборе — бледнее выбранного (27.D): его
    /// цвет и на карте, и полоской у карточки варианта.
    static let routeAlternative = adaptive(RouteColors.alternative.day, RouteColors.alternative.night)
    static let routeAlternativeCasing = adaptive(RouteColors.alternativeCasing.day,
                                                 RouteColors.alternativeCasing.night)

    /// Цвет смысла у значка и цифры: деньги и Работа — янтарь, оценка —
    /// зелёный, камера — красный, скорость — графит. Время и
    /// расстояние цвета не получают (docs/design_language.md, 2.4).
    enum Icon {
        static let speed    = Theme.textSecondary
        static let money    = Theme.warning
        static let rating   = Theme.success
        static let camera   = Theme.danger
        static let work     = Theme.warning
        static let streak   = Theme.warning
    }

    /// Состояние объекта — единственный законный способ выбрать «смысловой»
    /// цвет там, где состояние вычисляется. Прямая ссылка на warning/danger
    /// остаётся законной для статичной разметки (иконка раздела и т.п.).
    enum Level {
        case normal     // всё в порядке
        case attention  // стоит посмотреть
        case alarm      // требует действия
        case neutral    // без оценки
    }

    static func role(_ level: Level) -> Color {
        switch level {
        case .normal:    return success
        case .attention: return warning
        case .alarm:     return danger
        case .neutral:   return accent
        }
    }

    /// ВТОРОЙ носитель состояния — глиф рядом с цветом.
    ///
    /// Зачем он нужен, считается, а не предполагается. ΔE между `danger` и
    /// `success` при нормальном зрении 135, при дейтеранопии — **17,9**:
    /// красный и зелёный сливаются. Дейтеранопия есть примерно у 6 %
    /// мужчин, то есть у каждого шестнадцатого водителя.
    ///
    /// Само по себе это ещё не беда — беда в том, что цвет был ЕДИНСТВЕННЫМ
    /// носителем ровно там, где решается главный вопрос приложения «превышаю
    /// я сейчас или нет»: цифра скорости во весь экран, та же цифра на панели
    /// машины, строки проездов, точки на карте и на графике. Ни глифа, ни
    /// формы, ни подписи — «58» и «68» выглядели одинаково.
    ///
    /// Развести саму палитру нельзя: уводя `success` к бирюзе, мы сажаем его
    /// на `accent` (там уже ΔE 68,8, и он упадёт), то есть меняем одну
    /// неразличимую пару на другую. Поэтому добавлен второй канал.
    ///
    /// **Норма и «нет оценки» глифа не получают, и это не экономия.**
    /// Отсутствие значка — такой же однозначный сигнал, как его наличие, а
    /// вечная зелёная галочка у скорости превращается в фон, который
    /// перестают замечать к третьей поездке. Различает состояния ФОРМА
    /// значка: круг — «на грани», треугольник — «штраф».
    static func symbol(_ level: Level) -> String? {
        switch level {
        case .attention:        return "exclamationmark.circle.fill"
        case .alarm:            return "exclamationmark.triangle.fill"
        case .normal, .neutral: return nil
        }
    }

    /// Состояние по скорости относительно лимита — общее правило всего
    /// приложения: HUD телефона, панель CarPlay, строки проездов и Итоги
    /// обязаны красить одну и ту же ситуацию одинаково.
    /// `tolerance` — допуск, ниже которого превышение не считаем даже вниманием.
    static func speedLevel(speedKmh: Double, limitKmh: Int?, tolerance: Double = 2) -> Level {
        guard let limitKmh else { return .neutral }
        let over = speedKmh - Double(limitKmh)
        if over <= tolerance { return .normal }
        // Штрафной ступени ещё нет — это «внимание», а не «опасность».
        return FineSchedule.fine(overKmh: over) == 0 ? .attention : .alarm
    }

    /// Цвет балла поездки и рейтинга периода — ЕДИНСТВЕННЫЙ источник шкалы:
    /// кольцо на экране, строка истории, бейдж на карточке для шеринга.
    ///
    /// Появился из настоящего расхождения: карточка, которой делятся с
    /// друзьями, красила 55 жёлтым (`score >= 55`), а само приложение —
    /// красным (`DrivingScore.tier`). Человек показывал наружу оценку лучше
    /// той, что видел сам. Пороги живут в модели (tier), цвет — здесь, и
    /// второго места, где это решается, быть не должно.
    static func score(_ value: Int) -> Color {
        switch DrivingScore.tier(for: value) {
        case 2:  return success
        case 1:  return warning
        default: return danger
        }
    }

    /// `score` для формы — кольца, полосы, точки, столбика. Пороги те же.
    static func scoreMark(_ value: Int) -> Color {
        DrivingScore.tier(for: value) == 1 ? warningMark : score(value)
    }

    // MARK: - Типы камер
    //
    // Маркер — цветной круг с белым кантом (читается на любой подложке).
    // Стационарные камеры — один значок (29.C2) красного цвета камеры; свои
    // цвет и глиф у поста ДПС, ДТП и «прочего»; тренога и передвижной радар —
    // графитовый ромб (09.12, «серые — треноги, остальные — яркими»). Глиф на
    // заливке — не ниже 4,5:1. Тревогу отличают размер, ореол и окно тревоги.

    enum Types {
        /// Красный камеры (Shared/CameraGlyph.fillRGB).
        static let camera      = Color(uiColor: rgb(CameraGlyph.camera.fillRGB))
        /// Пост ДПС — фиолетовый.
        static let post        = Color(uiColor: rgb(CameraGlyph.post.fillRGB))
        /// ДТП — событие, а не характеристика точки: цвет опасности. На
        /// маркере — постоянный (дневной danger): ночной #FF7A70 с белым
        /// глифом не дотягивал до 4,5:1 (29.C).
        static let accident    = Color(uiColor: rgb(CameraGlyph.accident.fillRGB))
        /// Неизвестный тип — бирюзовый, белый глиф 5:1.
        static let other       = Color(uiColor: rgb(CameraGlyph.other.fillRGB))
        /// Тренога и передвижной радар, погасшая отметка — графитовый ромб с белым глифом.
        static let live        = Color(uiColor: rgb(CameraGlyph.tripod.fillRGB))
        /// Свежая отметка водителей — янтарный ромб с тёмным глифом (CameraEmblem).
        static let liveActive  = Color(uiColor: rgb(CameraEmblem.liveActiveRGB))
        /// Кольцо маркера.
        static let ring        = Color.white
    }

    // MARK: - Поверхности и текст

    nonisolated static let backgroundUIColor = adaptiveUIColor(WidgetPalette.background)
    static let background    = Color(uiColor: backgroundUIColor)
    static let surface       = adaptive(WidgetPalette.surface)
    /// Верхняя грань карточки и приподнятая поверхность над `surface`.
    static let surfaceTop    = adaptive(WidgetPalette.surfaceTop)
    static let stroke        = adaptive(0x000000, 0xFFFFFF, lightAlpha: 0.08, darkAlpha: 0.10)
    /// Подложка экрана тревоги — всегда графит, днём тоже: на белом фоне
    /// цифра расстояния читалась бы, но полоса цвета типа — нет (13.10).
    static let alertSurface  = Color(uiColor: rgb(WidgetPalette.alertSurface))

    // MARK: - Глубина
    //
    // Теней нет (docs/design_language.md, принцип 3): поверхность отделяют
    // кромка 1 pt (`edgePanel`, `edgeControl`) и отличие от фона.

    /// Чёрный рисунка (виньетка снимка карты) — вместо сырого `.black`.
    static let blackInk = Color(uiColor: rgb(0x000000))

    static let textPrimary   = adaptive(WidgetPalette.primary)
    static let textSecondary = adaptive(WidgetPalette.secondary)
    /// Третья ступень: ≥ 4,7:1 и днём, и ночью, на фоне и на карточке —
    /// это подписи под цифрами, которые читают на ходу, через блик.
    static let textTertiary  = adaptive(WidgetPalette.tertiary)

    // MARK: - Кромка
    //
    // Волосяная линия по краю панели и круглой кнопки. До 31D она была
    // градиентом «свет сверху» (стеклянный язык) — ровная линия того же
    // веса читается так же и не добавляет ещё одного градиента на экран.

    /// Кромка панели: карточка, бар действий, панель слоёв.
    static let edgePanel = adaptive(0x000000, 0xFFFFFF, lightAlpha: 0.08, darkAlpha: 0.12)
    /// Кромка круглой кнопки (экран тревоги, вставки).
    static let edgeControl = adaptive(0x000000, 0xFFFFFF, lightAlpha: 0.10, darkAlpha: 0.16)
    /// Кромка панели и круга ПОВЕРХ КАРТЫ — телефон и машина. Белая панель на
    /// светлой земле карты отличается от неё на 1,1:1, и кромка 8–10 % её не
    /// отделяла; 18 % днём держит ≥ 1,3:1 (PaletteTests), ночью — как прежде.
    static let edgeOverMap = adaptive(0x000000, 0xFFFFFF, lightAlpha: 0.18, darkAlpha: 0.14)

    // MARK: - Плашки

    /// Подложка значка, чипа, выделенной строки — нейтральная. Пастель цвета
    /// смысла с цветным текстом поверх (31D) читалась «цветное на цветном»;
    /// теперь цвет остаётся только у значка и текста.
    static let quietFill = adaptive(0x000000, 0xFFFFFF, lightAlpha: 0.05, darkAlpha: 0.08)

    /// Подсказка-иллюстрация (сцены онбординга, превью значков камер):
    /// трава, асфальт, разметка, подложка сцены, бордюр.
    enum Scene {
        static let grass     = adaptive(0xE2E8D4, 0x1C2420)
        static let panel     = adaptive(0xEBEAE6, 0x1C1C1C)
        static let asphalt   = adaptive(0xCFCFCB, 0x343434)
        static let marking   = adaptive(0xFFFFFF, 0x6E6E6E)
        static let kerb      = adaptive(0xE3B341, 0x8C7033)
        /// Превью значка камеры на карте дня/ночи и на полотне дороги.
        static let mapDay    = Color(uiColor: rgb(0xEEEEEB))
        static let mapNight  = Color(uiColor: rgb(0x1C1C1C))
        static let roadDark  = Color(uiColor: rgb(0x3F4348))
    }

    /// Кант знака ограничения скорости — красный дорожного знака (ПДД), а не
    /// красный камеры: знак рисуется как на столбе.
    nonisolated static let signRedUIColor = rgb(WidgetPalette.signRed)
    static let signRed = Color(uiColor: signRedUIColor)

    /// Полоска маршрута без данных о пробках.
    static let trafficUnknown = adaptive(0xCFCFCB, 0x4A4A4A)

    // MARK: - Сетка (docs/design_language.md, 2.1)
    //
    // Шаг 8, внутри компонента — половина шага. Других отступов нет: 2, 3, 5,
    // 6, 10, 14, 18 и 20 запрещены (DesignLintTests, R9).
    enum Space {
        /// От числа до подписи под ним; половина шага внутри компонента.
        static let tight: CGFloat = 4
        /// Между панелями над картой, между кругами, между элементами в ряду,
        /// от заголовка группы до карточки.
        static let gap: CGFloat = 8
        /// Поле внутри панели или карточки; строка — `edge` × `inset`.
        static let inset: CGFloat = 12
        /// От края экрана или листа до панели или карточки.
        static let edge: CGFloat = 16
        /// Между группами в листе, над заголовком группы.
        static let section: CGFloat = 24
    }

    // MARK: - Радиусы: три значения (docs/design_language.md, 2.2)
    //
    // Вложенный радиус концентричен внешнему: 20 − 8 (поле) = 12. Круг — только
    // у кнопок карты и монеты камеры, капсула — только у чипов выбора. Других
    // радиусов нет (DesignLintTests, R5).

    /// Всё, что лежит прямо на карте или на фоне листа: панели, верхняя
    /// карточка, док, «Ещё», карточки в листах, строка объявления.
    static let cornerPanel: CGFloat = 20
    /// Вложенное в панель: поле поиска, «Стоп», «Радар!», `PrimaryButton`,
    /// плитка 56 в доке, карта внутри карточки.
    static let cornerInner: CGFloat = 12
    /// Мелочь: плитка значка 30 и 22, ряд полос, тег, столбик графика.
    static let cornerSmall: CGFloat = 8

    /// Круглая кнопка поверх карты — ОДИН размер на всю колонку.
    ///
    /// В одном столбце стояли 42, 44 и 46: стеклянные `CircleControl` и
    /// сплошные «3D», звук и компас из MapViewControls — два облика и три
    /// размера рядом. 44 — минимум мишени по HIG и то, что палец находит
    /// вслепую; крупнее — колонка съедает карту на маленьком iPhone.
    static let controlSize: CGFloat = 44
}

// MARK: - Типографика (SF Pro; Rounded — только крупные цифры)
//
// Роли кеглей и три веса — docs/design_language.md, 2.3. Весов три: `.bold`
// (числа и заголовки от 24), `.semibold` (текст и кнопки), `.regular`
// (вторичное). `.heavy`, `.medium` и `.black` запрещены (DesignLintTests, R7).

/// Кегль по роли — та же шкала `Font.typeSteps`, но названная тем, что набрано.
nonisolated enum TypeRole {
    /// Скорость (телефон и машина), число-герой «Итогов». Bold.
    static let hero: CGFloat = 46
    /// Расстояние до манёвра, число-герой виджета. Bold.
    static let maneuver: CGFloat = 38
    /// Время прибытия, расстояние до камеры в поездке. Bold.
    static let figure: CGFloat = 30
    /// Заголовок листа (`BandHeader`). Bold.
    static let sheetTitle: CGFloat = 24
    /// Инструкция манёвра, улица, заголовок панели и группы, поле поиска,
    /// кнопки. Semibold.
    static let heading: CGFloat = 19
    /// Заголовок строки и значение-факт — semibold; вторичный текст, подпись
    /// под строкой, значение выбора — regular.
    static let body: CGFloat = 15
    /// Только оси графиков и одна сноска на страницу. Semibold.
    static let axis: CGFloat = 12
}

/// Где стоит текст: экран чтения растёт с системным кеглем заметно, панель
/// поверх карты — почти нет.
nonisolated enum TypeDensity: Sendable {
    case reading
    case dense
}

extension EnvironmentValues {
    /// Для общих компонентов (кнопки), которые стоят и в листах, и в панелях
    /// поверх карты; панель ставит `.typeDensity(.dense)`.
    @Entry var typeDensity: TypeDensity = .reading
}

extension View {
    func typeDensity(_ density: TypeDensity) -> some View {
        environment(\.typeDensity, density)
    }
}

extension Font {
    // MARK: - Шкала кегля
    //
    // Было 18 разных кеглей на одних только экранах карты: 8, 9, 10, 11, 12,
    // 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 26, 30. Это не иерархия, это
    // след истории: каждый новый элемент подбирал себе размер на глаз рядом с
    // соседом, и разница в один пункт не значила ничего.
    //
    // Прижим делает сама `ui`, а не 550 мест вызова. Так шкала перестаёт
    // быть договорённостью, которую можно забыть: девятнадцатого кегля больше
    // не существует, каким бы числом его ни попросили.
    //
    // ПЕРЕСМОТР 23 сентября — по замечанию «непонятно и много».
    //
    // Прижим работал, а шкала была плохая, и это видно в цифрах. Прогон всех
    // 550 обращений через прежние ступени [10,12,15,17,20,22,26,30]:
    //
    //   10 pt —  46 мест ( 8 %)      20 pt —  21 ( 4 %)
    //   12 pt — 256 мест (47 %)      22 pt —  13 ( 2 %)
    //   15 pt — 123 мест (22 %)      26 pt —  16 ( 3 %)
    //   17 pt —  54 мест (10 %)      30 pt —  21 ( 4 %)
    //
    // Пятьдесят пять процентов текста приложения рисовалось кеглем 12 и мельче
    // — в приложении, на которое смотрят за рулём. Мелкий текст в массе не
    // читается как «аккуратно»; он читается как «много и непонятно».
    //
    // Сверху шкала была обрезана ещё хуже: потолок 30 схлопывал всё, что
    // просили выше. Заголовок онбординга (44) и число в маленькой плитке
    // метрики (28) выходили на экран ОДНОГО размера. Разницу закладывали
    // трижды — её не было ни разу. Отношение «самое крупное / обычное»
    // получалось 30 ÷ 12 = 2,5×; приборному интерфейсу нужно вчетверо.
    //
    // Новая шкала — модульная, с постоянным отношением около 1,25. Это не
    // эстетика: постоянное отношение и есть то, из-за чего ступень читается
    // как решение, а не как случайность. Прежние 15 и 17 отличались на 13 % —
    // такую разницу глаз не видит, он видит небрежность.
    //
    // Что изменено, и каждое — ради иерархии, а не ради разнообразия:
    //   • потолок 46 — герою есть куда вырасти: 46 ÷ 12 = 3,8×;
    //   • ступени 10 больше НЕТ: нижний предел интерфейса — 12. Подпись,
    //     которую не прочесть, не экономит место, она его тратит впустую;
    //   • пары-двойники (15/17, 20/22) сведены в одну ступень каждая.
    //
    // Ступеней стало семь вместо восьми — это и есть «минималистично»:
    // меньше ступеней, и каждая отличается от соседней заметно.
    nonisolated static let typeSteps: [CGFloat] = [12, 15, 19, 24, 30, 38, 46]

    /// Ближайшая ступень шкалы; при равном расстоянии — БОЛЬШАЯ.
    /// За рулём крупнее безопаснее мельче.
    nonisolated static func snapType(_ size: CGFloat) -> CGFloat {
        guard let first = typeSteps.first, let last = typeSteps.last else { return size }
        if size <= first { return first }
        if size >= last { return last }
        var best = last
        var bestGap = CGFloat.greatestFiniteMagnitude
        for step in typeSteps {
            let gap = abs(step - size)
            // `<=` и порядок по возрастанию дают округление вверх на ничьей.
            if gap <= bestGap { bestGap = gap; best = step }
        }
        return best
    }

    // MARK: - Системное «Размер текста»
    //
    // Font.system(size:) не масштабируется ВООБЩЕ. Человек, увеличивший текст в
    // настройках iOS, не получал от приложения ничего — а это приложение, на
    // которое смотрят за рулём и в которое приходят не только двадцатилетние.
    //
    // Потолок разный по кеглю, и это не перестраховка. Цифра скорости видна с
    // вытянутой руки и без роста, а карточка вокруг неё тесная: плюс треть
    // выбьет цифру за её пределы, и «доступность» обернётся нечитаемым HUD.
    // Мелкий текст растёт полностью — он и есть нечитаемый.

    /// Насколько увеличить кегль. Чистое правило, отдельно от того, откуда
    /// взялся коэффициент, — иначе его нельзя проверить.
    ///
    /// Потолок РАСТЯНУТ, а не переключается порогом, и это починка регрессии,
    /// внесённой вместе с новой шкалой 25 сентября.
    ///
    /// Было: `size >= 20 ? 1.10 : 1.30` — ступенька в одной точке. На старой
    /// шкале она попадала в промежуток и не мешала, а на новой легла ровно
    /// между 19 и 24. При максимальном системном кегле они превращались в
    /// 25 и 26 pt — отношение 1,04, то есть **две соседние ступени
    /// становились неразличимы**. Ровно та болезнь, от которой шкалу и
    /// переделывали, только проявлялась она лишь у тех, кто увеличил текст в
    /// настройках, — то есть у тех, кому это важнее всех.
    ///
    /// Теперь между 15 и 30 потолок идёт наклоном, а выше 30 остаётся прежние
    /// 1.10: крупное по-прежнему почти не растёт (цифра видна и так, а
    /// карточка вокруг тесная), но шкала сохраняет пропорции на любом
    /// системном кегле.
    ///
    /// С 10.11 потолков два (`TypeDensity`). Экран чтения (списки,
    /// настройки, «Итоги», листы) растёт до `readingCeiling` — это AX3 (2.55 по UIFontMetrics)
    /// целиком, а AX4–AX5 упираются в него: дальше строки списков ломаются.
    /// Ступени до 19 растут полностью (основной текст 17 снапается в 19),
    /// заголовки от 38 — до 1.90 (ниже 30 и 38 сливаются). Панели поверх карты держат прежние
    /// 1.30 / 1.10.
    nonisolated static let readingCeiling: Double = 2.60

    nonisolated static func typeFactor(raw: Double, size: CGFloat,
                                       density: TypeDensity) -> Double {
        let small: Double, large: Double, from: CGFloat, to: CGFloat
        switch density {
        case .reading: small = readingCeiling; large = 1.90; from = 19; to = 38
        case .dense:   small = 1.30; large = 1.10; from = 15; to = 30
        }
        let ceiling: Double
        if size <= from {
            ceiling = small
        } else if size >= to {
            ceiling = large
        } else {
            ceiling = small + (large - small) * Double((size - from) / (to - from))
        }
        return min(max(raw, 0.9), ceiling)
    }

    #if canImport(UIKit)
    /// Коэффициент считается ОДИН раз на изменение настройки, а не на каждый
    /// `Text`: `ui` зовут сотни раз за кадр, и поход в UIKit на каждый из
    /// них свёл бы на нет работу по изоляции пересборок.
    @MainActor private static var factorCache: (category: UIContentSizeCategory,
                                                value: Double)?
    #endif

    @MainActor private static var rawTypeFactor: Double {
        #if canImport(UIKit)
        let traits = UITraitCollection.current
        let category = traits.preferredContentSizeCategory
        if let cache = factorCache, cache.category == category { return cache.value }
        let reference: CGFloat = 17
        let scaled = UIFontMetrics(forTextStyle: .body)
            .scaledValue(for: reference, compatibleWith: traits)
        let value = reference > 0 ? Double(scaled / reference) : 1
        factorCache = (category, value)
        return value
        #else
        // watchOS: UIKit нет, а системный кегль там свой — не наше дело.
        1
        #endif
    }

    /// Текст интерфейса — SF Pro по шкале, плотность экрана чтения. До 10.12
    /// звалась `rounded`, хотя Rounded здесь нет с 31D.
    static func ui(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font {
        scaled(size, weight, .default, .reading)
    }

    /// То же для панелей поверх карты (HUD, манёвр, тревога, CarPlay): там
    /// тесно, и системный кегль держится под прежним жёстким потолком.
    static func dense(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font {
        scaled(size, weight, .default, .dense)
    }

    static func ui(_ size: CGFloat, _ weight: Font.Weight = .regular,
                   density: TypeDensity) -> Font {
        scaled(size, weight, .default, density)
    }

    private static func scaled(_ size: CGFloat, _ weight: Font.Weight,
                               _ design: Font.Design, _ density: TypeDensity) -> Font {
        let step = snapType(size)
        let factor = typeFactor(raw: rawTypeFactor, size: step, density: density)
        return .system(size: (step * CGFloat(factor)).rounded(), weight: weight, design: design)
    }

    /// Крупная цифра — скорость, расстояние, балл, время, деньги. Единственное
    /// место, где остался SF Pro Rounded: приборная цифра читается с вытянутой
    /// руки и отличает «число» от подписи вокруг.
    static func numeral(_ size: CGFloat, _ weight: Font.Weight = .bold) -> Font {
        scaled(size, weight, .rounded, .reading)
    }

    /// Цифра панели поверх карты — под жёстким потолком, как `dense`.
    static func denseNumeral(_ size: CGFloat, _ weight: Font.Weight = .bold) -> Font {
        scaled(size, weight, .rounded, .dense)
    }

    /// Цифра вне шкалы: экран тревоги, знак лимита, карточки для шеринга,
    /// подпись балла на снимке карты.
    nonisolated static func numeralFree(_ size: CGFloat, _ weight: Font.Weight = .bold) -> Font {
        .system(size: size, weight: weight, design: .rounded)
    }

    /// Кегль ВНЕ шкалы — для подписей, растущих вместе с масштабом схемы,
    /// и картинок, которые рисуются вне приложения (карточки для шеринга).
    ///
    /// Исключение честное: на схеме кегль вычисляется (`11 * strokeScale`), и
    /// прижим к ступеням превратил бы плавный зум в скачки размера. Шкала
    /// описывает интерфейс, а не рисунок карты.
    nonisolated static func uiFree(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font {
        .system(size: size, weight: weight)
    }
}

// MARK: - Цвет/иконка для типа камеры (UI-слой, модель остаётся без SwiftUI)

extension CameraType {
    /// Цвет типа числом — один на SwiftUI (`tint`), стиль движка
    /// (EngineMapStyle.typeHex) и растры значков (CameraIconArt).
    nonisolated var markerRGB: UInt32 { glyph.fillRGB }

    /// Заливка значка вне тревоги (CameraEmblem, 09.12 «Да, везде»): камера из
    /// базы — цвет своего типа, тренога и передвижной радар — графит.
    var tint: Color { Color(uiColor: Theme.rgb(CameraEmblem.fill(glyph, alert: false))) }

    /// Цвет значка НА заливке `tint` — белый (≥ 4,5:1).
    var glyphTint: Color { Color(uiColor: Theme.rgb(CameraEmblem.ink(glyph, alert: false))) }

    /// Заливка значка в тревоге: красный камеры, у ДТП — свой красный.
    var alertTint: Color { Color(uiColor: Theme.rgb(CameraEmblem.fill(glyph, alert: true))) }

    /// Глиф на `alertTint` — белый.
    var alertGlyphTint: Color { Color(uiColor: Theme.rgb(CameraEmblem.ink(glyph, alert: true))) }
}

/// Палитра пробок на карте (33H) ЧИСЛАМИ — стиль движка, растры указателей и
/// токены SwiftUI берут цвет отсюда. Четыре уровня — свободно, медленно,
/// пробка, стоят; у каждого пара день/ночь. «Обычно в это время» (33G) — те
/// же цвета, светлее и тоньше (`usual`): один язык на весь слой.
///
/// Правило проекта: красный на карте — только камера (`CameraGlyph.camera`,
/// #D93025). До 33H «пробка» днём была побайтово этим красным (ночью — ΔE
/// 14). 27.10 — «Малина и слива» (малиновая пробка, слива «стоят»); 28.10
/// владелец назвал её «палитрой как у ИИ»: стоковые светофорные тона на
/// предельной насыщенности, неон ночью, и с 33H2 этим неоном залит весь
/// город. С 33H3 — «Сигнал» (ниже). Все правила — PaletteTests.
///
/// На тёмном асфальте поездки слой берёт НОЧНОЙ набор и днём — как линия
/// маршрута (DriveAsphalt.routeDaylight, EngineDriveAsphalt): дневные
/// тёмные гранат и баклажан на асфальте #3F4859 не держали и 1,5:1.
nonisolated enum TrafficPalette {
    typealias Pair = RouteColors.Pair

    struct Colors: Sendable {
        let free: Pair
        let slow: Pair
        let jam: Pair
        let stand: Pair
    }

    /// «Сигнал» (33H3, 28.10, выбор владельца из трёх: «Сигнал», «Тихая
    /// шкала», «Сумерки»). Тона — те же, что у токенов состояний Theme:
    /// «свободно» — зелёный `success` (153°), «медленно» — охра `warning`
    /// (64–75°), пробка — гранат, «стоят» — баклажан. Насыщенность — как у
    /// токенов, а не неон (OKLCH C ≤ 0,15 против 0,16–0,22 у «Малины»), и
    /// ЛЕСТНИЦА: днём чем тяжелее, тем темнее (читается и без цвета), ночью
    /// «свободно» самое тихое, пробка и «стоят» — самые насыщенные.
    static let active = Colors(free: (0x7BAC89, 0x8ED3A0), slow: (0xBB731E, 0xFCBE62),
                               jam: (0x993357, 0xD86691), stand: (0x562353, 0xB06AAD))

    /// Цвет уровня показа 1…4 (TrafficLines.displayLevel).
    static func level(_ level: Int, in colors: Colors = active) -> Pair {
        switch level {
        case 4: return colors.stand
        case 3: return colors.jam
        case 2: return colors.slow
        default: return colors.free
        }
    }

    /// «Обычно в это время» (33G, профиль часа недели: поездки водителей за
    /// недели или модель дороги) — тот же цвет, смешанный с полотном дороги
    /// темы: светлее днём, глуше ночью; тоньше живого.
    /// Смешение, а не прозрачность: полупрозрачные круглые концы соседних
    /// линий темнели бы бусинами на стыках.
    static let usualMix = 0.45
    static let usualRoad: Pair = (0xFFFFFF, 0x30343C)
    static let usualWidthShare = 0.7

    static func usual(_ pair: Pair) -> Pair {
        (mix(pair.day, usualRoad.day, usualMix), mix(pair.night, usualRoad.night, usualMix))
    }

    /// Тонкая кайма линии: тёмная в обеих темах — линия отделяется и от
    /// белой улицы днём, и от светлой магистрали ночью.
    static let casing: Pair = (0x1A1D24, 0x0B0D12)
    static let casingOpacity: (day: Double, night: Double) = (0.35, 0.85)

    /// Указатель направления на линии (наконечник шире линии): заливка —
    /// цвет линии, на светлых уровнях затемнённый, на тёмных высветленный,
    /// контур — кайма темы. Наконечник отличается от своей линии яркостью и
    /// читается и на тёмной «стоят» ночью, и на светлой «свободно» днём —
    /// второй носитель направления и уровня (дейтеранопия).
    static func arrow(on line: UInt32, daylight: Bool) -> (fill: UInt32, rim: UInt32, rimAlpha: Double) {
        let fill = luminance(line) > 0.25 ? mix(line, 0x000000, 0.38) : mix(line, 0xFFFFFF, 0.5)
        return (fill, daylight ? casing.day : casing.night, daylight ? 0.6 : 0.9)
    }

    static func mix(_ a: UInt32, _ b: UInt32, _ share: Double) -> UInt32 {
        func channel(_ value: UInt32, _ shift: UInt32) -> Double { Double((value >> shift) & 0xFF) }
        var out: UInt32 = 0
        for shift: UInt32 in [16, 8, 0] {
            let v = channel(a, shift) * (1 - share) + channel(b, shift) * share
            out |= UInt32(max(0, min(255, v.rounded()))) << shift
        }
        return out
    }

    static func luminance(_ rgb: UInt32) -> Double {
        func lin(_ shift: UInt32) -> Double {
            let c = Double((rgb >> shift) & 0xFF) / 255
            return c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * lin(16) + 0.7152 * lin(8) + 0.0722 * lin(0)
    }
}

/// Цвета линии маршрута ЧИСЛАМИ: из них строятся и токены `Theme.route…`
/// (SwiftUI), и строки стиля движка (EngineMapStyle.routeLayers) — один
/// источник на оба мира. Каждая пара — день/ночь; проверены PaletteTests
/// (контраст с полотном дороги обеих тем, пробка ≠ маршрут).
nonisolated enum RouteColors {
    typealias Pair = (day: UInt32, night: UInt32)
    /// Днём с 27.10 (31D) — тот же азурный, что `Theme.accent` (#0B62D0):
    /// прежний #2A6FF0 стоял рядом со своим синим интерфейса вторым, чуть
    /// другим синим. Кайма темнее (#0A3F8F), чтобы тело и кайма различались
    /// (ΔE 21; с прежней каймой было бы 8).
    /// Ночной с 09.12 — #709DFF (владелец не принял голубой #66A3FF с белой
    /// жилой и белой каймой в машине): синее и насыщеннее, ≥ 3:1 к тёмному
    /// асфальту машины (стиль A днём и ночью) и ночи телефона; кайма тёмная
    /// везде — и в машине.
    /// С 18.12 («Кобальт») — #1866E3 / #70A8FF: светлее и звонче кобальтовой
    /// кнопки и дальше от фиолетового «умного радара» (ΔE 29 против 21).
    static let body: Pair = (0x1866E3, 0x70A8FF)
    static let casing: Pair = (0x0A3F8F, 0x0E1A33)
    /// Пройденное (28.D): серо-синее, бледнее линии впереди, но читается на
    /// полотне любого класса. Ночной 0x4A5568 сливался с графитом улиц
    /// (ΔE 4–6 — линия позади машины просто пропадала, а не «гасла»);
    /// 0x7A869C держит ΔE ≥ 8,5 на всех полотнах обеих палитр (RouteTraveledTests).
    static let traveled: Pair = (0x9AA6B8, 0x7A869C)
    /// Подсветка ближнего манёвра на линии.
    static let maneuver: Pair = (0x123A8F, 0xD6E6FF)
    /// Свечение под линией (29.F): днём на светлой земле — лёгкий ореол,
    /// ночью и на тёмном асфальте поездки — заметнее (линия «светится»).
    static let glowOpacity: (day: Double, night: Double) = (0.28, 0.55)
    /// Стрелки направления вдоль линии: белая заливка с каймой линии.
    static let arrow: UInt32 = 0xFFFFFF
    /// Пробки: свободно / медленно / пробка — из выбранной палитры пробок
    /// (TrafficPalette, 33H): цвет пробки на линии маршрута и на улицах один.
    static var free: Pair { TrafficPalette.active.free }
    static var slow: Pair { TrafficPalette.active.slow }
    static var jam: Pair { TrafficPalette.active.jam }

    /// Цвет куска пробок на линии по `level`: 3 — стоим, иначе медленно. На
    /// линии только живые данные (09.12): «обычно в этот час» бурело на
    /// синем и читалось пробкой — его место на улицах обзора, не на маршруте.
    static func trafficLine(daylight: Bool) -> [Any] {
        ["match", ["get", "level"], 3, pick(jam, daylight: daylight), pick(slow, daylight: daylight)]
    }
    /// Другие варианты маршрута при выборе (27.D): тот же синий род, но
    /// бледнее и без насыщенности — выбранный остаётся главным предметом
    /// карты, а другой вариант всё равно читается на асфальте любого класса
    /// (≥ 3:1 телом или каймой — PaletteTests, palette_check). Ночью тело
    /// светлее выбранного, но серое: на освещённом графите тёмная линия
    /// терялась бы (2,5:1), а отличает её от выбранной насыщенность и ширина.
    static let alternative: Pair = (0x93B4EA, 0x98ACD2)
    static let alternativeCasing: Pair = (0x46679F, 0x0E1A33)

    static func pick(_ pair: Pair, daylight: Bool) -> String { hex(daylight ? pair.day : pair.night) }

    /// Линия зоны «остановка запрещена» у бордюра: жёлтое тело с тёмной
    /// каймой, одна пара на обе темы — днём жёлтое на светлом полотне
    /// не держит 3:1, и его держит кайма (PaletteTests).
    static let curb: UInt32 = 0xFFD60A
    static let curbCasing: UInt32 = 0x4A3A00

    /// «#rrggbb» — язык стиля движка.
    static func hex(_ value: UInt32) -> String { String(format: "#%06x", value & 0xFFFFFF) }
}

/// Заливки значков, которые приложение рисует для карты движка (UIKit,
/// один растр на обе темы — ночная карта получает тот же значок). Каждая —
/// токен Theme в числах, кроме двух своих ролей ниже.
nonisolated enum MapIconColors {
    /// Графит предметов карты: светофор, заправка, места, «газа нет». Совпадает
    /// со спрайтом выпуска (server/omt/make_arrows.py), поэтому своё число.
    static let graphite: UInt32 = 0x3B4047
    /// Корпус светофора — тёмный графит в обе темы (владелец, 09.12: тёмный
    /// корпус с крупными огнями читается издалека).
    static let signalBody: UInt32 = CameraEmblem.graphiteNight
    /// Огни — светлые пары «опасно», «внимание» и «норма»: ≥ 3:1 к корпусу,
    /// красный — на ΔE ≥ 25 от красного камеры.
    static let signalStop: UInt32 = WidgetPalette.danger.dark
    static let signalCaution: UInt32 = WidgetPalette.warning.dark
    static let signalGo: UInt32 = WidgetPalette.success.dark
    /// Козырёк над огнём — чуть светлее корпуса: деталь, не четвёртый огонь.
    static let signalVisor: UInt32 = 0x4A535F
    /// Светлая кромка ночью отделяет тёмный корпус от тёмной карты.
    static let signalNightRim: UInt32 = 0xE3E7ED

    /// Светофор по теме: корпус, огни и козырьки одни, кромка днём белая, ночью светлая.
    static func signal(daylight: Bool)
        -> (body: UInt32, rim: UInt32, visor: UInt32, stop: UInt32, caution: UInt32, go: UInt32) {
        (signalBody, daylight ? 0xFFFFFF : signalNightRim, signalVisor, signalStop, signalCaution, signalGo)
    }
    /// «STOP» — приглушённый красный знака, на ΔE 32 от красного камеры:
    /// дорожный знак на карте не должен читаться камерой.
    static let stopSign: UInt32 = 0xA33B38
    /// Синий диск под белым знаком (флаг цели, булавка, машина, парковка,
    /// выбранный вариант маршрута) — `Theme.accentFill` дня: до 10.11 здесь
    /// стоял Tailwind #2563D9, ушедший из интерфейса с 31D.
    static let accentFill: UInt32 = WidgetPalette.accentFill.light
    /// «Внимание» под белым знаком: перекрытие, ремонт, «известна только
    /// очередь». Перекрытие было #C2410C — на ΔE 15 от красного камеры.
    static let warning: UInt32 = WidgetPalette.warning.light
    /// «Норма» под белым знаком: своя камера, «газ есть».
    static let success: UInt32 = WidgetPalette.successFill.light
    /// Значок «?» неподтверждённой отметки — графит: это слух, не камера.
    static let ghost: UInt32 = 0x46525E
    /// Отметка водителей: графит ромба треноги и передвижного радара (вне
    /// карты; на ночной карте ромб светлее — CameraMarkerLook). Глиф — `liveInk`.
    static let live: UInt32 = CameraGlyph.tripod.fillRGB
    static let liveInk: UInt32 = CameraGlyph.tripod.inkRGB
    /// Текст на белой пилюле значка — `textPrimary` дня.
    static let ink: UInt32 = WidgetPalette.primary.light
}
