// Vectors.swift: the restore window's money rules, written by the iOS code itself.
//
// Compiled by tools/money-vectors/generate.sh together with getfoxy/iOS's own
// Foxy/Keychain/CounterRules.swift, the `RestoreWindow` enum of
// Foxy/Keychain/SeedCandidates.swift and NUT13.swift's `keysetVersion` and
// `derivationIndex`, each copied unchanged from the commit in core/PIN. It
// writes what seedAdopt raises the counters and the reach to
// (RestoreWindow.countersBySlot, adoptedCounters with and without the page's
// proved counters: iOS b19/money, reviews R6 and N8) and how far the saved seed
// may be restored (savedSeedAllowed with next = max(counter, reach): review W2),
// for ids drawn from one fixed pseudorandom stream: aliases of one `00` slot,
// other `00` and `01` ids in either case, and ids that are none. The Kotlin
// tests replay app/src/test/resources/fixtures/money-vectors.json
// (io.islandbitcoin.foxy.keychain.MoneyVectorsTest).
import Foundation

struct SplitMix { var s: UInt64; mutating func next() -> UInt64 { s &+= 0x9E3779B97F4A7C15; var z = s; z = (z ^ (z >> 30)) &* 0xBF58476D1CE4E5B9; z = (z ^ (z >> 27)) &* 0x94D049BB133111EB; return z ^ (z >> 31) } }
var rng = SplitMix(s: 20261119)
func below(_ n: UInt64) -> UInt64 { rng.next() % n }
func hexDigits(_ n: Int) -> String { (0..<n).map { _ in String(format: "%x", below(16)) }.joined() }

let aliases = ["009a1f293253e41e", "0000000033882270", "009a1f29b253e41d", "009a1f28b253e41f"]
var pool: [String] = aliases
for _ in 0..<40 { pool.append("00" + hexDigits(14)) }
for _ in 0..<40 { pool.append("01" + hexDigits(64)) }
pool += ["zz", "02" + hexDigits(14), "00" + hexDigits(13), "01" + hexDigits(63), ""]
func anyId() -> String {
    let id = pool[Int(below(UInt64(pool.count)))]
    return below(5) == 0 ? id.uppercased() : id
}
func value(_ big: Bool) -> UInt64 {
    switch below(6) {
    case 0: return 0
    case 1: return below(1_000)
    case 2: return below(25_000)
    case 3: return big ? below(1 << 53) : below(30_000)
    case 4: return [UInt64(900), 1_000, 19_000, 20_000, 21_000][Int(below(5))]
    default: return below(5_000)
    }
}
/// A map of `n` distinct ids, no two of one slot with the same value (iOS's countersBySlot keeps whichever its dictionary meets first then).
func entries(_ n: Int, big: Bool) -> [(String, UInt64)] {
    var out: [(String, UInt64)] = []
    var ids = Set<String>()
    var bySlot: [String: Set<UInt64>] = [:]
    while out.count < n {
        let id = anyId()
        guard !ids.contains(id) else { if ids.count >= pool.count * 2 - 2 { break }; continue }
        var v = value(big)
        if let slot = CounterRules.slot(id) { while bySlot[slot, default: []].contains(v) { v += 1 }; bySlot[slot, default: []].insert(v) }
        ids.insert(id)
        out.append((id, v))
    }
    return out
}
func dict(_ e: [(String, UInt64)]) -> [String: UInt64] { Dictionary(uniqueKeysWithValues: e) }
func pairs(_ e: [(String, UInt64)]) -> [[Any]] { e.map { [$0.0, NSNumber(value: $0.1)] } }
/// An output map as [id, value] pairs sorted by id: JSONSerialization's sorted keys compare ids that differ only in case as
/// equal, and would write them in the dictionary's own order, a different file each run.
func obj(_ d: [String: UInt64]) -> [[Any]] { d.sorted { $0.key < $1.key }.map { [$0.key, NSNumber(value: $0.value)] } }

var bySlotCases: [[String: Any]] = []
for i in 0..<300 {
    let e = entries(Int(below(i < 6 ? 300 : 40)) + 1, big: true)
    let most = [256, 256, 256, 3, 1, 0][Int(below(6))]
    bySlotCases.append(["given": pairs(e), "most": most, "kept": obj(RestoreWindow.countersBySlot(dict(e), most: most))])
}
// the cap itself: 300 `01` ids of one value each
var many: [(String, UInt64)] = []
for k in 0..<300 { many.append(("01" + String(format: "%064x", k), UInt64(k % 7) * 1_000 + UInt64(k))) }
bySlotCases.append(["given": pairs(many), "most": 256, "kept": obj(RestoreWindow.countersBySlot(dict(many), most: 256))])

var adoptCases: [[String: Any]] = []
for _ in 0..<400 {
    let served = entries(Int(below(12)) + 1, big: false)
    let proved = entries(Int(below(12)), big: below(4) == 0)
    adoptCases.append([
        "served": pairs(served), "proved": pairs(proved),
        "raisedTo": obj(RestoreWindow.adoptedCounters(dict(served), proved: dict(proved))),
        "withoutProved": obj(RestoreWindow.adoptedCounters(dict(served))),
    ])
}

var windowCases: [[String: Any]] = []
for _ in 0..<1_500 {
    let counter = value(below(8) == 0)
    let reach = below(3) == 0 ? 0 : value(false)
    let next = max(counter, reach)
    let start = below(3) == 0 ? next + below(2_000) : below(30_000)
    let count = Int(below(1_002))
    windowCases.append(["counter": NSNumber(value: counter), "reach": NSNumber(value: reach), "start": NSNumber(value: start), "count": count,
                        "allowed": RestoreWindow.savedSeedAllowed(start: start, count: count, next: next),
                        "candidateAllowed": RestoreWindow.candidateAllowed(start: start, count: count, servedEnd: reach)])
}

let out: [String: Any] = [
    "source": CommandLine.arguments[1],
    "about": "RestoreWindow (Foxy/Keychain/SeedCandidates.swift) and CounterRules at the source commit: countersBySlot (the page's counters for seedAdopt, one per slot, the `most` highest), adoptedCounters (what seedAdopt raises the counters and the reach to, with and without the page's proved counters) and savedSeedAllowed / candidateAllowed (the saved seed's restore window at next = max(counter, reach)). Every map, given or answered, is a list of [id, value] pairs (answers sorted by id).",
    "beyond": NSNumber(value: RestoreWindow.beyond),
    "countersBySlot": bySlotCases,
    "adoptedCounters": adoptCases,
    "window": windowCases,
]
let data = try! JSONSerialization.data(withJSONObject: out, options: [.sortedKeys])
try! data.write(to: URL(fileURLWithPath: CommandLine.arguments[2]))
