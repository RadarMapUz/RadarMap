//
//  AddCameraBar.swift
//  RadarMap
//
//  Нижняя панель прицела: что ставим (AddPointKind) и кто это увидит — своя
//  камера навсегда и только у вас или тренога для всех водителей.
//

import SwiftUI

struct AddCameraBar: View {
    /// Зовётся в body бара, а не экрана: центр карты и своя точка меняются часто.
    let tripod: () -> TripodAvailability
    let onCancel: () -> Void
    let onAdd: (AddPointKind, String) -> Void

    @State private var kind: AddPointKind = .speedCamera
    @State private var name = ""

    var body: some View {
        let tripodState = tripod()
        VStack(alignment: .leading, spacing: Theme.Space.inset) {
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text(kind == .tripod ? String(localized: "Где стоит тренога?")
                                     : String(localized: "Где стоит камера?"))
                    .font(.dense(19, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                Text("Подвиньте карту, чтобы прицел встал на неё")
                    .font(.dense(12))
                    .foregroundStyle(Theme.textSecondary)
            }
            .accessibilityElement(children: .combine)

            VStack(spacing: Theme.Space.tight) {
                ForEach(AddPointKind.allCases) { option in
                    tile(option, tripod: tripodState)
                }
            }

            Text(Self.consequence(kind, tripod: tripodState))
                .font(.dense(12))
                .foregroundStyle(Theme.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)

            if kind.isOwnCamera {
                TextField("Название (необязательно)", text: $name)
                    .font(.dense(15))
                    .textFieldStyle(.plain)
                    .padding(.horizontal, Theme.Space.inset)
                    .frame(minHeight: Theme.controlSize)
                    .background(Theme.background, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
                    .foregroundStyle(Theme.textPrimary)
            }

            HStack(spacing: Theme.Space.gap) {
                QuietButton(title: "Отмена", touch: .cancel, action: onCancel)
                    .frame(maxWidth: 140)
                // Отклик — по итогу сохранения или отметки (MapScreen.addPoint).
                PrimaryButton(title: kind == .tripod ? LocalizedStringKey("Радар!")
                                                     : LocalizedStringKey("Сохранить"),
                              systemImage: kind == .tripod ? Icon.reportRadar : "checkmark",
                              touch: .ownFeedback) {
                    onAdd(kind, kind.isOwnCamera ? name : "")
                }
                .disabled(kind == .tripod && !tripodState.isAvailable)
            }
        }
        .padding(Theme.Space.inset)
        .typeDensity(.dense)
        .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
    }

    /// Строка 44: значок и полное имя. Выбранная залита `accentFill`.
    /// Тренога выбирается и там, где её сейчас не поставить: прицел можно
    /// довести до места, а кнопка честно ждёт.
    private func tile(_ option: AddPointKind, tripod: TripodAvailability) -> some View {
        let selected = option == kind
        let open = option != .tripod || tripod.isAvailable
        let shape = RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous)
        return Button {
            withMotion { kind = option }
        } label: {
            HStack(spacing: Theme.Space.gap) {
                // Пунктирный кант — так свежая отметка водителей и встанет на карте.
                CameraIcon(kind: option.cameraType, side: 26, dashedRim: option == .tripod)
                    .opacity(open ? 1 : 0.55)
                Text(Self.title(option))
                    .font(.dense(15, .semibold))
                    .foregroundStyle(selected ? Theme.onAccentFill : Theme.textPrimary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, Theme.Space.inset)
            .frame(maxWidth: .infinity, minHeight: Theme.controlSize)
            .background(selected ? Theme.accentFill : Theme.background, in: shape)
            .contentShape(shape)
        }
        .buttonStyle(PressableStyle(.choice))
        .accessibilityLabel(Text(Self.title(option)))
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private static func title(_ option: AddPointKind) -> String {
        switch option {
        case .speedCamera:  return String(localized: "Камера скорости")
        case .signalCamera: return String(localized: "Камера на светофоре")
        case .tripod:       return ReportWords.title(.tripod)
        }
    }

    private static func consequence(_ option: AddPointKind, tripod: TripodAvailability) -> String {
        switch option {
        case .speedCamera:  return String(localized: "Меряет скорость · только у вас")
        case .signalCamera: return String(localized: "Светофор и полосы · только у вас")
        case .tripod:
            if let passed = tripod.observedAt {
                return String(format: String(localized: "Вы проезжали здесь в %@ · увидят все водители"),
                              Formatting.clock(passed))
            }
            return tripod.note ?? String(localized: "Увидят все водители · исчезнет сама")
        }
    }
}

extension TripodAvailability {
    /// Почему отметку для всех пальцем сейчас не поставить; nil — можно.
    var note: String? {
        switch self {
        case .available, .passedBy: return nil
        case .tooFar:
            return String(localized: "Только рядом с вами или там, где вы проезжали за последние 3 часа")
        case .noPosition:
            return String(localized: "Нужна геопозиция — или место, где вы проезжали за последние 3 часа")
        case .reportsOff: return String(localized: "Отметки водителей сейчас выключены")
        }
    }
}

/// Прицел постановки: в середине видимой карты (AddPointAim) — там же, откуда
/// движок берёт координату. Точка в центре — ровно место установки.
struct AddPointCrosshair: View {
    let frame: MapFrameState

    private static let ring: CGFloat = 46
    private static let dot: CGFloat = 8

    var body: some View {
        GeometryReader { geo in
            let aim = AddPointAim.point(width: geo.size.width, height: geo.size.height, insets: frame.insets)
            mark
                .position(aim)
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    /// Белый кант под синим — заметно и на светлой карте, и на ночной.
    private var mark: some View {
        ZStack {
            Circle()
                .stroke(Theme.onAccentFill, lineWidth: 6)
            Circle()
                .stroke(Theme.accentFill, lineWidth: 3)
            ForEach(0..<4, id: \.self) { quarter in
                Capsule()
                    .fill(Theme.accentFill)
                    .overlay(Capsule().stroke(Theme.onAccentFill, lineWidth: 1))  // lint:allow рисунок прицела, не поверхность
                    .frame(width: 3, height: 12)
                    .offset(y: -Self.ring / 2)
                    .rotationEffect(.degrees(Double(quarter) * 90))
            }
            Circle()
                .fill(Theme.accentFill)
                .overlay(Circle().stroke(Theme.onAccentFill, lineWidth: 2))
                .frame(width: Self.dot, height: Self.dot)
        }
        .frame(width: Self.ring, height: Self.ring)
    }
}
