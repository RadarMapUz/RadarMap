//
//  MapBottomSlot.swift
//  RadarMap
//
//  Одна карточка снизу над картой (каркас 26б, 08.12): над доком без поездки,
//  над панелью поездки в ней. Порядок:
//
//    0. окно камеры — вне очереди: все ждут, их сроки стоят (RoadPromptPolicy);
//    1. «Радар!» → тип → «Отменить»; «Без звука · Вернуть»;
//    2. объезд пробки; 3. «ещё стоит?»; 4. погода на перевале;
//    5. «Вы на месте»; 6. «Поездка сохранена»;
//    7. «опаздываете — предупредить?»; 8. карта по пути без интернета;
//    9. «Похоже, вы едете · Начать поездку»;
//   10. «Новые камеры на ваших дорогах» (только без поездки);
//   11. машина и карта без интернета — после всех.
//
//  Вопросы (1–4, 7, 8, 10) решает RoadPromptPolicy; здесь — как с ними
//  делят место карточки вне очереди: прибытие, итог поездки, «похоже, вы
//  едете» и пара «машина / карта без интернета». Пока карточка старше
//  вопроса на экране, вопрос ждёт и его отсчёт стоит (`promptFloor`); пока
//  на экране вопрос, младшие карточки вне очереди уступают ему место.
//
//  С 11.12 справка (10–11) делит одно место ещё и с верхней плашкой — общая
//  очередь MapCardQueue: над картой в покое одна справочная карточка.
//
//  Чистая логика — MapBottomSlotTests.
//

import Foundation

nonisolated enum MapBottomSlot {

    /// Младший вопрос, который ещё может встать при карточке вне очереди;
    /// nil — ждать никому не нужно.
    /// - прибытие и итог поездки старше «опаздываю», карты по пути и новых
    ///   камер, младше погоды на перевале;
    /// - «Похоже, вы едете» старше только новых камер.
    static func promptFloor(arrival: Bool, tripEnd: Bool, driving: Bool) -> RoadPromptPolicy.Kind? {
        if arrival || tripEnd { return .roadWeather }
        if driving { return .corridor }
        return nil
    }

    /// Карточки вне очереди, которые сейчас видны, при вопросе на экране
    /// (`prompt` — показанный вопрос, nil — вопроса нет). Вопрос показан
    /// очередью только если он не младше `promptFloor`, поэтому здесь —
    /// просто «кто старше».
    struct Visible: Equatable, Sendable {
        var arrival = false
        var tripEnd = false
        var driving = false
        /// «Машина · 350 м» и «Карта без интернета» — после всех.
        var extras = false
    }

    static func visible(prompt: RoadPromptPolicy.Kind?, arrival: Bool, tripEnd: Bool,
                        driving: Bool, extrasWanted: Bool) -> Visible {
        // Любой вопрос, дошедший до экрана, старше карточек вне очереди:
        // младшие до него не допускает `promptFloor`.
        guard prompt == nil else { return Visible() }
        if arrival { return Visible(arrival: true) }
        if tripEnd { return Visible(tripEnd: true) }
        if driving { return Visible(driving: true) }
        return Visible(extras: extrasWanted)
    }
}
