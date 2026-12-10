//
//  FeedbackFormView.swift
//  RadarMap
//
//  «Написать разработчику»: свободное сообщение + необязательный контакт.
//  Каждое сообщение читается вручную — это главный канал беты и прода.
//

import SwiftUI

struct FeedbackFormView: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss

    private enum SendState: Equatable { case idle, sending, sent, queued }
    @State private var message = ""
    @State private var contact = ""
    @State private var state: SendState = .idle
    @State private var confirmsDiscard = false
    @FocusState private var messageFocused: Bool

    /// Есть набранный и ещё не отправленный текст — его нельзя терять молча.
    private var hasDraft: Bool {
        state == .idle && !message.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: Theme.Space.edge) {
                    if state == .sent || state == .queued {
                        sentCard
                    } else {
                        editor
                    }
                }
                .padding(Theme.Space.edge)
            }
            .background(Theme.background)
            .navigationTitle("Написать разработчику")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                // «Закрыть» и смахивание вниз выбрасывали набранное сообщение
                // без вопроса — а это часто пять минут описания бага. С текстом
                // лист закрывается только через подтверждение.
                ToolbarItem(placement: .cancellationAction) {
                    Button("Отмена") {
                        if hasDraft { confirmsDiscard = true } else { dismiss() }
                    }
                }
                if state == .idle {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Отправить") { send() }
                            .disabled(message.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
            }
            .confirmationDialog("Удалить сообщение?", isPresented: $confirmsDiscard,
                                titleVisibility: .visible) {
                Button("Удалить", role: .destructive) { dismiss() }
                Button("Продолжить писать", role: .cancel) {}
            }
        }
        .interactiveDismissDisabled(hasDraft)
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
    }

    @ViewBuilder private var editor: some View {
        Text("Нашли ошибку или есть идея? Мы читаем каждое сообщение.")
            .font(.ui(15))
            .foregroundStyle(Theme.textSecondary)

        TextEditor(text: $message)
            .font(.ui(15))
            .foregroundStyle(Theme.textPrimary)
            .scrollContentBackground(.hidden)
            .focused($messageFocused)
            .frame(minHeight: 140)
            .padding(Theme.Space.inset)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
            .overlay(alignment: .topLeading) {
                if message.isEmpty {
                    Text("Опишите проблему или идею…")
                        .font(.ui(15))
                        .foregroundStyle(Theme.textTertiary)
                        .padding(.top, Theme.Space.edge)
                        .padding(.leading, Theme.Space.edge)
                        .allowsHitTesting(false)
                }
            }

        Text("Контакт для ответа (необязательно)")
            .font(.ui(12, .semibold))
            .foregroundStyle(Theme.textSecondary)
            .padding(.bottom, -Theme.Space.gap)
        TextField("Телефон или Telegram", text: $contact)
            .accessibilityLabel(Text("Контакт для ответа (необязательно)"))
            .font(.ui(15))
            .foregroundStyle(Theme.textPrimary)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .padding(.horizontal, Theme.Space.edge)
            .padding(.vertical, Theme.Space.inset)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))

        if state == .sending {
            HStack(spacing: Theme.Space.gap) {
                ProgressView().controlSize(.small)
                Text("Отправляем…")
                    .font(.ui(15, .regular))
                    .foregroundStyle(Theme.textSecondary)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, Theme.Space.inset)
        } else {
            Text(String(format: String(localized: "К письму приложим версию %@."), SettingsView.appVersionShort))
                .font(.ui(12))
                .foregroundStyle(Theme.textTertiary)
        }
    }

    /// Честный итог: «отправлено» либо «сохранено в очередь» — не врём про сеть.
    private var sentCard: some View {
        let queued = state == .queued
        return VStack(spacing: Theme.Space.inset) {
            IconBadge(symbol: queued ? "tray.full.fill" : "checkmark.circle.fill",
                      size: 44)
            Text(queued ? String(localized: "Спасибо! Отправим, когда появится связь.")
                        : String(localized: "Спасибо! Мы читаем каждое сообщение."))
                .font(.ui(19, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, Theme.Space.section + Theme.Space.section)
        .transition(.scale(scale: 0.9).combined(with: .opacity))
    }

    private func send() {
        messageFocused = false
        state = .sending
        Task {
            // Очередь не теряет сообщение: нет связи → уйдёт при следующем запуске.
            let outcome = await env.feedback.sendMessage(message, contact: contact)
            withMotion(Motion.standard) {
                state = outcome == .queued ? .queued : .sent
            }
            await Task.pause(seconds: 1.6)
            dismiss()
        }
    }
}
