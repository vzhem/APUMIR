import APUMessageWire
import Foundation

/// Мост к Rust-конверту ключа ядра: те же FFI, что зовёт Android
/// (`create_file_key_envelope` / `open_file_key_envelope` /
/// `file_exchange_binding_node_id`). Swift-слой `APUMessageWire` (AES-GCM
/// тело, манифест, разбор конверта) получает колбэки отсюда; секреты не
/// покидают IdentityManager/Keychain, в конверт уходит только результат.
enum CryptoBridge {
    enum Failure: Error {
        case invalidBinding
        case senderMismatch
    }

    /// node_id, подписанный в binding; nil — binding невалиден.
    static func bindingNodeId(_ binding: Data) -> String? {
        try? fileExchangeBindingNodeId(binding: [UInt8](binding))
    }

    static func verifyBinding(_ binding: Data) -> Bool {
        verifyFileExchangeBinding(binding: [UInt8](binding))
    }

    /// Верификатор для PeerPins: возвращает аутентифицированный node_id или бросает.
    static func verifyForPins(binding: Data) throws -> String {
        guard verifyFileExchangeBinding(binding: [UInt8](binding)) else {
            throw Failure.invalidBinding
        }
        return try fileExchangeBindingNodeId(binding: [UInt8](binding))
    }

    /// wrapKey для `MessageCipher.seal`: (ключ сообщения, манифест) -> конверт.
    static func wrapKey(
        myBinding: Data,
        mySecret: Data,
        peerBinding: Data
    ) -> (Data, Data) throws -> Data {
        { key, manifest in
            Data(try createFileKeyEnvelope(
                senderExchangeBinding: [UInt8](myBinding),
                recipientExchangeBinding: [UInt8](peerBinding),
                senderX25519Secret: [UInt8](mySecret),
                manifest: [UInt8](manifest),
                fileKey: [UInt8](key)
            ))
        }
    }

    /// unwrapKey для `MessageCipher.open`: конверт вскрывается FFI, затем
    /// подписанный отправитель сверяется с заявленным (как
    /// `openedByExpectedSender` на Android). Успешное вскрытие без совпадения
    /// отправителя сообщением не считается.
    static func unwrapKey(
        myBinding: Data,
        mySecret: Data,
        wire: String,
        expectedSender: String
    ) -> (Data, Data) throws -> Data {
        { envelope, manifest in
            let key = Data(try openFileKeyEnvelope(
                envelope: [UInt8](envelope),
                recipientExchangeBinding: [UInt8](myBinding),
                recipientX25519Secret: [UInt8](mySecret),
                manifest: [UInt8](manifest)
            ))
            guard let senderBinding = SealedWire.senderBinding(wire),
                  bindingNodeId(senderBinding) == expectedSender
            else { throw Failure.senderMismatch }
            return key
        }
    }
}
