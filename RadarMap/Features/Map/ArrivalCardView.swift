//
//  ArrivalCardView.swift
//  RadarMap
//
//  Карточка «Вы на месте»: итоги пути в момент прибытия к цели маршрута.
//
//  Стоит ВМЕСТО нижней панели поездки, а не поверх экрана. Раньше она
//  висела над всем, закрывала кнопки справа, а снизу одновременно оставалась
//  панель поездки со своим «стоп» — две кнопки «завершить» на одном экране
//  (docs/plan_drive_ux_2026-10-07.md, п. 6). Теперь кнопка одна — здесь;
//  где карточку показывать, решает TripScreenLayout. «Ещё не приехал» —
//  если прибытие решило рано: маршрут и ведение к той же цели возвращаются
//  (RouteService.resumeAfterArrival, план 11.12).
//

import SwiftUI

struct ArrivalCardView: View {
    @Environment(AppEnvironment.self) private var env
    let arrival: RouteService.ArrivalSummary
    let onDismiss: () -> Void

    @State private var isArmed = false
    @State private var disarmTask: Task<Void, Never>?

    /// На ходу — двумя касаниями, как «Стоп» в панели поездки (порог тот же,
    /// что у экрана машины): слепой тап по карточке иначе заканчивал поездку.
    private var needsConfirm: Bool { env.location.speedKmh >= AppConfig.carPlayEndTripConfirmKmh }

    var body: some View {
        VStack(spacing: Theme.Space.inset) {
            // Без зелёного флага в круге: зелёный поверх карты — не «приехали»,
            // а вердикт «в норме» (docs/design_language.md, 2.4), а значок
            // здесь ничего не различает (раздел 3).
            HStack(spacing: Theme.Space.inset) {
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    Text(verbatim: arrival.name.isEmpty
                         ? String(localized: "Приехали")
                         : String(format: String(localized: "Приехали: %@"), arrival.name))
                        .font(.dense(19, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                    // Кнопка — чтобы закрыть сразу: на стоянке у цели поездка
                    // закроется сама (ArrivalFinish). В «Ручном» следить некому — и подписи нет.
                    if env.location.isTripActive, env.location.arrivalWatch != nil {
                        Text("Завершится сама, когда встанете")
                            .font(.dense(15, .regular))
                            .foregroundStyle(Theme.textSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                Spacer(minLength: 0)
            }
            .accessibilityElement(children: .combine)

            // Единственная «завершить» на экране: панель поездки с её «стоп»
            // на это время убрана (TripScreenLayout.showsTripBar), «Радар!» тоже.
            if env.location.isTripActive {
                VStack(spacing: Theme.Space.tight) {
                    PrimaryButton(title: isArmed ? LocalizedStringKey("Точно? Нажмите ещё раз")
                                                 : LocalizedStringKey("Завершить поездку"),
                                  systemImage: isArmed ? "questionmark" : "stop.fill",
                                  touch: .ownFeedback, action: tapEnd)
                    if needsConfirm {
                        Text("На ходу — двойным касанием")
                            .font(.dense(15, .regular))
                            .foregroundStyle(Theme.textSecondary)
                    }
                }
            }
            if env.route.canResumeArrival {
                SecondaryButton(title: "Ещё не приехал", systemImage: "arrow.uturn.backward",
                                action: resume)
            }
            QuietButton(title: "Свернуть", touch: .cancel, action: onDismiss)
        }
        .padding(Theme.Space.edge)
        .frame(maxWidth: .infinity)
        .typeDensity(.dense)
        .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
        .transition(.move(edge: .bottom).combined(with: .opacity))
        .onAppear {
            UINotificationFeedbackGenerator().notificationOccurred(.success)
        }
        .onDisappear { disarmTask?.cancel() }
        // Поехали дальше (искать парковку) — карточка сворачивается сама:
        // иначе до конца поездки не было бы ни «Стоп», ни «Радар!», ни колонки.
        .onChange(of: collapses, initial: true) { _, collapse in
            if collapse { onDismiss() }
        }
        .task(id: env.location.isTripActive) {
            // Пока поездка идёт, карточка не гаснет: убирает её «Свернуть» или
            // конец поездки. Без поездки — сама, водителю не до кнопок.
            guard !env.location.isTripActive else { return }
            await Task.pause(seconds: 12)
            onDismiss()
        }
    }

    private var collapses: Bool {
        let location = env.location
        let meters: Double? = {
            guard let target = arrival.destination, let here = location.currentCoordinate else { return nil }
            return GeoMath.fastDistance(here.latitude, here.longitude, target.lat, target.lon)
        }()
        return TripScreenLayout.collapsesArrival(isTripActive: location.isTripActive,
                                                 speedKmh: location.speedKmh, metersFromTarget: meters)
    }

    private func tapEnd() {
        disarmTask?.cancel()
        guard needsConfirm else {
            isArmed = false
            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            finish()
            return
        }
        guard isArmed else {
            isArmed = true
            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            disarmTask = Task {
                // Ошибка sleep — только отмена задачи; что делать после неё, решает проверка ниже.
                try? await Task.sleep(for: .seconds(3))
                guard !Task.isCancelled else { return }
                isArmed = false
            }
            return
        }
        isArmed = false
        UINotificationFeedbackGenerator().notificationOccurred(.success)
        finish()
    }

    private func resume() {
        env.location.stopArrivalWatch()
        withMotion(Motion.standard) {
            env.route.resumeAfterArrival(here: env.location.currentCoordinate)
        }
    }

    private func finish() {
        env.location.endTrip()
        onDismiss()
    }
}
