//
//  MapFrameState.swift
//  RadarMap
//
//  Поля карты главного экрана: какую долю высоты закрывают панели сверху и
//  снизу. По ним карта движка ставит «я» в видимую часть, а не под панель.
//
//  Раньше это жило в SketchState схемы, а высоту вида в него писала только
//  вью схемы. Спидометр (а с ним схема на телефоне) ушёл 11.10 — высоту
//  больше никто не ставил, поля навсегда оставались нулевыми, и «я» на карте
//  движка стоял по геометрии пустого экрана, не видя панелей. Теперь высоту
//  сообщает сама карта, а панели — хозяин экрана.
//

import SwiftUI

@MainActor
@Observable
final class MapFrameState {
    /// Снос без прыжка на актор — тот же обход бага рантайма, что у MapState.
    nonisolated deinit {}

    /// Поля вида в долях высоты. Наблюдаемы: от них зависит, где стоит «я».
    private(set) var insets = MapViewport.Insets.none

    /// Высота карты в пунктах и кромки панелей в пунктах окна приходят в
    /// разном порядке — хранятся оба, поля считаются, когда есть всё.
    @ObservationIgnored private var viewHeight: CGFloat = 0
    @ObservationIgnored private var panelTop: CGFloat = 0
    @ObservationIgnored private var panelBottom: CGFloat = 0
    /// Порог и склейка записей (MapInsetsGate): кромки меняются на каждом
    /// переходе панели, а запись пересобирает карту.
    @ObservationIgnored private var gate = MapInsetsGate()

    /// Карта измерила себя.
    func setViewHeight(_ height: CGFloat) {
        guard height != viewHeight else { return }
        viewHeight = height
        apply()
    }

    /// Хозяин экрана измерил панели: нижняя кромка верхней стопки и верхняя
    /// кромка нижней, в пунктах окна.
    func setPanelEdges(top: CGFloat, bottom: CGFloat) {
        panelTop = top
        panelBottom = bottom
        let fresh = Self.rail(top: top, bottom: bottom)
        if fresh?.lowerBound.rounded() != rail?.lowerBound.rounded()
            || fresh?.upperBound.rounded() != rail?.upperBound.rounded() {
            rail = fresh
        }
        apply()
    }

    /// Просвет для полосы пути справа (RouteProgressRail), в пунктах окна;
    /// nil — меньше `routeRailMinHeight`. Наблюдается: читает только полоса.
    private(set) var rail: ClosedRange<CGFloat>?

    nonisolated static func rail(top: CGFloat, bottom: CGFloat) -> ClosedRange<CGFloat>? {
        let lower = top + AppConfig.routeRailGap
        let upper = bottom - AppConfig.routeRailGap
        return upper - lower >= AppConfig.routeRailMinHeight ? lower...upper : nil
    }

    private func apply() {
        let fresh = Self.insets(viewHeight: viewHeight, panelTop: panelTop, panelBottom: panelBottom)
        let now = ProcessInfo.processInfo.systemUptime
        // Сколько записей было бы без порога — «до» в той же сборке.
        if fresh != gate.latest { Perf.event(Perf.Name.panelEdges) }
        guard let due = gate.offer(fresh, now: now) else { return }
        Task { [weak self] in
            await Task.pause(seconds: max(0, due - now))
            guard !Task.isCancelled, let self else { return }
            self.write(at: ProcessInfo.processInfo.systemUptime)
        }
    }

    private func write(at now: TimeInterval) {
        guard let value = gate.fire(now: now) else { return }
        Perf.event(Perf.Name.panelInsets)
        insets = value
    }

    /// Поля по замерам. Ноль снизу — «ещё не мерили», а не «панель во весь
    /// экран»: до первого замера поле обязано быть пустым, иначе первый же
    /// кадр сожмётся в треть экрана. Без высоты вида полей нет вовсе.
    /// Нижняя кромка, над которой карта держит «я»: выше из нижней стопки
    /// панелей и карточки предупреждения о камере. 0 у панели — «не мерили».
    nonisolated static func bottomEdge(panel: CGFloat, overlay: CGFloat?) -> CGFloat {
        guard let overlay, overlay > 0 else { return panel }
        return panel > 0 ? min(panel, overlay) : overlay
    }

    /// Верхняя кромка, под которой карта держит «я»: ниже из верхней
    /// стопки панелей и верхней карточки предупреждения о камере (28.K).
    /// 0 у панели — «не мерили».
    nonisolated static func topEdge(panel: CGFloat, overlay: CGFloat?) -> CGFloat {
        guard let overlay, overlay > 0 else { return panel }
        return max(panel, overlay)
    }

    nonisolated static func insets(viewHeight: CGFloat, panelTop: CGFloat,
                                   panelBottom: CGFloat) -> MapViewport.Insets {
        guard viewHeight > 0 else { return .none }
        let height = Double(viewHeight)
        let bottom = panelBottom > 0 ? max(0, height - Double(panelBottom)) / height : 0
        return MapViewport.Insets(top: max(0, Double(panelTop)) / height, bottom: bottom)
    }
}

/// Когда писать поля карты (этап 4 плана 09.12). У камеры подряд выезжают
/// чип, прибор и карточка тревоги, каждая стопка мерит себя, и без порога
/// поля переписывались на каждую кромку — а каждая запись пересобирает
/// модель карты, зовёт `apply` движка и даёт камере новую цель ровно в
/// момент голоса.
///
/// Правило: сдвиг меньше порога не пишется вовсе (сравнение с ЗАПИСАННЫМ, так
/// что медленный дрейф всё равно дойдёт); заметная смена пишется через
/// короткую склейку, чтобы пара кромок одного прохода раскладки легла
/// вместе; дальше — не чаще раза за переход, последней кромкой. «Есть
/// панель / нет» — всегда заметная смена.
nonisolated struct MapInsetsGate: Equatable {
    let threshold: Double
    let coalesce: TimeInterval
    let settle: TimeInterval

    init(threshold: Double = AppConfig.mapInsetsThreshold,
         coalesce: TimeInterval = AppConfig.mapInsetsCoalesceSeconds,
         settle: TimeInterval = AppConfig.mapInsetsSettleSeconds) {
        self.threshold = threshold
        self.coalesce = coalesce
        self.settle = settle
    }

    private(set) var published = MapViewport.Insets.none
    private(set) var latest = MapViewport.Insets.none
    /// Когда назначена запись; nil — не назначена.
    private(set) var dueAt: TimeInterval?
    private var lastWriteAt: TimeInterval = -.infinity

    /// Стоит ли переписывать `old` на `new`. Порог — только когда панели
    /// ОСВОБОДИЛИ место: запас у кромки меньше порога (у верхней 7–9 pt), и
    /// неписаный рост панели на 10 pt уводил бы тревожную камеру под неё.
    static func differs(_ old: MapViewport.Insets, _ new: MapViewport.Insets, threshold: Double) -> Bool {
        if (old.top > 0) != (new.top > 0) || (old.bottom > 0) != (new.bottom > 0) { return true }
        if new.top > old.top + growthEpsilon || new.bottom > old.bottom + growthEpsilon { return true }
        return old.top - new.top > threshold || old.bottom - new.bottom > threshold
    }

    /// Рост меньше этого — дрожание раскладки (доли пункта), не панель.
    static let growthEpsilon = 0.0005

    /// Новый замер. Возвращает время, на которое назначить запись, если её
    /// надо назначить сейчас; nil — уже назначена или писать нечего.
    mutating func offer(_ fresh: MapViewport.Insets, now: TimeInterval) -> TimeInterval? {
        latest = fresh
        guard dueAt == nil, Self.differs(published, fresh, threshold: threshold) else { return nil }
        let due = max(now + coalesce, lastWriteAt + settle)
        dueAt = due
        return due
    }

    /// Срок записи настал: последний замер, если он всё ещё заметно другой.
    mutating func fire(now: TimeInterval) -> MapViewport.Insets? {
        dueAt = nil
        guard Self.differs(published, latest, threshold: threshold) else { return nil }
        published = latest
        lastWriteAt = now
        return latest
    }
}
