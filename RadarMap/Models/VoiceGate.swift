//
//  VoiceGate.swift
//  RadarMap
//
//  Говорить ли фразу вообще — одно решение на все виды фраз (VoiceGateTests).
//  Фразы маршрута (манёвр, перестроение, объезд, прибытие) слушаются
//  «Повороты голосом» и кнопки беззвучия на карте и молчат, пока ведение
//  уступлено другому навигатору; пробка впереди, дорога на работу и погода на
//  перевале — голоса о камерах («Без голоса» глушит их). До 11.12 фразы
//  маршрута проверяли не тот признак голоса — решение было размазано по
//  замыканиям AppEnvironment.
//
//  Камеры здесь — для справки: LocationService+Announcer проверяет голос сам,
//  тем же правилом, а КАК говорить о камере решает AlertPolicy.
//

import Foundation

nonisolated enum VoiceGate {

    /// Вид фразы.
    enum Phrase: CaseIterable, Sendable {
        case camera
        case maneuver
        case reroute
        case detour
        case arrival
        case jamAhead
        case commute
        case passWeather

        /// Фраза ведения по маршруту: молчит при уступленном ведении.
        var followsGuidance: Bool {
            switch self {
            case .maneuver, .reroute, .detour, .arrival: true
            case .camera, .jamAhead, .commute, .passWeather: false
            }
        }
    }

    /// Что знает приложение о голосе сейчас.
    struct State: Equatable {
        /// Голос о камерах.
        var voiceMode: VoiceMode
        /// Кнопка беззвучия на карте (`AppSettings.isMuted`).
        var isMuted: Bool
        /// «Повороты голосом».
        var turnByTurnVoice: Bool
        /// Ведение уступлено другому навигатору (NavigationFlow.Yield).
        var guidanceYielded: Bool
    }

    static func speaks(_ phrase: Phrase, in state: State) -> Bool {
        if phrase.followsGuidance {
            return state.turnByTurnVoice && !state.isMuted && !state.guidanceYielded
        }
        return state.voiceMode != .off
    }
}
