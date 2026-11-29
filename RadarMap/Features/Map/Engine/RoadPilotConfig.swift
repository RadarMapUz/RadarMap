// Значения только для экрана сверки; рабочая карта их не использует.
#if DEBUG && canImport(MapLibre)
import Foundation

nonisolated extension AppConfig {
    /// Полупрозрачное полотно позволяет сравнить линии с базовой картой.
    static let roadPilotOpacity = 0.7
    /// Охват для детальной сверки одного снимка.
    static let roadPilotSpanMeters = 350.0
    static let roadPilotAnchorY = 0.5
    static let roadPilotNoCourse = -1.0
    /// Папка снимков в Documents: в проект и бандл они не входят (правило 18.10).
    static let roadPilotFolder = "RoadPilot"
    static let roadPilotCatalogName = "road-pilot-catalog.json"
    /// Ключ запуска `-roadPilotDir <path>` — другая папка вместо Documents/RoadPilot.
    static let roadPilotDirArgument = "-roadPilotDir"
}
#endif
