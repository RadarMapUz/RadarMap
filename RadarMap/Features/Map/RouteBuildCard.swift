//
//  RouteBuildCard.swift
//  RadarMap
//
//  Карточка хода построения маршрута: стадия, куда, «Отмена», при неудаче —
//  что случилось и «Повторить». Появляется в момент касания, ещё до GPS и сети.
//  Отдельная вью: смены стадий не пересобирают экран карты.
//

import SwiftUI

struct RouteBuildCard: View {
    @Environment(AppEnvironment.self) private var env
    let onRetry: (RouteBuildFlow.Target) -> Void

    private let shape = RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)

    var body: some View {
        Group {
            switch env.route.buildFlow.state {
            case .idle:
                EmptyView()
            case .working(let target, let stage, let slow):
                working(target, stage: stage, slow: slow)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            case .failed(let target, let failure):
                failed(target, failure: failure)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .motionAnimation(Motion.standard, value: env.route.buildFlow.state)
    }

    private func working(_ target: RouteBuildFlow.Target, stage: RouteBuildFlow.Stage, slow: Bool) -> some View {
        HStack(spacing: Theme.Space.inset) {
            ProgressView()
                .controlSize(.regular)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text(verbatim: String(format: String(localized: "Строим маршрут: %@"), target.name))
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(1)
                Text(verbatim: slow ? String(localized: "Сеть медленная, ещё немного…") : stage.title)
                    .font(.dense(12, .semibold))
                    .foregroundStyle(slow ? Theme.warning : Theme.textSecondary)
                    .lineLimit(1)
                    .contentTransition(.opacity)
            }
            Spacer(minLength: 0)
            PillButton(title: String(localized: "Отмена"), style: .quiet, touch: .cancel) {
                env.route.cancelBuild()
            }
        }
        .padding(.horizontal, Theme.Space.inset)
        .padding(.vertical, Theme.Space.gap)
        .mapSurface(shape)
        .accessibilityElement(children: .contain)
    }

    private func failed(_ target: RouteBuildFlow.Target, failure: RouteBuildFlow.Failure) -> some View {
        HStack(spacing: Theme.Space.inset) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.dense(19, .semibold))
                .foregroundStyle(Theme.warning)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text(verbatim: failure.title ?? env.route.errorMessage ?? String(localized: "Маршрут не построен"))
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(2)
                    .minimumScaleFactor(0.85)
                if let hint = failure.hint {
                    Text(verbatim: hint)
                        .font(.dense(12, .regular))
                        .foregroundStyle(Theme.textSecondary)
                        .lineLimit(2)
                }
            }
            Spacer(minLength: 0)
            if RouteBuildFlow.canRetry(target, failure) {
                PillButton(title: String(localized: "Повторить"), touch: .primary) { onRetry(target) }
            }
            CloseButton { env.route.dismissBuildFailure() }
        }
        .padding(.horizontal, Theme.Space.inset)
        .padding(.vertical, Theme.Space.gap)
        .mapSurface(shape)
        .accessibilityElement(children: .contain)
    }
}
