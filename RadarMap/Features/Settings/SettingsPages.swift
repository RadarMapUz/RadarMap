//
//  SettingsPages.swift
//  RadarMap
//
//  Страницы разделов настроек (список разделов — SettingsView). Каждая —
//  одна тема; содержимое и поведение перенесены со старого общего экрана
//  без изменений.
//

import SwiftUI
import UniformTypeIdentifiers
import UIKit

// MARK: - Оповещения и звук

struct AlertSettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            Section {
                Toggle("Звук", isOn: $settings.soundEnabled)
                if settings.soundEnabled {
                    HStack(spacing: 10) {
                        Image(systemName: "speaker.fill").foregroundStyle(Theme.textSecondary)
                        Slider(value: $settings.alertVolume, in: 0.2...1.0).tint(Theme.accent)
                        Image(systemName: "speaker.wave.3.fill").foregroundStyle(Theme.textSecondary)
                    }
                    // Ползунок без прослушивания — это гадание: громкость
                    // оповещения зависит и от него, и от системного звука,
                    // и от того, играет ли музыка. Проверять это на дороге,
                    // когда камера уже рядом, поздно.
                    Button {
                        env.alerts.beep(count: 1)
                        env.alerts.speak(String(localized: "Камера, триста метров"))
                    } label: {
                        Label("Прослушать оповещение", systemImage: "play.circle.fill")
                            .font(.rounded(14, .semibold))
                            .foregroundStyle(Theme.accent)
                    }
                }
                Toggle("Вибрация у камер", isOn: $settings.hapticsEnabled)
            } footer: {
                Text("Звук и вибрация предупреждают о камере всегда. Голос настраивается отдельно.")
                    .fixedSize(horizontal: false, vertical: true)
            }

            Section { AlertSampleButton() }

            Section {
                // Один профиль вместо четырёх перечислений. Раньше поведение
                // задавали голос, режим город/трасса, фоновые баннеры и старт
                // поездки, и в трёх из них было своё «Авто»/«Умно» с разным
                // смыслом — предсказать комбинацию было нельзя.
                Picker("Профиль", selection: $settings.alertProfile) {
                    ForEach(AlertProfile.allCases) { Text($0.title).tag($0) }
                }
                Text(settings.alertProfile.detail)
                    .font(.rounded(13))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)

                // «Свой» — для тех, кто хочет разобрать поведение по частям.
                if settings.alertProfile == .custom {
                    Picker("Голос о камерах", selection: $settings.voiceMode) {
                        ForEach(VoiceMode.allCases) { Text($0.title).tag($0) }
                    }
                    Text(settings.voiceMode.detail)
                        .font(.rounded(13))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    Picker("Город или трасса", selection: $settings.alertMode) {
                        ForEach(AlertMode.allCases) { Text($0.title).tag($0) }
                    }
                }

                // Записанный голос (этап 16): строка есть, только когда для
                // языка приложения в сборке есть пакет диктора.
                if env.alerts.recorded.isAvailable {
                    Picker("Голос оповещений", selection: Binding(
                        get: { VoiceSource.effective(choice: settings.voiceSourceChoice, packAvailable: true) },
                        set: { settings.voiceSourceChoice = $0 })) {
                        ForEach(VoiceSource.allCases) { Text($0.title).tag($0) }
                    }
                    // Женский или мужской набор (28.M) — когда в сборке оба
                    // и звучит запись.
                    if env.alerts.recorded.genders.count > 1, env.alerts.recorded.isActive {
                        Picker("Голос", selection: Binding(
                            get: { settings.voiceGender },
                            set: {
                                settings.voiceGender = $0
                                env.alerts.recorded.reload()
                            })) {
                            ForEach(VoiceGender.allCases) { Text($0.title).tag($0) }
                        }
                    }
                }
                #if DEBUG
                // Ключ запуска -voicePlaceholder включает заглушку и без
                // переключателя — показываем то, что действует на деле.
                Toggle(isOn: Binding(
                    get: { settings.placeholderVoiceAllowed },
                    set: {
                        settings.placeholderVoice = $0
                        env.alerts.recorded.reload()
                    })) {
                    Text(verbatim: "Заглушка записанного голоса (отладка)")
                }
                #endif
                SettingsExplainer([
                    "«Авто» различает город и трассу: в городе короткая фраза, на трассе полная, при превышении — громче и с лимитом.",
                    "О камерах, которые вы каждый день проезжаете спокойно, приложение молчит и только отмечает вибрацией. Подъедете с превышением — заговорит.",
                ] + (env.alerts.recorded.isAvailable ? [
                    "«Записанный голос» — заранее озвученные фразы: голос ровный, без синтезатора в моменте. Фразу, которой в записи нет (например, с названием улицы), целиком прочтёт системный голос.",
                ] : []))
            } header: {
                Text("Голос")
            } footer: {
                Text("Что и как говорить о камерах и превышении.")
            }

            Section {
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text("Радиус оповещения")
                        Spacer()
                        Text("\(Int(settings.alertRadius)) м")
                            .foregroundStyle(Theme.accent)
                            .font(.rounded(15, .semibold))
                    }
                    Slider(value: $settings.alertRadius, in: 200...1000, step: 50)
                        .tint(Theme.accent)
                        .onChange(of: settings.alertRadius) { _, _ in
                            env.location.refreshMonitoring()
                        }
                }
            } header: {
                Text("Дистанция")
            } footer: {
                Text("За сколько метров до камеры предупреждать. Голос отсчитывает пороги по мере приближения.")
                    .fixedSize(horizontal: false, vertical: true)
            }

            Section {
                NavigationLink {
                    AlertExtrasPage()
                } label: {
                    Text("Дополнительно")
                }
            } footer: {
                Text("Голос о превышении, погода на перевалах, уведомления.")
            }
        }
        .settingsPage("Оповещения и звук")
    }
}

/// Второй этаж «Оповещений»: то, что настраивают один раз.
struct AlertExtrasPage: View {
    @Environment(AppEnvironment.self) private var env
    @State private var showsRecall = false

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            Section {
                // Голос о САМОМ превышении — отдельно от голоса о камерах:
                // просьба из реальной поездки — фраза без камеры впереди
                // воспринимается как ворчание, штраф-то возможен у камеры.
                Picker("Голос о превышении", selection: $settings.overspeedVoice) {
                    ForEach(OverspeedVoice.allCases) { Text($0.title).tag($0) }
                }
                // Ночной голос (12.6): короче, но не тише.
                Toggle("Ночью короче", isOn: $settings.nightVoice)
                SettingsExplainer([
                    "«Голос о превышении» — про фразу без камеры. В режиме «У камер» она звучит, только когда камера впереди по вашей дороге; в остальное время превышение видно цветом скорости.",
                    "«Ночью короче» — после заката о камере говорится коротко: «Камера, 300 метров». Громкость та же, а при превышении фраза звучит целиком.",
                ])
            } header: {
                Text("Голос")
            }

            Section {
                Toggle("Погода на дороге", isOn: $settings.weatherToday)
                    .onChange(of: settings.weatherToday) { _, _ in
                        Task { await env.weatherToday.refresh() }
                    }
                Toggle("Погода утром", isOn: $settings.weatherMorning)
                    .disabled(!settings.weatherToday)
                    .onChange(of: settings.weatherMorning) { _, _ in env.refreshWeatherMorning() }
                if settings.weatherToday, settings.weatherMorning { NotificationsOffNote() }
                if settings.weatherToday, !env.config.current.isWeatherTodayEnabled { ServerPausedNote() }
                SettingsExplainer([
                    "На главном экране — значок и температура ближайшего города или трассы. Если сегодня гололёд, снегопад, туман, сильный ветер, ливень, пыльная буря, жара или мороз — карточка один раз в день и одна спокойная фраза при старте поездки.",
                    "Гололёд считается по температуре дороги, осадкам и точке росы. Официальное предупреждение Узгидромета важнее расчёта и подписано его именем.",
                    "«Погода утром» — уведомление за 30 минут до обычного выезда на работу, если в дороге застанет гололёд, снег, туман или другое явление. Время выезда приложение узнаёт из ваших поездок и никуда не отправляет; пока оно не выучено, уведомлений нет.",
                ])
            } header: {
                Text("Погода")
            } footer: {
                Text("Прогноз, а не факт: о камерах приложение предупреждает всегда, с погодой или без.")
            }

            Section {
                Toggle("Погода на перевалах", isOn: $settings.roadWeatherAlerts)
                    .onChange(of: settings.roadWeatherAlerts) { _, _ in
                        Task { await env.roadWeather.refresh() }
                    }
                if settings.roadWeatherAlerts, !env.config.current.isRoadWeatherEnabled { ServerPausedNote() }
                SettingsExplainer([
                    "Перед перевалами Камчик и Тахтакарача и на равнинных участках трасс M39 и A373 приложение один раз скажет, если там снег, гололёд, туман или сильный ветер: «На перевале Камчик туман».",
                    "Фраза звучит за 20–40 км, по маршруту или по ходу движения на трассе, и никогда не перебивает предупреждение о камере.",
                    "Прогноз — Open-Meteo, обновляется раз в полчаса. Где вы находитесь, сервер не узнаёт: телефон скачивает погоду по всем точкам и решает сам.",
                ])
            } header: {
                Text("Дальняя дорога")
            } footer: {
                Text("Одна спокойная фраза и баннер о погоде на перевале впереди.")
            }

            Section {
                Picker("Баннеры в фоне", selection: $settings.backgroundAlerts) {
                    ForEach(BackgroundAlertMode.allCases) { Text($0.title).tag($0) }
                }
                Toggle("Итоги недели по воскресеньям", isOn: $settings.weeklyDigest)
                    .onChange(of: settings.weeklyDigest) { _, enabled in
                        if !enabled { env.notifications.cancelWeeklyDigest() }
                    }
                NotificationsOffNote()
            } header: {
                Text("Уведомления")
            }

            // Охват предупреждений — про работу приложения, не про вождение:
            // переехал сюда из «Итогов» (П5 плана 34).
            let tally = env.trip.alertRecall
            if let recall = tally.recall, tally.ours >= AppConfig.recallMinPassesToShow {
                Section {
                    Button {
                        showsRecall = true
                    } label: {
                        HStack {
                            Text("Камер названо заранее")
                                .foregroundStyle(Theme.textPrimary)
                            Spacer()
                            Text(String(format: String(localized: "%1$lld %% · %2$lld из %3$lld"),
                                        Int((recall * 100).rounded()), tally.warned, tally.ours))
                                .monospacedDigit()
                                .foregroundStyle(recall >= AppConfig.recallGoodShare ? Theme.success : Theme.warning)
                        }
                    }
                } header: {
                    Text("Как сработали предупреждения")
                } footer: {
                    Text("За всё время: о скольких камерах на вашей дороге приложение сказало дальше 80 метров.")
                }
            }
        }
        .settingsPage("Дополнительно")
        .sheet(isPresented: $showsRecall) { AlertRecallInfoSheet(tally: env.trip.alertRecall) }
    }
}

// MARK: - Скорость

struct SpeedSettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            Section {
                Toggle("Лимиты скорости", isOn: $settings.speedLimitsEnabled)
                if settings.speedLimitsEnabled {
                    Picker("Допуск превышения", selection: $settings.overspeedTolerance) {
                        Text("0 км/ч").tag(0.0)
                        Text("+5 км/ч").tag(5.0)
                        Text("+10 км/ч").tag(10.0)
                        Text("+15 км/ч").tag(15.0)
                        Text("+20 км/ч").tag(20.0)
                    }
                }
            } footer: {
                Text("Допуск — на сколько можно превысить, прежде чем приложение сочтёт это превышением.")
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .settingsPage("Скорость")
    }
}

// MARK: - Поездка

struct TripSettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            CarOnlyOfferSection()

            Section {
                Picker("Старт поездки", selection: $settings.tripStartMode) {
                    ForEach(TripStartMode.allCases) { Text($0.title).tag($0) }
                }
                .onChange(of: settings.tripStartMode) { _, mode in env.setTripStartMode(mode) }
                SettingsExplainer([
                    "«Только в машине» — поездка начинается при подключении к CarPlay или к магнитоле, выбранной ниже, и заканчивается при отключении. В такси не пишется.",
                    "«Умный» — поездка включается сама только в вашей машине (CarPlay или знакомая магнитола); в чужой сначала спросит «вы за рулём?».",
                    "«Авто» — сама, как только тронулись; если магнитола выбрана ниже, а её нет — сначала спросит. «Ручной» — только кнопкой, слежение за движением выключено совсем.",
                    "Уведомления о камерах без поездки приходят, только когда понятно, что вы едете на машине: дома, на стоянке и пешком — тишина.",
                    "Заезд по пути — магазин, заправка — новой поездкой не становится: это остановка внутри той же.",
                ])
            } footer: {
                Text("Когда поездка начинается сама.")
            }

            if settings.tripStartMode != .manual {
                CarLinkDevicesSection()
            }

            Section {
                NavigationLink {
                    FamilyShareSettingsPage()
                } label: {
                    LabeledContent("Близкие видят прибытие") {
                        Text(FamilyShareSettingsPage.summary(env.family.circle))
                            .lineLimit(1)
                    }
                }
            } footer: {
                Text("Время прибытия — тем, кто ждёт: у каждого своя ссылка.")
            }

            if env.showsCarLog(.workDriver) {
                Section {
                    Toggle("Работаю водителем", isOn: $settings.workDriverMode)
                        .onChange(of: settings.workDriverMode) { _, _ in env.refreshLearnedPlaces() }
                    SettingsExplainer([
                        "Для такси и доставки. Поездки собираются в смены — от первого рейса до простоя дольше часа; в «Итогах» появляются «Смены»: часы, километры, превышения, штрафы по замерам и топливо.",
                        "В смене нет подсказок «Домой» и «На работу», рейсы не учатся как дорога на работу и не меняют выученные Дом и Работу.",
                        "Голос о камерах — короткий, если режим оповещений «Авто».",
                        "Выключение режима прошлые поездки не трогает.",
                    ])
                } footer: {
                    Text("Такси, доставка: день — это смена, а не поездки.")
                }
            }

            // Автодневник — только при включённых «Машине и расходах» (CarLog).
            if env.showsCarLog(.journal) {
                Section {
                    // Машина, расход и цены переехали в раздел верхнего уровня
                    // (21.10); ссылка здесь — на релиз, чтобы привычный путь вёл туда.
                    NavigationLink {
                        EnergySettingsPage()
                    } label: {
                        LabeledContent("Машина и расходы") {
                            Text(EnergyText.shortTitle(settings.vehicleEnergy))
                        }
                    }
                    NavigationLink {
                        MaintenancePage()
                    } label: {
                        LabeledContent("Обслуживание") {
                            Text(MaintenanceText.summary(env.maintenance.states(),
                                                         hasOdometer: env.maintenance.odometerKm != nil))
                        }
                    }
                } footer: {
                    Text("Тип машины, расход и цены — теперь в разделе «Машина и расходы» в начале настроек.")
                }
            }

            FineCheckSection()

            Section {
                NavigationLink {
                    TripHistorySettingsPage()
                } label: {
                    LabeledContent("История поездок") {
                        Text(Formatting.decimal(Double(env.trip.storedTripCount), digits: 0))
                    }
                }
            } footer: {
                if env.showsCarLog(.export) {
                    Text("Выгрузить все поездки одним архивом или стереть историю.")
                } else {
                    Text("Сколько поездок хранится и как стереть историю.")
                }
            }

            Section {
                Toggle("Не гасить экран в поездке", isOn: $settings.keepScreenOn)
                    .onChange(of: settings.keepScreenOn) { _, keepOn in
                        if env.location.isTripActive {
                            UIApplication.shared.isIdleTimerDisabled = keepOn
                        }
                    }
            } header: {
                Text("Экран")
            } footer: {
                Text("Выключите — экран погаснет по таймеру iOS, а о камерах скажет голос.")
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .settingsPage("Поездка")
    }
}

// MARK: - Маршрут

struct RouteSettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            Section {
                Toggle("Голосовая навигация", isOn: $settings.turnByTurnVoice)
                Toggle("Варианты маршрута", isOn: $settings.routeAlternatives)
                Toggle("Следующая камера в панели", isOn: $settings.showNextCamera)
            } footer: {
                Text("Подсказки «через 300 м направо» и выбор из вариантов при построении.")
                    .fixedSize(horizontal: false, vertical: true)
            }

            Section {
                Toggle("Учитывать мои поездки", isOn: $settings.personalRoutes)
                    .disabled(!settings.routeAlternatives)
                SettingsExplainer([
                    "Варианты сравниваются с вашими поездками: «Знакомый» — путь, которым вы уже ездили, «Спокойнее» — без камер, где вы раньше превышали.",
                    "«Моя дорога» — домой и на работу тем путём, которым вы ездите каждый день, даже если сервер предложил другой. Время — по вашим поездкам в этот час.",
                    "Моя дорога и знакомый предлагаются первыми, если они ненамного дольше быстрого с учётом пробок.",
                    "Всё считается на телефоне и никуда не отправляется.",
                ])
            } footer: {
                Text("Метки «Моя дорога», «Знакомый» и «Спокойнее» на вариантах маршрута.")
            }

            // 33E: личный темп — только время прибытия, не выбор пути.
            Section {
                Toggle("Учитывать мою манеру езды", isOn: $settings.personalPace)
                    .onChange(of: settings.personalPace) { _, isOn in
                        if !isOn { env.personalPace.erase() }
                    }
                SettingsExplainer([
                    "Приложение сравнивает, за сколько вы проезжаете маршрут, со временем, которое считает навигатор, — только по свободной дороге, без пробок.",
                    "Город и трасса считаются отдельно; поправка — не больше 15 % и появляется после 50 км поездок.",
                    "Влияет только на время прибытия, не на выбор пути. Всё считается на телефоне и никуда не отправляется; выключение стирает расчёт.",
                ])
            } footer: {
                Text("Время прибытия — с поправкой на то, как быстро вы обычно едете.")
            }
        }
        .settingsPage("Маршрут")
    }
}

// MARK: - Карта

struct MapSettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            Section {
                Picker("Тема", selection: $settings.mapAppearance) {
                    ForEach(MapAppearance.allCases) { Text($0.title).tag($0) }
                }
            } footer: {
                Text("«Авто» — днём светлые панели и карта (тёмное на солнце бликует), ночью графитовые. Экран тревоги тёмный всегда.")
                    .fixedSize(horizontal: false, vertical: true)
            }

            Section {
                CursorStylePicker(selection: $settings.cursorStyle)
            } header: {
                Text("Значок на карте")
            } footer: {
                Text("Так вы выглядите на карте — на телефоне и в CarPlay. Значок поворачивается по ходу движения.")
                    .fixedSize(horizontal: false, vertical: true)
            }

            Section {
                Picker("Тип камер", selection: $settings.filter) {
                    ForEach(CameraFilter.allCases) { Text($0.title).tag($0) }
                }
                .pickerStyle(.segmented)
            } header: {
                Text("Камеры на карте")
            }

            Section {
                #if DEBUG && canImport(MapLibre)
                NavigationLink("Пилот дорог · черновик") { RoadPilotPreview() }
                #endif
                Toggle("Кнопки масштаба", isOn: $settings.mapZoomButtons)
                NavigationLink {
                    OfflineMapsView().settingsPage()
                } label: {
                    Text("Офлайн-карты")
                }
            }
        }
        .settingsPage("Карта")
    }
}

// MARK: - Мои места

struct PlacesSettingsPage: View {
    @Environment(AppEnvironment.self) private var env
    @State private var assignSlot: PlaceSlot?
    /// «Выбрать на карте» — тот же экран, что у «Моих мест» в баре.
    @State private var pickSlot: PlaceSlot?

    var body: some View {
        Form {
            Section {
                ForEach(PlaceSlot.allCases) { slot in
                    placeRow(slot)
                }
            } footer: {
                Text("Маршрут в один тап — кнопкой «Мои места» на карте или из «Поиска». Адрес можно найти словами или показать на карте.")
                    .fixedSize(horizontal: false, vertical: true)
            }
            // Срок работает через призрак: без «Время дороги на работу» он
            // ничего бы не дал.
            if hasWork, env.settings.commuteLearning {
                arrivalTargetSection
            }
        }
        .settingsPage("Мои места")
        .sheet(item: $assignSlot) { slot in
            SearchView(initialAssign: slot)
        }
        .fullScreenCover(item: $pickSlot) { slot in
            PlacePickerMap(slot: slot, start: .init(for: slot, env: env))
        }
    }

    /// Работа известна — заданная или выученная: срок без работы не к чему.
    private var hasWork: Bool {
        env.settings.place(for: .work) != nil || env.learnedPlaces.contains { $0.kind == .work }
    }

    /// «Быть на работе к 9:00» (8.6): запас в дороге вместо «как обычно».
    private var arrivalTargetSection: some View {
        let settings = env.settings
        let enabled = Binding<Bool>(
            get: { settings.workArrivalTarget != nil },
            set: { on in
                settings.workTargetAsked = true
                settings.workArrivalTarget = on
                    ? ArrivalTarget(minute: env.workTargetSuggestion ?? AppConfig.arrivalTargetDefaultMinute)
                    : nil
            })
        let time = Binding<Date>(
            get: {
                let minute = settings.workArrivalTarget?.minute ?? AppConfig.arrivalTargetDefaultMinute
                return Calendar.current.date(bySettingHour: minute / 60, minute: minute % 60, second: 0,
                                             of: Date()) ?? Date()
            },
            set: { settings.workArrivalTarget?.minute = Commute.minuteOfDay($0) })
        let saturday = Binding<Bool>(
            get: { settings.workArrivalTarget?.saturday ?? false },
            set: { settings.workArrivalTarget?.saturday = $0 })
        return Section {
            Toggle("Быть на работе к сроку", isOn: enabled)
            if settings.workArrivalTarget != nil {
                DatePicker("Срок", selection: time, displayedComponents: .hourAndMinute)
                Toggle("И по субботам", isOn: saturday)
            }
        } header: {
            Text("Работа")
        } footer: {
            Text("В дороге на работу будет видно, успеваете ли: «с запасом 9 мин» или «впритык». Без срока — только «как обычно», и никогда «опоздаете». Срок не уходит с телефона.")
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func placeRow(_ slot: PlaceSlot) -> some View {
        let place = env.settings.place(for: slot)
        return HStack(spacing: 12) {
            Image(systemName: slot.symbol)
                .foregroundStyle(place == nil ? Theme.textSecondary : Theme.accent)
                .frame(width: 24)
            VStack(alignment: .leading, spacing: 2) {
                Text(slot.name)
                if let place {
                    Text(place.title)
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textSecondary)
                        .lineLimit(1)
                }
            }
            Spacer()
            // Два пути вместо одного: раньше «Задать» вело только в поиск, а
            // дом без номера в OSM словами не находится («там выбор по карте
            // нет»).
            PlaceAssignMenu(onSearch: { assignSlot = slot }, onMap: { pickSlot = slot },
                            onCurrent: PlaceTitle.currentAssigner(slot, env: env)) {
                PlaceAssignLabel(isSet: place != nil)
            }
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            if place != nil {
                Button(role: .destructive) {
                    env.settings.setPlace(nil, for: slot)
                } label: {
                    Label("Удалить", systemImage: "trash")
                }
            }
        }
    }
}

// MARK: - Приложение учится

/// Что приложение выучивает само. Эти вещи меняют поведение молча (камера
/// перестала называться вслух, на экране появилась подсказка «Домой»),
/// поэтому им нужен и тумблер, и объяснение: необъяснённая догадка
/// читается как сбой.
struct LearningSettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            Section {
                Toggle("Умная тишина у знакомых камер", isOn: $settings.smartSilence)
                    .onChange(of: settings.smartSilence) { _, _ in
                        env.location.refreshFamiliarCameras()
                    }
                Toggle("Подсказка «Домой» и «На работу»", isOn: $settings.destinationSuggestions)
                    .onChange(of: settings.destinationSuggestions) { _, _ in
                        env.refreshLearnedPlaces()
                    }
                Toggle("Время дороги на работу", isOn: $settings.commuteLearning)
                    .onChange(of: settings.commuteLearning) { _, _ in
                        env.commuteLearningChanged()
                    }
                // «Выезжайте раньше»: только когда выгоднее выехать в другое
                // время или нужен срок — обычное «пора ехать» не шлём.
                Toggle("Когда выезжать на работу", isOn: Binding(
                    get: { settings.departureReminders },
                    set: { env.setDepartureReminders($0) }))
                // Выключенная настройка не должна оставлять данные лежать:
                // человек выключил подсказки — значит и списку мест на
                // диске взяться неоткуда.
                Toggle("Подсказки о треногах по памяти", isOn: $settings.tripodHints)
                    .onChange(of: settings.tripodHints) { _, enabled in
                        if enabled {
                            Task { await env.hotspots.refresh() }
                        } else {
                            env.hotspots.clear()
                            env.tripodMemory.clear()
                        }
                    }
                Toggle("Заранее о частых местах треног", isOn: $settings.tripodHabitVoice)
                    .disabled(!settings.tripodHints)
                Toggle("Где оставили машину", isOn: $settings.parkedCarHint)
                    .onChange(of: settings.parkedCarHint) { _, enabled in
                        if !enabled { env.location.forgetParkedCar() }
                    }
                SettingsExplainer([
                    "Камеру, которую вы проезжаете шесть и больше раз за месяц и ни разу с превышением, приложение перестаёт называть вслух. На карте у неё галочка, предупреждение остаётся.",
                    "Одно превышение — и она снова говорит. О передвижных радарах, треногах и ДТП голос звучит всегда.",
                    "Дом и работа определяются по распорядку: куда вы приезжаете вечером и куда утром буднего дня.",
                    "Время дороги дом–работа запоминается по участкам — из него получится прогноз «приеду в 9:12, как обычно». Только обычное время, не лучшее: гнать ради цифры незачем.",
                    "«Где оставили машину»: после поездки, когда вы отошли дальше 150 м, на карте появляются метка машины и строка с расстоянием и стрелкой. Точка забывается, когда вы вернулись к машине, начали поездку или прошло трое суток.",
                    "«Заранее о частых местах треног»: где разные водители в разные дни отмечали треногу в одно и то же время суток, голос один раз за поездку скажет «Здесь вечером часто стоит тренога». Это память о прошлом, а не отметка: стоит ли тренога сейчас, приложение не знает.",
                    "Где вы сами в два разных дня отметили треногу или ответили «стоит», на карте появляется серый ромб «здесь часто ставят треногу». Эта память только на телефоне, выключатель подсказок о треногах её стирает.",
                    "«Когда выезжать на работу» напоминает по будням, только если выехать в другое время выгоднее или нужно успеть к сроку «быть к».",
                    "Всё считается на телефоне и никуда не отправляется.",
                ])
            } footer: {
                Text("Выключенная настройка стирает и то, что приложение выучило.")
            }
        }
        .settingsPage("Приложение учится")
    }
}

// MARK: - Для опытных

/// Инженерные переключатели со всех разделов — одной страницей в конце настроек.
struct AdvancedSettingsPage: View {
    @Environment(AppEnvironment.self) private var env
    @State private var allTracks: ShareFilePayload?

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            Section {
                Toggle("Адаптивный GPS", isOn: $settings.adaptiveGPS)
                    .onChange(of: settings.adaptiveGPS) { _, _ in
                        // Иначе выключение в поездке залипало бы на последнем тире.
                        env.location.refreshLocationMode()
                    }
            } header: {
                Text("Батарея")
            } footer: {
                Text("Вдали от камер GPS бережёт батарею, у камеры работает в полную силу.")
            }

            Section {
                Toggle("Вождение 3D", isOn: $settings.drive3D)
            } header: {
                Text("Карта")
            } footer: {
                Text("Наклонная карта в поездке и маршрут во всю полосу — на телефоне и в машине.")
            }

            // 26.4: метаданные ведения CarPlay. Действует сразу — идущее
            // ведение в машине начинается заново (CarPlayGuidance).
            Section {
                Toggle("Манёвры на приборке и HUD", isOn: $settings.carPlayNavigationMetadata)
            } header: {
                Text(verbatim: "CarPlay")
            } footer: {
                Text("Стрелка поворота на приборной панели, если машина умеет. Ряд полос на экране CarPlay при этом скрыт.")
            }

            Section {
                Toggle("Подробный трек для регистратора", isOn: $settings.recordTimedTrack)
                    .onChange(of: settings.recordTimedTrack) { _, on in
                        env.trip.recordsTimedTrack = on
                    }
                // Выгрузка — часть автодневника (CarLog), запись трека — нет.
                let exports = env.showsCarLog(.export)
                if exports {
                    Button("Выгрузить все поездки (GPX)") {
                        if let url = TimedTrackStore.gpxFile(forAll: env.trip.history) {
                            allTracks = ShareFilePayload(url: url)
                        }
                    }
                    .disabled(env.trip.history.isEmpty)
                }
                SettingsExplainer([
                    "Точка каждую секунду со временем — чтобы видео с регистратора можно было поставить на карту. Хранится только на телефоне 30 дней.",
                ] + (exports ? [
                    "«Выгрузить все поездки» отдаёт один файл GPX: линии поездок последней недели и проезды камер за месяц.",
                ] : []))
            } header: {
                Text("Регистратор")
            } footer: {
                Text("Точка каждую секунду — чтобы положить видео регистратора на карту.")
            }
        }
        .settingsPage("Для опытных")
        .sheet(item: $allTracks) { payload in
            ActivityFileSheet(url: payload.url)
                .presentationDetents([.medium, .large])
        }
    }
}

// MARK: - Конфиденциальность

struct PrivacySettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            Section {
                Toggle("Помогать улучшать приложение", isOn: $settings.usageStatsEnabled)
            } footer: {
                Text("Раз в сутки — обезличенные числа: поездки, километры, оповещения. Без маршрутов и координат.")
                    .fixedSize(horizontal: false, vertical: true)
            }
            Section {
                Toggle("Приватный экран блокировки", isOn: $settings.lockScreenPrivate)
                    .onChange(of: settings.lockScreenPrivate) { _, _ in
                        env.lockScreenPrivacyChanged()
                    }
            } footer: {
                Text("На экране блокировки вместо «На работу» и «Домой» — «Дорога», а плашка поездки не называет цель.")
                    .fixedSize(horizontal: false, vertical: true)
            }
            Section {
                Toggle("Помогать с пробками", isOn: $settings.trafficContribution)
                if settings.trafficContribution, !env.config.current.isTrafficEnabled { ServerPausedNote() }
                SettingsExplainer([
                    "Во время поездки отправляем отрезки пути по километру: где и с какой скоростью ехала машина. Из них сервер считает пробки для всех.",
                    "Без устройства, без поездки и без времени суток. Начало и конец каждой поездки и всё ближе 300 м от дома и работы не уходят никогда.",
                    "На оповещения о камерах это не влияет.",
                ])
            } footer: {
                Text("Отрезки пути без устройства и времени — из них считаются пробки.")
            }
            Section {
                Link(destination: AppConfig.privacyPolicyURL) {
                    HStack {
                        Text("Политика конфиденциальности")
                            .foregroundStyle(Theme.textPrimary)
                        Spacer()
                        Image(systemName: "arrow.up.right")
                            .foregroundStyle(Theme.textTertiary)
                    }
                }
            } footer: {
                Text("Что уходит на сервер и что остаётся только на телефоне.")
            }
        }
        .settingsPage("Конфиденциальность")
    }
}

// MARK: - Помощь

/// Ответы на вопросы, которые чаще всего приходят в «Написать разработчику».
/// Каждый ответ ведёт к месту в приложении, где это решается, — а не
/// объясняет устройство: за рулём нужен путь, а не теория.
struct HelpSettingsPage: View {
    private struct Item {
        let icon: String
        let question: LocalizedStringKey
        let answer: LocalizedStringKey
    }
    private struct Group {
        let title: LocalizedStringKey
        let items: [Item]
    }

    /// По темам, с значком у вопроса: список из восьми одинаковых строк
    /// искали глазами сверху вниз; тема и значок дают найти ответ быстрее
    /// (снимок 12.10).
    private let groups: [Group] = [
        Group(title: "За рулём", items: [
            Item(icon: "speaker.slash.fill", question: "Почему приложение не сказало о камере?",
                 answer: "Проверьте звук — кнопка с динамиком на карте. О камерах, которые вы часто проезжаете без превышения, приложение молчит намеренно: на карте у них зелёная галочка (Настройки → Приложение учится). Скрытую камеру можно вернуть в Настройках → О приложении → База камер → Скрытые камеры. Если ничего не подошло — нажмите «Не предупредила» на карточке «Поездка сохранена» сразу после стопа или у этого проезда в Итогах, мы разберём случай."),
            // Вместе с Яндексом ездит большинство: маршрут у него, камеры у нас.
            // Ответ честный — что работает всегда и чего CarPlay может не дать.
            Item(icon: "square.2.layers.3d.top.filled", question: "Можно ли пользоваться вместе с Яндекс Навигатором?",
                 answer: "Да. Начните поездку в RadarMap (или она начнётся сама), затем откройте Яндекс. RadarMap предупреждает о камерах голосом поверх Яндекса и музыки — для этого нужен доступ к геопозиции «Всегда», и приложение нельзя закрывать смахиванием. В CarPlay на экране будет Яндекс: баннер о камере поверх Яндекса CarPlay показывает, только когда маршрут ведёт RadarMap. Когда ведёт Яндекс, о камере предупредит голос. Пробки и объезды — у того, кто ведёт маршрут."),
            // «19:40 arrival · 0.7 km» в машине (снимок 63): эту карточку
            // печатает CarPlay, и язык у неё — телефона, не приложения.
            Item(icon: "character.bubble", question: "Почему в CarPlay «arrival» и «km» не по-русски?",
                 answer: "Время прибытия и километры в карточке CarPlay печатает сама система — на языке iPhone (Настройки → Основные → Язык и регион), а не на языке RadarMap. Подсказки, баннеры и голос RadarMap — на языке приложения."),
            Item(icon: "questionmark.circle.fill", question: "Что значат полупрозрачные отметки с «?»",
                 answer: "Это отметки водителей, которые ещё никто не подтвердил. Приложение предупреждает и о них, но говорит, что это отметка водителей. Подтвердить или опровергнуть можно в карточке отметки или ответом на вопрос «радар ещё стоял?» после проезда."),
            Item(icon: "exclamationmark.triangle.fill", question: "Зачем отмечать треноги?",
                 answer: "С 30.10.2026 знак перед треногой не обязателен — поэтому отметки водителей важнее. Ответ «Стоит» или «Уже нет» после проезда держит отметку свежей для всех: на карте видно, когда её последний раз подтвердили."),
            Item(icon: "mappin.slash", question: "Камеры уже нет или она стоит не там",
                 answer: "Откройте карточку камеры и нажмите «Камеры больше нет» или «Стоит не там». Модератор проверит и поправит базу для всех. До проверки камера продолжает предупреждать — так безопаснее."),
            Item(icon: "wifi.slash", question: "Почему маршрут не строится без интернета?",
                 answer: "Маршрут считает наш сервер. Без связи карта скачанной области и предупреждения о камерах работают, а новый маршрут — нет."),
        ]),
        Group(title: "Телефон", items: [
            // Честно: фон при «При использовании» живёт до авто-стопа, и на сервер уходит перечень (40D).
            Item(icon: "location.fill", question: "Зачем доступ к геопозиции «Всегда»?",
                 answer: "Без него поездка не начнётся сама, пока приложение свёрнуто, и о камерах оно промолчит. Поездка, начатая на экране, звучит и в фоне — до первой долгой остановки; доступ «Всегда» снимает это ограничение. На сервер уходят запрос маршрута, ваши отметки и «Поделиться прибытием», а в поездке — обезличенные отрезки пути для пробок; их можно выключить: Настройки → Конфиденциальность → «Помогать с пробками»."),
            Item(icon: "battery.75percent", question: "Сколько тратится батареи?",
                 answer: "Вне поездки — почти ничего: приложение просыпается только у камер. В поездке GPS работает постоянно, но вдали от камер точность снижается сама (Настройки → Для опытных). Больше всего тратит экран: если смотреть на карту не нужно, погасите его — при доступе «Всегда» о камерах приложение предупредит голосом и с погашенным экраном."),
            Item(icon: "externaldrive.fill", question: "Как перенести поездки на новый телефон?",
                 answer: "Включите Настройки → Поездка → История поездок → «Хранить поездки: в iCloud» — на новом iPhone с тем же Apple ID история появится сама. Без iCloud — Настройки → О приложении → Мои данные → «Сохранить копию», затем на новом телефоне «Восстановить из файла». На наш сервер история не уходит ни так, ни так."),
        ]),
    ]

    var body: some View {
        Form {
            ForEach(Array(groups.enumerated()), id: \.offset) { _, group in
                Section {
                    ForEach(Array(group.items.enumerated()), id: \.offset) { _, item in
                        DisclosureGroup {
                            Text(item.answer)
                                .font(.rounded(15))
                                .foregroundStyle(Theme.textSecondary)
                                .fixedSize(horizontal: false, vertical: true)
                                .padding(.vertical, 4)
                        } label: {
                            HStack(spacing: 12) {
                                IconBadge(symbol: item.icon, tint: Theme.accent, size: 32)
                                Text(item.question)
                                    .font(.rounded(15, .semibold))
                                    .foregroundStyle(Theme.textPrimary)
                            }
                        }
                        .tint(Theme.accent)
                    }
                } header: {
                    Text(group.title)
                }
            }
            Section {
                Text("Не нашли ответа — напишите нам: Настройки → Написать разработчику.")
                    .font(.rounded(14))
                    .foregroundStyle(Theme.textSecondary)
            }
        }
        .settingsPage("Помощь")
    }
}

// MARK: - Мои данные

/// Резервная копия поездок и своих камер: сохранить файл и восстановить из
/// него (BackupSection — сама логика и тексты).
struct BackupSettingsPage: View {
    var body: some View {
        Form {
            BackupSection()
        }
        .settingsPage("Мои данные")
    }
}

// MARK: - Скрытые камеры

/// Камеры, которые человек скрыл у себя. Скрытая камера не только пропадает с
/// карты, но и МОЛЧИТ — поэтому список говорит об этом прямо и возвращает
/// камеру одним касанием. До него скрытие было необратимым.
struct HiddenCamerasPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        let cameras = env.cameras.hiddenCameras
        Form {
            Section {
                ForEach(cameras) { camera in
                    HStack(spacing: 12) {
                        CameraIcon(kind: camera.kind, side: 30)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(camera.displayTitle)
                                .font(.rounded(15, .semibold))
                                .foregroundStyle(Theme.textPrimary)
                                .lineLimit(2)
                            Text(camera.kind.displayName)
                                .font(.rounded(12))
                                .foregroundStyle(Theme.textSecondary)
                        }
                        Spacer(minLength: 8)
                        Button("Вернуть") { env.cameras.unhide(id: camera.id) }
                            .font(.rounded(15, .semibold))
                            .buttonStyle(.borderless)
                            .tapTarget()
                    }
                }
            } footer: {
                Text("Скрытая камера не показывается на карте и не предупреждает.")
            }
            if env.cameras.hiddenIDs.count > cameras.count || cameras.count > 1 {
                Section {
                    Button("Вернуть все") { env.cameras.unhideAll() }
                }
            }
        }
        .settingsPage("Скрытые камеры")
    }
}

// MARK: - База камер

struct DatabaseSettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        Form {
            Section {
                LabeledContent("Версия базы", value: "v\(env.cameras.dbVersion)")
                LabeledContent("Своих камер", value: "\(env.cameras.custom.count)")
                if !env.cameras.hiddenIDs.isEmpty {
                    NavigationLink {
                        HiddenCamerasPage()
                    } label: {
                        LabeledContent("Скрытые камеры", value: "\(env.cameras.hiddenIDs.count)")
                    }
                }
                Button {
                    Task { await env.sync.check(force: true) }
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Проверить обновления")
                            // Длинная причина на узком SE не помещалась в одну
                            // строку с заголовком — она под ним.
                            if env.sync.state == .failed { syncFailureView }
                        }
                        Spacer()
                        if env.sync.state != .failed { syncStatusView }
                    }
                }
                .disabled(env.sync.state == .checking || env.sync.state == .downloading)
            } footer: {
                if let date = env.sync.lastCheckDate {
                    Text("Последняя проверка: \(Formatting.dateAndClock(date))")
                }
            }
        }
        .settingsPage("База камер")
    }

    @ViewBuilder private var syncStatusView: some View {
        switch env.sync.state {
        case .checking, .downloading:
            ProgressView().controlSize(.small)
        case .upToDate:
            Label("Актуальна", systemImage: "checkmark.circle.fill")
                .font(.rounded(13)).foregroundStyle(Theme.success).labelStyle(.titleAndIcon)
        case .updated:
            Label("Обновлено", systemImage: "arrow.down.circle.fill")
                .font(.rounded(13)).foregroundStyle(Theme.accent).labelStyle(.titleAndIcon)
        case .failed:
            syncFailureView
        case .idle:
            EmptyView()
        }
    }

    /// Подпись, разбор, место — не «сеть»: своя причина и значок (S23).
    private var syncFailureView: some View {
        let failure = env.sync.failure ?? .network
        return Label { Text(verbatim: failure.message) } icon: { Image(systemName: failure.symbol) }
            .font(.rounded(13)).foregroundStyle(Theme.danger).labelStyle(.titleAndIcon)
            .fixedSize(horizontal: false, vertical: true)
    }
}

// MARK: - Язык

struct LanguageSettingsPage: View {
    @Environment(AppEnvironment.self) private var env
    @State private var showRestart = false

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            Section {
                Picker("Язык приложения", selection: $settings.appLanguage) {
                    ForEach(AppLanguage.allCases) { Text($0.title).tag($0) }
                }
                .pickerStyle(.inline)
                .labelsHidden()
                .onChange(of: settings.appLanguage) { _, _ in
                    showRestart = true
                }
            } footer: {
                Text("Язык применяется полностью после перезапуска приложения.")
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .settingsPage("Язык")
        .alert("Язык изменён", isPresented: $showRestart) {
            Button("OK", role: .cancel) { }
        } message: {
            Text("Перезапустите приложение, чтобы язык применился полностью.")
        }
    }
}

// MARK: - Портал штрафов

/// Госномер и кнопка на официальный портал (FineCheck, 12б.8). Номер — только
/// в буфер, не в адрес ссылки; рядом своя оценка с честной пометкой.
struct FineCheckSection: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.openURL) private var openURL
    @State private var copied = false
    /// «Мои штрафы» — пришедшие постановления (этап 17).
    @State private var showsFines = false

    var body: some View {
        @Bindable var settings = env.settings
        let plate = FineCheck.normalizedPlate(settings.licensePlate)
        let estimate = FineCheck.estimate(days: env.trip.days, now: Date())
        Section {
            TextField("Госномер, например 01 A 123 BC", text: $settings.licensePlate)
                .textInputAutocapitalization(.characters)
                .autocorrectionDisabled()
                .onSubmit {
                    if let plate { settings.licensePlate = FineCheck.displayPlate(plate) }
                }
            if !settings.licensePlate.isEmpty, plate == nil {
                Text("Не похоже на номер Узбекистана — проверьте буквы и цифры.")
                    .font(.footnote)
                    .foregroundStyle(Theme.warning)
            }
            Button {
                if let plate {
                    UIPasteboard.general.setItems(
                        [[UTType.plainText.identifier: FineCheck.displayPlate(plate)]],
                        options: [.localOnly: true,
                                  .expirationDate: Date().addingTimeInterval(AppConfig.fineCheckClipboardSeconds)])
                    copied = true
                }
                openURL(AppConfig.fineCheckPortalURL)
            } label: {
                // Название — что кнопка делает на деле: штрафы показывает портал, не приложение.
                Label {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Открыть портал штрафов")
                        Text(plate == nil ? String(localized: "Откроется в браузере")
                                          : String(localized: "Скопируем номер — вставьте его на портале"))
                            .font(.footnote)
                            .foregroundStyle(Theme.textSecondary)
                    }
                } icon: {
                    Image(systemName: "arrow.up.right.square")
                }
            }
            // Кнопка уводит из приложения в браузер — об этом говорится до
            // нажатия, а не после.
            .accessibilityHint(Text("Откроет портал госуслуг в браузере"))
            if copied {
                Text("Номер скопирован — вставьте его на портале.")
                    .font(.footnote)
                    .foregroundStyle(Theme.textSecondary)
            }
            LabeledContent("По нашим замерам за 30 дней") {
                Text(estimate > 0 ? Formatting.money(estimate) : String(localized: "без штрафов"))
                    .foregroundStyle(estimate > 0 ? Theme.danger : Theme.success)
            }
            Button {
                showsFines = true
            } label: {
                LabeledContent {
                    let unpaid = env.fines.fines.count { !$0.isPaid }
                    if unpaid > 0 {
                        Text(String(format: String(localized: "не оплачено: %lld"), unpaid))
                    }
                } label: {
                    Label("Мои штрафы", systemImage: "doc.text")
                }
            }
            .foregroundStyle(Theme.textPrimary)
            SettingsExplainer([
                "Приложение не узнаёт о штрафах само: кнопка копирует госномер и открывает официальный портал в браузере.",
                "Пришедший штраф внесите в «Мои штрафы» — сверим с поездкой и напомним о сроке.",
                "Номер машины хранится только на телефоне. Штрафы — тоже, а при включённом iCloud ещё и в вашем iCloud.",
            ])
        } header: {
            Text("Штрафы")
        } footer: {
            Text("Оценка, не постановление: пришёл ли штраф, знает только портал.")
        }
        .sheet(isPresented: $showsFines) { FinesScreen() }
    }
}

/// Уведомления запрещены в iOS — строка у тумблеров, которые без них молчат,
/// и кнопка в настройки iPhone. Тумблер включён, а баннер не приходит — без
/// этой строки это выглядело поломкой приложения (аудит 07.12).
struct NotificationsOffNote: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        if env.notifications.authorizationStatus == .denied {
            Button {
                guard let url = URL(string: UIApplication.openSettingsURLString) else { return }
                UIApplication.shared.open(url)
            } label: {
                HStack(spacing: 10) {
                    Image(systemName: "bell.slash.fill")
                        .foregroundStyle(Theme.warning)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Уведомления выключены в настройках iPhone")
                            .font(.rounded(15, .medium))
                            .foregroundStyle(Theme.textPrimary)
                        Text("Без них этих сообщений не будет. Открыть настройки")
                            .font(.rounded(12))
                            .foregroundStyle(Theme.accent)
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle(.row))
        }
    }
}

/// Функцию временно выключили на сервере (пульт): тумблер включён, а она
/// молчит. Без строки это читалось поломкой (аудит 07.12). Камер не касается
/// никогда — их пульт выключить не может.
struct ServerPausedNote: View {
    var body: some View {
        Label {
            Text("Временно выключено на сервере — включится само")
                .font(.rounded(12))
                .foregroundStyle(Theme.textSecondary)
        } icon: {
            Image(systemName: "pause.circle.fill")
                .foregroundStyle(Theme.warning)
        }
    }
}
