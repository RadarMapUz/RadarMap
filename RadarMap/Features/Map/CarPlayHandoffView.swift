//
//  CarPlayHandoffView.swift
//  RadarMap
//
//  Экран телефона, пока едет CarPlay: чёрный фон вместо живой карты.
//
//  Пока водитель смотрит на экран машины, телефон зря рисовал карту со
//  всеми маркерами — тот же дорогой рендер, только в держателе и без
//  зрителя. Картинка в машину стримится с телефона, так что карта на двух
//  экранах — двойной нагрев ровно там, где солнце. Так делают все большие
//  навигаторы: телефон показывает заставку, машина — карту.
//
//  Чёрный фон — осознанно (OLED не светит чёрным), и поэтому тема здесь
//  ЗАКРЕПЛЕНА тёмной: до 12.10 фон был чёрным, а цвета брались из темы
//  приложения, днём светлой, — тёмно-синий заголовок на чёрном и серая
//  кнопка на сером, которую не прочесть («сделай нормально», владелец).
//  Шапка — строкой, без большого круга по центру. Значок — машина на связи,
//  а не две машины с восклицательным знаком: тот читался как «авария».
//
//  Карточка состояния — для взгляда мельком и для пассажира: прибытие по
//  маршруту, ближайшая камера, время и путь в поездке — каждое число с
//  подписью («33:35 · 0 м» без подписи было загадкой). Пер-тиковые числа —
//  в отдельных листьях и только на экране: в кармане фиксы их не будят.
//
//  Кнопка возврата — для пассажира: настройки, поиск и Итоги живут на
//  телефоне. Выбор действует до отключения CarPlay.
//

import SwiftUI

struct CarPlayHandoffView: View {
    @Environment(AppEnvironment.self) private var env
    /// «Открыть карту на телефоне» — до конца сессии CarPlay (сбрасывает RootView).
    var onShowMap: () -> Void

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea() // lint:allow экран передачи в машину

            VStack(spacing: 0) {
                Spacer()

                HStack(spacing: Theme.Space.inset) {
                    Image(systemName: "car.front.waves.up.fill")
                        .font(.dense(24, .semibold))
                        .foregroundStyle(Theme.accent)
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: Theme.Space.tight) {
                        Text("Едем в CarPlay")
                            .font(.dense(24, .bold))
                            .foregroundStyle(Theme.textPrimary)
                        Text("Карта и предупреждения — на экране машины.\nТелефон отдыхает и не греется.")
                            .font(.dense(15))
                            .foregroundStyle(Theme.textSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 0)
                }
                .frame(maxWidth: 340)
                .accessibilityElement(children: .combine)

                HandoffStatus()
                    .padding(.top, Theme.Space.section)

                Spacer()

                SecondaryButton(title: "Открыть карту на телефоне", systemImage: "iphone", action: onShowMap)
                    .frame(maxWidth: 340)
                    .padding(.bottom, Theme.Space.section)
            }
            .padding(.horizontal, Theme.Space.section)
        }
        // Тёмная тема — у самой поверхности: фон чёрный всегда.
        .environment(\.colorScheme, .dark)
        // Экран передачи обязан ДАВАТЬ телефону гаснуть: дисплей — крупнейший
        // потребитель, и прибитый чёрный экран за «телефон отдыхает» — обман.
        // Возврат на карту при живой поездке возвращает прежнее правило.
        .onAppear { UIApplication.shared.isIdleTimerDisabled = false }
        .onDisappear {
            UIApplication.shared.isIdleTimerDisabled =
                env.location.isTripActive && env.settings.keepScreenOn
        }
    }
}

/// Карточка состояния поездки: прибытие, камера, время и путь.
private struct HandoffStatus: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        VStack(spacing: 0) {
            if env.location.isTripActive {
                if env.route.isActive {
                    HandoffArrival()
                    divider
                }
                HandoffCamera()
                divider
                if let started = env.trip.startedAt {
                    HStack(spacing: RowMetrics.gap) {
                        IconBadge(symbol: "clock.fill", tint: Theme.textSecondary, size: RowMetrics.badge)
                        Text("В пути")
                            .font(.dense(15, .semibold))
                            .foregroundStyle(Theme.textSecondary)
                        // Минутами: секундомер «16:17» рядом с «Прибытие 19:26»
                        // читался временем суток (поездка 18.12).
                        TimelineView(.periodic(from: started, by: 60)) { context in
                            Text(Formatting.duration(max(60, context.date.timeIntervalSince(started))))
                                .font(.dense(15, .semibold).monospacedDigit())
                                .foregroundStyle(Theme.textPrimary)
                        }
                        Text(verbatim: "·").foregroundStyle(Theme.textTertiary)
                        HandoffDistance()
                        Spacer(minLength: 0)
                    }
                    .padding(.horizontal, RowMetrics.horizontal)
                    .padding(.vertical, RowMetrics.vertical)
                    .frame(minHeight: Theme.controlSize)
                }
            } else {
                RowContent(symbol: "car.fill", title: env.settings.tripStartMode.usesMotion
                               ? String(localized: "Поездка начнётся сама, когда тронетесь")
                               : String(localized: "Начните поездку кнопкой на экране машины"),
                           titleWeight: .regular)
                    .padding(.horizontal, RowMetrics.horizontal)
                    .padding(.vertical, RowMetrics.vertical)
                    .frame(minHeight: Theme.controlSize)
            }
        }
        .frame(maxWidth: 340)
        .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
    }

    private var divider: some View {
        Rectangle().fill(Theme.stroke).frame(height: 1).padding(.leading, RowMetrics.dividerLeading)
    }
}

/// Прибытие по маршруту — главное в карточке, отдельным листом: оценка
/// меняется с каждым фиксом.
private struct HandoffArrival: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        if scenePhase != .background {
            HStack(alignment: .firstTextBaseline, spacing: Theme.Space.inset) {
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    Text(verbatim: env.route.destinationName.isEmpty
                         ? String(localized: "Прибытие")
                         : String(format: String(localized: "Прибытие · %@"), env.route.destinationName))
                        .font(.dense(12, .regular))
                        .foregroundStyle(Theme.textSecondary)
                        .lineLimit(1)
                    Text(verbatim: env.route.arrivalText)
                        .font(.dense(38, .bold).monospacedDigit())
                        .foregroundStyle(Theme.textPrimary)
                }
                Spacer(minLength: 0)
                Text(verbatim: [Formatting.duration(env.route.remainingTime),
                                Formatting.distance(env.route.remainingDistance)]
                    .joined(separator: " · "))
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .padding(.horizontal, RowMetrics.horizontal)
            .padding(.vertical, RowMetrics.vertical)
            .accessibilityElement(children: .combine)
        }
    }
}

/// Ближайшая камера — то же правило, что у дока в машине
/// (`carPlayNearestCameraMeters`).
private struct HandoffCamera: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        // Фаза — первой (аудит 05.11, №13): в кармане ближайшая камера и
        // расстояние не читаются вовсе, и фикс этот лист не будит.
        if scenePhase == .background {
            Color.clear.frame(height: 0)
        } else if let camera = env.location.displayNearestCamera,
                  let distance = env.location.displayDistanceToNearest,
                  distance <= AppConfig.carPlayNearestCameraMeters {
            // Отметка погасла по времени без нового фикса — значок перекрасится.
            let _ = env.cameras.liveLookRevision
            RowContent(symbol: camera.kind.symbolName,
                       tone: .red,
                       cameraActive: camera.isActiveLiveMark(now: Date()),
                       title: String(format: String(localized: "%1$@ через %2$@"),
                                     camera.kind.shortName, Formatting.distance(distance)),
                       caption: String(localized: "Голос предупредит заранее"))
                .padding(.horizontal, RowMetrics.horizontal)
                .padding(.vertical, RowMetrics.vertical)
                .frame(minHeight: Theme.controlSize)
                .liveNumber()
        } else {
            RowContent(symbol: "checkmark.shield.fill", title: String(localized: "Камер рядом нет"))
                .padding(.horizontal, RowMetrics.horizontal)
                .padding(.vertical, RowMetrics.vertical)
                .frame(minHeight: Theme.controlSize)
        }
    }
}

/// Пробег поездки — отдельным листом. Он читает километраж, который пишется
/// каждым фиксом; в корне экрана это пересобирало весь экран передачи на
/// каждом фиксе всю CarPlay-поездку, в том числе с телефоном в кармане
/// (аудит 11.10). В фоне лист пуст — фиксы его не будят.
private struct HandoffDistance: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        if scenePhase != .background {
            Text(Formatting.distance(env.trip.distanceMeters))
                .font(.dense(15, .semibold).monospacedDigit())
                .foregroundStyle(Theme.textSecondary)
                .liveNumber()
        }
    }
}
