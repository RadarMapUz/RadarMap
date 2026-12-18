//
//  Components.swift
//  RadarMap
//
//  Переиспользуемые элементы тёмного интерфейса.
//

import SwiftUI
import UIKit

/// Панель стоит над светлой подложкой карты (дневная тема): фон карточек
/// уплотняется, иначе белые цифры на солнце теряются в полупрозрачном стекле.
/// Флаг, а не смена colorScheme: интерфейс обязан остаться тёмным, иначе
/// системные материалы посветлеют вместе с белым текстом на них.
private struct OnLightMapKey: EnvironmentKey {
    static let defaultValue = false
}

extension EnvironmentValues {
    var onLightMap: Bool {
        get { self[OnLightMapKey.self] }
        set { self[OnLightMapKey.self] = newValue }
    }
}

/// Знак-иконка строки: плитка тона (`IconTone`). Цвет плитки — только из
/// явного `tone`, без него плитка нейтральная; глиф типа камеры — монета
/// своего типа. `tint` плитку не красит: он нужен облику `.glyph` и признаку
/// «неприменимо» (`textTertiary` — тихий круг). Цветной `tint` без `.glyph`
/// ловит DesignLintTests (R10).
struct IconBadge: View {
    let symbol: String
    var tint: Color = Theme.textSecondary
    var size: CGFloat = 36
    var tone: IconTone? = nil
    /// `.glyph` — прежний облик (цветной глиф на тихом круге) для вопроса
    /// на карте в поездке (`RoadPromptCard`): панель поездки здесь не меняем.
    var style: Style = .tile
    /// Свежая отметка водителей (Camera.isActiveLiveMark): ромб янтарный.
    var cameraActive = false

    enum Style { case tile, glyph }

    var body: some View {
        switch IconTone.look(symbol: symbol, tint: tint, tone: tone, glyphStyle: style == .glyph) {
        case .glyph(let camera):
            Group {
                if let camera {
                    CameraGlyphView(glyph: camera, ink: tint, side: size * 0.56)
                } else {
                    Image(systemName: symbol)
                        .font(.system(size: size * 0.44, weight: .semibold))
                        .foregroundStyle(tint)
                }
            }
            .frame(width: size, height: size)
            .background(Theme.quietFill, in: Circle())
            .accessibilityHidden(true)
        case .tile(let tone):
            IconTile(symbol: symbol, tone: tone, size: size)
        case .camera(let glyph):
            // Тот же значок, что на карте и в HUD: монета с кантом, у отметок
            // водителей — ромб (графит погасшей, янтарь свежей).
            let emblem = CameraEmblemColors(glyph, alert: false, active: cameraActive)
            CameraCoinView(glyph: glyph, fill: emblem.fill, ink: emblem.ink, rim: emblem.rim, side: size)
        case .quiet:
            Image(systemName: symbol)
                .font(.system(size: size * 0.44, weight: .semibold))
                .foregroundStyle(Theme.textTertiary)
                .frame(width: size, height: size)
                .background(Theme.quietFill, in: Circle())
                .accessibilityHidden(true)
        }
    }
}

/// Панель поверх ЖИВОЙ карты — сплошная заливка вместо стекла.
///
/// Стекло (`glassEffect`, материалы) размывает то, что под ним, и пока карта
/// под панелью едет, система заново считает размытие на каждом её кадре —
/// всю поездку, на сервере рендеринга (backboardd +32 % на ходу в профиле
/// 11.10). Над картой, которая стоит (маршрут до старта, постановка камеры),
/// стекло остаётся: там оно бесплатно.
struct SolidPanel<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        content.mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
    }
}

extension View {
    /// Единственная подложка панели и чипа над картой: сплошная заливка и
    /// кромка 1 pt, без тени (docs/design_language.md, принцип 3).
    func mapSurface<S: InsettableShape>(_ shape: S) -> some View {
        background(Theme.surface, in: shape)
            .overlay(shape.strokeBorder(Theme.edgeOverMap, lineWidth: 1))
    }
}

/// Единый контейнер карточки статистики: одинаковые отступы, радиус и фон.
/// Раньше каждый блок Итогов задавал их сам и они расходились на пару пунктов.
extension View {
    func statCard(padding: CGFloat = Theme.Space.edge) -> some View {
        self.padding(padding)
            .background {
                let shape = RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
                // Ровная заливка без тени (31D): карточку от тёплого серого
                // фона отделяют светлота и кромка. Мягкая тень под каждой
                // карточкой — первый признак сгенерированного интерфейса, а
                // до 11.10 она ещё и размывала каждый вложенный элемент.
                shape.fill(Theme.surface)
                    // Кромка — та же, что у панелей над картой (`Theme.edgePanel`).
                    .overlay(shape.strokeBorder(Theme.edgePanel, lineWidth: 1))
            }
    }
}

/// Мишень пальца: 44 pt — не круглое число, а размер подушечки пальца, и в
/// этом приложении по нему уже выровнены точки камер, шестерёнка приборки и
/// строки выбора слоёв. У кнопок закрытия он разъехался: где 44, а где 18–32,
/// потому что каждая задавала размер сама. Растёт ТОЛЬКО область касания —
/// `minWidth`/`minHeight` не трогают ни кегль глифа, ни широкую кнопку, а
/// `contentShape` делает всю мишень нажимаемой, а не только сам глиф.
///
/// За рулём это не придирка к доступности: промах по крестику в баннере
/// означает второй взгляд на экран вместо взгляда на дорогу.
extension View {
    func tapTarget(_ side: CGFloat = Theme.controlSize) -> some View {
        self.frame(minWidth: side, minHeight: side)
            .contentShape(Rectangle())
    }
}

/// Заголовок секции: подпись слева, необязательный акцент справа. Один размер и
/// цвет на все секции — «Километры по дням», «Достижения», список поездок.
struct SectionHeader<Accessory: View>: View {
    let title: String
    @ViewBuilder var accessory: Accessory

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: Theme.Space.gap) {
            Text(title)
                .font(.ui(15, .semibold))
                .foregroundStyle(Theme.textSecondary)
            Spacer(minLength: 0)
            accessory
        }
    }
}

extension SectionHeader where Accessory == EmptyView {
    init(_ title: String) {
        self.init(title: title) { EmptyView() }
    }
}

/// Круглая кнопка-контрол поверх карты (мой геопоиск, слои и т.п.).
struct CircleControl: View {
    let systemName: String
    var tint: Color = Theme.textPrimary
    var size: CGFloat = Theme.controlSize
    /// Что читает VoiceOver (иконка без текста сама по себе нема).
    var accessibilityLabel: LocalizedStringKey = ""
    let action: () -> Void

    var body: some View {
        Button(action: { IconMotion.perform(systemName, action) }) {
            CircleControlFace(systemName: systemName, tint: tint, size: size)
                .accessibilityLabel(Text(accessibilityLabel))
        }
        .buttonStyle(PressableStyle())
    }
}

/// Облик круглой кнопки — отдельно от самой кнопки.
///
/// Тот же круг может носить `Menu`, а меню не принимает `Button` своим label.
/// Без этого разделения такой круг пришлось бы рисовать вторым набором той же
/// подложки и кромки, и «один язык панелей» кончился бы на второй кнопке.
struct CircleControlFace: View {
    let systemName: String
    var tint: Color = Theme.textPrimary
    var size: CGFloat = Theme.controlSize

    var body: some View {
        Image(systemName: systemName)
            .font(.dense(19, .semibold))
            .foregroundStyle(tint)
            .tapMotion(systemName)
            .controlCircle(size: size)
    }
}

extension View {
    /// Подложка круглой кнопки поверх карты — одна на всю колонку: сплошная
    /// поверхность и кромка 1 pt, без тени.
    func controlCircle(size: CGFloat = Theme.controlSize) -> some View {
        frame(width: size, height: size)
            .background(Theme.surface, in: Circle())
            .overlay(Circle().strokeBorder(Theme.edgeOverMap, lineWidth: 1))
    }
}

extension View {
    /// Панель состояния: блок, покрашенный целиком, а не подпись внутри него.
    ///
    /// «Плоско» начиналось именно здесь — состояние жило цветом одной строки
    /// среди одинаково серых соседей. Покрашенный блок с цветной кромкой
    /// виден боковым зрением, и его не надо вычитывать.
    func statePanel(_ color: Color, padding: CGFloat = Theme.Space.edge) -> some View {
        self.padding(padding)
            // Нейтральная плашка и обычная кромка (31D): состояние несут
            // значок и текст внутри, а не пастель цвета под ними.
            .background(Theme.quietFill, in: RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
                .strokeBorder(Theme.stroke, lineWidth: 1))
    }
}

/// Основная кнопка (CTA) — ОДНА на экран: «Поехали», «Начать поездку»,
/// «Отправить». Второе действие рядом — `SecondaryButton`: две залитые
/// подряд (карточка камеры) не говорят, какая главная.
///
/// Цвет — по смыслу (`Role`), а не произвольной заливкой: у каждой роли своя
/// проверенная пара фона и текста (PaletteTests). Нажатая — `actionPressed`,
/// недоступная — нейтральная плашка и третичный текст (и признак `disabled`
/// для VoiceOver), загрузка — тот же размер, индикатор вместо значка и
/// запрет повторного нажатия.
struct PrimaryButton: View {
    enum Role {
        /// Главное действие — кобальт (`action` / `onAction`).
        case action
        /// Необратимое: удалить, остановить — `dangerFill` и белый.
        case danger
        /// Подтверждение по смыслу — `successFill` и белый.
        case success
    }

    let title: LocalizedStringKey
    var systemImage: String? = nil
    var role: Role = .action
    /// Идёт отправка: кнопка держит размер и подпись, повтор не принимает.
    var isLoading: Bool = false
    /// Средняя вибрация главного действия. `.ownFeedback` — когда действие
    /// само отвечает «успехом» (две вибрации разом сливаются в дребезг).
    var touch: TouchRole = .primary
    let action: () -> Void
    @Environment(\.typeDensity) private var density

    var body: some View {
        Button(action: {
            // Загрузка — не «недоступно»: кнопка своего цвета, но повтор не уходит.
            guard !isLoading else { return }
            IconMotion.perform(systemImage, action)
        }) {
            PrimaryButtonFace(title: title, systemImage: systemImage, role: role,
                              isLoading: isLoading, density: density)
        }
        .buttonStyle(PressableStyle(touch))
        .allowsHitTesting(!isLoading)
        .environment(\.drawsOwnDisabled, true)
        .accessibilityAddTraits(isLoading ? .updatesFrequently : [])
    }
}

/// Облик главной кнопки: читает нажатие и доступность из окружения.
private struct PrimaryButtonFace: View {
    let title: LocalizedStringKey
    let systemImage: String?
    let role: PrimaryButton.Role
    let isLoading: Bool
    let density: TypeDensity
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.isPressedFace) private var pressed

    var body: some View {
        HStack(spacing: Theme.Space.gap) {
            if isLoading {
                ProgressView().controlSize(.small).tint(ink)
            } else if let systemImage {
                Image(systemName: systemImage).tapMotion(systemImage)
            }
            Text(title)
        }
        .font(.ui(TypeRole.heading, .semibold, density: density))
        .foregroundStyle(ink)
        .frame(maxWidth: .infinity)
        .padding(.vertical, Theme.Space.edge)
        .background(fill, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        .contentShape(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
    }

    /// Недоступная — своя нейтральная пара (общего затемнения PressFace нет:
    /// `drawsOwnDisabled`), загрузка — своего цвета.
    private var muted: Bool { !isEnabled && !isLoading }

    private var fill: Color {
        if muted { return Theme.quietFill }
        switch role {
        case .action:  return pressed ? Theme.actionPressed : Theme.action
        case .danger:  return Theme.dangerFill
        case .success: return Theme.successFill
        }
    }

    private var ink: Color {
        if muted { return Theme.textTertiary }
        return role == .action ? Theme.onAction : Theme.onAccentFill
    }
}

/// Второе действие рядом с главным: та же форма и высота, что у
/// `PrimaryButton`, но без заливки — белая карточка с синим текстом
/// (5,4:1 днём). Форма одна, громкость разная: глаз сразу видит, какая
/// кнопка главная, и обе нажимаются одинаково уверенно.
struct SecondaryButton: View {
    let title: LocalizedStringKey
    var systemImage: String? = nil
    /// Лёгкая вибрация; «Отмена» рядом с главным — `.cancel`.
    var touch: TouchRole = .regular
    let action: () -> Void
    @Environment(\.typeDensity) private var density

    var body: some View {
        Button(action: { IconMotion.perform(systemImage, action) }) {
            HStack(spacing: Theme.Space.gap) {
                if let systemImage { Image(systemName: systemImage).tapMotion(systemImage) }
                Text(title)
            }
            .font(.ui(TypeRole.heading, .semibold, density: density))
            .foregroundStyle(Theme.accent)
            .frame(maxWidth: .infinity)
            .padding(.vertical, Theme.Space.edge)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous)
                .stroke(Theme.stroke, lineWidth: 1))
            .contentShape(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        }
        .buttonStyle(PressableStyle(touch))
    }
}

/// Каскадное появление секций экрана: прозрачность + сдвиг, задержка по индексу.
/// Одноразовая анимация — после появления GPU не нагружает.
struct EntranceModifier: ViewModifier {
    let index: Int
    let appeared: Bool

    func body(content: Content) -> some View {
        content
            .opacity(appeared ? 1 : 0)
            .offset(y: appeared ? 0 : 16)
            .motionAnimation(.spring(duration: 0.5, bounce: 0.18).delay(Double(index) * 0.07),
                       value: appeared)
    }
}

extension View {
    func entrance(_ index: Int, _ appeared: Bool) -> some View {
        modifier(EntranceModifier(index: index, appeared: appeared))
    }
}

/// Кольцо рейтинга вождения 0–100: цвет по зоне, заполняется один раз при появлении.
struct RatingRing: View {
    let rating: Int
    var compact: Bool = false
    /// false — кольцо сразу заполнено (для ImageRenderer: onAppear там не приходит).
    var animated: Bool = true
    @State private var shown = false

    init(rating: Int, compact: Bool = false, animated: Bool = true) {
        self.rating = rating
        self.compact = compact
        self.animated = animated
        _shown = State(initialValue: !animated)
    }

    /// На цвете шапки рейтинга кольцо белое: цвет оценки уже у самой шапки.
    @Environment(\.onBand) private var onBand

    private var color: Color { onBand ? Theme.onAccentFill : Theme.scoreMark(rating) }

    var body: some View {
        let line: CGFloat = compact ? 5 : 7
        // Обводка внутрь рамки: по центру контура она вылезала на полтолщины и срезалась краем шапки.
        ZStack {
            Circle().inset(by: line / 2).stroke(onBand ? Theme.Band.barMuted : Theme.stroke.opacity(0.7), lineWidth: line)
            Circle()
                .inset(by: line / 2)
                .trim(from: 0, to: shown ? Double(rating) / 100 : 0)
                .stroke(color,
                        style: StrokeStyle(lineWidth: line, lineCap: .round))
                .rotationEffect(.degrees(-90))
                // Без неонового ореола: он остался от тёмной «радарной» темы
                // и на белой карточке читался размытым краем кольца.
            VStack(spacing: 0) {
                Text("\(rating)")
                    .font(.numeral(compact ? 19 : 30, .bold).monospacedDigit())
                    .foregroundStyle(onBand ? Theme.onAccentFill : Theme.textPrimary)
                // «из 100», а не «рейтинг» (аудит «Итогов» 05.11): число
                // без шкалы читалось наравне с километрами рядом.
                if !compact {
                    Text("из 100")
                        .font(.ui(12, .regular))
                        .foregroundStyle(onBand ? Theme.Band.ink : Theme.textTertiary)
                }
            }
        }
        .onAppear {
            guard animated else { return }
            withMotion(.spring(duration: 0.9, bounce: 0.15).delay(0.25)) { shown = true }
        }
    }
}

// MARK: - Шэр картинки

/// ShareLink внутри вложенного sheet (Итоги → деталка) на iOS молча не
/// презентуется — шэрим через UIActivityViewController, он работает всегда.
struct ShareImagePayload: Identifiable {
    let id = UUID()
    let image: UIImage
}

struct ActivityShareSheet: UIViewControllerRepresentable {
    let image: UIImage
    @Environment(\.dismiss) private var dismiss

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let controller = UIActivityViewController(activityItems: [image],
                                                  applicationActivities: nil)
        controller.completionWithItemsHandler = { _, _, _, _ in dismiss() }
        return controller
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

/// Текст для системного «Поделиться» — с ответом, отправил ли человек его
/// («Поделиться прибытием» начинает обновлять ссылку только после отправки).
struct ActivityTextPayload: Identifiable {
    let id = UUID()
    let text: String
}

struct ActivityTextSheet: UIViewControllerRepresentable {
    let text: String
    let onDone: (Bool) -> Void
    @Environment(\.dismiss) private var dismiss

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let controller = UIActivityViewController(activityItems: [text], applicationActivities: nil)
        controller.completionWithItemsHandler = { _, completed, _, _ in
            onDone(completed)
            dismiss()
        }
        return controller
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

/// Файл для системного «Поделиться» (GPX трека поездки).
struct ShareFilePayload: Identifiable {
    let id = UUID()
    let url: URL
}

struct ActivityFileSheet: UIViewControllerRepresentable {
    let url: URL
    @Environment(\.dismiss) private var dismiss

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let controller = UIActivityViewController(activityItems: [url], applicationActivities: nil)
        controller.completionWithItemsHandler = { _, _, _, _ in dismiss() }
        return controller
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
