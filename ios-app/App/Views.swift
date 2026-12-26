import SwiftUI
import UIKit

/// Минимальные экраны MVP: список чатов, мой код, добавление контакта,
/// переписка 1:1 текстом. Тексты пока литералами — локализация позже.

struct RootView: View {
    @ObservedObject var store: ChatStore
    @StateObject private var driver: CoreDriver
    @State private var showingAddContact = false

    init(store: ChatStore) {
        self.store = store
        _driver = StateObject(wrappedValue: CoreDriver(store: store))
    }

    var body: some View {
        NavigationView {
            VStack(alignment: .leading, spacing: 12) {
                switch driver.state {
                case .idle, .starting:
                    HStack(spacing: 10) {
                        ProgressView()
                        Text("Запуск ядра…")
                    }
                    .padding(.horizontal)
                case .running(let nodeId):
                    NavigationLink("Мой код: \(String(nodeId.suffix(10)))") {
                        MyCodeView(nodeId: nodeId)
                    }
                    .padding(.horizontal)
                case .failed(let message):
                    Text(message)
                        .font(.footnote)
                        .foregroundColor(.red)
                        .padding(.horizontal)
                }

                List {
                    Section("Чаты") {
                        if store.contacts.isEmpty {
                            Text("Пока нет собеседников. Добавьте по коду (pk_…).")
                                .font(.footnote)
                                .foregroundColor(.secondary)
                        }
                        ForEach(store.contacts) { contact in
                            NavigationLink(destination: ChatView(store: store, driver: driver, peerId: contact.id)) {
                                HStack {
                                    Text(contact.name).lineLimit(1)
                                    Spacer()
                                    if !contact.ready {
                                        Text("ключи…")
                                            .font(.caption)
                                            .foregroundColor(.secondary)
                                    }
                                }
                            }
                        }
                    }
                }
                .listStyle(.insetGrouped)
            }
            .navigationTitle("APU")
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button {
                        showingAddContact = true
                    } label: {
                        Image(systemName: "plus")
                    }
                }
            }
            .sheet(isPresented: $showingAddContact) {
                AddContactView(
                    onAdd: { peerId in
                        store.addContact(id: peerId)
                        driver.sendHello(to: peerId)
                    },
                    onDismiss: { showingAddContact = false }
                )
            }
            .task {
                driver.start()
            }
        }
    }
}

struct MyCodeView: View {
    let nodeId: String

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Ваш код для добавления в контакты:")
                .font(.headline)
            Text(nodeId)
                .font(.system(.body, design: .monospaced))
                .textSelection(.enabled)
            Button("Копировать код") {
                UIPasteboard.general.string = nodeId
            }
            .buttonStyle(.bordered)
            Spacer()
        }
        .padding()
        .navigationTitle("Мой код")
    }
}

struct AddContactView: View {
    var onAdd: (String) -> Void
    var onDismiss: () -> Void

    @State private var code: String = ""
    @State private var errorText: String?

    private var trimmed: String {
        code.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    var body: some View {
        NavigationView {
            Form {
                Section("Код собеседника (pk_…)") {
                    TextField("pk_…", text: $code)
                        .font(.system(.body, design: .monospaced))
                        .autocorrectionDisabled(true)
                        .textInputAutocapitalization(.never)
                    if let errorText {
                        Text(errorText)
                            .font(.footnote)
                            .foregroundColor(.red)
                    }
                }
            }
            .navigationTitle("Добавить контакт")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Отмена", action: onDismiss)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Добавить") {
                        if CoreDriver.isNodeId(trimmed) {
                            onAdd(trimmed)
                            onDismiss()
                        } else {
                            errorText = "Код должен начинаться с pk_ и содержать 32 или 64 hex-символа."
                        }
                    }
                }
            }
        }
    }
}

struct ChatView: View {
    @ObservedObject var store: ChatStore
    var driver: CoreDriver
    let peerId: String

    @State private var draft: String = ""

    private var ready: Bool {
        store.contact(id: peerId)?.ready ?? false
    }

    var body: some View {
        VStack(spacing: 0) {
            if !ready {
                Text("Обмен ключами с собеседником ещё не завершён — сообщение уйдёт после обмена.")
                    .font(.footnote)
                    .foregroundColor(.secondary)
                    .padding(8)
            }
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 8) {
                        ForEach(store.messages(peerId: peerId)) { message in
                            HStack {
                                if message.outgoing { Spacer(minLength: 40) }
                                Text(message.text)
                                    .padding(10)
                                    .background(message.outgoing ? Color.blue.opacity(0.85) : Color.gray.opacity(0.25))
                                    .foregroundColor(message.outgoing ? .white : .primary)
                                    .cornerRadius(14)
                                if !message.outgoing { Spacer(minLength: 40) }
                            }
                            .id(message.id)
                        }
                    }
                    .padding(12)
                }
                .onChange(of: store.messages.count) { _ in
                    if let last = store.messages(peerId: peerId).last {
                        withAnimation { proxy.scrollTo(last.id, anchor: .bottom) }
                    }
                }
            }
            HStack(spacing: 8) {
                TextField("Сообщение…", text: $draft)
                    .textFieldStyle(.roundedBorder)
                Button("Отправить") {
                    let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !text.isEmpty else { return }
                    draft = ""
                    let message = ChatMessage(
                        id: UUID().uuidString,
                        peerId: peerId,
                        text: text,
                        outgoing: true,
                        timestamp: Int64(Date().timeIntervalSince1970 * 1000)
                    )
                    store.append(message: message)
                    driver.sendText(text, to: peerId)
                }
                .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            .padding(10)
        }
        .navigationTitle(store.contact(id: peerId)?.name ?? String(peerId.suffix(8)))
        .task {
            if !ready { driver.sendHello(to: peerId) }
        }
    }
}
