//
//  Storage.swift
//  RadarMap
//
//  Типизированный доступ к UserDefaults: все ключи — в одном перечислении,
//  сырые строки по коду запрещены (ARCHITECTURE.md, правило 5).
//  Значения ключей менять нельзя — под ними уже лежат данные пользователей.
//

import CoreFoundation
import Foundation
import os

enum Storage {
    enum Key: String {
        case lifetimeStats          // пожизненные счётчики поездок (JSON)
        case passGeoCleanup1        // флаг одноразовой гео-чистки истории
        // Второй прогон: порог сузили со 120 до 70 м вслед за живым гейтом
        // траверза, и на развязках всплыли камеры поперечных улиц, которые
        // первый прогон пропускал. Отдельный флаг, потому что первый у всех
        // уже отработал и сам себя больше не запустит.
        case passGeoCleanup2
        case passCrowdCleanup1      // S30: проезды мимо «Поста»/«ДТП» сняты, подписи отметок очищены
        case passLabelsNormalized1  // 11.6: подписи проездов камер базы — одним алфавитом
        case passDuplicateCleanup1  // 11.1: повторы проезда пары камер-дублей сняты
        case passAxisCleanup1       // флаг одноразовой чистки «мостовых» проездов (ось дороги)
        // Флаг одноразового подъёма лимитов до пола фиксации (EnforcedLimit):
        // записи старше пола судились по тегу OSM ниже 60 и носили штрафы,
        // которых камера не выписывает.
        case passLimitFloor1
        // Одноразовый перевод сумм дней на ступени действующей ст. 128-3 и
        // дописывание штрафных баллов там, где поездки дня целы (FineLawRescale).
        case fineLawRescale1
        case alertRecallTotal       // охват предупреждений за всё время (JSON)
        case metricsDeviceID        // анонимный ID для MetricKit-отчётов
        case mobileDeviceID         // анонимный ID для голосований по камерам
        case feedbackDeviceID       // анонимный ID для обратной связи
        case lastSyncCheck          // дата последней проверки базы камер
        case passengerSessionUntil  // «я пассажир» действует до (переживает перезапуск системой, S29)
        case rejectedDB             // «сборка|версия|подпись» базы, отвергнутой проверкой — не качать снова
        case remoteConfigCheck      // дата последней проверки «пульта» (config.json)
        case overridesCheck         // дата последней проверки правок модератора (overrides.json)
        case cameraDBVersion        // версия локальной базы камер
        case speedLimitsLastCheck   // дата последней проверки базы лимитов
        // Храповик лимитов (LimitsTrust): подписанный индекс уже видели —
        // неподписанный путь закрыт НАВСЕГДА. Без него тот, кто срежет индекс
        // (404 вместо файла), вернул бы телефон на старые неподписанные лимиты.
        case speedLimitsSignedSeen
        case speedLimitsSignedVersion   // версия последнего применённого подписанного индекса лимитов (S18)
        case dbReleaseSignedSeen        // увидели подписанную версию базы камер — неподписанная больше не берётся (S18)
        case roadsIndexLastCheck    // дата последней проверки индекса дорожных тайлов
        case roadsIndexETag         // «имя|ETag» последнего принятого индекса дорог (условный запрос, 304)
        case hotspotsLastCheck      // дата последней проверки горячих точек треног
        case searchPatchLastCheck   // дата последнего ответа сервера по заплатке поиска (search_patch.json)
        case searchPatchETag        // ETag последней принятой заплатки поиска
        case laneOverlayLastCheck   // дата последнего ответа сервера по индексу слоя полос (20.8)
        case laneOverlayVersion     // версия последнего применённого подписанного индекса слоя полос (откат не берём)
        case hasCompletedOnboarding // онбординг пройден (@AppStorage)
        case whatsNewEdition        // какой выпуск «Что нового» уже показан (WhatsNew.edition)
        case reviewAskedVersion     // версия, в которой уже просили оценку App Store
        case hintTogglesShown       // разовая подсказка «долгий тап — переключатели» показана
        case hintRadarShown         // разовая подсказка «жёлтая кнопка — радар» показана
        case hintSilenceShown       // разовая подсказка «знакомые камеры не называю вслух» показана
        case hintCarOnlyShown       // разовая подсказка «поездка только в машине — Настройки» показана (26.2)
        case alwaysAccessAsked      // окно повышения до «Всегда» уже запрашивали (LocationAccessStep, 40D)
        case alwaysPromptDeferred   // «Позже» на шаге «Всегда» в онбординге: само не просим, только с баннера карты
        case rejectedLearnedPlaces  // догадки Дом/Работа, которые отвергли «Это не мой дом» (FrequentPlaces)
        case familiarForgottenAt    // «Забыть» знакомые камеры: проезды раньше не в счёт
        case commuteForgottenAt     // «Забыть» дорогу дом — работа: поездки раньше не в счёт
        case arrivalMemory          // где обычно встают у целей (ArrivalMemory, только на телефоне)
        case offlineOfferAnswered   // на предложение «скачать карту области» ответили (любой ответ; до 09.11 — одно на жизнь)
        case offlineOfferRegions    // области, по которым на предложение уже ответили (id через запятую)
        case mergeSuggestDismissedID // id поездки, для которой «Объединить?» отклонили
        case pendingReports         // отметки, ждущие связи (ReportQueue)
        case reportQueueNotBefore   // сервер ответил «рано»: очередь отметок ждёт до этого момента
        case myReports              // свои отметки и их судьба (счётчик в Итогах)
        case pendingVotes           // голоса «на месте / уже нет», ждущие связи (VoteQueue)
        case undeliveredReports     // отметок протухло в очереди, а водителю ещё не сказали
        case tripRewardSeenConfirmations // подтверждений своих отметок, уже показанных итогом поездки (TripReward)
        // Звук, выбранный в CarPlay (10.1; до 20.10 — только тишина). Хранится,
        // а не живёт в делегате: при переподключении делегат создаётся заново
        // и «что было до машины» терялось — восстановление включало звук тем,
        // кто выключал его намеренно. Имена ключей — прежние: маркер старой
        // тишины читается как «машина меняла звук».
        case carPlayMuted           // машина меняла звук (снимается при выходе из машины)
        case carPlayVoiceBeforeMute // rawValue VoiceMode до машины
        case carPlaySoundBeforeMute // soundEnabled до машины
        case carPlayVoiceSet        // rawValue VoiceMode, поставленный машиной
        case carPlaySoundSet        // soundEnabled, поставленный машиной
        case parkedCar              // «Где машина»: точка конца поездки (ParkedCar, JSON)
        case cngAskedAt             // метан: о какой станции и когда спрашивали (JSON, 3 ч)
        case workShiftLog           // журнал закрытых смен таксиста (WorkShift, JSON, 90 дней)
        case familyLink             // семейная ссылка до 22.1 (FamilyLink, JSON) — только для переноса в familyCircle
        case familyCircle           // близкие, видящие прибытие (FamilyCircle, JSON с ключами записи)
        case familyNoticeShownAt    // когда показали «Мама увидит, что вы едете домой» (раз в день)
        case maintenanceBook        // обслуживание машины: пробег и пункты (MaintenanceBook, JSON)
        case maintenanceReminders   // журнал напоминаний об обслуживании: id → момент показа (JSON)
        case quietAlertLog          // тихий фон: камера → когда уведомили (QuietAlertGate, JSON, окно повтора)
        case quietZones             // выученные Дом/Работа для тишины тихого фона ([[lat, lon]], JSON)
        case carPlaySeen            // CarPlay хоть раз подключался (предложение «Только в машине», 26.2)
        case carOnlyOfferAnswered   // на предложение «Только в машине» ответили (любой ответ)
        case cloudSyncMode          // «Хранить поездки»: CloudSyncMode.rawValue (нет — ещё не решено, 27.F)
        case cloudOfferAnswered     // на предложение «Сохранять поездки в iCloud?» ответили (любой ответ)
        case cloudRemoteWiped       // копию в iCloud стёрли на другом устройстве — хранение выключено (строка в настройках)
        case cloudSettingsPushed    // настройки, уже отправленные в iCloud (CloudSettingsSync, JSON) — с чем сверять свои
        case cameraKnownIDs         // id камер базы, уже виденные телефоном (CameraNews, JSON, 31E)
        case cameraNews             // новые камеры на своих дорогах: id и когда нашли (JSON, 31E)
        case cameraNewsMap          // те же новости для подписи «новая» на карте, 14 дней, без «Понятно» (JSON, 08.12)
        case cameraNewsPlaqueSeen   // плашку «Новые камеры на ваших дорогах» коснулись: до какой новости (Date)
        case personalPaceSamples    // личный темп: проезды по маршруту за 30 дней (PersonalPace.Sample, JSON, 33E)
        case carLogMigrated1        // «Машина и расходы» решено однократно по записям на телефоне (CarLog, план 78)
        case maintenanceDiaryReset1 // без дневника «Напоминать» об обслуживании выключено один раз при обновлении
        case retiredKnobsReset1     // убранные из настроек ручки (адаптивный GPS, радиус, манёвры на приборке) сброшены к умолчанию
        case weatherTodayDismissed  // «Понятно» на карточке погоды: день и вид явления (WeatherToday.dismissKey)
        case weatherTodaySpoken     // фраза о погоде при старте поездки уже звучала: день и вид явления
    }

    private static var defaults: UserDefaults { .standard }

    static func bool(_ key: Key) -> Bool { defaults.bool(forKey: key.rawValue) }
    static func int(_ key: Key) -> Int { defaults.integer(forKey: key.rawValue) }
    static func string(_ key: Key) -> String? { defaults.string(forKey: key.rawValue) }
    static func date(_ key: Key) -> Date? { defaults.object(forKey: key.rawValue) as? Date }
    static func data(_ key: Key) -> Data? { defaults.data(forKey: key.rawValue) }
    static func double(_ key: Key) -> Double { defaults.double(forKey: key.rawValue) }
    /// Int с различием «нет значения» и «ноль».
    static func intIfPresent(_ key: Key) -> Int? { defaults.object(forKey: key.rawValue) as? Int }
    static func remove(_ key: Key) { defaults.removeObject(forKey: key.rawValue) }

    static func set(_ value: Bool, for key: Key) { defaults.set(value, forKey: key.rawValue) }
    static func set(_ value: Int, for key: Key) { defaults.set(value, forKey: key.rawValue) }
    static func set(_ value: String, for key: Key) { defaults.set(value, forKey: key.rawValue) }
    static func set(_ value: Date, for key: Key) { defaults.set(value, forKey: key.rawValue) }
    static func set(_ value: Data, for key: Key) { defaults.set(value, forKey: key.rawValue) }
    static func set(_ value: Double, for key: Key) { defaults.set(value, forKey: key.rawValue) }

    /// Первый язык ТЕЛЕФОНА, а не приложения: выбор RU/UZ в приложении пишет
    /// свой `AppleLanguages` в домен приложения, и `Locale.preferredLanguages`
    /// отдаёт уже его. Окна iOS идут на языке системы — его и читаем из
    /// глобального домена. nil — прочитать не удалось.
    static func systemLanguage() -> String? {
        let value = CFPreferencesCopyValue("AppleLanguages" as CFString, kCFPreferencesAnyApplication,
                                           kCFPreferencesCurrentUser, kCFPreferencesAnyHost)
        return (value as? [String])?.first
    }

    // MARK: - Codable

    /// Значение из JSON под ключом. Битые данные логируются и трактуются как
    /// отсутствие: пережившая обновление структура не должна ронять запуск.
    static func decoded<T: Decodable>(_ type: T.Type, for key: Key) -> T? {
        guard let data = data(key) else { return nil }
        do {
            return try JSONDecoder().decode(type, from: data)
        } catch {
            Log.app.error("\(key.rawValue, privacy: .public) не декодировался: \(error.localizedDescription, privacy: .public)")
            return nil
        }
    }

    static func encode<T: Encodable>(_ value: T, for key: Key) {
        do {
            set(try JSONEncoder().encode(value), for: key)
        } catch {
            Log.app.error("\(key.rawValue, privacy: .public) не закодировался: \(error.localizedDescription, privacy: .public)")
        }
    }

    /// Анонимный идентификатор устройства: создаётся при первом обращении,
    /// дальше стабилен. Не связан с Apple ID/рекламными идентификаторами.
    /// Анонимный идентификатор с ротацией раз в 30 дней: анти-спам-лимиты
    /// суточные и не страдают, а связать перемещения/репорты одного устройства
    /// дольше месяца становится невозможно (privacy by design).
    static func anonymousID(_ key: Key) -> String {
        let stampRaw = key.rawValue + ".rotatedAt"
        let rotatedAt = defaults.object(forKey: stampRaw) as? Date
        if let existing = string(key), let rotatedAt,
           Date().timeIntervalSince(rotatedAt) < 30 * 86400 {
            return existing
        }
        let fresh = UUID().uuidString
        set(fresh, for: key)
        defaults.set(Date(), forKey: stampRaw)
        return fresh
    }
}
