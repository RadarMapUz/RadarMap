//
//  SearchCaption.swift
//  RadarMap
//
//  Подпись под строкой своего ответа поиска — одна на телефон и машину.
//

import CoreLocation
import Foundation

enum SearchCaption {

    /// «Метро · бывш. Хамза · 2,1 км». Вид — у мест, которые по имени не
    /// узнать (метро, местность, ТЦ, вокзал…), и у улицы с перекрёстком; у АЗС
    /// и аптек имя говорит само. `former` — старое имя, по которому нашлось.
    static func text(kind: Venue.Kind?, address: Address? = nil, former: String?,
                     meters: CLLocationDistance?) -> String? {
        let parts = [
            kind.flatMap { $0.rawValue >= Venue.Kind.metro.rawValue ? $0.title : nil },
            address.flatMap { address -> String? in
                if address.isCrossing { return String(localized: "Перекрёсток") }
                return address.isStreet ? String(localized: "Улица") : nil
            },
            former.map { String(format: String(localized: "бывш. %@"), $0) },
            meters.map { Formatting.distance($0) },
        ].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
}
