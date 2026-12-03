import XCTest
@testable import APUMessageWire

final class PeerPinsTests: XCTestCase {
    private final class Memory: PeerPinStorage {
        var rows = [String: Data]()
        func read(peer: String) throws -> Data? { rows[peer] }
        func insert(peer: String, binding: Data) throws -> Bool {
            if rows[peer] != nil { return false }
            rows[peer] = binding
            return true
        }
    }
    private let id = "pk_" + String(repeating: "a", count: 32)

    func testFirstPinRepeatAndChangedKey() throws {
        let storage = Memory()
        let pins = PeerPins(storage: storage) { [id] _ in id }
        XCTAssertEqual(try pins.accept(peer: id, binding: Data([1])), .firstSeen)
        XCTAssertEqual(try pins.accept(peer: id, binding: Data([1])), .unchanged)
        XCTAssertThrowsError(try pins.accept(peer: id, binding: Data([2])))
        XCTAssertEqual(try pins.binding(for: id), Data([1]))
    }

    func testInvalidIdentityNeverStoredAndExistingIsReverified() throws {
        let storage = Memory()
        let pins = PeerPins(storage: storage) { _ in "pk_" + String(repeating: "b", count: 32) }
        XCTAssertThrowsError(try pins.accept(peer: id, binding: Data([1])))
        XCTAssertNil(try storage.read(peer: id))
        storage.rows[id] = Data([1])
        XCTAssertThrowsError(try pins.binding(for: id))
        XCTAssertThrowsError(try pins.accept(peer: "invalid", binding: Data([1])))
    }
}
