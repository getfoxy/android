'use strict';
/* flows-instant.test.js — instant pay (PERF-APP-06, iOS build 4): the phone's own NUT-17 socket for the quote of an invoice a
 * person is waiting on.
 *
 * A mint that says it pushes mint quotes (NUT-17) and a receive screen's own invoice (`early`): the page asks the phone for a
 * socket (`mintQuoteSubscribe`, the mint's address, the quote, a circuit named for it), the phone says what the mint pushed
 * (`_quotePushed`), and the page lets the socket go (`mintQuoteUnsubscribe`) once the invoice is claimed. A mint that does not
 * say it pushes is never asked for a socket.
 *
 * The checks after every flow (no violation, nothing on the network, every answer in the contract), and the record of what the
 * flows posted for the coverage check (test/coverage/flows-coverage.test.js), are lib/flows.js's.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const { record, flow, NO_PRICE } = require('../lib/flows');

record(__filename);

for (const nut17 of [true, false]) {
  test('P3: a receive screen\'s invoice at a mint ' + (nut17 ? 'that pushes quotes is given the phone\'s socket, told what it hears, and lets it go' : 'that does not push is given no socket') + ' (PERF-APP-06)', async () => {
    const s = await flow({ seed: true, tor: 'up', phase: 'P3', nut17, answers: NO_PRICE }, async (s) => {
      const W = s.W;
      await s.until(() => W.connected === true, 30000, 'connected');
      const inv = await W.invoice(21, 'instant pay');
      const quote = inv.hash || inv.quote || inv.id;
      const paid = new Promise((resolve) => { W.watch(quote, resolve, { early: true }); });
      if (nut17) {
        await s.until(() => s.host.asked.get('mintQuoteSubscribe') > 0, 30000, 'the page to ask for the mint\'s socket');
        const asked = s.host.posted.find((m) => m.action === 'mintQuoteSubscribe');
        assert.equal(asked.quote, quote, 'for this invoice\'s quote');
        assert.match(String(asked.circuit), /\S/, 'on a circuit named for it');
        assert.ok(String(asked.url).length > 0, 'at the mint that made it');
        // what the socket hears is handed to the quote's watch, which asks the mint (and claims)
        s.host.pushAs('_quotePushed', quote, 'PAID', asked.url);
      }
      await Promise.race([paid, new Promise((_, no) => setTimeout(() => no(new Error('the invoice was not claimed')), 60000))]);
      if (nut17) await s.until(() => s.host.asked.get('mintQuoteUnsubscribe') > 0, 30000, 'the page to let the socket go');
      else assert.equal(s.host.asked.get('mintQuoteSubscribe') || 0, 0, 'no socket asked of a mint that does not push');
    });
    assert.ok(s);
  });
}
