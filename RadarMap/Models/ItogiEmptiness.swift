//
//  ItogiEmptiness.swift
//  RadarMap
//
//  «Итоги» без единой поездки показывают приглашение, а не нули. Пока
//  история не прочитана с диска, пусто ещё ничего не значит — приглашение
//  не мигает у тех, у кого поездки есть.
//

import Foundation

nonisolated enum ItogiEmptiness {
    static func isFirstRun(isLoaded: Bool, historyIsEmpty: Bool, lifetimeIsEmpty: Bool) -> Bool {
        isLoaded && historyIsEmpty && lifetimeIsEmpty
    }
}
