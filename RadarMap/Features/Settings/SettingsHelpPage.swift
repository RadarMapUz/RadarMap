//
//  SettingsHelpPage.swift
//  RadarMap
//
//  Ответы на вопросы, которые чаще всего приходят в «Написать разработчику».
//  Последняя строка ответа — переход туда, где это решается, а не текст-путь
//  из четырёх уровней. Пути в текстах — по корню настроек 08.12.
//

import SwiftUI

struct HelpSettingsPage: View {
    @Environment(AppEnvironment.self) private var env
    @State private var showFeedback = false
    @State private var showsRecall = false

    private struct Item {
        let icon: String
        let question: LocalizedStringResource
        let answer: [LocalizedStringKey]
        /// Переход в конце ответа: подпись и маршрут страницы настроек.
        var link: (title: LocalizedStringResource, route: String)? = nil
        /// Строка «названо заранее» — в ответе о молчании.
        var showsRecall = false
    }

    private struct Group {
        let title: LocalizedStringKey
        let items: [Item]
    }

    private let groups: [Group] = [
        Group(title: "За рулём", items: [
            Item(icon: "speaker.slash.fill", question: "Почему не сказало о камере?",
                 answer: [
                    "Проверьте звук — кнопка с динамиком на карте. Чаще всего молчит скрытая камера.",
                    "Знакомые камеры без превышений молчат намеренно: на карте у них зелёная галочка (Настройки → Приложение учится).",
                    "Не подошло — нажмите «Не предупредила» на карточке «Поездка сохранена» или у проезда в Итогах: разберём случай.",
                 ],
                 link: ("Открыть «Скрытые камеры»", "hidden"), showsRecall: true),
            Item(icon: "speaker.wave.2.fill", question: "Как выключить голос",
                 answer: [
                    "Профиль «Тихий» — ни слова: камеру показывает панель, отмечает вибрация.",
                    "Кнопка с динамиком на карте выключает звук до конца поездки.",
                 ],
                 link: ("Открыть «Камеры и звук»", "alerts")),
            Item(icon: "square.2.layers.3d.top.filled", question: "Можно ли пользоваться вместе с Яндекс Навигатором?",
                 answer: [
                    "Да. Начните поездку в RadarMap (или она начнётся сама), затем откройте Яндекс: голос о камерах прозвучит поверх него.",
                    "Нужен доступ к геопозиции «Всегда», и приложение нельзя закрывать смахиванием.",
                    "В CarPlay баннер о камере виден, если маршрут ведёт RadarMap; если Яндекс — предупредит голос.",
                 ]),
            Item(icon: "character.bubble", question: "Почему в CarPlay «arrival» и «km» не по-русски?",
                 answer: [
                    "Время прибытия и километры в карточке CarPlay печатает система — на языке iPhone (Настройки iPhone → Основные → Язык и регион).",
                    "Подсказки, баннеры и голос RadarMap — на языке приложения.",
                 ]),
            Item(icon: "questionmark.circle.fill", question: "Что значат полупрозрачные отметки с «?»",
                 answer: [
                    "Это отметки водителей, которые ещё никто не подтвердил. Приложение предупреждает и о них.",
                    "Подтвердить или опровергнуть — в карточке отметки или ответом на «радар ещё стоял?» после проезда.",
                 ]),
            Item(icon: "exclamationmark.triangle.fill", question: "Зачем отмечать треноги?",
                 answer: [
                    "С 30.10.2026 знак перед треногой не обязателен — поэтому отметки водителей важнее.",
                    "Ответ «Стоит» или «Уже нет» после проезда держит отметку свежей для всех.",
                 ]),
            Item(icon: "mappin.slash", question: "Камеры уже нет или она стоит не там",
                 answer: [
                    "Откройте карточку камеры и нажмите «Камеры больше нет» или «Стоит не там».",
                    "До проверки модератором камера продолжает предупреждать — так безопаснее.",
                 ]),
            Item(icon: "wifi.slash", question: "Почему маршрут не строится без интернета?",
                 answer: [
                    "Маршрут считает наш сервер, поэтому без интернета новый маршрут не построить.",
                    "Карта скачанной области и предупреждения о камерах работают и без связи.",
                 ],
                 link: ("Открыть «Офлайн-карты»", "offline")),
        ]),
        Group(title: "Телефон", items: [
            Item(icon: "car.fill", question: "Начать поездку без Bluetooth",
                 answer: [
                    "Старт «Авто» начинает поездку сам, как только машина поехала, — Bluetooth не нужен.",
                    "«Умный» без своей магнитолы сначала спросит «вы за рулём?». Всегда можно начать кнопкой на карте.",
                 ],
                 link: ("Открыть «Поездка»", "trip")),
            Item(icon: "location.fill", question: "Зачем доступ к геопозиции «Всегда»?",
                 answer: [
                    "Без него поездка не начнётся сама, пока приложение свёрнуто, и о камерах оно промолчит.",
                    "На сервер уходят запрос маршрута, отметки, «Поделиться прибытием» и куски пути для пробок — их выключает «Помогать с пробками» (Настройки → Конфиденциальность).",
                 ],
                 link: ("Открыть «Разрешения»", "permissions")),
            Item(icon: "battery.75percent", question: "Сколько тратится батареи?",
                 answer: [
                    "Вне поездки — почти ничего: приложение просыпается только у камер.",
                    "В поездке GPS работает постоянно, но вдали от камер точность снижается сама.",
                    "Больше всего тратит экран: при доступе «Всегда» его можно погасить — о камерах предупредит голос.",
                 ]),
            Item(icon: "externaldrive.fill", question: "Как перенести поездки?",
                 answer: [
                    "Настройки → История поездок → «В iCloud» — на новом iPhone с тем же Apple ID история появится сама.",
                    "Без iCloud — «Сохранить копию в файл» там же, на новом телефоне — «Восстановить из файла».",
                    "На наш сервер история не уходит ни так, ни так.",
                 ],
                 link: ("Открыть «История поездок»", "history")),
        ]),
    ]

    var body: some View {
        Form {
            ForEach(Array(groups.enumerated()), id: \.offset) { _, group in
                Section {
                    ForEach(Array(group.items.enumerated()), id: \.offset) { _, item in
                        DisclosureGroup {
                            VStack(alignment: .leading, spacing: 10) {
                                ExplainerBullets(lines: item.answer.map { Text($0) })
                                if item.showsRecall { recallLine }
                            }
                            .padding(.vertical, 4)
                            if let link = item.link {
                                NavigationLink(value: link.route) {
                                    Text(link.title).foregroundStyle(Theme.accent)
                                }
                            }
                        } label: {
                            RowContent(symbol: item.icon, title: String(localized: item.question))
                        }
                        .tint(Theme.accent)
                    }
                } header: {
                    FormHeader(group.title)
                }
            }
            Section {
                Button("Написать разработчику") { showFeedback = true }
            } footer: {
                FormFooter("Не нашли ответа — напишите нам.")
            }
        }
        .settingsPage("Помощь")
        .sheet(isPresented: $showFeedback) { FeedbackFormView() }
        .sheet(isPresented: $showsRecall) { AlertRecallInfoSheet(tally: env.trip.alertRecall) }
    }

    /// «Названо заранее: 92 % · 46 из 50» — сколько камер на вашей дороге
    /// приложение назвало дальше 80 метров, за всё время.
    @ViewBuilder private var recallLine: some View {
        let tally = env.trip.alertRecall
        if let recall = tally.recall, tally.ours >= AppConfig.recallMinPassesToShow {
            Button {
                showsRecall = true
            } label: {
                Text(String(format: String(localized: "Названо заранее: %1$lld %% · %2$lld из %3$lld"),
                            Int((recall * 100).rounded()), tally.warned, tally.ours))
                    .font(.rounded(15, .semibold).monospacedDigit())
                    .foregroundStyle(recall >= AppConfig.recallGoodShare ? Theme.success : Theme.warning)
            }
            .buttonStyle(PressableStyle())
        }
    }
}
