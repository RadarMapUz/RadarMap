//
//  SearchMissService.swift
//  RadarMap
//
//  Отправка «адреса нет» (`SearchMiss`): один POST /api/search_miss {q, cell}
//  по нажатию кнопки. Очереди и повторов нет сознательно: сообщение
//  отправляет человек, и «не ушло» он видит сразу, а копить в телефоне его
//  запросы незачем.
//

import Foundation

nonisolated enum SearchMissService {
    static func send(_ body: SearchMiss.Body) async -> Bool {
        await APIClient(timeout: 10).postAccepted("api/search_miss", json: body.json)
    }
}
