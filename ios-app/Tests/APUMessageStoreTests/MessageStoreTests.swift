import XCTest
import Foundation
import APUMessageStore
import APUMessageWire

final class MessageStoreTests: XCTestCase {
    private func location() throws -> URL {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: dir) }
        return dir.appendingPathComponent("messages.sqlite")
    }
    private func frame(_ marker: UInt8 = 1) -> Data {
        Data(SealedWire.encode(.init(keyEnvelope: Data([marker]), iv: Data(repeating: 0, count: 12), ciphertext: Data(repeating: marker, count: 16))).utf8)
    }

    func testRestartKeepsQueueAndReceiptRequiresMatchingPeer() throws {
        let url = try location()
        do {
            let store = try MessageStore(url: url)
            try store.storeOutgoing(id: "b", peer: "peer1", sealedFrame: frame(), createdMs: 2)
            try store.storeOutgoing(id: "a", peer: "peer2", sealedFrame: frame(), createdMs: 1)
            XCTAssertTrue(try store.markSent(id: "b", peer: "peer1"))
            XCTAssertFalse(try store.recordVerifiedDelivery(id: "b", peer: "wrong-peer"))
        }
        let reopened = try MessageStore(url: url)
        XCTAssertEqual(try reopened.retryCandidates(limit: 10).map(\.id), ["a", "b"])
        XCTAssertEqual(try reopened.find(id: "b")?.status, .sent)
        XCTAssertTrue(try reopened.recordVerifiedDelivery(id: "b", peer: "peer1"))
        XCTAssertFalse(try reopened.markSent(id: "b", peer: "peer1"))
        XCTAssertEqual(try reopened.retryCandidates(limit: 10).map(\.id), ["a"])
    }

    func testDuplicatesAreIdempotentButConflictingIdsAreRejected() throws {
        let store = try MessageStore(url: location())
        try store.storeOutgoing(id: "id", peer: "peer", sealedFrame: frame(), createdMs: 4)
        XCTAssertTrue(try store.recordVerifiedDelivery(id: "id", peer: "peer"))
        try store.storeOutgoing(id: "id", peer: "peer", sealedFrame: frame(), createdMs: 4)
        XCTAssertEqual(try store.find(id: "id")?.status, .delivered)
        XCTAssertThrowsError(try store.storeOutgoing(id: "id", peer: "peer", sealedFrame: frame(2), createdMs: 4))
        XCTAssertThrowsError(try store.storeOutgoing(id: "id", peer: "other", sealedFrame: frame(), createdMs: 4))
        XCTAssertThrowsError(try store.storeVerifiedIncoming(id: "id", peer: "peer", sealedFrame: frame(), createdMs: 4))
        XCTAssertEqual(try store.find(id: "id")?.frame, frame())
    }

    func testIncomingCommitSurvivesRestartAndDoesNotBecomeOutgoing() throws {
        let url = try location()
        do {
            let store = try MessageStore(url: url)
            try store.storeVerifiedIncoming(id: "in", peer: "peer", sealedFrame: frame(), createdMs: 12)
            try store.storeVerifiedIncoming(id: "in", peer: "peer", sealedFrame: frame(), createdMs: 12)
        }
        let reopened = try MessageStore(url: url)
        XCTAssertEqual(try reopened.find(id: "in")?.status, .received)
        XCTAssertEqual(try reopened.retryCandidates(limit: 3), [])
        XCTAssertFalse(try reopened.recordVerifiedDelivery(id: "in", peer: "peer"))
    }

    func testRejectsPlaintextAndInvalidLimitsWithoutWriting() throws {
        let store = try MessageStore(url: location())
        XCTAssertThrowsError(try store.storeOutgoing(id: "id", peer: "peer", sealedFrame: Data("secret".utf8), createdMs: 1))
        XCTAssertThrowsError(try store.storeOutgoing(id: "id", peer: "peer", sealedFrame: frame(), createdMs: -1))
        XCTAssertThrowsError(try store.retryCandidates(limit: 0))
        XCTAssertThrowsError(try store.retryCandidates(limit: 501))
        XCTAssertNil(try store.find(id: "id"))
    }
}
