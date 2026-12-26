import Foundation
import Security

/// Собственная идентичность минимального iOS-клиента: зеркалит Android-поток
/// `IdentitySigningKeyStore` + `FileExchangeKeyStore`:
///  1) сид подписи (32 байта) — один раз, в Keychain;
///  2) `installIdentitySigningSeed(1, nodeId, seed)` в Rust-ядро — после того
///     как движок выдал node_id (legacy routing id);
///  3) identity binding создаётся один раз и кэшируется (Android хранит так же,
///     иначе пины собеседников на чужой binding менялись бы каждый запуск);
///  4) статический секрет X25519 — один раз, в Keychain; exchange binding
///     создаётся из identity binding + секрета и тоже кэшируется.
enum IdentityError: Error {
    case keychain(OSStatus)
    case invalidState(String)
}

final class IdentityManager {
    private let seedStore = KeychainDataStore(service: "com.vladimir.apu.ios.identity", account: "signing_seed_v1")
    private let secretStore = KeychainDataStore(service: "com.vladimir.apu.ios.identity", account: "x25519_secret_v1")
    private let identityBindingStore = KeychainDataStore(service: "com.vladimir.apu.ios.identity", account: "identity_binding_v1")
    private let exchangeBindingStore = KeychainDataStore(service: "com.vladimir.apu.ios.identity", account: "exchange_binding_v1")
    private let legacyPkStore = KeychainDataStore(service: "com.vladimir.apu.ios.identity", account: "existing_public_key_v1")

    private(set) var exchangeBinding: Data?

    /// Устанавливает сид в ядро для уже запущенного движка и возвращает
    /// готовый exchange binding. Порядок шагов повторяет Android
    /// (CoreServerService: после start() и чтения node_id).
    func install(nodeId: String) throws -> Data {
        let seed = try loadOrCreate(seedStore)
        try installIdentitySigningSeed(formatVersion: 1, legacyRoutingNodeId: nodeId, seed: [UInt8](seed))

        let identityBinding: Data
        if let cached = try identityBindingStore.read(), !cached.isEmpty {
            identityBinding = cached
            guard verifyIdentitySigningBinding(binding: [UInt8](cached)),
                  identitySigningBindingMatchesInstalled(binding: [UInt8](cached))
            else { throw IdentityError.invalidState("cached identity binding does not match installed seed") }
        } else {
            let created = try createIdentitySigningBinding(createdAtMs: Int64(Date().timeIntervalSince1970 * 1000))
            guard !created.isEmpty,
                  verifyIdentitySigningBinding(binding: created),
                  identitySigningBindingMatchesInstalled(binding: created)
            else { throw IdentityError.invalidState("new identity binding failed verification") }
            identityBinding = Data(created)
            try identityBindingStore.save(identityBinding)
        }

        if let cached = try exchangeBindingStore.read(), !cached.isEmpty,
           verifyFileExchangeBinding(binding: [UInt8](cached)),
           (try? fileExchangeBindingNodeId(binding: [UInt8](cached))) == nodeId {
            exchangeBinding = cached
            return cached
        }
        let secret = try loadOrCreate(secretStore)
        let binding = try createFileExchangeBinding(
            identityBinding: [UInt8](identityBinding),
            x25519Secret: [UInt8](secret),
            createdAtMs: Int64(Date().timeIntervalSince1970 * 1000)
        )
        guard !binding.isEmpty else { throw IdentityError.invalidState("empty exchange binding") }
        let data = Data(binding)
        try exchangeBindingStore.save(data)
        exchangeBinding = data
        return data
    }

    /// Legacy routing identity: публичный ключ, который Rust сгенерировал при
    /// первом запуске. Android хранит его как `existing_public_key` и передаёт
    /// обратно в `create_engine_durable(pk, pk, …)` — без этого node_id
    /// перегенерировался бы при каждом старте (create_engine без ключей).
    func legacyPublicKey() -> String? {
        guard let data = try? legacyPkStore.read(), let pk = String(data: data, encoding: .utf8), !pk.isEmpty else {
            return nil
        }
        return pk
    }

    func saveLegacyPublicKey(_ pk: String) {
        try? legacyPkStore.save(Data(pk.utf8))
    }

    /// Секрет X25519 для конверта (вскрытие/запечатывание). Никогда не покидает устройство.
    func x25519Secret() throws -> Data {
        try loadOrCreate(secretStore)
    }

    private func loadOrCreate(_ store: KeychainDataStore) throws -> Data {
        if let existing = try store.read(), existing.count == 32 { return existing }
        var bytes = [UInt8](repeating: 0, count: 32)
        let status = SecRandomCopyBytes(kSecRandomDefault, 32, &bytes)
        guard status == errSecSuccess else { throw IdentityError.keychain(status) }
        let data = Data(bytes)
        try store.save(data)
        return data
    }
}

/// Один секрет в Keychain (this-device-only, не синхронизируется).
final class KeychainDataStore {
    private let service: String
    private let account: String

    init(service: String, account: String) {
        self.service = service
        self.account = account
    }

    func read() throws -> Data? {
        var query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecAttrSynchronizable as String: false,
        ]
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else { throw IdentityError.keychain(status) }
        return result as? Data
    }

    func save(_ data: Data) throws {
        let base: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecAttrSynchronizable as String: false,
        ]
        let updates: [String: Any] = [kSecValueData as String: data]
        let updateStatus = SecItemUpdate(base as CFDictionary, updates as CFDictionary)
        if updateStatus == errSecSuccess { return }
        if updateStatus != errSecItemNotFound { throw IdentityError.keychain(updateStatus) }
        var add = base
        add[kSecValueData as String] = data
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        let addStatus = SecItemAdd(add as CFDictionary, nil)
        guard addStatus == errSecSuccess else { throw IdentityError.keychain(addStatus) }
    }
}
