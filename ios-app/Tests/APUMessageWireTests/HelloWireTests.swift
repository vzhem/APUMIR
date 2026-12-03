import XCTest
@testable import APUMessageWire

final class HelloWireTests: XCTestCase {
    func testAndroidWireAndIDVector() throws {
        XCTAssertEqual(try HelloWire.encode(Data([1, 2, 3])), "apu-file-hello1|AQID")
        XCTAssertEqual(HelloWire.decode("apu-file-hello1|AQID"), Data([1, 2, 3]))
        XCTAssertEqual(try HelloWire.messageID(sender: "pk_sender", recipient: "pk_recipient"),
                       "fhec139936bfd85aad855821422ef2cb40")
        XCTAssertNotEqual(try HelloWire.messageID(sender: "pk_recipient", recipient: "pk_sender"),
                          try HelloWire.messageID(sender: "pk_sender", recipient: "pk_recipient"))
    }

    func testMalformedOrExcessiveBindingRejected() {
        XCTAssertNil(HelloWire.decode("apu-file-hello1|"))
        XCTAssertNil(HelloWire.decode("apu-file-hello1|!!"))
        XCTAssertNil(HelloWire.decode("apu-file-hello1|" + Data(repeating: 0, count: 513).base64EncodedString()))
        XCTAssertThrowsError(try HelloWire.encode(Data()))
        XCTAssertThrowsError(try HelloWire.messageID(sender: "", recipient: "pk_peer"))
        XCTAssertThrowsError(try HelloWire.messageID(sender: "я", recipient: "pk_peer"))
    }
}
