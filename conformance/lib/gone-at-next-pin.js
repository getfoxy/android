'use strict';
/* gone-at-next-pin.js — actions the pinned page still posts that native no longer serves, because the next pin's page
 * (iOS build 4) no longer posts them: built ahead of the pin, as `nextPin` entries are for what it adds.
 *
 * `pasteStart` and `pasteStop`: iOS 36b8a82b took the near-invisible paste control away (every PASTE reads through
 * `clipboard`), and Android's see-through paste button went with it. The pinned page posts them only for a PASTE button
 * laid out on screen, and answered "Unknown action" its own PASTE button reads through `clipboard` as before.
 *
 * At the re-pin the page posts neither: empty this list (docs/NEXT-PIN.md). */
const GONE_AT_NEXT_PIN = new Set(['pasteStart', 'pasteStop']);

module.exports = { GONE_AT_NEXT_PIN };
