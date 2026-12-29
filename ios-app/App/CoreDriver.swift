import APUMessageWire
import Foundation

/// Водитель Rust-ядра минимального iOS-клиента: старт движка, цикл событий,
/// HELLO-обмен ключами и текстовые личные сообщения. Транспорт и конверт —
/// те же FFI, что у Android; своего протокола здесь нет.
///
/// MVP-ограничения (сознательно): работает только в foreground (нет APNs),
/// только текст 1:1, события вне `message_received` игнорируются.
final class CoreDriver: ObservableObject {
    enum State: Equatable {
        case idle
        case starting
        case running(nodeId: String)
        case failed(String)
    }

    @Published private(set) var state: State = .idle

    private let store: ChatStore
    private let identity = IdentityManager()
    private let pins = PeerPins(
        storage: KeychainPeerPinStorage(service: "com.vladimir.apu.ios.peerpins"),
        verify: { binding in try CryptoBridge.verifyForPins(binding: binding) }
    )

    private var handle: P2pCoreHandle?
    private var myNodeId: String = ""
    private let pollQueue = DispatchQueue(label: "com.vladimir.apu.ios.core.poll", qos: .userInitiated)
    private var polling = false

    /// Кэшированные binding собеседников (после пина PeerPins).
    private var peerBindings: [String: Data] = [:]
    /// HELLO отвечен в этой сессии (анти-флуд, как HELLO_MIN_INTERVAL на Android — только мягко).
    private var helloRepliedTo: Set<String> = []
    /// Тексты, ждущие binding собеседника.
    private var pendingTexts: [String: [String]] = [:]

    private let lock = NSLock()

    init(store: ChatStore) {
        self.store = store
    }

    func start() {
        lock.lock()
        defer { lock.unlock() }
        guard case .idle = state else { return }
        state = .starting
        let initialContacts = store.contactsSnapshot()
        pollQueue.async { [weak self] in self?.startEngine(initialContacts: initialContacts) }
    }

    private func startEngine(initialContacts: [ChatContact]) {
        do {
            _ = try initializeCore()
            // Как Android (`existing_public_key`/`existing_private_key` = publicKey):
            // первый запуск — Rust генерирует pk_/sk_, дальше передаём сохранённый pk
            // обратно, иначе create_engine без ключей даст новый node_id при каждом старте.
            // Custody пока только в памяти (durable relay DB + at-rest ключ — следующий шаг).
            let legacyPk = identity.legacyPublicKey()
            let engine: P2pCoreHandle
            if let legacyPk {
                engine = createEngineWithKeys(displayName: "APU iOS", publicKey: legacyPk, privateKey: legacyPk)
            } else {
                engine = createEngine(displayName: "APU iOS")
            }
            guard engine.start() else {
                setState(.failed("Движок ядра не запустился"))
                return
            }
            guard let nodeId = engine.nodeId(), !nodeId.isEmpty else {
                setState(.failed("Ядро не выдало node_id"))
                return
            }
            if legacyPk == nil {
                identity.saveLegacyPublicKey(nodeId)
            }
            handle = engine
            myNodeId = nodeId
            _ = try identity.install(nodeId: nodeId)
            setState(.running(nodeId: nodeId))
            // Восстановить кэш пинов из Keychain и дослать HELLO тем, кто ещё не готов.
            for contact in initialContacts {
                if let binding = try? pins.binding(for: contact.id) {
                    peerBindings[contact.id] = binding
                    markReady(contact.id)
                } else {
                    sendHello(to: contact.id)
                }
            }
            startPolling()
        } catch {
            setState(.failed("Ошибка запуска: \(error)"))
        }
    }

    private func setState(_ newState: State) {
        DispatchQueue.main.async { self.state = newState }
    }

    private func markReady(_ peerId: String) {
        DispatchQueue.main.async { [weak self] in self?.store.markReady(peerId: peerId) }
    }

    // ── Цикл событий ────────────────────────────────────────────────────────

    private func startPolling() {
        guard !polling else { return }
        polling = true
        pollQueue.async { [weak self] in
            while let self, let handle = self.handle {
                if let event = handle.pollEvent() {
                    self.process(event)
                } else {
                    Thread.sleep(forTimeInterval: 0.05)
                }
            }
        }
    }

    private func process(_ event: CoreEventFfi) {
        guard event.eventType == "message_received",
              let senderId = event.senderId,
              Self.isNodeId(senderId),
              senderId != myNodeId,
              let text = event.text
        else { return }

        if let binding = HelloWire.decode(text) {
            handleHello(from: senderId, binding: binding)
            return
        }
        if SealedWire.decode(text) != nil {
            handleSealed(wire: text, senderId: senderId, event: event)
        }
        // Прочие пакеты (звонки, файлы, группы) MVP сознательно игнорирует.
    }

    private func handleHello(from peerId: String, binding: Data) {
        do {
            let result = try pins.accept(peer: peerId, binding: binding)
            peerBindings[peerId] = binding
            markReady(peerId)
            if result == .firstSeen && !helloRepliedTo.contains(peerId) {
                helloRepliedTo.insert(peerId)
                sendHello(to: peerId)
            }
            flushPending(peerId)
        } catch {
            // Чужой/подменённый binding молча не принимаем (как Android: дроп без записи).
        }
    }

    private func handleSealed(wire: String, senderId: String, event: CoreEventFfi) {
        do {
            let mySecret = try identity.x25519Secret()
            guard let myBinding = identity.exchangeBinding else { return }
            let unwrap = CryptoBridge.unwrapKey(
                myBinding: myBinding,
                mySecret: mySecret,
                wire: wire,
                expectedSender: senderId
            )
            let plaintext = try MessageCipher.open(wire, unwrapKey: unwrap)
            // TOFU-пин отправителя после успешного вскрытия и сверки подписанта.
            if let senderBinding = SealedWire.senderBinding(wire) {
                _ = try? pins.accept(peer: senderId, binding: senderBinding)
                peerBindings[senderId] = (try? pins.binding(for: senderId)) ?? senderBinding
                markReady(senderId)
            }
            let message = ChatMessage(
                id: event.messageId ?? UUID().uuidString,
                peerId: senderId,
                text: plaintext,
                outgoing: false,
                timestamp: event.timestamp ?? Int64(Date().timeIntervalSince1970 * 1000)
            )
            DispatchQueue.main.async { [weak self] in self?.store.append(message: message) }
        } catch {
            // Конверт не для нас или подписант не совпал — как Android `open`: дроп.
        }
    }

    // ── Отправка ────────────────────────────────────────────────────────────

    func sendHello(to peerId: String) {
        guard let handle, let myBinding = identity.exchangeBinding, Self.isNodeId(peerId) else { return }
        do {
            let payload = try HelloWire.encode(myBinding)
            let messageId = try HelloWire.messageID(sender: myNodeId, recipient: peerId)
            _ = handle.sendMessage(messageId: messageId, chatId: peerId, recipientId: peerId, text: payload)
        } catch {
            // HELLO повторится sweep-ом при следующем старте/отправке.
        }
    }

    /// Текст уже показан в UI (оптимистично) — здесь только конверт и транспорт.
    func sendText(_ text: String, to peerId: String) {
        pollQueue.async { [weak self] in self?.sealAndSend(text, to: peerId) }
    }

    private func sealAndSend(_ text: String, to peerId: String) {
        guard let handle else { return }
        let binding: Data
        if let cached = peerBindings[peerId] {
            binding = cached
        } else if let pinned = try? pins.binding(for: peerId) {
            peerBindings[peerId] = pinned
            binding = pinned
        } else {
            pendingTexts[peerId, default: []].append(text)
            sendHello(to: peerId)
            return
        }
        do {
            let mySecret = try identity.x25519Secret()
            guard let myBinding = identity.exchangeBinding else { return }
            let wire = try MessageCipher.seal(
                text,
                wrapKey: CryptoBridge.wrapKey(myBinding: myBinding, mySecret: mySecret, peerBinding: binding)
            )
            _ = handle.sendMessage(
                messageId: UUID().uuidString,
                chatId: peerId,
                recipientId: peerId,
                text: wire
            )
        } catch {
            // Текст уже в UI-истории; MVP не ретраит сам — повтор следующим сообщением/sweep.
        }
    }

    private func flushPending(_ peerId: String) {
        let pending = pendingTexts.removeValue(forKey: peerId) ?? []
        for text in pending {
            sealAndSend(text, to: peerId)
        }
    }

    static func isNodeId(_ value: String) -> Bool {
        let bytes = Array(value.utf8)
        guard (bytes.count == 35 || bytes.count == 67), value.hasPrefix("pk_") else { return false }
        return bytes.dropFirst(3).allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }
}
