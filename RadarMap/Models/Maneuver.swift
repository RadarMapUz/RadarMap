//
//  Maneuver.swift
//  RadarMap
//
//  Манёвр маршрута как ДАННЫЕ, а не как фраза с картинкой.
//
//  Раньше разбор OSRM превращал `maneuver.type` + `modifier` сразу в текст и
//  SF-символ и выбрасывал сам факт «это поворот направо». Для баннера этого
//  хватало, а для схемы — нет: символ баннера нельзя ни положить на полотно
//  стрелкой, ни сопоставить с полосами. Тип манёвра живёт здесь, отдельно от
//  его озвучки.
//
//  Полосы — из того же ответа OSRM. Запрос давно идёт со `steps=true`, то есть
//  `intersections[].lanes` уже приезжает и уже разбирается JSON'ом; их просто
//  не декодировали. Ни одного лишнего байта по сети они не стоят.
//

import CoreLocation

/// Куда сворачивает манёвр. Описывает ГЕОМЕТРИЮ поворота, а не его озвучку:
/// фраза («держитесь правее» против «поверните направо») зависит ещё и от типа
/// развязки, и живёт в RouteService рядом с разбором.
nonisolated enum ManeuverKind: String, Equatable, Sendable, CaseIterable {
    case straight
    case slightLeft, left, sharpLeft, uturn
    case slightRight, right, sharpRight
    case roundabout
    case arrive

    /// Сторона манёвра — по ней полоса считается «нашей».
    enum Side: Equatable, Sendable { case left, right }

    var side: Side? {
        switch self {
        case .slightLeft, .left, .sharpLeft, .uturn: return .left
        case .slightRight, .right, .sharpRight:      return .right
        case .straight, .roundabout, .arrive:        return nil
        }
    }

    /// Рисуем ли манёвр стрелкой на полотне. Прибытие — не поворот: там флаг,
    /// а не стрелка, и рисовать «поверните» на финише было бы ложью.
    var isDrawable: Bool { self != .arrive }

    /// Объявляем ли за 850 метров.
    ///
    /// Голос звучит трижды на манёвр — за 850, 280 и 45 метров. Для настоящего
    /// поворота это верно: перестроиться нужно заранее. Для «плавно правее» и
    /// «держитесь правее» дальний анонс — шум: решение принимается на подходе,
    /// а за восемьсот метров водитель ещё и не поймёт, о какой развилке речь.
    ///
    /// Неизвестный тип (Apple отдаёт только готовую фразу) считается достойным
    /// дальнего анонса: лучше сказать лишний раз, чем промолчать о повороте.
    var deservesEarlyCall: Bool {
        switch self {
        case .left, .right, .sharpLeft, .sharpRight, .uturn, .roundabout, .arrive:
            return true
        case .straight, .slightLeft, .slightRight:
            return false
        }
    }

    /// Разбор модификатора OSRM. Неизвестный модификатор — `straight`, а не
    /// падение: чужой сервер вправе прислать то, чего мы не знаем, и маршрут
    /// от этого ломаться не должен.
    static func fromOSRM(modifier: String?) -> ManeuverKind {
        switch modifier {
        case "slight left":  return .slightLeft
        case "left":         return .left
        case "sharp left":   return .sharpLeft
        case "uturn":        return .uturn
        case "slight right": return .slightRight
        case "right":        return .right
        case "sharp right":  return .sharpRight
        default:             return .straight
        }
    }
}

/// Пиктограмма одной стрелки на полосе. Набор — тот же, что у OSRM
/// `lanes[].indications`; на одной полосе их может быть несколько
/// («прямо и направо»).
nonisolated enum LaneArrow: String, Equatable, Sendable {
    case straight
    case slightLeft, left, sharpLeft, uturn
    case slightRight, right, sharpRight
    case mergeToLeft, mergeToRight

    var side: ManeuverKind.Side? {
        switch self {
        case .slightLeft, .left, .sharpLeft, .uturn, .mergeToLeft: return .left
        case .slightRight, .right, .sharpRight, .mergeToRight:     return .right
        case .straight:                                            return nil
        }
    }

    /// Пиктограмма полосы. Крутой поворот берёт тот же глиф, что обычный:
    /// на полосе водитель читает СТОРОНУ, а острота угла — дело стрелки на
    /// полотне, где она видна геометрией, а не намёком в пятнадцать пунктов.
    var symbolName: String {
        switch self {
        case .straight:                 return "arrow.up"
        case .slightLeft:               return "arrow.up.left"
        case .left, .sharpLeft:         return "arrow.turn.up.left"
        case .uturn:                    return "arrow.uturn.left"
        case .slightRight:              return "arrow.up.right"
        case .right, .sharpRight:       return "arrow.turn.up.right"
        case .mergeToLeft, .mergeToRight: return "arrow.merge"
        }
    }

    /// `none` OSRM (полоса без разметки) осмысленно читать как «прямо»:
    /// пустая клетка в ряду полос выглядит поломкой рендера.
    static func fromOSRM(_ indication: String) -> LaneArrow? {
        switch indication {
        case "none", "straight":   return .straight
        case "slight left":        return .slightLeft
        case "left":               return .left
        case "sharp left":         return .sharpLeft
        case "uturn":              return .uturn
        case "slight right":       return .slightRight
        case "right":              return .right
        case "sharp right":        return .sharpRight
        case "merge to left":      return .mergeToLeft
        case "merge to right":     return .mergeToRight
        default:                   return nil
        }
    }
}

/// Одна полоса на подходе к манёвру.
nonisolated struct LaneHint: Equatable, Sendable {
    /// Куда с этой полосы можно уехать. Пусто не бывает: полосу без единой
    /// стрелки мы не создаём.
    let arrows: [LaneArrow]
    /// Полоса ведёт туда, куда нам нужно (OSRM `valid`). Ровно эта полоса
    /// подсвечивается белым, остальные — серые.
    let isValid: Bool

    /// Главная стрелка полосы: если полоса подходит нам, показываем ту, что
    /// совпала со стороной манёвра, — иначе водитель на «прямо и направо»
    /// увидит «прямо» и поедет прямо.
    func primaryArrow(for kind: ManeuverKind?) -> LaneArrow {
        guard isValid, let side = kind?.side,
              let matching = arrows.first(where: { $0.side == side })
        else { return arrows.first ?? .straight }
        return matching
    }
}

nonisolated extension LaneArrow {
    /// Стрелка в общем рисунке полос (Shared/LaneGlyph): набор тот же.
    var glyph: LaneGlyph.Direction {
        switch self {
        case .straight:     return .straight
        case .slightLeft:   return .slightLeft
        case .left:         return .left
        case .sharpLeft:    return .sharpLeft
        case .uturn:        return .uturn
        case .slightRight:  return .slightRight
        case .right:        return .right
        case .sharpRight:   return .sharpRight
        case .mergeToLeft:  return .mergeToLeft
        case .mergeToRight: return .mergeToRight
        }
    }
}

nonisolated extension LaneHint {
    /// Какую стрелку подсветить на полосе по маршруту: та, что совпала с
    /// манёвром; затем — его сторона; на прямом проезде — «прямо». Без этого
    /// «налево и разворот» на левом повороте подсвечивал разворот (у обоих
    /// сторона левая), а «налево и прямо» на прямом проезде — «налево».
    /// nil — полоса не по маршруту.
    func litArrow(for kind: ManeuverKind?) -> LaneArrow? {
        guard isValid else { return nil }
        if let kind, let exact = arrows.first(where: { $0.rawValue == kind.rawValue }) { return exact }
        if let side = kind?.side, let match = arrows.first(where: { $0.side == side }) { return match }
        if arrows.contains(.straight) { return .straight }
        return arrows.first
    }

    /// Код полосы для общего рисунка — все её стрелки и подсвеченная.
    func glyph(for kind: ManeuverKind?) -> LaneGlyph.Code {
        LaneGlyph.Code(arrows: Set(arrows.map(\.glyph)), lit: litArrow(for: kind)?.glyph)
    }
}

/// Откуда ряд полос: от OSRM (`turn:lanes` в OSM) или из нашего слоя полос
/// (LaneOverlay, 20.8). Показываются одинаково; различие — для журнала и для
/// того, чтобы слой можно было снять или заменить, не трогая ряды OSRM.
nonisolated enum LaneSource: String, Equatable, Sendable {
    case osrm, overlay
}

/// Ограничение полос на перекрёстке, который маршрут проезжает ПРЯМО: «крайний
/// правый — только направо». Манёвра здесь нет, и раньше такие ряды
/// выбрасывались, а водитель в правом ряду узнавал о нём у самой стоп-линии.
nonisolated struct LaneNotice: Equatable, Sendable {
    /// Где перекрёсток, метры от старта.
    let distanceAlong: CLLocationDistance
    let lanes: [LaneHint]
    /// Откуда ряд.
    var source: LaneSource = .osrm
}

/// Манёвр на маршруте («через 300 м — направо»).
nonisolated struct RouteStep: Equatable, Sendable {
    /// Где манёвр, метры от старта.
    let distanceAlong: CLLocationDistance
    /// «Поверните направо на Амира Темура» — то, что произносит голос.
    let text: String
    /// SF-символ для баннера.
    let icon: String
    /// Тип манёвра. nil — движок его не сообщил (MKDirections отдаёт только
    /// готовую фразу): стрелку тогда чертим по самой геометрии маршрута, а
    /// голову подбираем нейтральную.
    var kind: ManeuverKind?
    /// Полосы на подходе. Пусто — данных нет, и пузырь полос не показывается
    /// вовсе: нарисовать три полосы по догадке нельзя.
    var lanes: [LaneHint] = []
    /// Та же команда без улицы («поверните налево»). Карточка манёвра в
    /// машине берёт первый вариант фразы, который помещается, — с одной
    /// длинной фразой «…на улицу Амира Темура» узкая карточка оставалась без
    /// текста вовсе (CarPlay Simulator, 11.10). nil — улицы во фразе нет.
    var shortText: String? = nil
    /// Команда типом — для записанного голоса (этап 16). nil — фразу
    /// говорит только синтезатор: в ней улица, остановка, или её построил
    /// MKDirections готовой строкой.
    var voiceAction: VoiceEvent.Action? = nil
    /// С какого края выполнять манёвр по его типу (`LaneAdvice.edge`) — ещё
    /// без числа полос. nil — у манёвра края нет (развилка, кольцо, прямо).
    var edge: LaneAdvice.Edge? = nil
    /// Полос в нашу сторону на подъезде — по своей сети дорог, когда манёвр
    /// стал ближайшим (RouteService). nil — ещё не знаем.
    var approachLanes: Int? = nil
    /// Откуда `lanes`: OSRM или слой полос. При пустом ряде смысла не имеет.
    var laneSource: LaneSource = .osrm
    /// Улица после манёвра — имя OSM, как его отдал OSRM (не для голоса):
    /// по нему подпись этой улицы в машине ставится первой (Р5). nil — нет.
    var street: String? = nil
    /// Что известно об узле манёвра — для врезки развязки (JunctionInset).
    /// nil — движок узла не описал (MKDirections, прибытие).
    var junction: JunctionInset.Facts? = nil
    /// Улица, по которой едем К манёвру — имя OSM предыдущего шага; nil — нет.
    var approachStreet: String? = nil
    /// Соседняя ветка развилки, доказанная своей сетью (ForkBranch), — когда
    /// манёвр стал ближайшим. nil — не развилка или не доказали.
    var forkOther: ForkBranch.Other? = nil
    /// Та же ветка строкой на языке приложения: «улица Навои — левее».
    var forkCaption: String? = nil
    /// Чистый участок подъезда (метры) от последнего попутного перекрёстка с
    /// левым поворотом/разворотом до этого манёвра — чтобы не звать в крайний
    /// левый ряд до проезда предыдущего перекрёстка. nil — помех не найдено.
    var clearApproachMeters: CLLocationDistance? = nil
    /// Шаг последних метров (ArrivalPhase.lastMeters): ведёт к самой точке
    /// цели, а не к концу линии; сторона цели — данными, не только текстом
    /// (тип манёвра в машине, CarPlayArrival). nil — обычный шаг.
    var lastMeters: ArrivalDoor.Approach? = nil

    /// Развилка или съезд: два близких выхода, и значок — развилка, а не стрелка.
    var isFork: Bool {
        guard let type = junction?.type else { return false }
        return type == "fork" || type == "off ramp" || type == "on ramp"
    }

    /// Сложный ли узел для врезки; nil — врезки нет.
    var junctionReason: JunctionInset.Reason? { JunctionInset.reason(facts: junction, kind: kind) }

    /// Улица для `street`: имя шага OSRM без крайних пробелов; у прибытия и
    /// пустого имени — nil.
    static func street(osrmName: String, type: String) -> String? {
        let name = osrmName.trimmingCharacters(in: .whitespaces)
        return name.isEmpty || type == "arrive" ? nil : name
    }

    /// В какой ряд встать: полосы (OSRM или слой), иначе край при
    /// многополосном подъезде.
    var laneAdvice: LaneAdvice.Advice? {
        LaneAdvice.advice(lanes: lanes, edge: edge, lanesPerDirection: approachLanes)
    }

    /// Край без полос OSRM — для строки под фразой манёвра; nil — показывать
    /// нечего (или есть ряд стрелок).
    var laneEdge: LaneAdvice.Edge? {
        guard case .edge(let edge)? = laneAdvice else { return nil }
        return edge
    }

    /// Одна строка карточки (свой баннер в машине): с краем — команда без
    /// улицы и край, «поверните налево, левый ряд»: в одну строку улица
    /// уступает краю.
    var compactInstruction: String {
        guard laneEdge != nil else { return text }
        return LaneAdvice.instruction(shortText ?? text, advice: laneAdvice)
    }
}
