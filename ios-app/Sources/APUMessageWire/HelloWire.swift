import CryptoKit
import Foundation

/// Android's signed file-exchange HELLO is also the handshake for personal
/// messages. This codec does not verify the binding or perform TOFU pinning.
public enum HelloWire {
    public static let prefix = "apu-file-hello1|"
    public static let maxBindingBytes = 512
    public enum Error: Swift.Error { case invalidBinding, invalidNodeID }

    public static func encode(_ binding: Data) throws -> String {
        guard (1...maxBindingBytes).contains(binding.count) else { throw Error.invalidBinding }
        return prefix + binding.base64EncodedString()
    }

    public static func decode(_ text: String) -> Data? {
        guard text.utf16.count <= 4096, text.hasPrefix(prefix),
              let binding = SealedWire.javaBase64(String(text.dropFirst(prefix.count))),
              (1...maxBindingBytes).contains(binding.count) else { return nil }
        return binding
    }

    /// This mirrors Android's deterministic per-direction relay ID. Limit to
    /// ASCII; routing IDs are ASCII and Java US_ASCII replaces other characters.
    public static func messageID(sender: String, recipient: String) throws -> String {
        guard !sender.isEmpty, !recipient.isEmpty,
              sender.utf8.allSatisfy({ $0 < 128 }), recipient.utf8.allSatisfy({ $0 < 128 }) else {
            throw Error.invalidNodeID
        }
        let digest = SHA256.hash(data: Data((sender + "|" + recipient).utf8))
        return "fh" + digest.prefix(16).map { String(format: "%02x", $0) }.joined()
    }
}
