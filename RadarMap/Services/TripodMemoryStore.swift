//
//  TripodMemoryStore.swift
//  RadarMap
//
//  Своя память о треногах на диске (TripodMemory) и места для карты: сервер
//  и своя память одним списком. Файл вне резервной копии и никуда не уходит.
//

import Foundation
import Observation
import CoreLocation
import os

@MainActor
@Observable
final class TripodMemoryStore {

    /// См. HotspotService: без синтезированного isolated deinit (рантайм iOS 26).
    nonisolated deinit {}

    private(set) var marks: [TripodMemory.Mark] = []
    /// Места своей памяти — пересчитываются на отметке, а не в body.
    private(set) var ownPlaces: [TripodPlace] = []

    @ObservationIgnored private var mergedKey: Int?
    @ObservationIgnored private var mergedCache: [TripodPlace] = []

    nonisolated private static var fileURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("tripod_memory.json")
    }

    init() {
        let url = Self.fileURL
        let loaded = JSONFile.orderedSync { JSONFile.load([TripodMemory.Mark].self, from: url, log: Log.trips) } ?? []
        marks = TripodMemory.pruned(loaded, now: Date())
        ownPlaces = TripodMemory.places(from: marks)
    }

    /// Водитель сам отметил треногу или ответил «стоит» после проезда.
    func note(_ coordinate: CLLocationCoordinate2D, at date: Date = Date()) {
        marks = TripodMemory.noted(TripodMemory.Mark(lat: coordinate.latitude, lon: coordinate.longitude, at: date),
                                   into: marks, now: date)
        ownPlaces = TripodMemory.places(from: marks)
        save()
    }

    /// Выключили подсказки о треногах — память стирается целиком.
    func clear() {
        marks = []
        ownPlaces = []
        JSONFile.removeOrdered(at: Self.fileURL, log: Log.trips)
    }

    /// Места для карты: сервер и своя память, без тех, где стоит живая тренога.
    func places(server: [TripodHotspots.Spot], live: [CLLocationCoordinate2D]) -> [TripodPlace] {
        var hasher = Hasher()
        hasher.combine(server)
        hasher.combine(ownPlaces)
        for point in live { hasher.combine(point.latitude); hasher.combine(point.longitude) }
        let key = hasher.finalize()
        if key != mergedKey {
            mergedKey = key
            mergedCache = TripodMemory.shown(TripodMemory.merged(server: server, own: ownPlaces), live: live)
        }
        return mergedCache
    }

    private func save() {
        let snapshot = marks
        let url = Self.fileURL
        JSONFile.enqueue(wait: false) {
            guard JSONFile.save(snapshot, to: url, log: Log.trips) else { return }
            var file = url
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            do { try file.setResourceValues(values) } catch {
                Log.trips.error("память треног: не исключена из копии — \(error.localizedDescription, privacy: .public)")
            }
        }
    }
}
