# Foxy Wallet privacy policy

Effective date: 2026-12-12

This policy covers Foxy Wallet for Android (package `io.islandbitcoin.getfoxy`),
published by Island Bitcoin LLC. Questions go to apple@islandbitcoin.com.

## Summary

Foxy is a bitcoin wallet for Lightning and Cashu ecash whose seed stays on
your phone. The app talks directly to the services you pay and get paid
through. Foxy works without an account. The app contains no analytics,
advertising or crash-reporting code, and no Google Play services or Firebase
library.

Island Bitcoin runs no server the app needs to make a payment. This build of
Foxy for Android sends Island Bitcoin no diagnostics. Foxy sends Island Bitcoin
something only if you ask Foxy's help chat a question (ASK FOXY, below) or send
a problem report (REPORT A PROBLEM, below; the app then asks whether we
replied to it, and sends your answer if we ask you something).

## What leaves your phone, and where it goes

Foxy connects to these services to do what you ask of it. Each request goes
over Tor, which Foxy runs inside the app, so the service sees a Tor exit or an
onion connection and your IP address stays hidden from it. Requests carry no
app name and no cookies.

- **Cashu mints.** The mints your wallet uses: the default mint
  (forge.flashapp.me), the other mints Foxy lists (mint.minibits.cash and
  mint.macadamia.cash), any mint you add, and the mint behind ecash someone
  sends you. The first time Foxy contacts a host outside its built-in list,
  Android shows a dialog with the host's name, and Foxy contacts it only if you
  tap Allow. A mint receives the ecash requests your wallet makes, the
  Lightning invoices you ask it to pay, the invoices and bitcoin addresses it
  creates for you to be paid, and the amounts involved. After Foxy connects
  to a mint, and at most once an hour for that mint, it asks the mint whether
  the pieces of card loads this phone still keeps the text of have been spent
  (a NUT-07 state check, on a Tor circuit used for nothing else, at most 400
  pieces a request). This is not the check of sent tokens that was taken out
  because it showed a mint who paid whom: a card load is paid by this phone
  to a card of its own, and the mint saw these same pieces made by this
  phone. A load whose every piece the mint calls spent keeps only a copy for
  showing, which is trimmed with the other copies.
- **Lightning address and LNURL servers.** When you pay a Lightning address or
  an LNURL, Foxy asks that server for an invoice (after the same dialog, the
  first time). The server receives the amount you are paying and any note you
  write.
- **Price and chart sources.** A mempool.space onion service, Kraken,
  Bitstamp, blockchain.info, Gemini and Coinbase, for the bitcoin price in
  dollars, and Kraken for the chart. These are public price requests, the same
  for everyone who asks. Whatever your mint, Foxy also asks Flash
  (api.flashapp.me) for its public price, at most once a minute while
  Foxy is open, so every Foxy shows the same price, and checks it with
  mempool.space's onion and Kraken. The request carries no login and nothing
  about you, not even your mint. It goes over Tor, and over your open
  connection only after you choose CONTINUE UNPROTECTED (below).
- **Block explorers.** The mempool.space and Blockstream onion services, then
  mempool.space and blockstream.info, for the newest Bitcoin block header.
  Foxy uses it as the clock for the Foxy Card. It asks when Tor connects,
  when the app comes back to the front, and when a card is tapped.
- **Nostr relays and onion addresses.** When you pay or are paid through a
  payment request, the payment travels to the other person through a Tor onion
  address or through Nostr relays. While Foxy shows a payment request, it runs
  a temporary onion address of its own on your phone and listens on three
  Nostr relays (relay.damus.io, relay.primal.net and
  relay.minibits.cash) under a key made for that one request. When you pay a
  request, Foxy delivers to the onion address, the relays or the web address
  the request names. A web address gets the same question as a new mint the
  first time, and the payment goes to it over Tor only.
  Over Nostr the payment is encrypted to the receiver (NIP-44 inside NIP-59
  gift wraps), so a relay sees an encrypted message. Over an onion address it
  travels inside Tor from end to end. A payment to your Ecash ID is left at
  keys that change every day, and Foxy asks one relay, picked at random, for
  only that day's keys, so a relay that does not know your ID cannot tie one
  day you opened Foxy to another by what was asked (anyone who has your ID can
  work the keys out). Foxy asks while it is open, and, if you turn SOMETHING
  NEW on, about every six hours in the background as well (see "SOMETHING NEW"
  below). MY ECASH ID shows the same ID until a payment
  comes to it or you name it, then a new one, so two people you show it to
  before then get the same ID; Foxy asks for all of your IDs
  together, so a relay that knows two of them can tell they are one person's.
  The names you give your IDs, when each was made and what each received stay
  on your phone (MY IDS); only the names go out, in the encrypted copy to your
  own recovery key that lets a restore bring them back. MY IDS opens only after
  your phone's screen lock or your Foxy PIN, where one is set.
- **Foxy's help chat (getfoxy.io).** When you ask a question in ASK FOXY (the ?
  on the home screen, or the last row of the menu), Foxy sends that question to
  getfoxy.io over Tor (or over the open connection if you chose CONTINUE
  UNPROTECTED, below), with the app's language and, when you tapped one of the
  questions it lists, which one. Nothing else goes: no balance, no history, no
  contact, no ID and no earlier question. An email address in it is sent as [email]. A question
  that looks like recovery words, a key, an LNURL, an invoice or ecash is not sent
  at all. Each question goes on a Tor circuit of its own. Nothing is sent while you
  have chosen to work offline. The chat is answered by an AI model, as on the
  website; what Island Bitcoin keeps of a question is described on
  getfoxy.io/privacy. Questions to the help chat and its answers stay
  in the app's memory and are gone when Foxy is closed. A problem report's
  conversation is kept (see "Problem reports").
- **Problem reports.** A report you send, the app's question whether we
  replied, and your answer to a question from us go to Island Bitcoin over Tor
  only. See "Problem reports" below.
- **The Tor network.** Tor relays and directory authorities, and when a direct
  connection to Tor fails, Tor's built-in obfs4 bridges or Snowflake. These
  carry everything above. Snowflake reaches Tor through a content delivery
  network (CDN77), public STUN servers and a volunteer proxy. Those contacts go
  directly from your phone, so they see your IP address and that you are
  starting Snowflake, as with any Snowflake user. Mints, amounts and payments
  travel only inside Tor.

Two exceptions leave Foxy's Tor:

- If Tor cannot connect, Foxy offers CONTINUE UNPROTECTED. It takes effect
  only after you confirm it in an Android dialog, and it lasts until Tor connects or
  the app is closed. During that time a row across the app reads IP ADDRESS
  EXPOSED, and mints, price sources, Lightning address servers, the block
  explorers' ordinary addresses and ASK FOXY's questions to getfoxy.io are
  reached over HTTPS from your own IP address. Onion addresses, Nostr relays,
  payments to a request's web address and problem reports are reached over
  Tor only.
- The links that open a company's site (Cash App, Strike, River and Flash) or
  Foxy's own page about the card (getfoxy.io) open in your phone's browser,
  outside Foxy. Those sites' own privacy policies apply there.

## What stays on your phone

- **Your seed.** Foxy creates your twelve recovery words on the phone and
  seals them with a key held in the Android Keystore, in the phone's secure
  chip (StrongBox) where it has one. The key cannot be taken out of the phone
  and works only while the phone is unlocked. When you turn on the lock for
  your seed in settings, the key also needs your fingerprint, face or screen
  lock for every read.
- **Your wallet.** Your ecash, history, contacts, notes and settings are kept
  in Foxy's private storage on the phone. Nothing of Foxy's is in Android's
  cloud backup or a device-to-device transfer. Your recovery words are the way
  to restore the wallet on another phone. Each history entry keeps a short
  fingerprint of the ecash pieces paid (never the pieces). The same
  fingerprint is on the payer's and the receiver's phones, so the two can be
  matched by anyone holding both phones, or by a mint that recorded the
  pieces.
- **Hosts you allowed.** The mints and payment domains you allowed in the
  Android dialog are kept sealed with a Keystore key, out of every backup.
- **Camera.** Foxy uses the camera to scan QR codes. Frames are decoded on the
  phone and discarded right after.
- **Bluetooth.** Tap to pay passes a payment between two phones held close
  together over Bluetooth Low Energy, encrypted between the two phones. It
  works between Android phones and iPhones running Foxy. A receiving phone
  advertises a random identifier made for that one payment while its invoice
  screen is open, or only after you tap TAP when BLUETOOTH TAP is off in
  settings. When Foxy comes back to the front, it can start a receiver again
  by itself. A paying phone only listens, from home and SEND, and only while
  Foxy is in front. With BLUETOOTH TAP off it does not listen at all, and
  nothing goes on the air unless you tap TAP. Paying by tap needs Android 12
  or later. A receiver's identifier is new for every payment, so Android
  cannot filter the scan for it: the paying phone hears every nearby
  Bluetooth advertisement. Foxy sorts them inside the app, keeps a phone only
  if its advertisement looks like a Foxy receiver's, keeps at most the 256
  most recent, and sends none of them anywhere.
- **NFC.** Foxy talks to a Foxy Card over NFC while you hold the card to
  the phone during a card session, and Foxy lets it talk only to the Foxy card
  applet. A Foxy Card's web address (getfoxy.io/card) opens Foxy; to allow
  that, Android checks getfoxy.io's association file.
- **The Foxy Card.** A Foxy Card answers any NFC reader held to it.
  Without a PIN, a reader can see how much the card holds and the card's
  public key. That key is the same every time, so two readers could tell it is
  the same card. Spending needs the card itself, and its PIN where one is
  required. The card's own log opens only to its owner's phone. The web
  address in a card's tag is the same on every card.
- **Screen lock and the PIN.** The lock and the seed's protection use
  Android's own fingerprint, face or screen-lock prompt, and Foxy receives
  only whether it succeeded. A Foxy PIN, if you set one, is stored as a
  salted hash.
- **Notifications.** "Payment sent" and "Payment received" notifications are
  created on the phone itself and carry no amount. They are made only while
  Foxy runs. On the lock screen a Foxy notification shows only its title,
  "Foxy", with its text hidden. SOMETHING NEW's notification is described below. Notifications are
  turned off in Android's own settings for Foxy.
- **Clipboard.** When you copy a sensitive value, such as an ecash token, Foxy
  marks it sensitive, so Android hides it from clipboard previews, and clears
  it 120 seconds later if it is still Foxy's copy. Foxy reads the clipboard
  only when you tap PASTE, or press the keyboard's Paste key. The Paste key
  puts nothing into Foxy's screens: Foxy reads the clipboard then only to note
  in its log whether it held recovery words. The text menu has no Paste.
  On Android 12 and later, Android shows its own message each time Foxy reads
  the clipboard. Nothing can be dropped into Foxy's screens. A keyboard's own
  clipboard bar can still type text into a field.
- **Screen.** Every Foxy screen is protected from capture, so a screenshot or
  a screen recording of it is blank. On Android 14 and later, Android tells
  Foxy when a screenshot is taken, so the app can tell you what the picture
  would have held.
- **Diagnostic log.** Foxy keeps a log of what it is doing, in memory, with
  ecash tokens, invoices, payment requests, LNURLs, Ecash IDs, Lightning
  addresses, onion addresses, Nostr keys (encrypted ones too), extended
  private keys (xprv and its kin), WIF private keys (checked by their
  checksum), bitcoin addresses, long hexadecimal values and recovery words
  replaced by a placeholder. Mint
  addresses and amounts stay in it. A shorter record of the connection (never
  a mint, an amount or a token) is saved on the phone for the next launch, so
  a stuck start can be explained, and deleted when it is read. You can read
  the log on the ERRORS and LOGS screens. It leaves the phone only if you tap
  COPY and paste it somewhere yourself. A problem report does not carry this
  log, nor the app's money journal, a separate record of what its payments
  did: the journal goes only if we ask for it and you tap APPROVE (see below).

Uninstalling Foxy deletes its storage and its Keystore keys from the phone.
Write down your recovery words first if you want to keep the wallet.

## Ecash and mints

Cashu ecash is a bearer claim on the mint that issued it. The mint holds the
bitcoin behind your ecash, and it can see the operations your wallet sends it,
though Cashu's blind signatures keep it from linking the ecash it issues to
the ecash it later redeems. Choose mints you trust with the amounts you hold.
Each mint has its own terms.

## Permissions

| Permission | Why |
|---|---|
| Internet, network state | Tor and the services above. Foxy takes Tor off the network while the phone has none |
| Camera | Scanning QR codes, asked the first time you scan |
| Nearby devices (Bluetooth advertise, connect and scan; on Android 11, Bluetooth and Bluetooth admin) | Tap to pay. Foxy asks first, on its own Bluetooth screen. Android asks after you tap APPROVE, or the first time you tap TAP. If you tapped REJECT, Bluetooth stays off until you tap TAP yourself or turn BLUETOOTH TAP on in settings. A listen Foxy starts by itself never asks. The scan is declared never used for location, and Foxy asks for no location permission |
| Notifications | "Payment sent" and "Payment received", asked the first time one is due; and SOMETHING NEW, asked once on the first home screen on Android 13 and later, and again only when you turn SOMETHING NEW on |
| Run at startup | Only to keep SOMETHING NEW's background check after the phone restarts, and only while SOMETHING NEW is on. Foxy does nothing at startup itself |
| NFC | The Foxy Card, limited to the Foxy card applet |
| Biometrics | The lock and the seed's protection, through Android's own prompt |
| Detect screen capture | On Android 14 and later, Android tells Foxy when a screenshot is taken while it is open |

These are all the permissions Foxy asks for. Foxy does not use location,
contacts, photos, the microphone or tracking, and it reads no advertising or
device identifier. Foxy never asks to be left out of Android's battery
saving.

## The getfoxy.io website

getfoxy.io is a separate website run by Island Bitcoin. The app sends it
nothing but the questions you ask its help chat (above). The Terms and Privacy pages that the first screen asks you to agree
to are kept inside the app, word for word as on getfoxy.io/terms and
getfoxy.io/privacy, and MENU, SETTINGS shows them again. Reading them reaches
no network and opens no browser. A Foxy Card held to a phone without Foxy opens getfoxy.io/card
in the browser. Like any website, its server receives your IP address and
browser type with the request. It keeps no visitor log and uses no analytics.
Its pages load their fonts from Google Fonts, so your browser also contacts
Google. Mail sent to an address at getfoxy.io is forwarded to Island Bitcoin.

## Google Play

Foxy for Android is distributed through Google Play. Google's privacy policy
applies to what Google Play and Android collect. Inside Foxy, Android's web
view runs with Safe Browsing and its usage reports turned off.

## Problem reports (REPORT A PROBLEM)

REPORT A PROBLEM (under MENU, HELP, from ASK FOXY's "Report a problem", on a
payment's detail, and at the end of FIND LOST MONEY) sends Island Bitcoin a report, only when you press SEND. Before
SEND, SEE WHAT IS SENT shows every character that will go, and SEND sends
exactly that. It goes over Tor only, on a circuit of its own, only while Foxy
is in front, to Island Bitcoin's collector (path /p), so it carries no IP
address.

A first report holds: the app's line, which on Android reads "other" for the
build, the system and the phone, the app's language, and a short code for the
version of Foxy's page; the few words you
wrote and what you said it is about; if it was made from a payment, that
payment's direction, amount, fee, mint, state and times, and its public
references (the pieces' Y values, keysets, payment hash, quote id once
settled); and if it came from FIND LOST MONEY, the steps and answers you chose
and references to what you pasted (never the token or invoice itself). It does
not hold the app's money journal: we can ask for that afterwards, and it goes
only if you tap APPROVE (below). It is not
built to hold your recovery words, any key, ecash that can be spent, a token, an
invoice, a quote id not yet claimed, your balance, contacts, or notes you wrote
on a payment. Sixty-four hex characters you typed or pasted that are not one of
this phone's own transactions or payment hashes are taken out (they could be a
private key), even broken into groups or over lines; and text that looks like
recovery words is left out (ten list words in any sixteen, spaced, numbered or
run together). The check can miss; WHAT'S SENT shows every word before SEND.

The collector keeps each report with its case code (the FX- code the app shows
you after sending) and the day it arrived, for at most 90 days, and Island
Bitcoin reads them on a private page.

Island Bitcoin can reply to a report. Each report has a secret of its own,
made on your phone when the report is made and kept there beside its case code
(never in a backup, never shown, never in a report); the report carries only a
hash of it, so nothing in it names your phone. After you sent a report, Foxy
asks the same collector over Tor (path /q), with one report's secret, whether there is a
reply: once per opening, a random 1 to 10 minutes after you open it and only
if it is still open then, at most once an hour, only while no payment is
running and no card sheet is open, and for at most 90 days. While ASK FOXY is
open on a case waiting for us, it asks about that case every 10 to 30 seconds,
for up to 20 minutes.
Like a report and an answer, a lookup goes only while Foxy is in front, and
one still under way stops when Foxy is put away or its screen reloads.
It asks about one report at a time, picked at random, so the asking does not
show that two reports came from one phone. If you only open Foxy for a moment,
a reply takes longer to show. The answer is the same size whether there is one
or not, and the collector keeps no record of the asking. A reply is plain
text, which the collector keeps with the report and deletes with it after 90
days. The app says on the home screen that there is one (FOXY REPLIED and the
case code) and shows it in ASK FOXY, as FOXY TEAM only when the phone has
checked our signature on it, with a line under it: Foxy never asks for your
words, keys or money. The conversation, with the words you wrote, stays on your
phone for up to a year after the case is closed.

A reply can ask you for more facts. Foxy shows such a request only if it
carries our signature. It names what it wants from a fixed list: the app's line
and language; the screen (its size, density, display size, font scale, and
light or dark); the phone (free memory to the nearest 50 MB, battery to the
nearest 10 percent, Battery Saver and how hot it is); the network (its kind and Data Saver); how many
contacts you have; your settings; the money journal for a stretch of time; or
one payment's record, with the journal around it. Foxy never sends free storage or anything that
identifies the phone. Foxy shows the exact answer first. APPROVE sends it, and
DENY sends only a no. Either is sealed on your phone to our keys and goes over
Tor to the same collector (path /a), which cannot read it.

## Diagnostics

This build of Foxy for Android has no diagnostics and no beta reports. It
sends Island Bitcoin nothing about how the app runs.

## SOMETHING NEW

SOMETHING NEW tells you when a payment is waiting, even while Foxy is closed.
It is off until you turn it on. On Android 13 and later, the first home screen
asks once whether Foxy may send notifications, and a yes turns it on. Its
switch is in SETTINGS. There is no push service and no server of ours in it.

While it is on:

- Android's job scheduler starts a short check about every six hours, only
  when the phone has a network. It stays scheduled after a restart (the "Run
  at startup" permission) only while SOMETHING NEW is on. Turning it off
  cancels the job and deletes its file.
- The check starts Foxy's Tor in the background and asks one Nostr relay,
  picked at random from your Ecash ID's relays, for that day's keys, as Foxy
  does when it is open (above).
- If Foxy's screen is still in memory, the check also asks your mints about
  invoices and bitcoin addresses still waiting to be paid, and may collect one
  paid invoice Foxy made ready earlier.
- When it finds something, the notification says "You have something new in
  Foxy", with no amount. On the lock screen it shows only its title, "Foxy".
- It keeps a small file in Foxy's private storage, out of every backup: a
  random salt, salted hashes of what it already told you, a tag of your seed
  (a hash of a public key, never your words), the ids of messages it read,
  the day's requests, and the messages it found, still sealed.

## Children

Foxy is for people 18 and over. It is a wallet for real money, made for
adults.

## Changes

When this policy changes, the new version is published at this address with a
new effective date, and the history of every change is public in this
repository.

## Contact

Island Bitcoin LLC
apple@islandbitcoin.com
https://getfoxy.io
