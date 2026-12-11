//
//  ItogiSegmentBar.swift
//  RadarMap
//
//  «Неделя · Месяц · Всё время» на цвете шапки «Итогов»: выбранный — белая
//  плашка с текстом цвета раздела, она переезжает к нажатому.
//

import SwiftUI

struct ItogiSegmentBar: View {
    @Binding var selection: ItogiSegment

    @Namespace private var pill
    @Environment(\.bandTint) private var tint

    var body: some View {
        HStack(spacing: Theme.Space.tight) {
            ForEach(ItogiSegment.allCases) { item in
                let chosen = item == selection
                Button {
                    guard !chosen else { return }
                    withMotion(Motion.standard) { selection = item }
                } label: {
                    Text(item.title)
                        .font(.ui(15, chosen ? .bold : .semibold))
                        .foregroundStyle(chosen ? tint : Theme.onAccentFill)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                        .frame(maxWidth: .infinity, minHeight: Theme.controlSize - Theme.Space.tight)
                        .background {
                            if chosen {
                                RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous)
                                    .fill(Theme.onAccentFill)
                                    .matchedGeometryEffect(id: "pill", in: pill)
                            }
                        }
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle(.choice))
                .accessibilityAddTraits(chosen ? [.isButton, .isSelected] : .isButton)
            }
        }
        .padding(Theme.Space.tight)
        .background(Theme.Band.control,
                    in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        .accessibilityElement(children: .contain)
        .accessibilityLabel(Text("Период"))
        .sensoryFeedback(.selection, trigger: selection)
    }
}
