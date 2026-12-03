import CryptoKit
import Foundation

/// Android-compatible AES-GCM message body. The envelope callbacks are the
/// trust boundary: production callers MUST use the Rust authenticated key
/// envelope with a verified and pinned peer binding, never an untrusted key.
public enum MessageCipher {
    public enum Error: Swift.Error {
        case invalidPlaintext, invalidEnvelope, invalidKey, invalidCiphertext
    }

    public static let maxPlaintextBytes = 64 * 1024

    /// wrapKey must bind the generated 32-byte key to the provided manifest.
    public static func seal(_ text: String, wrapKey: (Data, Data) throws -> Data) throws -> String {
        let body = Data(text.utf8)
        guard !body.isEmpty && body.count <= maxPlaintextBytes else { throw Error.invalidPlaintext }
        let key = SymmetricKey(size: .bits256)
        let box = try AES.GCM.seal(body, using: key)
        let ciphertext = box.ciphertext + box.tag
        let keyBytes = key.withUnsafeBytes { Data($0) }
        let envelope = try wrapKey(keyBytes, SealedWire.manifest(ciphertext: ciphertext))
        guard !envelope.isEmpty else { throw Error.invalidEnvelope }
        let nonce = box.nonce.withUnsafeBytes { Data($0) }
        let wire = SealedWire.encode(.init(keyEnvelope: envelope, iv: nonce, ciphertext: ciphertext))
        guard wire.utf16.count <= SealedWire.maxWireChars else { throw Error.invalidEnvelope }
        return wire
    }

    /// unwrapKey must authenticate the sender and compare it to the persisted
    /// peer pin before returning the key. Parse success alone is NOT trust.
    public static func open(_ wire: String, unwrapKey: (Data, Data) throws -> Data) throws -> String {
        guard let parts = SealedWire.decode(wire), parts.ciphertext.count >= 16 else {
            throw Error.invalidCiphertext
        }
        let key = try unwrapKey(parts.keyEnvelope, SealedWire.manifest(ciphertext: parts.ciphertext))
        guard key.count == 32 else { throw Error.invalidKey }
        let nonce = try AES.GCM.Nonce(data: parts.iv)
        let box = try AES.GCM.SealedBox(nonce: nonce,
                                        ciphertext: parts.ciphertext.dropLast(16),
                                        tag: parts.ciphertext.suffix(16))
        let plaintext = try AES.GCM.open(box, using: SymmetricKey(data: key))
        guard !plaintext.isEmpty, plaintext.count <= maxPlaintextBytes,
              let text = String(data: plaintext, encoding: .utf8) else { throw Error.invalidPlaintext }
        return text
    }
}
