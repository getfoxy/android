# Seed changes and the counters: whose counters these are (Android)

The scheme is iOS's `docs/SEED-ADOPT-ORDER.md` at 69108290 (the commit in `core/PIN`, build 2.1, which carries b21/seed-claim; the file is the same as at c5754036) (1da57312,
android-2 M2: the record written ahead of every write, a claim's record before its bring-back), ported exactly: its
section "What Android must change to match", points 1 to 12, with the three review rounds' fixes. Android wrote the first form
(968c019: `{"seed":"<tag>"}` alone); iOS's review added the record of the files, the tagged set-aside names, the
bring-back, the parked reach, the "moved since" rule, the settle before ERASE and the bounds. That document is the
reference; this one says where each part is in the Android code and where Android differs.

## Where it is

| iOS | Android |
| --- | --- |
| `StoreSeedTag.tag(seed)` | `keychain/SeedTag.of` (the store's `StoreSeedTag.tag` calls it): the same bytes |
| `Application Support/foxy-counters-seed.json` | `noBackupFilesDir/foxy-counters-seed.json`, `{"files":{…},"seed":"<tag>"}`, keys sorted (`Json.write`), written by `AtomicWrite` |
| `CounterStore.fingerprint` (`lstat` `st_mtimespec`) | `CounterStore.fingerprint`: `<sha256 hex> <size> <mtime s>.<9-digit ns>`, the time from `Os.lstat(path).st_mtim` on a phone (`CounterStore.liveMTime`; never `File.lastModified` or `Files.getLastModifiedTime`), from the `unix:lastModifiedTime` attribute (nanoseconds on macOS and Linux) in the JVM tests |
| `parseSeedRecord`, `loadSeedRecord` | the same names; `SeedRecord.Absent`, `Malformed`, `Record(tag, files)` (`files` null for the first form) |
| `belongTo(tag:)`, `movedSinceLocked`, `retagOlderAsidesLocked`, `claimLocked`, `bringBackLocked`, `refreshRecordLocked`, `precedeRecordLocked`, `asideTagsLocked` | the same names, the same table in the same order |
| `parkReach`, `unparkReach`, `putBackLocked` | the same names; `foxy-reach.parked.<tag>.json` |
| `moveAside` (tagged names, the index copied when it will not move) | `moveAside`; `foxy-counters.replaced.<stamp>.<tag>.json`, `foxy-p2pk.replaced.<stamp>.<tag>.json`, `unknown` the literal word |
| `SeedActions.seedForCounters`, `settleCounters`, `markSeed` (twice) | the same names |
| `SeedEnvironment.currentTag` (`StoreSeedTag.current()`) | `SeedEnvironment.currentTag`, wired to `seedTag.current()` in `FoxyServices`: the seed's tag side (`StoreSeedTag` over the note `foxy.store.seedtag`, dated by the seed files' stat) is made with the services, the store awake or asleep, as iOS installs it at every launch; it hears every seed file written or deleted and every seed read, made, replaced or deleted, and reads none itself. Null only where iOS's is: no read or change of the seed in this process and no note the seed files' stat vouches for (the first launch of this build before any seed read, or a seed written by an older build); the counter actions then read the seed, and ERASE skips the settle |
| `SeedVault.unknownOutcome`, `SeedActions.replacedUnchecked`, `adoptRefusedBeforeWrite` | `SeedVault.UNKNOWN_OUTCOME`, `SeedActions.REPLACED_UNCHECKED`, `SeedActions.ADOPT_REFUSED_BEFORE_WRITE` (held to iOS's `tests/fixtures/native-rules.json` `adoptBeforeWrite`, copied into the fixtures) |

## Where Android differs, and why

- **The write ahead** (point 2): `AtomicWrite.write`'s `beforeRename`, given the temporary file once written and flushed,
  runs `CounterStore.precedeRecordLocked` with that file's fingerprint (`Os.lstat`, as every fingerprint), then the
  rename. Nothing touches the file after the rename but the folder's flush: there is no per-file backup exclusion on
  Android (the folder is `noBackupFilesDir`), so the file lands with the fingerprint the record names
  (`CounterStoreTest`). As on iOS: an unreadable record skips the write ahead; the other file that cannot be read, a
  temporary file whose fingerprint cannot be made, or a record that cannot be written refuses the write, the temporary
  file deleted; "only if it differs" compares with the record as last read or written, which a failed record write
  forgets.

- **A throwable part way through seedAdopt** (`SeedBridge.guarded`) is answered "the change to the seed stopped part
  way", not "the seed could not be read": the second is on the page's before-the-write list, and something thrown after
  the vault's write must never be told to the page as "nothing written". Not on the list, the page marks every proof it
  holds (the safe side). Swift has no such path.
- **How a test kills the run**: an `Error` thrown out of the step hook or the file-operation hook (`CounterStore.fileOp`),
  which no catch of an `Exception` takes; iOS copies the folder at the step. The sequence sweep copies the folder between
  states; a JVM copy keeps a file's time to the microsecond only, so the sweep's fingerprint clock is cut to the
  microsecond (the comparison is the same).
- **Hooks**: `renameFile` and `removeFile` answer false instead of throwing; `emptyReach` throws `IOException`;
  `fileOp` is told before every write, rename and delete (Android only, for the sweep).
- **The record of a file that cannot be looked at** (`Os.lstat` failing with anything but `ENOENT`) is refused as
  unreadable, as iOS's `lstat` failing with anything but `ENOENT` is.

## Tests

- `SeedAdoptOrderTest`: iOS `SeedAdoptOrderTests` case for case (adopt cut at each of its 11 steps, wipe at each of 7,
  create at both, A→B→A at every step of the return, the older build played with the seed file out of the way and its
  set-asides stamped with the clock, malformed and unreadable seed files, round 2's R2-1, R2-2, the older build's own
  hole, the old untagged set-aside from before the record, re-tagging, the ERASE after a stale record, the index that
  will not move, the bounds, seedMigrate's set-aside, round 3's L-a, L-b, L-d and H1-bis, the refusal list against
  `native-rules.json`), the first-form record, and iOS `SeedActionsTests`' reach and settle cases.
- `SeedOrderSweepTest`: iOS `SeedOrderSweepTests` (b21/seed-claim) over Android's code, its eighteen events (this
  build's reserve, lock key, advance, import, adopt, wipe, create; the older builds' adopt, reserve, lock key, ERASE, the
  same with the clock set back or in the record's second, Build 27's ERASE as its code runs, its create and migrate),
  each cut at an observed operation (before every change, after every temporary file and every rename, every step, the
  keychain's write and delete), then two fresh processes. Every run: android-2 M2's traced sequence (its third event cut
  at every operation, its fourth whole or cut after its keychain write), a write under a record of no files, and 3,000
  four-event sequences (SplitMix64 seed `0x5eed_2026_1120`). `-Pfoxy.sweep=pairs`: every pair; `-Pfoxy.sweep=triples`:
  the triples from a write cut between its record and its rename. No BRICK; no counter CROSS (a seed counting on from
  another seed's numbers) but the older build's own hole (two older builds' events or more, and one cut just after its
  keychain write: that build cannot be made to follow the record); REUSE and a lock-key CROSS only after an older build's
  event, the documented limits. Twice: with the seed's tag straight from the words (awake), and
  as the app knows it (asleep: a `StoreSeedTag` new in each process over a note the seed's writes follow, cut off
  between the seed's write and the note's, and moved by every older build's seed write; review 2026-11-20 android-2,
  M1). `-Pfoxy.sweep=ns` (with `pairs` or `triples`, comma-separated) leaves the fingerprint's clock uncut, so every
  copy reads as a record behind its files.
- `SeedOrderVectorsTest`: belongTo's table against iOS's own code. `tools/seed-order-vectors/generate.sh` compiles iOS's
  CounterStore.swift unchanged with swiftc and writes what it does with 976 folders (`fixtures/seed-order-vectors.json`);
  Android builds the same folders and must come to the same refusal, counter, index, reach, record tag and names.

