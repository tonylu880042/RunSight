import Testing
@testable import RunSightDomain

struct GaitModeTests {
    @Test func requireTwoDistinctVotesAndHysteresisAcrossJogBoundary() {
        var tracker = GaitModeTracker()
        func vote(_ n: Int64, _ cadence: Double) -> GaitMode {
            tracker.update(now: n * 360, steps: ((n-3)...n).map { $0 * 360 },
                           spm: cadence, bounce: 6, supportMs: 260)
        }
        #expect(vote(3, 155) == .unknown)
        #expect(vote(4, 155) == .slowJog)
        #expect(vote(5, 167) == .slowJog)
        #expect(vote(6, 171) == .unknown)
        #expect(vote(7, 171) == .running)
        #expect(vote(8, 162) == .running)
        #expect(vote(9, 158) == .unknown)
        #expect(vote(10, 158) == .slowJog)
    }

    @Test func distinctStepsAndSupportOverrideCadence() {
        func classify(_ period: Int64, _ support: Double?, _ vo: Double?) -> GaitMode {
            var tracker = GaitModeTracker()
            func at(_ n: Int64, delay: Int64 = 0) -> GaitMode {
                tracker.update(now: n * period + delay, steps: (0...n).map { $0 * period },
                               spm: 60000 / Double(period), bounce: vo, supportMs: support)
            }
            #expect(at(3) == .unknown)
            #expect(at(3) == .unknown)
            let mode = at(4)
            #expect(at(4, delay: 1200) == .unknown)
            return mode
        }
        #expect(classify(500, 620, 5.5) == .walking)
        #expect(classify(400, 460, 6) == .walking)
        #expect(classify(400, 310, 3) == .slowJog)
        #expect(classify(330, nil, 6) == .running)
        #expect(classify(400, nil, 3) == .unknown)
    }
}
