//
//  CarPlayStatusChips.swift
//  RadarMap
//
//  Честные плашки состояния на экране машины.
//
//  До этого CarPlay сообщал ровно об одном состоянии — о жаре. Ни «нет сети»,
//  ни объявления пульта в машине не показывались вообще: карта становилась
//  серой, приложение молчало, и водителю оставалось решать, что сломалось.
//  На телефоне такие плашки есть с самого начала, и разница между
//  «приложение сломалось» и «карта не грузится, но я предупреждаю» стоит
//  ровно одной строки текста.
//
//  Порядок жёсткий и осмысленный: сверху то, что отнимает у водителя защиту
//  (нет разрешения), ниже то, что портит картинку (нет сети), ниже то, что
//  экономит ресурс (жара). Объявления владельца поверх карты машины нет
//  (docs/design_language.md, 4.3): за рулём его не дочитать, а место —
//  дороге; оно остаётся на телефоне. Больше двух плашек разом не
//  показываем: экран машины — не лента.
//

import SwiftUI

struct CarPlayStatusChips: View {
    @Environment(AppEnvironment.self) private var env
    /// Ведение на паузе «Нет сигнала GPS» (iOS 27): то же говорит карточка
    /// манёвра системы — плашку не дублируем (CarPlayGuidancePause).
    var systemLocating = false

    var body: some View {
        // Только две верхние по важности: третья уже не читается за рулём.
        let shown = chips.prefix(2)
        if !shown.isEmpty {
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                ForEach(shown) { chip in
                    CarPlayStatusChip(chip: chip)
                }
            }
            .padding(.top, Theme.Space.gap)
            .transition(.move(edge: .top).combined(with: .opacity))
            .motionAnimation(.easeOut(duration: 0.3), value: shown.map(\.id))
        }
    }

    private var chips: [CarPlayChip] {
        var result: [CarPlayChip] = []
        // Без разрешения экран машины мёртв целиком — это важнее всего
        // остального вместе взятого.
        if !env.location.isAuthorized {
            // Коротко и действием: за рулём читают глиф и два-три слова,
            // длинная фраза на узком экране обрезалась на самом важном.
            result.append(CarPlayChip(id: "auth", symbol: Icon.noLocationAccess,
                                      tint: Theme.danger,
                                      text: String(localized: "Нет доступа к геопозиции")))
        } else if !env.location.isAlwaysAuthorized {
            // «При использовании»: наш экран жив, но стоит открыть в машине
            // другое приложение при заблокированном телефоне — фиксы встанут,
            // и голос замолчит. Молчать о такой деградации нельзя.
            result.append(CarPlayChip(id: "whenInUse", symbol: "location.circle",
                                      tint: Theme.warning,
                                      text: String(localized: "Нет доступа «Всегда»")))
        }
        // Нет фиксов: камеры молчат не потому, что их нет. До 21.10 это
        // говорила ячейка камеры в доке; камера из дока ушла (CarPlayCameraCue) —
        // состояние переехало сюда, к остальным «о чём водитель обязан знать».
        if env.location.isAuthorized,
           CarPlayGuidancePause.showsGPSChip(signalStale: env.location.isSignalStale,
                                             systemLocating: systemLocating) {
            result.append(CarPlayChip(id: "gps", symbol: Icon.noGPSSignal,
                                      tint: Theme.warning,
                                      text: String(localized: "Нет сигнала GPS")))
        }
        // Тайлы карты требуют сети, база камер — нет. Сказать об этом обязаны:
        // серая карта без объяснения читается как сломанное приложение.
        if !env.network.isOnline {
            result.append(CarPlayChip(id: "offline", symbol: "wifi.slash",
                                      tint: Theme.warning,
                                      text: String(localized: "Нет сети — камеры работают")))
        } else if env.network.isTileServerDown {
            // Связь есть, сервер карты лёг (S22): «нет сети» было бы неправдой.
            result.append(CarPlayChip(id: "offline", symbol: "server.rack",
                                      tint: Theme.warning,
                                      text: String(localized: "Карта не отвечает — камеры работают")))
        }
        // Жара или мало заряда (автоэконом, 12.3): бюджеты уже урезаны
        // (маркеры, наклон, кадры) — но молча. Причина своя у каждой.
        switch env.thermal.reason {
        case .heat?:
            result.append(CarPlayChip(id: "thermal", symbol: "thermometer.sun.fill",
                                      tint: Theme.warning,
                                      text: String(localized: "Жарко — экран проще")))
        case .battery?:
            result.append(CarPlayChip(id: "thermal", symbol: "battery.25percent",
                                      tint: Theme.warning,
                                      text: String(localized: "Мало заряда — экран проще")))
        case nil:
            break
        }
        return result
    }
}

/// Одна плашка. Значение — чтобы список можно было сравнивать и анимировать.
struct CarPlayChip: Identifiable, Equatable {
    let id: String
    let symbol: String
    let tint: Color
    let text: String
}

/// Внешний вид плашки — один на все состояния: за рулём разный вид у
/// однотипных сообщений заставляет читать каждое заново.
struct CarPlayStatusChip: View {
    let chip: CarPlayChip

    var body: some View {
        // Глиф на пункт крупнее и жирнее текста: так он читается пиктограммой,
        // а не первой буквой фразы.
        Label {
            Text(chip.text)
                .font(.dense(15, .semibold))
        } icon: {
            Image(systemName: chip.symbol)
                .font(.dense(15, .bold))
        }
        .foregroundStyle(chip.tint)
        .lineLimit(2)
        .fixedSize(horizontal: false, vertical: true)
        .padding(.horizontal, Theme.Space.inset)
        .padding(.vertical, Theme.Space.gap)
        // Подложка — общая для нашего слоя в машине (carPanel): плашка, док и
        // круг скорости — одна семья. Тон несут глиф и текст.
        .carPanel(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
    }
}
