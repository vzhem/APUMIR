import Foundation
import Security

/// Keychain persistence is independent of verification. Never insert an
/// unverified HELLO into it; use PeerPins.accept instead.
public protocol PeerPinStorage {
    func read(peer: String) throws -> Data?
    /// Atomic insert-if-absent; false means a pin already exists.
    func insert(peer: String, binding: Data) throws -> Bool
}

public final class KeychainPeerPinStorage: PeerPinStorage {
    private let service: String
    public init(service: String) { self.service = service }
    public struct Failure: Error { public let status: OSStatus }

    private func query(_ peer: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service, kSecAttrAccount as String: peer,
         kSecAttrSynchronizable as String: false]
    }

    public func read(peer: String) throws -> Data? {
        var request = query(peer)
        request[kSecReturnData as String] = true
        request[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else { throw Failure(status: status) }
        guard let bytes = result as? Data else { throw Failure(status: errSecDecode) }
        return bytes
    }

    public func insert(peer: String, binding: Data) throws -> Bool {
        var request = query(peer)
        request[kSecValueData as String] = binding
        request[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        let status = SecItemAdd(request as CFDictionary, nil)
        if status == errSecDuplicateItem { return false }
        guard status == errSecSuccess else { throw Failure(status: status) }
        return true
    }
}

/// Strict first-use pinning: even another valid signed binding for the same
/// node is rejected once pinned. `verify` must invoke the Rust verifier and
/// return its authenticated node ID, not the transport's claimed sender.
public final class PeerPins {
    public enum Failure: Error { case invalidPeer, invalidBinding, keyChanged, missingAfterRace }
    public enum Result: Equatable { case firstSeen, unchanged }
    private let storage: PeerPinStorage
    private let verify: (Data) throws -> String

    public init(storage: PeerPinStorage, verify: @escaping (Data) throws -> String) {
        self.storage = storage
        self.verify = verify
    }

    public func accept(peer: String, binding: Data) throws -> Result {
        try validate(peer: peer, binding: binding)
        if try storage.insert(peer: peer, binding: binding) { return .firstSeen }
        guard let old = try storage.read(peer: peer) else { throw Failure.missingAfterRace }
        try validate(peer: peer, binding: old)
        guard old == binding else { throw Failure.keyChanged }
        return .unchanged
    }

    public func binding(for peer: String) throws -> Data? {
        guard let data = try storage.read(peer: peer) else { return nil }
        try validate(peer: peer, binding: data)
        return data
    }

    private func validate(peer: String, binding: Data) throws {
        let id = Array(peer.utf8)
        guard (id.count == 35 || id.count == 67), peer.hasPrefix("pk_"),
              id.dropFirst(3).allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }) else {
            throw Failure.invalidPeer
        }
        guard (1...HelloWire.maxBindingBytes).contains(binding.count), try verify(binding) == peer else {
            throw Failure.invalidBinding
        }
    }
}
