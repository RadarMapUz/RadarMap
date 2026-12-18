//
//  CameraDetailHost.swift
//  RadarMap
//
//  Оболочка листа деталей камеры — одна на всё время, пока лист открыт
//  (CameraSelection). Камеру, выбранную на карте под листом, она меняет
//  внутри, не закрывая лист: размер листа остаётся, а содержимое — своё у
//  каждой камеры (`.id(поколение)`), чтобы начатый ответ, подтверждение и
//  прокрутка прежней камеры не перешли к новой.
//
//  Размеры: «кратко» — шапка и карточка фактов (высота по содержимому, не
//  процент экрана), средний — с ответами «на месте?», большой — всё. Над
//  кратким и средним карта остаётся живой: её можно двигать и выбирать на
//  ней другую камеру. Верх листа уходит в MapState уже установившимся —
//  по нему карта решает, не закрыт ли выбранный значок.
//

import SwiftUI
import UIKit

struct CameraDetailHost: View {
    let map: MapState
    var onRoute: ((Camera) -> Void)?

    /// Пространство листа: от его верха меряется высота краткого размера.
    static let space = "cameraDetailSheet"

    private enum Size { case peek, medium, large }

    /// Последняя измеренная высота краткого размера: следующий лист сразу
    /// открывается своей высотой, а не догадкой.
    private static var lastPeek = AppConfig.cameraDetailPeekDefault

    /// На крупном тексте краткий размер не вмещает и шапку — начинаем со среднего.
    @State private var size: Size = UIApplication.shared.preferredContentSizeCategory
        .isAccessibilityCategory ? .medium : .peek
    @State private var peek: CGFloat = CameraDetailHost.lastPeek
    @State private var windowHeight: CGFloat = 0
    /// Последняя показанная камера: лист уезжает, а выбор уже пуст.
    @State private var shown: Shown?
    @State private var scroll = ScrollPosition(edge: .top)
    /// Верх листа в точках окна, ещё не установившийся.
    @State private var rawCoverTop: CGFloat?

    private struct Shown: Equatable {
        let camera: Camera
        let generation: Int
    }

    var body: some View {
        // Пока лист уезжает, в нём — прежняя камера: выбранная за это время
        // откроется своим листом после него.
        let selection = map.cameraSelection
        let current = (selection.isPresented ? selection.camera : nil)
            .map { Shown(camera: $0, generation: selection.generation) } ?? shown
        ZStack(alignment: .top) {
            if let current {
                CameraDetailSheet(camera: current.camera,
                                  generation: current.generation,
                                  scrollPosition: $scroll,
                                  isCurrent: { map.cameraSelection.isCurrent($0) },
                                  close: { map.closeCameraDetail(generation: $0) },
                                  onRoute: onRoute,
                                  onPeekHeight: { measured(peek: $0, generation: current.generation) })
                    .id(current.generation)
                    .transition(.opacity)
            }
        }
        .motionAnimation(.easeInOut(duration: AppConfig.cameraDetailSwapSeconds), value: current?.generation)
        .coordinateSpace(.named(Self.space))
        // На кратком размере лист не прокручивается: тянуть его вверх — это
        // и есть «показать больше», а высота краткого меряется от начала.
        .scrollDisabled(size == .peek && peekFits)
        .presentationDetents(Set(detents), selection: detentBinding)
        .presentationBackgroundInteraction(.enabled(upThrough: .medium))
        .background {
            WindowFrameReader { frame, height in
                rawCoverTop = frame.minY.rounded()
                if windowHeight != height { windowHeight = height }
            }
            .allowsHitTesting(false)
            .accessibilityHidden(true)
        }
        // Пока лист тянут, верх меняется на каждом кадре — карте нужен
        // только установившийся.
        .task(id: rawCoverTop) {
            try? await Task.sleep(for: .seconds(AppConfig.cameraDetailSettleSeconds))
            guard !Task.isCancelled else { return }
            map.setCameraCoverTop(rawCoverTop)
        }
        .onChange(of: current?.generation, initial: true) { old, new in
            if let current { shown = current }
            guard old != nil, old != new else { return }
            scroll = ScrollPosition(edge: .top)
        }
        .task(id: current?.generation) {
            // VoiceOver — к шапке новой камеры, один раз за серию быстрых смен.
            guard UIAccessibility.isVoiceOverRunning else { return }
            try? await Task.sleep(for: .seconds(AppConfig.cameraDetailVoiceOverDelay))
            guard !Task.isCancelled else { return }
            UIAccessibility.post(notification: .screenChanged, argument: nil)
        }
        .onChange(of: peekFits) { _, fits in
            if !fits, size == .peek { size = .medium }
        }
    }

    // MARK: - Размеры

    /// Краткий размер имеет смысл, пока он заметно ниже среднего (половина окна).
    private var peekFits: Bool {
        windowHeight <= 0 || peek < windowHeight * AppConfig.cameraDetailPeekMaxShare
    }

    private var peekDetent: PresentationDetent { .height(peek) }

    private var detents: [PresentationDetent] {
        (peekFits ? [peekDetent] : []) + [.medium, .large]
    }

    private var detentBinding: Binding<PresentationDetent> {
        Binding(get: {
            switch size {
            case .peek: peekFits ? peekDetent : .medium
            case .medium: .medium
            case .large: .large
            }
        }, set: { detent in
            let next: Size = detent == .large ? .large : detent == .medium ? .medium : .peek
            guard next != size else { return }
            size = next
            // Обратно в краткий — к началу, сразу и без анимации: в нём лист
            // не прокручивается, и замер высоты идёт от начала.
            if next == .peek {
                var jump = Transaction()
                jump.disablesAnimations = true
                withTransaction(jump) { scroll.scrollTo(edge: .top) }
            }
        })
    }

    private func measured(peek value: CGFloat, generation: Int) {
        // Мерить можно только с начала: на среднем и большом содержимое
        // прокручено, и высота вышла бы меньше.
        guard size == .peek, map.cameraSelection.isCurrent(generation), value.isFinite, value > 0 else { return }
        let rounded = value.rounded(.up)
        guard abs(rounded - peek) >= 1 else { return }
        peek = rounded
        Self.lastPeek = rounded
    }
}

/// Рамка вида в точках окна — для сравнения с картой из другой иерархии
/// (лист и карта лежат в одном окне, но в разных контроллерах).
struct WindowFrameReader: UIViewRepresentable {
    let onChange: (CGRect, CGFloat) -> Void

    func makeUIView(context: Context) -> ReaderView {
        let view = ReaderView()
        view.isUserInteractionEnabled = false
        view.onChange = onChange
        return view
    }

    func updateUIView(_ view: ReaderView, context: Context) {
        view.onChange = onChange
        view.report()
    }

    final class ReaderView: UIView {
        var onChange: ((CGRect, CGFloat) -> Void)?
        private var last: CGRect?

        override func layoutSubviews() {
            super.layoutSubviews()
            report()
        }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            report()
        }

        func report() {
            guard let window else { return }
            let frame = convert(bounds, to: nil)
            guard frame != last, frame.minY.isFinite, frame.height > 0 else { return }
            last = frame
            let height = window.bounds.height
            // Не во время обновления SwiftUI: отчёт пишет состояние.
            DispatchQueue.main.async { [onChange] in onChange?(frame, height) }
        }
    }
}
