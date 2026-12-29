import Foundation

/// Минимальное локальное хранилище чатов MVP: контакты и открытый текст
/// (расшифрованный после вскрытия конверта) в JSON в Documents.
/// Это не замена `APUMessageStore` (очередь запечатанных кадров): история
/// для экрана сознательно отдельная и простая, как временная мера MVP.
struct ChatContact: Codable, Identifiable, Equatable {
    var id: String // peer node_id (pk_…)
    var name: String
    /// Binding собеседника получен и запинен — можно запечатывать сообщения.
    var ready: Bool
}

struct ChatMessage: Codable, Identifiable, Equatable {
    var id: String
    var peerId: String
    var text: String
    var outgoing: Bool
    var timestamp: Int64
}

private struct PersistedState: Codable {
    var contacts: [ChatContact]
    var messages: [ChatMessage]
}

/// Не @MainActor: CoreDriver читает контакты с фоновой очереди при старте ядра.
/// Мутации вызываются с главного потока (UI + диспатч из CoreDriver), чтение
/// снапшота защищено локом.
final class ChatStore: ObservableObject {
    @Published private(set) var contacts: [ChatContact] = []
    @Published private(set) var messages: [ChatMessage] = []

    private let fileURL: URL
    private let saveQueue = DispatchQueue(label: "com.vladimir.apu.ios.chatstore.save")
    private let lock = NSLock()

    /// Снапшот контактов для фоновых потоков (старт ядра).
    func contactsSnapshot() -> [ChatContact] {
        lock.lock()
        defer { lock.unlock() }
        return contacts
    }

    init() {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        fileURL = docs.appendingPathComponent("apu-chatstore.json")
        load()
    }

    func contact(id: String) -> ChatContact? {
        contacts.first { $0.id == id }
    }

    func messages(peerId: String) -> [ChatMessage] {
        messages.filter { $0.peerId == peerId }.sorted { $0.timestamp < $1.timestamp }
    }

    @discardableResult
    func addContact(id: String, name: String? = nil) -> ChatContact {
        lock.lock()
        defer { lock.unlock() }
        if let existing = contact(id: id) { return existing }
        let trimmed = (name ?? "").trimmingCharacters(in: .whitespaces)
        let contact = ChatContact(
            id: id,
            name: trimmed.isEmpty ? String(id.suffix(8)) : trimmed,
            ready: false
        )
        contacts.append(contact)
        persist()
        return contact
    }

    func markReady(peerId: String) {
        lock.lock()
        defer { lock.unlock() }
        guard let index = contacts.firstIndex(where: { $0.id == peerId }), !contacts[index].ready else { return }
        contacts[index].ready = true
        persist()
    }

    func append(message: ChatMessage) {
        lock.lock()
        let isDuplicate = messages.contains(where: { $0.id == message.id })
        if !isDuplicate { messages.append(message) }
        lock.unlock()
        guard !isDuplicate else { return }
        if contact(id: message.peerId) == nil {
            _ = addContact(id: message.peerId)
        }
        persist()
    }

    private func load() {
        guard let data = try? Data(contentsOf: fileURL),
              let state = try? JSONDecoder().decode(PersistedState.self, from: data)
        else { return }
        contacts = state.contacts
        messages = state.messages
    }

    private func persist() {
        let state = PersistedState(contacts: contacts, messages: messages)
        let url = fileURL
        saveQueue.async {
            guard let data = try? JSONEncoder().encode(state) else { return }
            try? data.write(to: url, options: [.atomic])
        }
    }
}
