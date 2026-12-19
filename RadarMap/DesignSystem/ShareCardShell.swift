//
//  ShareCardShell.swift
//  RadarMap
//
//  Каркас шеринг-карточки: фирменная шапка RadarMap, центральный контент,
//  подвал с адресом и QR на установку (28.J: карточку видят те, у кого
//  приложения нет, — это и есть дорога к нему). Заполняют TripShareCard (поездка), PeriodShareCard (период) и
//  AchievementShareCard (достижение).
//
//  Два формата, потому что делятся по-разному: лента (4:5) и сторис (9:16).
//  Сторис — не другая вёрстка, а тот же макет в более высоком поле: иначе
//  пришлось бы поддерживать две карточки на каждую тему и они бы разъехались.
//

import CoreImage
import CoreImage.CIFilterBuiltins
import os
import SwiftUI

/// Куда пойдёт картинка. Размеры — в точках рендера; ImageRenderer со scale 2
/// даёт привычные 1080×1350 и 1080×1920.
enum ShareFormat: String, CaseIterable, Identifiable {
    case feed, story

    var id: String { rawValue }

    var title: String {
        switch self {
        case .feed:  return String(localized: "Лента")
        case .story: return String(localized: "Сторис")
        }
    }

    var symbol: String {
        switch self {
        case .feed:  return "square"
        case .story: return "rectangle.portrait"
        }
    }

    var size: CGSize {
        switch self {
        case .feed:  return CGSize(width: 540, height: 675)
        case .story: return CGSize(width: 540, height: 960)
        }
    }
}

struct ShareCardShell<Content: View>: View {
    /// Подпись справа в шапке («дата» / «Мои итоги»).
    let subtitle: String
    var format: ShareFormat = .feed
    /// Тёмная по умолчанию; светлая — вид «Светлая» и «Чек».
    var scheme: ColorScheme = .dark
    /// Вид со своей шапкой («Трасса») прячет общую.
    var showsHeader = true
    @ViewBuilder let content: Content

    private var header: some View {
        HStack(spacing: Theme.Space.gap) {
            Image(systemName: "dot.radiowaves.left.and.right")
                .font(.uiFree(19, .semibold))
                .foregroundStyle(Theme.accent)
            Text(verbatim: "RadarMap")
                .font(.uiFree(TypeRole.sheetTitle, .bold))
                .foregroundStyle(Theme.textPrimary)
            Spacer(minLength: Theme.Space.gap)
            Text(subtitle)
                .font(.uiFree(15, .semibold))
                .foregroundStyle(Theme.textSecondary)
        }
        .padding(.horizontal, Theme.Space.section)
        .padding(.top, Theme.Space.section)
    }

    var body: some View {
        VStack(spacing: 0) {
            if showsHeader { header }
            content
            ShareInstallFooter()
                // В сторис нижняя треть перекрыта интерфейсом соцсети —
                // поднимаем подвал, иначе он уедет под кнопку «Отправить».
                .padding(.bottom, format == .story ? 96 : 0)
        }
        .frame(width: format.size.width, height: format.size.height)
        // Ровный фон: ни градиента, ни свечения (docs/design_language.md, 2.4).
        .background(Theme.background)
        // Рамка жёсткая (540×675/960): системный размер текста не должен
        // раздувать кегли — и кольцо балла с его числом тоже.
        .environment(\.dynamicTypeSize, .large)
        // Схему задаём явно: ImageRenderer рисует вне окружения приложения
        // (по умолчанию в светлой схеме), а токены Theme адаптивные.
        .environment(\.colorScheme, scheme)
    }
}

/// Подвал карточки: «RadarMap · radarmap.uz», строка о продукте и QR
/// на страницу установки. Тихий — данные карточки важнее; QR справа внизу,
/// не шире ~13 % карточки, и в сторис он вместе с подвалом выше полосы
/// интерфейса соцсети.
struct ShareInstallFooter: View {
    var body: some View {
        HStack(alignment: .center, spacing: Theme.Space.inset) {
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                // Бренд и адрес не переводятся — это имя и домен.
                Text(verbatim: "RadarMap · \(ShareInstallLink.caption)")
                    .font(.uiFree(15, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                Text("Карта камер и навигатор Узбекистана")
                    .font(.uiFree(12, .semibold))
                    .foregroundStyle(Theme.textTertiary)
            }
            // Картинка фиксированного размера: подвал не переносится и не
            // выталкивает QR, а ужимается.
            .lineLimit(1)
            .minimumScaleFactor(0.7)
            Spacer(minLength: Theme.Space.gap)
            ShareInstallQR()
        }
        .padding(.horizontal, Theme.Space.section)
        .padding(.top, Theme.Space.inset)
        .padding(.bottom, Theme.Space.edge)
    }
}

/// QR на страницу установки. Тёмные модули на белой плитке, а не светлые на
/// тёмной карточке: инвертированный код читает камера iPhone, но не каждый
/// сканер на Android, а карточку открывают и там.
struct ShareInstallQR: View {
    /// 68 pt из 540 — 12,6 % ширины: читается с экрана телефона, не спорит
    /// с данными.
    static let side: CGFloat = 68

    var body: some View {
        Group {
            if let image = ShareInstallLink.qr {
                // Без сглаживания: модуль должен остаться квадратом с резкой
                // границей, иначе масштаб ImageRenderer его размоет.
                Image(decorative: image, scale: 1)
                    .interpolation(.none)
                    .resizable()
                    .aspectRatio(1, contentMode: .fit)
            }
        }
        // Поле вокруг кода — тихая зона: без неё сканер не находит углы.
        // Плитка белая в любой теме: инвертированный код читает не всякий сканер.
        .padding(Theme.Space.tight)
        .frame(width: Self.side, height: Self.side)
        .background(Color(uiColor: Theme.rgb(0xFFFFFF)),
                    in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
    }
}

/// Адрес установки для карточек: подпись и QR из одной константы
/// (`AppConfig.installPageURL`).
enum ShareInstallLink {
    /// «radarmap.uz» — адрес без схемы и хвостового «/».
    static var caption: String { caption(for: AppConfig.installPageURL) }

    nonisolated static func caption(for url: URL) -> String {
        let path = url.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let host = url.host ?? url.absoluteString
        return path.isEmpty ? host : host + "/" + path
    }

    /// Один раз на процесс: адрес вкомпилирован, код не меняется.
    static let qr: CGImage? = qrImage(for: AppConfig.installPageURL.absoluteString)

    /// QR по модулю на пиксель (масштабирует SwiftUI). Уровень M — 15 %
    /// коррекции: хватает на сжатие соцсетью, а код остаётся крупным.
    nonisolated static func qrImage(for text: String) -> CGImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage,
              let image = CIContext(options: [.useSoftwareRenderer: false])
                .createCGImage(output, from: output.extent) else {
            Log.app.error("QR для карточки не построен")
            return nil
        }
        return image
    }
}

/// Карта на шеринг-карточке: занимает всё место между шапкой и итогом, размер
/// задаёт КОНТЕЙНЕР, картинка живёт в `overlay` и обрезается по нему.
///
/// Прямой путь — `Image.resizable().aspectRatio(.fill).frame(...).clipShape(...)` —
/// на деле не обрезает: картинка вылезает за рамку и выдавливает шапку и
/// футер. Здесь `Color.clear` фиксирует прямоугольник первым.
///
/// Снимок один на оба формата: высокий (под сторис), трек — в средней полосе
/// `trackAspect`, поэтому лента срезает сверху и снизу только карту. Ширина
/// снимка — ширина рамки (492 pt), подписи и щиты не растягиваются.
struct ShareMapFrame: View {
    let image: UIImage
    /// Во всю ширину карточки, без скругления и рамки.
    var bleed = false

    static let snapshotPixels = CGSize(width: 1032, height: 1216)
    /// Самая широкая рамка — лента вида «Скорость» с двумя панелями
    /// (≈ 492×230): трек вписан в неё, в остальных рамках карты просто больше.
    static let trackAspect = 2.2

    var body: some View {
        Color.clear
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .overlay {
                Image(uiImage: image)
                    .resizable()
                    .aspectRatio(contentMode: .fill)
            }
            .clipShape(RoundedRectangle(cornerRadius: bleed ? 0 : Theme.cornerPanel, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
                .strokeBorder(Theme.stroke, lineWidth: bleed ? 0 : 1))
            .overlay(alignment: .bottomTrailing) {
                Text(verbatim: "© OpenStreetMap")
                    .font(.uiFree(12, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                    .padding(Theme.Space.gap)
            }
    }
}

/// Итог на карточке — тот же герой, что в «Итогах»: «Пробег», километры 46,
/// «за рулём · поездки», вердикт у камер одной строкой и балл кольцом справа
/// (кольцо — только здесь и в разборе рейтинга) со словом уровня под ним:
/// число без слова чужому человеку ничего не говорит.
struct ShareHero: View {
    let distanceMeters: Double
    let facts: String
    let verdict: CameraVerdict?
    let score: Int?

    var body: some View {
        let parts = ItogiPeriodHero<EmptyView>.split(Formatting.distance(distanceMeters))
        HStack(alignment: .center, spacing: Theme.Space.edge) {
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text("Пробег")
                    .font(.uiFree(15, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                HStack(alignment: .firstTextBaseline, spacing: Theme.Space.tight) {
                    Text(verbatim: parts.number)
                        .font(.numeralFree(TypeRole.hero, .bold))
                        .foregroundStyle(Theme.textPrimary)
                    Text(verbatim: parts.unit)
                        .font(.uiFree(15, .semibold))
                        .foregroundStyle(Theme.textSecondary)
                }
                Text(facts)
                    .font(.uiFree(15))
                    .foregroundStyle(Theme.textSecondary)
                    .lineLimit(2)
                    .minimumScaleFactor(0.8)
                if let verdict {
                    Label {
                        Text(verdict.title)
                            .foregroundStyle(Theme.textPrimary)
                            .lineLimit(2)
                            .minimumScaleFactor(0.8)
                    } icon: {
                        Image(systemName: verdict.symbol)
                            .foregroundStyle(verdict.isClean ? Theme.success : Theme.danger)
                    }
                    .font(.uiFree(19, .semibold))
                    .padding(.top, Theme.Space.tight)
                }
            }
            Spacer(minLength: 0)
            if let score {
                VStack(spacing: Theme.Space.gap) {
                    RatingRing(rating: score, animated: false)
                        .frame(width: 104, height: 104)
                    Text(DrivingScore.level(for: score))
                        .font(.uiFree(13, .semibold))
                        .foregroundStyle(Theme.score(score))
                        .multilineTextAlignment(.center)
                        .lineLimit(2)
                        .frame(width: 128)
                }
            }
        }
        .padding(.horizontal, Theme.Space.section)
    }
}
