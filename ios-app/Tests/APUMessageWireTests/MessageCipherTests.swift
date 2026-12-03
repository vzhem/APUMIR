import XCTest
@testable import APUMessageWire

final class MessageCipherTests: XCTestCase {
    // Fake envelope used ONLY for testing AES and manifest; it provides no
    // authentication or secrecy and is not suitable for an application.
    func testRoundTripAndManifest() throws {
        var expectedManifest = Data()
        let wire = try MessageCipher.seal("Привет, APU! 🔐") { key, manifest in
            XCTAssertEqual(key.count, 32)
            expectedManifest = manifest
            return key
        }
        let result = try MessageCipher.open(wire) { envelope, manifest in
            XCTAssertEqual(manifest, expectedManifest)
            return envelope
        }
        XCTAssertEqual(result, "Привет, APU! 🔐")
    }

    func testTamperingAndBadKeyAreRejected() throws {
        let wire = try MessageCipher.seal("test") { key, _ in key }
        let parts = try XCTUnwrap(SealedWire.decode(wire))
        var damaged = parts.ciphertext
        damaged[0] ^= 1
        let changed = SealedWire.encode(.init(keyEnvelope: parts.keyEnvelope, iv: parts.iv, ciphertext: damaged))
        XCTAssertThrowsError(try MessageCipher.open(changed) { key, _ in key })
        XCTAssertThrowsError(try MessageCipher.open(wire) { _, _ in Data(repeating: 0, count: 31) })
        XCTAssertThrowsError(try MessageCipher.open(wire) { _, _ in throw MessageCipher.Error.invalidEnvelope })
    }

    func testInputBounds() {
        XCTAssertThrowsError(try MessageCipher.seal("") { _, _ in Data() })
        XCTAssertThrowsError(try MessageCipher.seal(String(repeating: "x", count: 65537)) { _, _ in Data() })
        XCTAssertThrowsError(try MessageCipher.seal("test") { _, _ in Data() })
        XCTAssertThrowsError(try MessageCipher.open("APUSEAL1|AQ==|AAAAAAAAAAAAAAAA|AQ==") { _, _ in Data() })
    }
}
