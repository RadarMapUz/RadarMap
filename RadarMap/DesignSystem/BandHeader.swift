//
//  BandHeader.swift
//  RadarMap
//
//  Цветная шапка листа (4.2 «Сочная», 11.12): шапка залита цветом раздела,
//  в углу — радарные круги со значка приложения. Одна и та же шапка на корне
//  листа и на каждой вложенной странице: системная панель навигации не
//  показывается нигде, поэтому при переходе ей нечего показывать и прятать —
//  до этого шапка дёргалась на высоту панели при каждом входе и возврате.
//

import SwiftUI
import UIKit

/// Что стоит у края шапки:
/// - `done` — «Готово» справа: корень большого листа (Итоги, Настройки);
/// - `close` — крестик справа: короткая справка, меню, лист с карты;
/// - `back` — «назад» слева: вложенная страница стека;
/// - `cancel` — крестик слева: форма, у которой справа «Сохранить»;
/// - `none` — ничего.
enum BandNav {
    case done(() -> Void)
    case close(() -> Void)
    case back
    case cancel(() -> Void)
    case none
}

extension EnvironmentValues {
    /// Цвет раздела: вложенные страницы наследуют его от корня листа.
    @Entry var bandTint: Color = Theme.Band.itogi
    /// Высота шапки — герою, чтобы круги продолжались без шва.
    @Entry var bandHeaderHeight: CGFloat = BandHeaderMetrics.estimatedHeight
    /// Вьюха стоит на цвете шапки (`BandHero`): графики и подписи — белым.
    @Entry var onBand = false
}

extension Theme {
    /// Заливки шапок по разделам. Текст на них — белый (`onAccentFill`),
    /// не ниже 4,5:1 в обеих темах (PaletteTests).
    enum Band {
        static let itogi = Theme.accentFill
        /// Сине-графитовая («Кобальт», 18.12): нейтральная шапка того же рода, что фон.
        static let settings = Theme.adaptive(0x2B3A55, 0x23324A)
        /// Превышение на синей шапке «Итогов» — сигнальный жёлтый (≥ 4,5:1 к
        /// `itogi`): до «Кобальта» им был жёлтый `action`, теперь действие синее
        /// и на синей шапке пропало бы.
        static let over = Theme.adaptive(0xFFD43B, 0xFFD43B)
        /// Красная и зелёная шапки ночью глубже кнопок `dangerFill`/`successFill`:
        /// на кнопке одно слово, а на шапке ещё и подпись 88 % белого.
        static let dangerFill = Theme.adaptive(0xC62828, 0xB3261E)
        static let successFill = Theme.adaptive(0x177A41, 0x16703C)
        static let warningFill = Theme.adaptive(0x9A5800, 0x8F5300)
        static let fines = dangerFill

        /// Шапка рейтинга — цвета оценки, теми же порогами, что `Theme.score`.
        static func score(_ value: Int) -> Color {
            switch DrivingScore.tier(for: value) {
            case 2:  return successFill
            case 1:  return warningFill
            default: return dangerFill
            }
        }

        /// Прозрачная подложка круглой кнопки на цвете шапки.
        static let control = Theme.onAccentFill.opacity(0.18)
        /// Второстепенный текст и оси на цвете: белый, чуть тише основного.
        static let ink = Theme.onAccentFill.opacity(0.88)
        /// Тише — для неважного (будущие дни, «—»): не ниже 3:1 на шапках.
        static let inkMuted = Theme.onAccentFill.opacity(0.7)
        /// Столбики графика на цвете.
        static let bar = Theme.onAccentFill.opacity(0.42)
        static let barMuted = Theme.onAccentFill.opacity(0.22)
    }
}

// MARK: - Шапка

/// Высота шапки до первого замера: круги героя стоят без шва с первого кадра.
enum BandHeaderMetrics {
    static let estimatedHeight = Theme.Space.section + Theme.controlSize + Theme.Space.gap + Theme.Space.inset
    /// На сколько цвет героя уходит вверх — под оттяжку прокрутки.
    static let overscroll: CGFloat = 600
}

struct BandHeader<Accessory: View>: View {
    let title: Text
    var caption: Text? = nil
    var nav: BandNav = .back
    @ViewBuilder var accessory: Accessory

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        HStack(alignment: .center, spacing: Theme.Space.inset) {
            switch nav {
            case .back:
                BandIconButton(systemName: "chevron.left", label: "Назад") { dismiss() }
            case .cancel(let action):
                BandIconButton(systemName: "xmark", label: "Отмена", action: action)
                    // Круг и мишень — Theme.controlSize (BandIconButton).
            default:
                EmptyView()
            }
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                title
                    .font(.ui(TypeRole.sheetTitle, .bold))
                    .lineLimit(2)
                    .minimumScaleFactor(0.8)
                    .accessibilityAddTraits(.isHeader)
                if let caption {
                    caption
                        .font(.ui(15))
                        .lineLimit(2)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            HStack(spacing: Theme.Space.gap) {
                accessory
                switch nav {
                case .done(let action):
                    BandPillButton(title: "Готово", role: .cancel, action: action)
                case .close(let action):
                    // Круг и мишень — Theme.controlSize (BandIconButton).
                    BandIconButton(systemName: "xmark", label: "Закрыть", action: action)
                default:
                    EmptyView()
                }
            }
        }
        .foregroundStyle(Theme.onAccentFill)
        .frame(minHeight: Theme.controlSize + Theme.Space.gap)
        .padding(.horizontal, Theme.Space.edge)
        .padding(.top, Theme.Space.section)
        .padding(.bottom, Theme.Space.inset)
    }
}

extension BandHeader where Accessory == EmptyView {
    init(title: Text, caption: Text? = nil, nav: BandNav = .back) {
        self.init(title: title, caption: caption, nav: nav) { EmptyView() }
    }
}

/// Белая плашка с текстом цвета шапки: «Готово», «Сохранить», «Добавить».
struct BandPillButton: View {
    let title: LocalizedStringKey
    var enabled = true
    var role: TouchRole = .regular
    let action: () -> Void

    @Environment(\.bandTint) private var tint

    var body: some View {
        Button(action: action) {
            Text(title)
                .font(.ui(15, .bold))
                .foregroundStyle(tint)
                .lineLimit(1)
                .padding(.horizontal, Theme.Space.edge)
                .frame(minHeight: Theme.controlSize)
                .background(Theme.onAccentFill,
                            in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
                .opacity(enabled ? 1 : 0.5)
        }
        .buttonStyle(PressableStyle(role))
        .disabled(!enabled)
    }
}

/// Круглая кнопка на цвете шапки: «назад», «поделиться», «+».
struct BandIconButton: View {
    let systemName: String
    let label: LocalizedStringKey
    var busy = false
    let action: () -> Void

    var body: some View {
        Button(action: { IconMotion.perform(systemName, action) }) {
            Group {
                if busy {
                    ProgressView().tint(Theme.onAccentFill)
                } else {
                    Image(systemName: systemName)
                        .font(.ui(15, .bold))
                        .tapMotion(systemName)
                }
            }
            .foregroundStyle(Theme.onAccentFill)
            .frame(width: Theme.controlSize, height: Theme.controlSize)
            .background(Theme.Band.control, in: Circle())
            .contentShape(Circle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(Text(label))
    }
}

/// То же для `Menu`: подпись — круг, как у кнопок шапки.
struct BandIconLabel: View {
    let systemName: String

    var body: some View {
        Image(systemName: systemName)
            .font(.ui(15, .bold))
            .foregroundStyle(Theme.onAccentFill)
            .frame(width: Theme.controlSize, height: Theme.controlSize)
            .background(Theme.Band.control, in: Circle())
            .contentShape(Circle())
    }
}

// MARK: - Радарные круги

/// Круги и луч в правом верхнем углу шапки — знак со значка приложения.
/// Луч один раз проходит дугу при появлении и встаёт; постоянного вращения
/// нет: лист открывают читать, а не смотреть заставку.
struct BandRings: View {
    var sweeps = true
    @State private var swept = false

    var body: some View {
        Canvas { context, size in
            let center = CGPoint(x: size.width, y: 0)
            for (index, radius) in [70.0, 125.0, 180.0, 235.0].enumerated() {
                let rect = CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2)
                context.stroke(Path(ellipseIn: rect),
                               with: .color(Theme.onAccentFill.opacity(0.16 - Double(index) * 0.035)),
                               lineWidth: 1.2)
            }
        }
        .overlay(alignment: .topTrailing) {
            if sweeps {
            Rectangle()
                .fill(Theme.onAccentFill.opacity(0.2))
                .frame(width: 230, height: 1.5)
                .rotationEffect(.degrees(swept ? 143 : 100), anchor: .leading)
                .offset(x: 230)
            }
        }
        .frame(width: 260, height: 230)
        .clipped()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
        .onAppear {
            withMotion(.easeOut(duration: 1.1)) { swept = true }
        }
    }
}

// MARK: - Страница с цветной шапкой

extension View {
    /// Шапка цвета раздела над прокруткой страницы, вместо панели навигации.
    ///
    /// `cap` — скруглённый край листа под шапкой. Страница, у которой первым
    /// блоком идёт `BandHero` (продолжение шапки с крупной цифрой), передаёт
    /// `false`: край тогда рисует сам герой, под своим содержимым.
    func bandChrome<Accessory: View>(_ title: Text, caption: Text? = nil, nav: BandNav = .back,
                                     tint: Color? = nil, cap: Bool = true,
                                     @ViewBuilder accessory: () -> Accessory) -> some View {
        modifier(BandChrome(title: title, caption: caption, nav: nav, tint: tint, cap: cap,
                            accessory: accessory()))
    }

    func bandChrome(_ title: Text, caption: Text? = nil, nav: BandNav = .back,
                    tint: Color? = nil, cap: Bool = true) -> some View {
        bandChrome(title, caption: caption, nav: nav, tint: tint, cap: cap) { EmptyView() }
    }
}

private struct BandChrome<Accessory: View>: ViewModifier {
    let title: Text
    let caption: Text?
    let nav: BandNav
    let tint: Color?
    let cap: Bool
    let accessory: Accessory

    @Environment(\.bandTint) private var inherited
    @State private var headerHeight = BandHeaderMetrics.estimatedHeight

    func body(content: Content) -> some View {
        let fill = tint ?? inherited
        content
            // Край листа уже отступ: без этого список добавлял под ним свои ~35 pt пустоты.
            .contentMargins(.top, cap ? Theme.Space.tight : 0, for: .scrollContent)
            .backport.scrollEdgeEffectHidden(true, for: .top)
            .safeAreaInset(edge: .top, spacing: 0) {
                VStack(spacing: 0) {
                    BandHeader(title: title, caption: caption, nav: nav) { accessory }
                        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { headerHeight = $0 }
                    if cap { BandCap() }
                }
                // Круги — наложением: в ZStack их рамка 260×230 растягивала подложку на страницу.
                .background {
                    fill
                        .overlay(alignment: .topTrailing) { BandRings() }
                        .clipped()
                }
            }
            .background(Theme.background)
            .toolbar(.hidden, for: .navigationBar)
            .navigationTitle(title)
            .background(PopGestureEnabler())
            .environment(\.bandTint, fill)
            .environment(\.bandHeaderHeight, headerHeight)
    }
}

/// Скруглённый край листа под шапкой: цвет шапки, поверх — начало фона листа.
struct BandCap: View {
    var body: some View {
        UnevenRoundedRectangle(topLeadingRadius: Theme.cornerPanel, topTrailingRadius: Theme.cornerPanel,
                               style: .continuous)
            .fill(Theme.background)
            .frame(height: Theme.cornerPanel)
            .accessibilityHidden(true)
    }
}

/// Продолжение шапки внутри прокрутки: крупная цифра, переключатели, график.
/// Уезжает под шапку при прокрутке; снизу — скруглённый край листа.
struct BandHero<Content: View>: View {
    @ViewBuilder var content: Content
    @Environment(\.bandTint) private var tint
    @Environment(\.bandHeaderHeight) private var headerHeight

    var body: some View {
        VStack(spacing: 0) {
            content
                .foregroundStyle(Theme.onAccentFill)
                .environment(\.onBand, true)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, Theme.Space.edge)
                .padding(.bottom, Theme.Space.section)
            BandCap()
        }
        // Круги продолжаются из шапки: та же точка, сдвинутая на её высоту.
        .background {
            Color.clear
                .overlay(alignment: .topTrailing) {
                    BandRings(sweeps: false)
                        .offset(y: -headerHeight)
                }
                .clipped()
        }
        // Цвет уходит вверх за героя — под оттяжку прокрутки, и едет вместе с ним.
        .background(alignment: .bottom) {
            tint.padding(.top, -BandHeaderMetrics.overscroll)
        }
    }
}

// MARK: - «Назад» свайпом без панели навигации

/// Скрытая панель навигации выключает системный свайп «назад» от края: UIKit
/// отдаёт решение делегату жеста, а тот без панели отказывает. Возвращаем
/// жест — но только когда в стеке есть куда вернуться: свайп на корне
/// подвешивает стек.
private struct PopGestureEnabler: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> Probe { Probe() }
    func updateUIViewController(_ controller: Probe, context: Context) {}

    final class Probe: UIViewController {
        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            navigationController?.interactivePopGestureRecognizer?.isEnabled = true
            navigationController?.interactivePopGestureRecognizer?.delegate = PopGestureDelegate.shared
        }
    }
}

private final class PopGestureDelegate: NSObject, UIGestureRecognizerDelegate {
    static let shared = PopGestureDelegate()

    func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        var responder: UIResponder? = gestureRecognizer.view
        while let next = responder?.next {
            if let navigation = next as? UINavigationController {
                return navigation.viewControllers.count > 1 && navigation.transitionCoordinator == nil
            }
            responder = next
        }
        return false
    }
}
