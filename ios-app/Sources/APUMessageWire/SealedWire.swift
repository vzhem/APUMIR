import Foundation
import CryptoKit

/// The Android APUSEAL1 wire envelope, not an identity or transport implementation.
/// Opening the key envelope and verifying the sender/pin must happen in the core
/// before decrypted text is accepted as a message.
public enum SealedWire {
    public static let prefix = "APUSEAL1|"
    public static let maxWireChars = 192 * 1024

    public struct Parts: Equatable {
        public let keyEnvelope: Data
        public let iv: Data
        /// AES-GCM ciphertext followed by its 16-byte authentication tag.
        public let ciphertext: Data
        public init(keyEnvelope: Data, iv: Data, ciphertext: Data) {
            self.keyEnvelope = keyEnvelope
            self.iv = iv
            self.ciphertext = ciphertext
        }
    }

    public static func encode(_ parts: Parts) -> String {
        prefix + parts.keyEnvelope.base64EncodedString() + "|" +
            parts.iv.base64EncodedString() + "|" + parts.ciphertext.base64EncodedString()
    }

    /// Bounds and field validation match Android's SealedWire.decode.
    public static func decode(_ wire: String) -> Parts? {
        guard wire.hasPrefix(prefix), wire.utf16.count <= maxWireChars else { return nil }
        let fields = wire.dropFirst(prefix.count).split(separator: "|", omittingEmptySubsequences: false)
        guard fields.count == 3,
              let envelope = javaBase64(String(fields[0])), !envelope.isEmpty,
              let iv = javaBase64(String(fields[1])), iv.count == 12,
              let ciphertext = javaBase64(String(fields[2])), !ciphertext.isEmpty else { return nil }
        return Parts(keyEnvelope: envelope, iv: iv, ciphertext: ciphertext)
    }

    /// Java's basic Base64 decoder accepts unpadded input; Foundation requires padding.
    private static func javaBase64(_ value: String) -> Data? {
        guard value.utf8.allSatisfy({
            (65...90).contains($0) || (97...122).contains($0) ||
            (48...57).contains($0) || $0 == 43 || $0 == 47 || $0 == 61
        }) else { return nil }
        let bytes = Array(value.utf8)
        let padding = bytes.reversed().prefix(while: { $0 == 61 }).count
        guard padding <= 2, !bytes.dropLast(padding).contains(61) else { return nil }
        if padding > 0 && bytes.count % 4 != 0 { return nil }
        let remainder = bytes.count % 4
        guard remainder != 1 else { return nil }
        return Data(base64Encoded: value + String(repeating: "=", count: (4 - remainder) % 4))
    }

    /// SHA-256 of the complete ciphertext including the GCM tag, in Android's
    /// ASCII manifest format. This is passed to the Rust key-envelope API.
    public static func manifest(ciphertext: Data) -> Data {
        let hex = SHA256.hash(data: ciphertext).map { String(format: "%02x", $0) }.joined()
        return Data(("apu-msg-v1|" + hex).utf8)
    }

    public static func senderBinding(_ wire: String) -> Data? {
        guard let envelope = decode(wire)?.keyEnvelope, envelope.count >= 204,
              envelope[0] == 1 else { return nil }
        let size = Int(envelope[1]) * 256 + Int(envelope[2])
        guard (1...512).contains(size), envelope.count == size + 203 else { return nil }
        return envelope.subdata(in: 3..<(3 + size))
    }
}
