//
//  UpcomingAlert.swift
//  RadarMap
//
//  Вторая цель: внезапная точка (тренога, передвижной радар, ДТП) сразу за
//  камерой, о которой уже сказали (94, вариант 2 владельца).
//
//  AlertEngine ведёт одну камеру на тик — ближайшую «нашу». Камера остаётся
//  ею, пока не уйдёт за спину дальше `corridorBehindToleranceMeters`, и
//  тренога в 81 м за ней получала первое оповещение только за ~42 м (3,5 с
//  на 43 км/ч), а одиночная — за 400. Голос и HUD всё это время вели камеру.
//
//  Здесь — только ДОБАВКА: своя фраза о второй цели, как только она вошла в
//  радиус. Ведущую камеру, её уровни, фразу и сирену не трогает ничто: эта
//  логика не пишет в AlertEngine. Когда точка сама станет ближайшей, её
//  первое оповещение придёт от AlertEngine как раньше — с эскалацией и
//  сиреной у самой точки.
//
//  Чистая логика, покрыта TripodBehindCameraTests и UpcomingAlertTests.
//

import CoreLocation

nonisolated struct UpcomingAlert {

    /// Точка за ведущей камерой — уже признанная гейтами «нашей».
    struct Candidate: Equatable {
        let id: Int
        let distance: CLLocationDistance
        /// О ней уже говорил AlertEngine (была ведущей) — второй раз не нужно.
        let announced: Bool
    }

    /// Сказать о второй цели.
    struct Fire: Equatable {
        let id: Int
        let distance: CLLocationDistance
        /// На сколько она дальше ведущей камеры.
        let gap: CLLocationDistance
    }

    /// О ком уже сказали «затем…» за этот подъезд.
    private var heard: Set<Int> = []
    /// Сколько тиков подряд сказанной нет ни во второй цели, ни в ведущей.
    private var missing: [Int: Int] = [:]

    /// Кандидаты во вторую цель: после ведущей (`leaderIndex`) в пределах
    /// радиуса, только внезапные и только те, кого гейты признали нашими.
    /// Внезапные проверяются первыми — их по стране единицы, и дорогие гейты
    /// зовутся для двух-трёх точек, а не для окна в полторы сотни камер.
    static func behindLeader(_ candidates: [LocationGates.Candidate], leaderIndex: Int,
                             radius: CLLocationDistance, situation: LocationGates.Situation,
                             routeProof: RouteProof? = nil,
                             announced: (Int) -> Bool) -> [Candidate] {
        guard leaderIndex + 1 < candidates.count else { return [] }
        var result: [Candidate] = []
        for entry in candidates[(leaderIndex + 1)...] {
            guard entry.distance <= radius else { break }   // отсортированы по расстоянию
            guard entry.camera.kind.isSudden,
                  LocationGates.isOnOurRoad(entry.camera, in: situation, isOnRoute: entry.onRoute,
                                            routeProof: routeProof)
            else { continue }
            result.append(Candidate(id: entry.camera.id, distance: entry.distance,
                                    announced: announced(entry.camera.id)))
        }
        return result
    }

    /// Тик. `leader` — ведущая камера AlertEngine и сказано ли о ней;
    /// `behind` — `behindLeader(...)`; `moving` — гейты работают (стоя они
    /// молчат, и «наша» за камерой — догадка). Возвращает, о ком сказать.
    mutating func update(leader: (id: Int, distance: CLLocationDistance, announced: Bool)?,
                         behind: [Candidate], radius: CLLocationDistance, moving: Bool,
                         hysteresis: CLLocationDistance = AppConfig.alertExitHysteresisMeters,
                         forgetAfter: Int = AppConfig.upcomingForgetFixes) -> Fire? {
        forgetGone(leader: leader, behind: behind, radius: radius + hysteresis, after: forgetAfter)
        // «Затем…» — только после фразы о ведущей: раньше неё «затем» не о чем.
        guard let leader, leader.announced, moving else { return nil }
        guard let next = behind.first(where: { !$0.announced && !heard.contains($0.id) && $0.distance <= radius })
        else { return nil }
        heard.insert(next.id)
        missing[next.id] = nil
        return Fire(id: next.id, distance: next.distance, gap: max(0, next.distance - leader.distance))
    }

    mutating func reset() {
        heard.removeAll()
        missing.removeAll()
    }

    /// Сказали ли уже о точке за этот подъезд.
    func isHeard(_ id: Int) -> Bool { heard.contains(id) }

    /// Серия забыта, когда точка ушла за радиус с запасом или пропала из
    /// впереди на `after` тиков подряд (проехали её — она позади, свернули).
    /// Один пропущенный тик (кривой курс) серию не сбрасывает — иначе «затем…»
    /// звучало бы дважды за подъезд.
    private mutating func forgetGone(leader: (id: Int, distance: CLLocationDistance, announced: Bool)?,
                                     behind: [Candidate], radius: CLLocationDistance, after: Int) {
        guard !heard.isEmpty else { return }
        var present: [Int: CLLocationDistance] = [:]
        for entry in behind { present[entry.id] = entry.distance }
        if let leader { present[leader.id] = leader.distance }
        for id in heard {
            if let distance = present[id] {
                if distance > radius {
                    heard.remove(id)
                    missing[id] = nil
                } else {
                    missing[id] = nil
                }
            } else {
                let streak = (missing[id] ?? 0) + 1
                if streak >= after {
                    heard.remove(id)
                    missing[id] = nil
                } else {
                    missing[id] = streak
                }
            }
        }
    }

    /// «Затем отметка водителей: тренога, 80 метров после камеры». Расстояние
    /// — до десятков (до 100 м) или полусотен: «83 метра» звучит по-роботски.
    static func phrase(kindName: String, gap: CLLocationDistance) -> String {
        let step: Double = gap >= 100 ? 50 : 10
        let rounded = max(Int(step), Int((gap / step).rounded() * step))
        return String(format: String(localized: "Затем отметка водителей: %@, %lld метров после камеры"),
                      midSentence(kindName), rounded)
    }

    /// Имя типа в середине фразы: «тренога», но «ДТП» остаётся «ДТП».
    static func midSentence(_ name: String) -> String {
        let letters = Array(name)
        guard letters.count > 1, !letters[1].isUppercase else { return name }
        return letters[0].lowercased() + String(letters.dropFirst())
    }
}
