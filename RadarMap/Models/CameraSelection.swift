//
//  CameraSelection.swift
//  RadarMap
//
//  Выбор камеры на карте и лист её деталей — одна сессия на всё время, пока
//  лист открыт. Лист был привязан к самой камере (`sheet(item:)`): касание
//  другой камеры через фон закрыло бы лист и открыло новый, а отложенное
//  закрытие от первой (жалоба ждёт 1,4 с) закрыло бы уже вторую.
//
//  Здесь — когда лист показан, какая камера в нём и её поколение. Поколение
//  растёт на каждую НОВУЮ камеру, в том числе на A → B → A: ответ, начатый
//  у первой A, проверяет поколение, а не номер камеры, и не трогает вторую.
//  Закрытие идёт в два шага — «закрываем» и «закрылся» (onDismiss): камера,
//  выбранная, пока лист уезжает, откроется после него, а не потеряется.
//
//  Чистая логика; CameraSelectionTests.
//

import Foundation

nonisolated struct CameraSelection: Equatable {

    /// Камера в листе; nil — листа нет или он уезжает.
    private(set) var camera: Camera?
    /// Растёт на каждую новую камеру — по нему отложенные действия узнают,
    /// что лист уже о другой.
    private(set) var generation = 0
    /// Показывать ли лист (то, что читает `sheet(isPresented:)`).
    private(set) var isPresented = false
    /// Лист уезжает: с этого момента до `didDismiss` нового не показываем.
    private(set) var dismissingSince: Date?

    /// Лист, который не закрылся за это время, считается закрытым: onDismiss
    /// приходит не всегда (лист не показался, поверх был другой) — и без
    /// предохранителя следующий выбор не открылся бы никогда.
    static let dismissTimeout: TimeInterval = 2

    /// Выбрать камеру. Та же камера — не новая сессия: прокрутка, размер и
    /// начатый ответ остаются, данные камеры обновляются.
    /// - Returns: true — камера новая (поколение выросло).
    @discardableResult
    mutating func select(_ chosen: Camera, now: Date) -> Bool {
        if let since = dismissingSince, now.timeIntervalSince(since) > Self.dismissTimeout {
            dismissingSince = nil
        }
        if camera?.id == chosen.id {
            camera = chosen
            return false
        }
        camera = chosen
        generation &+= 1
        if dismissingSince == nil { isPresented = true }
        return true
    }

    /// Закрыть лист: «Готово», свайп вниз, маршрут, жалоба. С поколением —
    /// только если лист ещё о той камере, для которой закрывают.
    /// - Returns: закрыли ли.
    @discardableResult
    mutating func close(generation expected: Int? = nil, now: Date) -> Bool {
        if let expected, expected != generation { return false }
        guard camera != nil || isPresented else { return false }
        camera = nil
        if isPresented { dismissingSince = now }
        isPresented = false
        return true
    }

    /// Лист уехал (onDismiss). Камеру, выбранную за это время, — показать.
    mutating func didDismiss() {
        dismissingSince = nil
        if camera != nil { isPresented = true }
    }

    /// Действие с поколением `generation` всё ещё о камере в листе.
    func isCurrent(_ expected: Int) -> Bool {
        camera != nil && expected == generation
    }
}
