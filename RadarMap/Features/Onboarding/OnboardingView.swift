//
//  OnboardingView.swift
//  RadarMap
//
//  Первый запуск — четыре экрана: что умеет приложение (B1), разрешения по
//  шагам (B2: подсказка перед каждым окном iOS, путь через Настройки, если
//  окна больше не будет), «Как вы ездите?» (OnboardingDriverPage.swift) и два
//  выбора (B3, OnboardingSetup.swift). На каждой странице одна жёлтая кнопка.
//
//  Подписи — `LocalizedStringKey` и `\.locale`: выбранный здесь язык виден
//  сразу, без перезапуска, поэтому `String(localized:)` тут не годится.
//

import SwiftUI
import CoreLocation
import CoreMotion
import UIKit
import UserNotifications

struct OnboardingView: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let onFinish: () -> Void

    @State private var page = Self.startPage
    private let permissionsIndex = 1
    private let driverIndex = 2
    private let lastPage = Self.lastPageIndex
    private static let lastPageIndex = 3
    /// «Как вы ездите?» отвечено на этом показе (до ответа галки нет).
    @State private var driverAnswered = false

    private typealias Step = OnboardingPermissions.Step
    /// Окно iOS открыто: кнопки ждут ответа.
    @State private var asking = false
    /// Шаги, отложенные «Позже» или «Продолжить без фона».
    @State private var skipped: Set<Step> = []
    /// Для ожидания окон геолокации: `scenePhase` из захваченной вью устарел бы.
    @State private var isActive = true
    @State private var lastInactive = Date.distantPast
    @State private var rowsShown = false
    @Namespace private var languageCapsule

    /// DEBUG `-onboardingPage N` — открыть страницу на снимок.
    private static var startPage: Int {
        #if DEBUG
        let args = ProcessInfo.processInfo.arguments
        if let i = args.firstIndex(of: "-onboardingPage"), i + 1 < args.count, let n = Int(args[i + 1]) {
            return max(0, min(lastPageIndex, n))
        }
        #endif
        return 0
    }

    @Environment(\.dynamicTypeSize) private var typeSize
    /// Размер экрана онбординга: низкий (SE) ужимает картинку.
    @State private var screen: CGSize = .zero
    private var isCompactHeight: Bool { screen.height > 0 && screen.height < 700 }

    var body: some View {
        ZStack {
            Theme.background.ignoresSafeArea()

            VStack(spacing: 0) {
                TabView(selection: $page) {
                    welcomePage.tag(0)
                    permissionsPage.tag(1)
                    scrollingPage {
                        OnboardingDriverPage(playing: page == driverIndex, answered: $driverAnswered)
                    }
                    .tag(2)
                    scrollingPage { OnboardingSetupPage(playing: page == lastPage) }.tag(3)
                }
                .tabViewStyle(.page(indexDisplayMode: .never))
                // Прокручиваемая страница не рисуется под точками и кнопкой:
                // на SE с крупным шрифтом нижняя строка ложилась на точки (12в F1).
                .clipped()
                .motionAnimation(Motion.standard, value: page)

                pageDots
                    .padding(.top, Theme.Space.inset)
                    .padding(.bottom, Theme.Space.edge)

                bottomActions
                    .padding(.horizontal, Theme.Space.edge)
                    .padding(.bottom, Theme.Space.gap)

                Color.clear.frame(height: 12)
            }
        }
        .onGeometryChange(for: CGSize.self) { $0.size } action: { screen = $0 }
        // Подписи — выбранным языком сразу: остальное приложение перейдёт на
        // него при следующем запуске.
        .environment(\.locale, Locale(identifier: env.settings.appLanguage.mapCode))
        .task {
            // «Всегда» просим своим шагом (B2b): окно повышения держит
            // LocationService.holdsAlwaysPrompt с самого запуска.
            await refreshPermissions()
            withMotion(.easeOut(duration: 0.45).delay(0.15)) { rowsShown = true }
        }
        // Вернулись из Настроек iOS: кнопка должна сразу показать новое состояние.
        .onChange(of: scenePhase) { _, phase in
            isActive = phase == .active
            if phase == .active {
                Task { await refreshPermissions() }
            } else {
                lastInactive = Date()
            }
        }
        .overlay(alignment: .topTrailing) {
            if page == 0 {
                VStack(alignment: .trailing, spacing: Theme.Space.tight) {
                    languageSwitch
                    if languageChanged {
                        Text("Полностью — после перезапуска")
                            .font(.ui(12))
                            .foregroundStyle(Theme.textSecondary)
                            .multilineTextAlignment(.trailing)
                            .frame(maxWidth: 180, alignment: .trailing)
                    }
                }
                .padding(.top, Theme.Space.gap)
                .padding(.trailing, Theme.Space.edge)
                .transition(.opacity)
            }
        }
        .sensoryFeedback(.success, trigger: grantedCount) { old, new in new > old }
    }

    /// Язык сменили здесь: подписи уже на нём, остальное — после перезапуска.
    private var languageChanged: Bool {
        Bundle.main.preferredLocalizations.first != env.settings.appLanguage.mapCode
    }

    private func finish() {
        env.location.holdsAlwaysPrompt = false
        onFinish()
    }

    private func refreshPermissions() async {
        env.motion.refreshAuthorization()
        await env.notifications.refreshStatus()
    }

    // MARK: - Окна iOS по шагам

    private var step: Step {
        OnboardingPermissions.step(location: env.location.accessStep,
                                   whenInUse: env.location.authorizationStatus == .authorizedWhenInUse,
                                   notificationsAsked: env.notifications.authorizationStatus != .notDetermined,
                                   motionPending: motionPending, skipped: skipped)
    }

    /// Подсказка прочитана — показать окно iOS этого шага и дождаться ответа.
    private func ask(_ step: Step) async {
        guard !asking else { return }
        asking = true
        switch step {
        case .location, .always:
            env.location.takeAccessStep()
            await waitForLocationDialogs()
        case .notifications:
            _ = await env.notifications.requestAuthorizationResult()
        case .motion:
            await env.motion.requestAuthorizationResult()
        case .settings, .done:
            break
        }
        asking = false
        await advanceIfDone()
    }

    /// «Позже» и «Продолжить без фона»: отказ в одном шаге не останавливает
    /// следующий. Без геопозиции нечего повышать до «Всегда».
    private func skip(_ step: Step) {
        withMotion(Motion.standard) {
            skipped.insert(step)
            if step == .location { skipped.insert(.always) }
        }
        // «Позже» про геопозицию — и про «Всегда»: само после «Открыть карту»
        // окно не всплывёт, только с баннера на карте.
        if step == .location || step == .always { env.location.deferAlwaysPrompt() }
        Task { await advanceIfDone() }
    }

    private func advanceIfDone() async {
        guard step == .done, page == permissionsIndex else { return }
        do {
            try await Task.sleep(for: .milliseconds(650))
        } catch {
            return
        }
        if page == permissionsIndex { go(to: driverIndex) }
    }

    /// У окон геолокации нет ответа «закрыто». Закрытыми считаем их, когда
    /// приложение снова активно секунду подряд; 2 минуты — предел на забытое
    /// окно. Окно, которое iOS не показала, — та же секунда ожидания.
    private func waitForLocationDialogs() async {
        let start = Date()
        lastInactive = start
        while Date().timeIntervalSince(start) < 120 {
            do {
                try await Task.sleep(for: .milliseconds(250))
            } catch {
                return
            }
            if isActive, Date().timeIntervalSince(lastInactive) >= 1 { return }
        }
    }

    // MARK: - Кнопки внизу

    private var motionRelevant: Bool { MotionService.isAvailable && env.settings.tripStartMode.usesMotion }
    private var motionPending: Bool { motionRelevant && env.motion.authorizationStatus == .notDetermined }

    @ViewBuilder private var bottomActions: some View {
        switch page {
        case 0:
            PrimaryButton(title: "Продолжить", systemImage: "chevron.right") { go(to: 1) }
        case permissionsIndex:
            permissionActions(step)
        case driverIndex:
            driverActions
        default:
            PrimaryButton(title: "Открыть карту", systemImage: "checkmark") { finish() }
        }
    }

    @ViewBuilder private func permissionActions(_ step: Step) -> some View {
        VStack(spacing: Theme.Space.gap) {
            switch step {
            case .location, .always, .notifications, .motion:
                PrimaryButton(title: "Продолжить", systemImage: "chevron.right") {
                    Task { await ask(step) }
                }
                .disabled(asking)
                QuietButton(title: "Позже") { skip(step) }
                    .disabled(asking)
            case .settings(let reason):
                PrimaryButton(title: "Открыть Настройки", systemImage: "gearshape.fill") { openSystemSettings() }
                QuietButton(title: reason == .whenInUse ? "Продолжить без фона" : "Продолжить без оповещений") {
                    skip(step)
                }
            case .done:
                PrimaryButton(title: "Далее", systemImage: "chevron.right") { go(to: driverIndex) }
            }
        }
        .typeDensity(isCompactHeight ? .dense : .reading)
    }

    /// «Далее» — после ответа; «Пропустить» — оставить как есть (по умолчанию «Для себя»).
    private var driverActions: some View {
        VStack(spacing: Theme.Space.gap) {
            PrimaryButton(title: "Далее", systemImage: "chevron.right") { go(to: lastPage) }
                .disabled(!driverAnswered && !env.settings.workDriverMode)
            // «Пропустить» ничего не пишет: режим, вернувшийся из iCloud, не трогаем.
            QuietButton(title: "Пропустить") { go(to: lastPage) }
        }
        .typeDensity(isCompactHeight ? .dense : .reading)
    }

    private func go(to index: Int) {
        withMotion(Motion.standard) { page = index }
    }

    private func openSystemSettings() {
        guard let url = URL(string: UIApplication.openSettingsURLString) else { return }
        UIApplication.shared.open(url)
    }

    // MARK: - Экран 1

    private var languageSwitch: some View {
        HStack(spacing: Theme.Space.tight) {
            languageButton(.ru, "RU")
            languageButton(.uz, "UZ")
        }
        .padding(Theme.Space.tight)
        .background(Theme.quietFill, in: Capsule())  // lint:allow чип выбора
        .sensoryFeedback(.selection, trigger: env.settings.appLanguage)
    }

    private func languageButton(_ language: AppLanguage, _ title: String) -> some View {
        let isOn = env.settings.appLanguage.mapCode == language.mapCode
        return Button {
            withMotion(Motion.standard) { env.settings.appLanguage = language }
        } label: {
            Text(verbatim: title)
                .font(.dense(12, .bold))
                .foregroundStyle(isOn ? Theme.textPrimary : Theme.textSecondary)
                .frame(width: 44, height: 36)
                .background {
                    if isOn {
                        Capsule().fill(Theme.surface).matchedGeometryEffect(id: "on", in: languageCapsule)
                    }
                }
                .tapTarget()
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(Text(verbatim: language.title))
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }

    private var welcomePage: some View {
        scrollingPage {
            VStack(alignment: .leading, spacing: 0) {
                // Под переключателем языка — его подпись: сцена ниже, чтобы не наезжать.
                Spacer(minLength: languageChanged ? Theme.controlSize + Theme.Space.section + Theme.Space.tight
                                                  : Theme.controlSize + Theme.Space.gap)
                CompactScene(scale: isCompactHeight ? 0.68 : 1) {
                    OnboardingRoadScene(playing: page == 0)
                }
                .padding(.horizontal, Theme.Space.edge)
                .padding(.bottom, isCompactHeight ? Theme.Space.edge : Theme.Space.section)
                Text("Предупредит о камере заранее")
                    .font(.ui(24, .bold))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, Theme.Space.section)
                    .padding(.bottom, Theme.Space.edge)
                // По режиму по умолчанию («При превышении»): заранее — панель и
                // вибрация, голос — при превышении и о внезапном радаре. Старт
                // поездки — на третьем экране, там же оговорка про чужую машину.
                VStack(spacing: Theme.Space.gap) {
                    row(0, "iphone.radiowaves.left.and.right", "Покажет камеру и дрогнет заранее")
                    row(1, "speaker.wave.2.fill", "Голосом — при превышении и о внезапном радаре")
                    row(2, "moon.fill", "С погашенным экраном — если дать геопозицию «Всегда»")
                }
                .padding(.horizontal, Theme.Space.section)
                Spacer(minLength: Theme.Space.gap)
            }
        }
    }

    /// Строки входят по очереди: взгляд идёт сверху вниз вслед за ними.
    private func row(_ index: Int, _ icon: String, _ text: LocalizedStringKey, tone: IconTone? = nil) -> some View {
        HStack(spacing: Theme.Space.inset) {
            IconBadge(symbol: icon, size: RowMetrics.badge, tone: tone)
            Text(text)
                .font(.ui(15))
                .foregroundStyle(Theme.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .opacity(rowsShown ? 1 : 0)
        .offset(y: rowsShown || reduceMotion ? 0 : 10)
        .motionAnimation(.easeOut(duration: 0.45).delay(0.2 + Double(index) * 0.12), value: rowsShown)
    }

    // MARK: - Экран 2: разрешения по шагам

    private var permissionsPage: some View {
        scrollingPage {
            OnboardingPermissionStep(step: step, motionRelevant: motionRelevant,
                                     compact: isCompactHeight, summary: summary)
                .id(step)
                .transition(.opacity)
                .motionAnimation(Motion.standard, value: step)
        }
    }

    /// Итог, когда всё решено: что дано, что нет.
    private var summary: [OnboardingPermissionStep.Summary] {
        var rows = [
            OnboardingPermissionStep.Summary(icon: "location.fill", title: "Геопозиция «Всегда»",
                                             granted: locationState == .granted),
            OnboardingPermissionStep.Summary(icon: "bell.badge.fill", title: "Уведомления",
                                             granted: notificationsState == .granted),
        ]
        if motionRelevant {
            rows.append(.init(icon: "figure.walk.motion", title: "Движение", granted: motionState == .granted))
        }
        return rows
    }

    private var scrollingBottomFade: some View {
        VStack(spacing: 0) {
            Color.black // lint:allow маска, не цвет
            LinearGradient(colors: [.black, .clear], startPoint: .top, endPoint: .bottom) // lint:allow маска, не цвет
                .frame(height: 28)
        }
    }

    /// Страница, которая прокручивается, когда не влезает. Высота не меньше
    /// экрана: пока всё влезает, Spacer'ы по-прежнему центрируют страницу.
    private func scrollingPage(@ViewBuilder _ content: () -> some View) -> some View {
        let page = content()
        return GeometryReader { proxy in
            ScrollView {
                page
                    .frame(maxWidth: .infinity, minHeight: proxy.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
            .mask { scrollingBottomFade }
        }
    }

    private var pageDots: some View {
        HStack(spacing: Theme.Space.gap) {
            ForEach(0...lastPage, id: \.self) { index in
                Capsule()
                    .fill(index == page ? Theme.accent : Theme.stroke)
                    .frame(width: index == page ? 22 : 7, height: 7)
            }
        }
        .motionAnimation(Motion.standard, value: page)
        // Точки — для глаза; VoiceOver слышит одну фразу «страница 2 из 3».
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(String(format: String(localized: "Страница %lld из %lld"),
                                        page + 1, lastPage + 1)))
    }

    // MARK: - Состояния разрешений

    private enum PermState { case granted, partial, pending, blocked }

    private var grantedCount: Int {
        [locationState, notificationsState, motionRelevant ? motionState : .pending]
            .filter { $0 == .granted }.count
    }

    private var locationState: PermState {
        switch env.location.authorizationStatus {
        case .authorizedAlways: return .granted
        case .authorizedWhenInUse: return .partial
        case .denied, .restricted: return .blocked
        default: return .pending
        }
    }

    private var notificationsState: PermState {
        switch env.notifications.authorizationStatus {
        case .authorized, .provisional, .ephemeral: return .granted
        case .denied: return .blocked
        default: return .pending
        }
    }

    private var motionState: PermState {
        switch env.motion.authorizationStatus {
        case .authorized: return .granted
        case .denied, .restricted: return .blocked
        default: return .pending
        }
    }

}

/// Сцена онбординга в масштабе: место в раскладке — по настоящей высоте
/// сцены × масштаб (`scaleEffect` сам по себе места не освобождает).
private struct CompactScene<Content: View>: View {
    let scale: CGFloat
    @ViewBuilder let content: Content
    @State private var height: CGFloat = 0

    var body: some View {
        content
            .fixedSize(horizontal: false, vertical: true)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
            .scaleEffect(scale, anchor: .top)
            .frame(height: height > 0 ? height * scale : nil, alignment: .top)
            .frame(maxWidth: .infinity)
    }
}
