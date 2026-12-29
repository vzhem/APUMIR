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
        try? fileExchangeBindingNodeId(binding: binding)
    }

    static func verifyBinding(_ binding: Data) -> Bool {
        verifyFileExchangeBinding(binding: binding)
    }

    /// Верификатор для PeerPins: возвращает аутентифицированный node_id или бросает.
    static func verifyForPins(binding: Data) throws -> String {
        guard verifyFileExchangeBinding(binding: binding) else {
            throw Failure.invalidBinding
        }
        return try fileExchangeBindingNodeId(binding: binding)
    }

    /// wrapKey для `MessageCipher.seal`: (ключ сообщения, манифест) -> конверт.
    static func wrapKey(
        myBinding: Data,
        mySecret: Data,
        peerBinding: Data
    ) -> (Data, Data) throws -> Data {
        { key, manifest in
            try createFileKeyEnvelope(
                senderExchangeBinding: myBinding,
                recipientExchangeBinding: peerBinding,
                senderX25519Secret: mySecret,
                manifest: manifest,
                fileKey: key
            )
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
            let key = try openFileKeyEnvelope(
                envelope: envelope,
                recipientExchangeBinding: myBinding,
                recipientX25519Secret: mySecret,
                manifest: manifest
            )
            guard let senderBinding = SealedWire.senderBinding(wire),
                  bindingNodeId(senderBinding) == expectedSender
            else { throw Failure.senderMismatch }
            return key
        }
    }
}
