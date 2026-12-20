import Foundation
import Testing
@testable import RunSightDomain

struct PairingTests {
    let uri = "runsight://pair?relay=wss%3A%2F%2Frunsight-relay-423399763263.asia-east1.run.app%2Frunsight%2Fv1&room=-Y897jeuuq4n3ROT5_07aQ&token=8Xm_Wh90HO5G1TRt_zOTCQ&name=TM%2007&future=1"

    @Test func parsesConsoleQr() throws {
        let p = try #require(PairingLink(uri))
        #expect(p.phoneURL.absoluteString == "wss://runsight-relay-423399763263.asia-east1.run.app/runsight/v1/rooms/-Y897jeuuq4n3ROT5_07aQ/phone")
        #expect(p.token == "8Xm_Wh90HO5G1TRt_zOTCQ")
        #expect(p.name == "TM 07")
    }

    @Test func rejectsOtherCodes() {
        #expect(PairingLink("https://example.com") == nil)
        #expect(PairingLink(uri.replacingOccurrences(of: "room=-Y897", with: "room=x")) == nil)
        #expect(PairingLink(uri.replacingOccurrences(of: "wss%3A", with: "http%3A")) == nil)
        #expect(PairingLink(uri.replacingOccurrences(of: "&token=8Xm_Wh90HO5G1TRt_zOTCQ", with: "")) == nil)
    }

    @Test func oneEuroPassesFirstAndSmoothsJitter() {
        var f = OneEuroFilter()
        #expect(f(0, [100]) == [100])
        // 30 fps 上下 ±5 px 抖動，濾後振幅應明顯變小。
        let out = (1...60).map { i in f(Double(i) / 30, [100 + (i.isMultiple(of: 2) ? 5 : -5)])[0] }
        #expect(out.suffix(20).allSatisfy { abs($0 - 100) < 2.5 })
    }
}
