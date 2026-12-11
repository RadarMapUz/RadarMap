//
//  RadarMapApp.swift
//  RadarMap
//
//  Created by Zafarbek Polvonboev on 14/07/26.
//

import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

@main
struct RadarMapApp: App {
    @State private var env = AppEnvironment.shared

    init() {
        #if canImport(UIKit)
        Self.configureNavigationBar()
        #endif
        #if DEBUG
        // Сторож подвисаний main (см. HitchWatch): каждый дебаг-прогон сам
        // ловит фризы дольше 250 мс и пишет их фолтом в лог.
        HitchWatch.start()
        #endif
    }

    #if canImport(UIKit)
    /// Навигационная панель всех вложенных страниц и форм повторяет фон
    /// `Theme.background` без серой плашки и без полосы-разделителя снизу.
    private static func configureNavigationBar() {
        let appearance = UINavigationBarAppearance()
        appearance.configureWithOpaqueBackground()
        appearance.backgroundColor = Theme.backgroundUIColor
        appearance.shadowColor = .clear
        appearance.shadowImage = UIImage()
        let bar = UINavigationBar.appearance()
        bar.standardAppearance = appearance
        bar.compactAppearance = appearance
        bar.scrollEdgeAppearance = appearance
        bar.compactScrollEdgeAppearance = appearance
    }
    #endif

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(env)
                // Тема: днём светлая, ночью тёмная — по настройке подложки
                // (env.interfaceIsDaylight). Двумя модификаторами намеренно:
                // preferredColorScheme просит систему об окне нужной темы
                // (статус-бар), а environment ЗАДАЁТ схему нашему дереву —
                // адаптивные токены Theme, материалы и стекло берут её оттуда.
                // Одного первого мало: если вид приложения переопределён в
                // настройках iOS, окно осталось бы в чужой теме.
                .preferredColorScheme(env.interfaceIsDaylight ? .light : .dark)
                .environment(\.colorScheme, env.interfaceIsDaylight ? .light : .dark)
                .tint(Theme.accent)
        }
        // Пробки на виджет «На работу» за 30 мин до выезда (12б.2):
        // система будит приложение в фоне по заявке из AppEnvironment.
        .backgroundTask(.appRefresh(AppConfig.commuteRefreshTaskID)) {
            await AppEnvironment.shared.commuteBackgroundRefresh()
        }
    }
}
