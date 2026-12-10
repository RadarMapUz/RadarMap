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

/// «Стеклянная» карточка — базовый контейнер интерфейса (нативный Liquid Glass).
struct GlassCard<Content: View>: View {
    var cornerRadius: CGFloat = Theme.cornerLarge
    @ViewBuilder var content: Content
    @Environment(\.onLightMap) private var onLightMap

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        let veil = onLightMap ? 0.62 : 0.32
        content
            // Тёмная подложка под стеклом: на светлой карте чистое стекло
            // белеет, и белый текст по нему исчезает.
            //
            // Тень — у ПОДЛОЖКИ, а не у всей панели. `.shadow` на составной
            // вью SwiftUI накладывает на каждый вложенный элемент: каждая
            // цифра скорости получала своё размытие, и оно пересчитывалось
            // на каждом тике GPS. Сила тени умножается на прозрачность
            // заливки, поэтому цвет тени поделён на неё — на глаз как было.
            .background {
                shape.fill(Theme.background.opacity(veil))
                    .shadow(color: Theme.shadowInk.opacity(min(0.25 / veil, 0.8)), radius: 14, y: 6)
            }
            .backport.glassEffect(.regular, in: .rect(cornerRadius: cornerRadius))
            // Световая кромка сверху — единый премиальный язык стекла в приложении.
            .overlay(shape.strokeBorder(Theme.edgePanel, lineWidth: 1))
    }
}

/// Знак-иконка строки. С 09.12 — плитка тона по смыслу (`IconTone`, с 10.12
/// тонированная: глиф тона на мягкой подложке), тон берётся из явного `tone`, иначе из цвета смысла
/// (`Theme.Icon`, состояния), иначе из символа. Глиф типа камеры — диск
/// цвета типа, как маркер на карте. `textTertiary` — неприменимое: тихий круг.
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
    var cornerRadius: CGFloat = Theme.cornerLarge
    @ViewBuilder var content: Content

    var body: some View {
        content.mapSurface(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
    }
}

extension View {
    /// Единственная подложка панели и чипа над картой: сплошная заливка и кромка.
    func mapSurface<S: InsettableShape>(_ shape: S) -> some View {
        liftedBackground(Theme.surface, in: shape)
            .overlay(shape.strokeBorder(Theme.edgePanel, lineWidth: 1))
    }
}

/// Единый контейнер карточки статистики: одинаковые отступы, радиус и фон.
/// Раньше каждый блок Итогов задавал их сам и они расходились на пару пунктов.
extension View {
    func statCard(padding: CGFloat = 16, radius: CGFloat = Theme.cornerMedium) -> some View {
        self.padding(padding)
            .background {
                let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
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
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text(title)
                .font(.rounded(15, .semibold))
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
        Button(action: action) {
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
            .controlCircle(size: size)
    }
}

extension View {
    /// Подложка круглой кнопки поверх карты — одна на всю колонку.
    ///
    /// Сплошная поверхность, а не стекло: на солнечной карте стекло с белой
    /// иконкой тонуло, и рядом стояли два облика одной роли (стеклянные
    /// слои/ориентация и сплошные «3D»/звук/компас). Теперь любой круг в
    /// колонке — этот модификатор, и третьего облика не появится.
    func controlCircle(size: CGFloat = Theme.controlSize) -> some View {
        frame(width: size, height: size)
            // Тень у круга, а не у глифа поверх него (см. statCard).
            .background {
                #if DEBUG
                if PanelLift.flat {
                    PanelLift.Flat(shape: Circle(), fill: Theme.surface,
                                   ink: Theme.shadowInk.opacity(0.18), y: 2)
                } else {
                    Circle().fill(Theme.surface)
                        .shadow(color: Theme.shadowInk.opacity(0.18), radius: 8, y: 3)
                }
                #else
                Circle().fill(Theme.surface)
                    .shadow(color: Theme.shadowInk.opacity(0.18), radius: 8, y: 3)
                #endif
            }
            .overlay(Circle().strokeBorder(Theme.edgeControl, lineWidth: 1))
    }
}

/// Подъём над картой — вторая половина той же поверхности, что и кромка.
///
/// Названы только ДВЕ тени из семи, и это не полумера: именно эти две
/// повторяются и означают одну роль. Остальные пять — по одной на место
/// (свечение CTA, полноэкранное предупреждение, маркер), и заводить им токены
/// значило бы завести словарь из синонимов.
extension View {
    /// Панель поверх карты: карточка, бар действий, панель слоёв.
    ///
    /// Только для стеклянных панелей без своей заливки — там тени не от чего
    /// отбрасываться, кроме самой панели. У панели с заливкой бери
    /// `liftedBackground`: `.shadow` на составной вью SwiftUI накладывает на
    /// КАЖДЫЙ вложенный элемент, и цифры, меняющиеся на каждом тике GPS,
    /// получали своё размытие заново.
    func liftPanel() -> some View {
        shadow(color: Theme.shadowInk.opacity(0.3), radius: 14, y: 6)
    }

    /// Заливка панели с тенью у ФОРМЫ — та же тень, что у `liftPanel`, но
    /// рисуется один раз и не ложится на текст поверх.
    func liftedBackground<S: Shape, F: ShapeStyle>(_ style: F, in shape: S) -> some View {
        background {
            #if DEBUG
            if PanelLift.flat {
                PanelLift.Flat(shape: shape, fill: style, ink: Theme.panelShadow, y: 3)
            } else {
                shape.fill(style)
                    .shadow(color: Theme.panelShadow, radius: 14, y: 6)
            }
            #else
            shape.fill(style)
                // Тень панели над картой (Theme.panelShadow: днём 0,16): 0,3
                // была подобрана под тёмную тему и днём лежала грязным
                // пятном под каждой панелью (4.3). Все пользователи — панели
                // над картой; карточки контента тени не носят (statCard).
                .shadow(color: Theme.panelShadow, radius: 14, y: 6)
            #endif
        }
    }

    /// Ближняя тень акцентной кнопки — та, что даёт объём под пальцем.
    func liftAccent() -> some View {
        shadow(color: Theme.shadowInk.opacity(0.25), radius: 4, y: 2)
    }

    /// Панель состояния: блок, покрашенный целиком, а не подпись внутри него.
    ///
    /// «Плоско» начиналось именно здесь — состояние жило цветом одной строки
    /// среди одинаково серых соседей. Покрашенный блок с цветной кромкой
    /// виден боковым зрением, и его не надо вычитывать.
    func statePanel(_ color: Color, radius: CGFloat = 20, padding: CGFloat = 16) -> some View {
        self.padding(padding)
            // Нейтральная плашка и обычная кромка (31D): состояние несут
            // значок и текст внутри, а не пастель цвета под ними.
            .background(Theme.quietFill, in: RoundedRectangle(cornerRadius: radius, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: radius, style: .continuous)
                .strokeBorder(Theme.stroke, lineWidth: 1))
    }
}

/// Основная акцентная кнопка (CTA). Жёлтая — ОДНА на экран: «Поехали»,
/// «Начать поездку», «Отправить». Второе действие рядом — `SecondaryButton`:
/// две жёлтые подряд (карточка камеры) не говорят, какая главная.
struct PrimaryButton: View {
    let title: LocalizedStringKey
    var systemImage: String? = nil
    /// По умолчанию — жёлтое главное действие с тёмным текстом. Другой
    /// заливке (danger и т.п.) — белый текст.
    var tint: Color = Theme.action
    /// Средняя вибрация главного действия. `.ownFeedback` — когда действие
    /// само отвечает «успехом» (две вибрации разом сливаются в дребезг).
    var touch: TouchRole = .primary
    let action: () -> Void
    @Environment(\.typeDensity) private var density

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                if let systemImage { Image(systemName: systemImage) }
                Text(title)
            }
            .font(.rounded(19, .semibold, density: density))
            .foregroundStyle(tint == Theme.action ? Theme.onAction : Color.white)  // lint:allow белый на заливке произвольного цвета
            .frame(maxWidth: .infinity)
            .padding(.vertical, 16)
            .background(tint, in: RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous))
            .contentShape(RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous))
        }
        .buttonStyle(PressableStyle(touch))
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
        Button(action: action) {
            HStack(spacing: 8) {
                if let systemImage { Image(systemName: systemImage) }
                Text(title)
            }
            .font(.rounded(19, .semibold, density: density))
            .foregroundStyle(Theme.accent)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 16)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous)
                .stroke(Theme.stroke, lineWidth: 1))
            .contentShape(RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous))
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

    private var color: Color { Theme.scoreMark(rating) }

    var body: some View {
        ZStack {
            Circle().stroke(Theme.stroke.opacity(0.7), lineWidth: compact ? 5 : 7)
            Circle()
                .trim(from: 0, to: shown ? Double(rating) / 100 : 0)
                .stroke(color,
                        style: StrokeStyle(lineWidth: compact ? 5 : 7, lineCap: .round))
                .rotationEffect(.degrees(-90))
                // Без неонового ореола: он остался от тёмной «радарной» темы
                // и на белой карточке читался размытым краем кольца.
            VStack(spacing: 0) {
                Text("\(rating)")
                    .font(.numeral(compact ? 19 : 30, .heavy).monospacedDigit())
                    .foregroundStyle(Theme.textPrimary)
                // «из 100», а не «рейтинг» (аудит «Итогов» 05.11): число
                // без шкалы читалось наравне с километрами рядом.
                if !compact {
                    Text("из 100")
                        .font(.rounded(12, .medium))
                        .foregroundStyle(Theme.textTertiary)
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

#if DEBUG
/// Ключ `-flatPanels` (только DEBUG, этап 4 плана 09.12): тени панелей и
/// кругов над картой — сдвинутой копией формы без размытия, как `CarPlayLift`.
/// Для замера `backboardd`: размытая тень у формы без `shadowPath` — проход
/// вне экрана на каждом кадре карты. Облик по умолчанию не меняется; решать,
/// менять ли его, — владельцу по замеру.
enum PanelLift {
    static let flat = ProcessInfo.processInfo.arguments.contains("-flatPanels")

    struct Flat<S: Shape, F: ShapeStyle>: View {
        let shape: S
        let fill: F
        let ink: Color
        let y: CGFloat

        var body: some View {
            ZStack {
                shape.fill(ink).offset(y: y)
                shape.fill(fill)
            }
        }
    }
}
#endif
