# Seed changes and the counters: whose counters these are

Android 2026-11-20 (review of `catch-up-b19`, finding (a)). iOS is to take the same scheme, byte for byte.

## The hole

`seedAdopt` (and `seedWipe`) writes the new seed, then sets the old seed's counter files aside. A process killed
between the two leaves the new seed beside the old seed's files: its next ecash is made at the old seed's counter
(say 5,000), past where a restore from the new words, which scans from 0 and stops after 1,000 empty counters, looks.
That money would not come back from the words. iOS has the same order (`SeedActions.adopt`).

## The scheme

**The tag.** `tag(seed)` = the first 8 bytes of SHA-256 over the 33-byte compressed public key the seed derives at
P2PK index `0x7FFFFF00` (path `m/129373'/10'/0'/0'/2147483392`), as 16 lowercase hex characters. It is
`StoreSeedTag.tag` on both platforms already (the native store's file carries it in plain in its meta). It is not a
secret and leads to none: a hash of a public key that is never handed out or locked to. Nothing new needs protecting.

**Where.** `foxy-counters-seed.json`, beside the counter files (`foxy-counters.json`, `foxy-p2pk.json`,
`foxy-reach.json`; Android `noBackupFilesDir`, iOS the counters' own directory), exactly `{"seed":"<tag>"}`, written
whole (write a temporary file, fsync, rename). It says which seed the three files count for. It is never deleted.

**Using the files with a seed.** Every action that reads the saved seed and uses those files with it (counterReserve
with a count, counterReserveAt, restoreSecrets from the saved seed, p2pkReserve with a count, p2pkPubkeys, p2pkKey,
and seedAdopt's "same seed" branch) first calls `belongTo(tag(seed))`, before anything is derived or moved:

1. no seed file: the files are this seed's (an older build's, or none). Write the tag. Done.
2. a seed file that cannot be read, or not 16 lowercase hex: refuse ("the counters could not be read"), as an
   unreadable counter file does. Nothing is derived.
3. the same tag: done.
4. another tag: set the three files aside (`moveAside`: reach dropped, counters and index renamed under one stamp); if
   that fails, delete them (`discard`); if that fails too, refuse ("the counters could not be saved") and derive
   nothing. Then write the tag; a failed write refuses the same way.

Where a check of a window was made before the seed was read (restoreSecrets' restore window, p2pkKey's lock-key
window, counterReserveAt's "already issued"), it is made again after `belongTo`.

**A seed change.** The tag is written only after the old files are gone, never before the new seed is saved:

- `seedAdopt`, a different seed: `belongTo(tag(old))` (refuse "Nothing was changed." on failure) → write the new seed
  → set the files aside (else delete, else refuse) → write `tag(new)` (refuse "…counters could not be raised" on
  failure) → raise the counters the page proved → raise the reach.
- `seedCreate` (also the end of `seedWipe`): any leftover counters, index or reach set aside → write the seed → write
  `tag(new)` (a failure is only logged: the files are empty, and step 4 or 1 settles them at the first use).
- `seedMigrate` writes no tag: counters the page imported for those words are claimed at the first use (step 1).

**At launch.** Nothing is read at launch (a `device` seed would ask for the screen lock). The first use of the seed in
a process, which always comes before any secret or lock key is derived from it, settles the files. Until then
`counterSnapshot` and a peek (`counterReserve` with count 0) may report the other seed's numbers; nothing is derived
from them.

## Any kill leaves one seed with its own counters

| cut off after | saved seed | seed file | next use of the seed finds |
| --- | --- | --- | --- |
| `belongTo(old)` | old | old | old seed, its own counters |
| the seed write | new | old | another seed's files: set aside, fresh |
| reach dropped / counters moved / index moved | new | old | the rest set aside, fresh |
| set aside | new | old | nothing to set aside, fresh |
| `tag(new)` written | new | new | fresh |
| counters raised | new | new | the page's proved counters, no reach |
| seedWipe's delete | none | old | seedCreate sets the leftovers aside, then as below |
| seedCreate's write | new | old | another seed's (empty) files: fresh |

`SeedAdoptOrderTest` cuts a run off at every one of these steps and checks the next process.

## Limits

- Files an older build wrote are claimed by the seed saved at the first use. An older build cut off inside its own
  seed change has already left the hole; this scheme closes it from this build on.
- An older build installed over this one (a downgrade) changes the seed without writing the tag. Back on this build,
  the new seed's counters are then set aside as another seed's: they count again from 0, and the mint refuses outputs
  it already signed ("already signed") until the counter passes them; no money is lost by a refused request. That is
  the safe direction (counters too low, never too high), and the files are kept aside, not deleted.
- 64 bits of tag: two seeds of one phone share a tag with probability 2^-64.
