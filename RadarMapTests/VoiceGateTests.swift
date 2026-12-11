//
//  VoiceGateTests.swift
//  RadarMapTests
//
//  Говорить ли фразу (VoiceGate): маршрут — по «Повороты голосом» и кнопке
//  беззвучия, молча при уступленном ведении; пробка, дорога на работу,
//  перевал и камеры — по голосу о камерах. Таблица всех сочетаний.
//

import XCTest
@testable import RadarMap

final class VoiceGateTests: XCTestCase {
    private typealias Gate = VoiceGate

    private let routePhrases: [Gate.Phrase] = [.maneuver, .reroute, .detour, .arrival]
    private let voicePhrases: [Gate.Phrase] = [.camera, .jamAhead, .commute, .passWeather]

    private func state(_ mode: VoiceMode, muted: Bool = false, turns: Bool = true,
                       yielded: Bool = false) -> Gate.State {
        Gate.State(voiceMode: mode, isMuted: muted, turnByTurnVoice: turns, guidanceYielded: yielded)
    }

    /// Каждая фраза — ровно в одной группе: новая фраза без решения не пройдёт.
    func testEveryPhraseBelongsToOneGroup() {
        XCTAssertEqual(Set(routePhrases + voicePhrases), Set(Gate.Phrase.allCases))
        XCTAssertTrue(routePhrases.allSatisfy(\.followsGuidance))
        XCTAssertFalse(voicePhrases.contains(where: \.followsGuidance))
    }

    /// Вся таблица: режим голоса × беззвучие × повороты × уступка.
    func testWholeTable() {
        for mode in VoiceMode.allCases {
            for muted in [false, true] {
                for turns in [false, true] {
                    for yielded in [false, true] {
                        let now = state(mode, muted: muted, turns: turns, yielded: yielded)
                        let label = "\(mode) muted=\(muted) turns=\(turns) yielded=\(yielded)"
                        for phrase in routePhrases {
                            XCTAssertEqual(Gate.speaks(phrase, in: now), turns && !muted && !yielded, "\(phrase) \(label)")
                        }
                        for phrase in voicePhrases {
                            XCTAssertEqual(Gate.speaks(phrase, in: now), mode != .off, "\(phrase) \(label)")
                        }
                    }
                }
            }
        }
    }

    /// «Без голоса» о камерах — повороты по маршруту всё равно читаются:
    /// это и обещают настройки («Повороты — отдельно»).
    func testVoiceOffKeepsTurnByTurn() {
        let off = state(.off)
        for phrase in routePhrases { XCTAssertTrue(Gate.speaks(phrase, in: off), "\(phrase)") }
        for phrase in voicePhrases { XCTAssertFalse(Gate.speaks(phrase, in: off), "\(phrase)") }
    }

    /// Кнопка беззвучия на карте глушит и маршрут.
    func testMuteButtonSilencesRoute() {
        for phrase in routePhrases {
            XCTAssertFalse(Gate.speaks(phrase, in: state(.off, muted: true)), "\(phrase)")
        }
    }

    /// Ведение у другого навигатора: манёвры молчат, камеры и пробки — нет.
    func testYieldedGuidanceSilencesOnlyRoute() {
        let yielded = state(.smart, yielded: true)
        for phrase in routePhrases { XCTAssertFalse(Gate.speaks(phrase, in: yielded), "\(phrase)") }
        for phrase in voicePhrases { XCTAssertTrue(Gate.speaks(phrase, in: yielded), "\(phrase)") }
    }

    /// «Повороты голосом» выключены — о камерах и пробках голос остаётся.
    func testTurnByTurnOffLeavesCameras() {
        let noTurns = state(.always, turns: false)
        for phrase in routePhrases { XCTAssertFalse(Gate.speaks(phrase, in: noTurns), "\(phrase)") }
        for phrase in voicePhrases { XCTAssertTrue(Gate.speaks(phrase, in: noTurns), "\(phrase)") }
    }
}
