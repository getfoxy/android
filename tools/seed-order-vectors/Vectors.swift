// Vectors.swift: what iOS's own CounterStore.belongTo(tag:) does with a folder, for Android to replay.
//
// Compiled by tools/seed-order-vectors/generate.sh with getfoxy/iOS's Foxy/Keychain/CounterStore.swift and
// CounterRules.swift unchanged from the commit in core/PIN, and stand-ins for what they lean on and this never reaches
// (NUT13.Seed, StoreSeedTag.tag: belongTo is asked by tag; keysetVersion and countersFit, and P2PK's index bounds, cut
// from NUT13.swift and P2PK.swift). Each case builds a folder (counter and lock-key files, a record of some kind naming
// some of them, the record's own files renamed into set-asides of some naming and stamp, other set-asides, files written
// again after the record, a reach), then asks belongTo with a tag, and writes down what came of it: a refusal, the
// counter, index and quote keys' index the store then answers, the reach, the record's tag, and the folder's names with stamps as S.
// The Kotlin replay is io.islandbitcoin.foxy.keychain.SeedOrderVectorsTest (docs/SEED-ADOPT-ORDER.md, Android).
import Foundation

let KS = "009a1f293253e41e"
let TAGS = ["A": "aaaaaaaaaaaaaaaa", "B": "bbbbbbbbbbbbbbbb"]
let fm = FileManager.default
let out = CommandLine.arguments[2]
let root = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("seed-order-vectors-" + UUID().uuidString)

func writeJSON(_ o: [String: Any], _ url: URL) {
    let d = try! JSONSerialization.data(withJSONObject: o, options: [.sortedKeys])
    try! d.write(to: url, options: .atomic)
}
func settle() { Thread.sleep(forTimeInterval: 0.004) }

var cases: [[String: Any]] = []
let recordKinds = ["none", "malformed", "first", "record", "empty"]
let namedSets: [[String]] = [[], ["counters"], ["index"], ["counters", "index"]]
let moveKinds = ["none", "untagged-now", "untagged-before", "untagged-future", "tagged-R", "unknown"]
let rewriteKinds = ["none", "counters", "index", "both"]
let extraKinds = ["none", "untagged-now-other", "tagged-use"]
var n = 0
for record in recordKinds {
    for R in ["A", "B"] {
        for use in ["A", "B"] {
            for named in (record == "record" ? namedSets : [[]]) {
                for move in (record == "record" && !named.isEmpty ? moveKinds : ["none"]) {
                    for rewrite in rewriteKinds {
                        for extra in extraKinds {
                            n += 1
                            // thin the grid where it repeats itself: keep every case of a full record, a third of the rest
                            if record != "record" && n % 3 != 0 { continue }
                            cases.append(["record": record, "R": R, "use": use, "named": named, "move": move,
                                          "rewrite": rewrite, "extra": extra, "reach": (n % 2 == 0)])
                        }
                    }
                }
            }
        }
    }
}

var results: [[String: Any]] = []
for (i, c) in cases.enumerated() {
    let dir = root.appendingPathComponent("\(i)")
    try! fm.createDirectory(at: dir, withIntermediateDirectories: true)
    let store = CounterStore(directory: dir)
    let record = c["record"] as! String, R = c["R"] as! String, use = c["use"] as! String
    let named = c["named"] as! [String], move = c["move"] as! String, rewrite = c["rewrite"] as! String
    let extra = c["extra"] as! String
    let counterURL = dir.appendingPathComponent("foxy-counters.json"), indexURL = dir.appendingPathComponent("foxy-p2pk.json")
    let seedURL = dir.appendingPathComponent("foxy-counters-seed.json")
    // the files as the record's seed left them: counter 5000, index 10, quote keys' index 50 (Build 33)
    writeJSON([KS: 5000], counterURL)
    writeJSON(["next": 10, "quote": 50], indexURL)
    settle()
    switch record {
    case "malformed": try! Data("not json".utf8).write(to: seedURL)
    case "first": writeJSON(["seed": TAGS[R]!], seedURL)
    case "empty": writeJSON(["seed": TAGS[R]!, "files": [String: String]()], seedURL)
    case "record":
        var files: [String: String] = [:]
        if named.contains("counters") { files["foxy-counters.json"] = try! CounterStore.fingerprint(counterURL)! }
        if named.contains("index") { files["foxy-p2pk.json"] = try! CounterStore.fingerprint(indexURL)! }
        writeJSON(["seed": TAGS[R]!, "files": files], seedURL)
    default: break
    }
    settle()
    var st = stat()
    let recSec = lstat(seedURL.path, &st) == 0 ? Int(st.st_mtimespec.tv_sec) : Int(Date().timeIntervalSince1970)
    let nowSec = Int(Date().timeIntervalSince1970)
    // the record's own files set aside (a seed change since), under some naming and stamp
    if move != "none" {
        for f in named {
            let url = f == "counters" ? counterURL : indexURL
            let prefix = f == "counters" ? "foxy-counters.replaced." : "foxy-p2pk.replaced."
            let name: String
            switch move {
            case "untagged-now": name = "\(prefix)\(recSec).json"
            case "untagged-before": name = "\(prefix)\(recSec - 5000).json"
            case "untagged-future": name = "\(prefix)\(nowSec + 3 * 86400).json"
            case "tagged-R": name = "\(prefix)\(recSec).\(TAGS[R]!).json"
            default: name = "\(prefix)\(recSec).unknown.json"
            }
            try! fm.moveItem(at: url, to: dir.appendingPathComponent(name))
        }
    }
    switch extra {
    case "untagged-now-other": writeJSON([KS: 7000], dir.appendingPathComponent("foxy-counters.replaced.\(recSec + 1).json"))
    case "tagged-use":
        writeJSON([KS: 6000], dir.appendingPathComponent("foxy-counters.replaced.100.\(TAGS[use]!).json"))
        writeJSON(["next": 30, "quote": 70], dir.appendingPathComponent("foxy-p2pk.replaced.100.\(TAGS[use]!).json"))
    default: break
    }
    settle()
    if rewrite == "counters" || rewrite == "both" { writeJSON([KS: 900], counterURL) }
    if rewrite == "index" || rewrite == "both" { writeJSON(["next": 3], indexURL) }
    if c["reach"] as! Bool { writeJSON([CounterRules.slot(KS)!: 20000], dir.appendingPathComponent("foxy-reach.json")) }
    // the use
    var o = c
    do {
        try store.belongTo(tag: TAGS[use]!)
        o["refused"] = NSNull()
    } catch {
        o["refused"] = (error as? CounterStore.Failure)?.message ?? "\(error)"
    }
    let fresh = CounterStore(directory: dir)
    o["counter"] = (try? fresh.next(KS)).map { NSNumber(value: $0) } ?? NSNull()
    o["index"] = (try? fresh.p2pkNext()).map { NSNumber(value: $0) } ?? NSNull()
    o["quote"] = (try? fresh.p2pkQuoteNext()).map { NSNumber(value: $0) } ?? NSNull()
    o["reach"] = NSNumber(value: fresh.reach(KS))
    let tag = (try? fresh.seedTag()) ?? nil
    o["seedTag"] = tag.map { t in TAGS.first { $0.value == t }?.key ?? t } ?? NSNull()
    let names = ((try? fm.contentsOfDirectory(atPath: dir.path)) ?? []).filter { !$0.hasPrefix(".") && $0 != "foxy-counters-seed.json" }
        .map { name -> String in
            var s = name
            for (k, v) in TAGS { s = s.replacingOccurrences(of: v, with: k) }
            return s.replacingOccurrences(of: #"\.[0-9]+\."#, with: ".S.", options: .regularExpression)
        }.sorted()
    o["names"] = names
    o["reachWanted"] = c["reach"]
    results.append(o)
}
try? fm.removeItem(at: root)
let doc: [String: Any] = ["source": CommandLine.arguments[1], "ks": KS, "tags": TAGS, "cases": results]
let data = try! JSONSerialization.data(withJSONObject: doc, options: [.sortedKeys])
try! data.write(to: URL(fileURLWithPath: out))
print("seed-order-vectors: \(results.count) cases")
