//
//  MapViewControls.swift
//  RadarMap
//
//  Кнопки вида карты, как у навигаторов: компас, 2D/3D, масштаб, звук.
//
//  Все — ЛИСТЬЯ: каждая читает только своё (поворот карты, 3D, звук), и
//  главный экран из-за них не пересобирается — его body и так на пределе
//  (docs/perf_audit_2026-10-07.md). Действуют на общий MapState, поэтому
//  значат одно и то же на карте Apple и на движке.
//

import SwiftUI

/// Компас: виден, только когда карта повёрнута. Стрелка показывает север;
/// тап — север вверх и слежение за машиной. Вечный компас при карте строго
/// на север не значит ничего — поэтому он и прячется (как у системных карт).
struct MapCompassButton: View {
    @Environment(AppEnvironment.self) private var env
    let map: MapState

    var body: some View {
        if map.isRotated {
            Button {
                map.showNorth(coordinate: env.location.currentCoordinate,
                              inTrip: env.location.isTripActive)
            } label: {
                // Нейтральная «N» с остриём на север, а не красная стрелка:
                // красное на этой карте значит камеру, а стрелка путалась с
                // соседней кнопкой «по ходу» (аудит 19.10, 4.1).
                VStack(spacing: -1) {
                    Image(systemName: "arrowtriangle.up.fill")
                        .font(.dense(12, .bold))
                    Text(verbatim: "N")
                        .font(.dense(15, .heavy))
                }
                .foregroundStyle(Theme.textPrimary)
                .rotationEffect(.degrees(-map.displayedDirection))
                .controlCircle()
            }
            .buttonStyle(PressableStyle())
            .tapTarget()
            .accessibilityLabel(Text("Север вверху"))
            .transition(.scale.combined(with: .opacity))
        }
    }
}

/// «+ / −» одной капсулой. Сдвигают автозум вдвое за нажатие, а не
/// выключают его: на скорости карта по-прежнему отодвигается сама.
struct MapZoomButtons: View {
    let map: MapState

    var body: some View {
        VStack(spacing: 0) {
            zoomButton("plus", delta: 1, label: "Приблизить")
            Rectangle().fill(Theme.stroke).frame(width: 24, height: 1)
            zoomButton("minus", delta: -1, label: "Отдалить")
        }
        // Тень у капсулы, а не у глифов поверх неё (см. View.statCard).
        .background {
            Capsule().fill(Theme.surface)
                .shadow(color: Theme.shadowInk.opacity(0.18), radius: 8, y: 3)
        }
        .overlay(Capsule().strokeBorder(Theme.edgeControl, lineWidth: 1))
    }

    private func zoomButton(_ symbol: String, delta: Double, label: LocalizedStringKey) -> some View {
        Button {
            map.zoomStep(delta)
        } label: {
            // Вес глифа — как у всех кругов колонки (CircleControlFace).
            Image(systemName: symbol)
                .font(.dense(19, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .frame(width: Theme.controlSize, height: Theme.controlSize)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(Text(label))
    }
}

/// Круг звука (решение владельца 08.12): одно касание — «Без звука до конца
/// поездки» (тот же TripMute, что кнопка в окне камеры) и плашка «Вернуть»
/// внизу; звук выключен — круг янтарный, перечёркнутый, касание возвращает
/// звук. Долгое нажатие — меню звука («Оповещения»). Вибрация и окно камеры
/// остаются: камера не пропадает, она молчит.
struct MapMuteButton: View {
    @Environment(AppEnvironment.self) private var env
    let map: MapState
    let onMenu: () -> Void
    /// Долгое нажатие сработало — отпускание пальца не должно ещё и
    /// переключить звук.
    @State private var longPressed = false

    var body: some View {
        let muted = env.settings.isMuted
        Button {
            if longPressed { longPressed = false; return }
            if muted {
                env.settings.setMuted(false)
            } else {
                env.settings.setMuted(true, untilTripEnd: true)
                env.alerts.hush()   // тишина сразу, а не после фразы
                withMotion(Motion.standard) { map.noteMutedByCircle() }
            }
        } label: {
            Image(systemName: muted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                .font(.dense(19, .semibold))
                // Охра `warning`, а не красный (33H3): красный на карте — только
                // камера и штраф; выключенный звук — «внимание», не «опасность».
                .foregroundStyle(muted ? Theme.warning : Theme.textPrimary)
                .controlCircle()
                .overlay {
                    if muted { Circle().strokeBorder(Theme.warning, lineWidth: 2) }
                }
        }
        .buttonStyle(PressableStyle())
        .tapTarget()
        .simultaneousGesture(LongPressGesture(minimumDuration: 0.45).onEnded { _ in
            longPressed = true
            onMenu()
        })
        // Палец отпустили — где угодно, хоть мимо кнопки: флаг долгого нажатия
        // гаснет чуть позже действия кнопки, иначе следующее касание «без
        // звука» у камеры проглатывалось бы.
        .simultaneousGesture(DragGesture(minimumDistance: 0).onEnded { _ in
            guard longPressed else { return }
            Task {
                await Task.pause(seconds: 0.15)
                longPressed = false
            }
        })
        .accessibilityLabel(muted ? Text("Звук выключен") : Text("Звук включён"))
        .accessibilityHint(muted ? Text("Включить звук")
                                 : Text(verbatim: TripMute.title(isTripActive: env.location.isTripActive)))
        .accessibilityAction(named: Text("Меню звука")) { onMenu() }
    }
}
