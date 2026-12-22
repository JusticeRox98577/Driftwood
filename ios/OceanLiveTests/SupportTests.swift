import XCTest
@testable import OceanLive

/// When "Charged to …" fires.
final class ChargeTargetAlertTests: XCTestCase {
    func testFiresOncePerCharge() {
        var a = ChargeTargetAlert()
        XCTAssertFalse(a.check(soc: 78, mode: .charging, target: 80))
        XCTAssertTrue(a.check(soc: 80, mode: .charging, target: 80))
        XCTAssertFalse(a.check(soc: 81, mode: .charging, target: 80))
        // The connection dropped and came back: the same charge.
        XCTAssertFalse(a.check(soc: 82, mode: .parked, target: 80))
        XCTAssertFalse(a.check(soc: 83, mode: .charging, target: 80))
    }

    func testNotForAChargeThatStartsAboveTheLevel() {
        var a = ChargeTargetAlert()
        XCTAssertFalse(a.check(soc: 85, mode: .charging, target: 80))
        XCTAssertFalse(a.check(soc: 90, mode: .charging, target: 80))
    }

    func testReadyAgainAfterADriveOrARealDrop() {
        var a = ChargeTargetAlert()
        _ = a.check(soc: 78, mode: .charging, target: 80)
        XCTAssertTrue(a.check(soc: 80, mode: .charging, target: 80))
        XCTAssertFalse(a.check(soc: 79, mode: .driving, target: 80))
        XCTAssertFalse(a.check(soc: 79, mode: .charging, target: 80))
        XCTAssertTrue(a.check(soc: 80, mode: .charging, target: 80))
        XCTAssertFalse(a.check(soc: 76.9, mode: .parked, target: 80))
        XCTAssertFalse(a.check(soc: 77, mode: .charging, target: 80))
        XCTAssertTrue(a.check(soc: 80, mode: .charging, target: 80))
    }
}

/// When the app sends to ABRP.
final class AbrpPacingTests: XCTestCase {
    private let t0: Int64 = 1_700_000_000_000

    func testOneRequestAtATime() {
        var p = AbrpPacing()
        XCTAssertTrue(p.start(now: t0, everyMs: 5000, token: "t", key: "k"))
        XCTAssertFalse(p.start(now: t0 + 60_000, everyMs: 5000, token: "t", key: "k"))
        p.finished(.sent, token: "t", key: "k")
        XCTAssertFalse(p.start(now: t0 + 4000, everyMs: 5000, token: "t", key: "k"))
        XCTAssertTrue(p.start(now: t0 + 5000, everyMs: 5000, token: "t", key: "k"))
    }

    func testWaitsLongerAfterFailures() {
        var p = AbrpPacing()
        var t = t0
        for wait: Int64 in [10_000, 20_000, 40_000] {
            XCTAssertTrue(p.start(now: t, everyMs: 5000, token: "t", key: "k"))
            p.finished(.failed("No internet"), token: "t", key: "k")
            XCTAssertFalse(p.start(now: t + wait - 1, everyMs: 5000, token: "t", key: "k"))
            t += wait
        }
        for _ in 0..<10 {
            XCTAssertTrue(p.start(now: t, everyMs: 5000, token: "t", key: "k"))
            p.finished(.failed("No internet"), token: "t", key: "k")
            t += AbrpPacing.maxWaitMs
        }
        XCTAssertTrue(p.start(now: t, everyMs: 5000, token: "t", key: "k"))
        p.finished(.sent, token: "t", key: "k")
        XCTAssertTrue(p.start(now: t + 5000, everyMs: 5000, token: "t", key: "k"))
    }

    func testStopsWhenTheTokenIsRefusedUntilItChanges() {
        var p = AbrpPacing()
        XCTAssertTrue(p.start(now: t0, everyMs: 5000, token: "t", key: "k"))
        p.finished(.rejected("ABRP rejected the token or API key"), token: "t", key: "k")
        XCTAssertFalse(p.start(now: t0 + 3_600_000, everyMs: 5000, token: "t", key: "k"))
        XCTAssertTrue(p.start(now: t0 + 3_600_000, everyMs: 5000, token: "new", key: "k"))
    }
}

/// Files with the car's data, and what an earlier run left open.
final class PrivateFileTests: XCTestCase {
    private var dir: URL!

    override func setUpWithError() throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("OceanLiveTests-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws { try FileManager.default.removeItem(at: dir) }

    func testMissingFileIsAnEmptyList() {
        let file = dir.appendingPathComponent("list.json")
        XCTAssertEqual(PrivateFile.read(file), .missing)
        XCTAssertEqual(PrivateFile.list(Int.self, from: file), [])
    }

    func testDamagedFileIsMovedAside() throws {
        let file = dir.appendingPathComponent("list.json")
        PrivateFile.write(Data("[1,2".utf8), to: file)
        XCTAssertEqual(PrivateFile.list(Int.self, from: file), [])
        let left = try FileManager.default.contentsOfDirectory(atPath: dir.path)
        XCTAssertEqual(left.count, 1)
        XCTAssertTrue(left[0].hasPrefix("list.corrupt-"))
        XCTAssertTrue(left[0].hasSuffix(".json"))
        XCTAssertEqual(try Data(contentsOf: dir.appendingPathComponent(left[0])), Data("[1,2".utf8))
    }

    func testFilesStayOutOfBackups() throws {
        let file = dir.appendingPathComponent("list.json")
        for text in ["[1]", "[1,2]"] {
            PrivateFile.write(Data(text.utf8), to: file)
            // A new URL: the old one keeps the values it has read.
            let values = try URL(fileURLWithPath: file.path).resourceValues(forKeys: [.isExcludedFromBackupKey])
            XCTAssertEqual(values.isExcludedFromBackup, true)
        }
        XCTAssertEqual(PrivateFile.list(Int.self, from: file), [1, 2])
    }

    func testOpenSessionIsRecoveredOnce() {
        let drive = HistoryEntry(kind: .Drive, start: 0, end: 600_000, kwh: 2, distanceKm: 8)
        let short = HistoryEntry(kind: .Drive, start: 700_000, end: 710_000, kwh: 0.1, distanceKm: 0.4)
        XCTAssertEqual(OpenSessionStore.recovered([drive, short], into: []), [drive])
        XCTAssertEqual(OpenSessionStore.recovered([drive], into: [drive]), [])
    }
}

final class SecurityAccessSettingsTests: XCTestCase {
    func testAgreementIsAcceptedPerVersionAndAccount() throws {
        var s = Settings()
        XCTAssertFalse(s.eulaAccepted(version: "2026-12-17", account: "a"))
        s.eulaVersion = "2026-12-17"
        s.eulaAccount = "a"
        XCTAssertTrue(s.eulaAccepted(version: "2026-12-17", account: "a"))
        XCTAssertFalse(s.eulaAccepted(version: "2027-01-01", account: "a"))
        XCTAssertFalse(s.eulaAccepted(version: "2026-12-17", account: "b"))
        XCTAssertFalse(s.eulaAccepted(version: "2026-12-17", account: nil))
        let back = try JSONDecoder().decode(Settings.self, from: JSONEncoder().encode(s))
        XCTAssertTrue(back.eulaAccepted(version: "2026-12-17", account: "a"))
        // An older version only saved that some agreement was accepted: ask again.
        let old = try JSONDecoder().decode(Settings.self, from: Data(#"{"eulaAccepted":true}"#.utf8))
        XCTAssertFalse(old.eulaAccepted(version: "2026-12-17", account: "a"))
    }

    func testAnUpdateKeepsTheKeychain() throws {
        let name = "OceanLiveTests.secrets"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defaults.removePersistentDomain(forName: name)
        XCTAssertTrue(SecretStore.clearLeftovers(existing: true, defaults: defaults))
        // Settled: the next launch looks no further.
        XCTAssertTrue(SecretStore.clearLeftovers(existing: false, defaults: defaults))
        defaults.removePersistentDomain(forName: name)
    }
}
