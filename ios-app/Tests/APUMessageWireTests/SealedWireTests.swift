import XCTest
@testable import APUMessageWire

final class SealedWireTests: XCTestCase {
    func testAndroidWireVectorAndUnpaddedBase64() {
        let parts = SealedWire.Parts(keyEnvelope: Data([1, 2, 3]), iv: Data(repeating: 0, count: 12), ciphertext: Data([255, 0]))
        let wire = "APUSEAL1|AQID|AAAAAAAAAAAAAAAA|/wA="
        XCTAssertEqual(SealedWire.encode(parts), wire)
        XCTAssertEqual(SealedWire.decode(wire), parts)
        XCTAssertEqual(SealedWire.decode("APUSEAL1|AQID|AAAAAAAAAAAAAAAA|/wA"), parts)
    }

    func testManifestIncludesCiphertextTagBytes() {
        XCTAssertEqual(String(data: SealedWire.manifest(ciphertext: Data("abc".utf8)), encoding: .utf8),
                       "apu-msg-v1|ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
    }

    func testRejectsMalformedAndOversizedInputs() {
        for wire in ["", "APUSEAL1||AAAAAAAAAAAAAAAA|AQ==", "APUSEAL1|AQ==|AA==|AQ==",
                     "APUSEAL1|AQ==|AAAAAAAAAAAAAAAA|AQ==|extra", "APUSEAL1|AQ==|AAAAAAAAAAAAAAAA|AQ==\n",
                     "APUSEAL1|A===|AAAAAAAAAAAAAAAA|AQ==", String(repeating: "A", count: SealedWire.maxWireChars + 1)] {
            XCTAssertNil(SealedWire.decode(wire))
        }
    }

    func testSenderBindingIsOnlyParsedNotAuthenticated() {
        let envelope = Data([1, 0, 1, 42] + Array(repeating: UInt8(0), count: 200))
        let wire = SealedWire.encode(.init(keyEnvelope: envelope, iv: Data(repeating: 0, count: 12), ciphertext: Data([1])))
        XCTAssertEqual(SealedWire.senderBinding(wire), Data([42]))
        let invalid = SealedWire.encode(.init(keyEnvelope: envelope + Data([0]), iv: Data(repeating: 0, count: 12), ciphertext: Data([1])))
        XCTAssertNil(SealedWire.senderBinding(invalid))
    }
}
