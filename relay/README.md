# Island Drop relay

A Cloudflare Worker with one Durable Object per paired phone, plus the phone app (a PWA in `public/`).
Wire format: [`../PROTOCOL.md`](../PROTOCOL.md). Everything stored here is end-to-end encrypted.

No R2 and no payment method needed: files are kept in the pair's Durable Object storage, which is
part of the Workers free plan.

## Deploy (once)
In this folder:
```powershell
npm install
```
```powershell
npx wrangler login
```
```powershell
npx wrangler deploy
```
Put the printed `https://island-drop.<you>.workers.dev` address into the mod setting
**Island Drop relay URL**. Run `npx wrangler deploy` again after pulling updates.

## How big files work
- The relay holds at most 1 GiB per pair at a time (`BUFFER_BYTES` in `wrangler.jsonc`).
- Small files wait there until the other device picks them up (up to 24 hours).
- Bigger files stream through: the receiver downloads while the sender uploads, and each 8 MiB piece is
  deleted as soon as it's received. Both devices need to be online, with Island open on the phone,
  until the transfer finishes. The PC resumes an interrupted download where it stopped.
- Largest single file: 200 GiB (`MAX_BYTES`).
- Free plan, per day: roughly 70–80 GB of transfers before Cloudflare's daily limits pause things
  until the next day. You are never charged.

## Run locally
```powershell
npx wrangler dev --ip 127.0.0.1 --port 8787
```
In another terminal:
```powershell
npm test
```
To also test the "relay full, sender waits" path, start the relay with a small buffer
(`npx wrangler dev --ip 127.0.0.1 --port 8787 --var BUFFER_BYTES:16777216`) and run
`$env:SMALL_BUFFER="1"; npm test`.

To test phone notifications end to end, start the relay with
`--var PUSH_TEST_ORIGIN:http://127.0.0.1:8799` and run `$env:PUSH_TEST_PORT="8799"; npm test`: the test plays
the push service and checks the relay's signed, empty push.

`node test/e2e.mjs --pair` registers a throwaway pair and prints a `/p#…` link to try the phone app in a
desktop browser. Service workers (and so the share sheet and big downloads) only work on the real
deployed HTTPS URL or on `localhost` / `127.0.0.1` in a normal Chrome.

## Phone setup
1. On the PC: right-click the island → **Island Drop** → **Pair phone…**
2. Scan the QR with the S25's camera, open it in **Chrome** (Samsung Internet may not register the share target).
3. Tap **Install app** (or ⋮ → Add to home screen → Install).
4. In **Receiving**, turn **Notifications** on and tap **Send test** (then go to the home screen: it pops up
   within ~5 s). Files from the PC then pop up with **Save** and **Decline**, even when Island is closed.
   While Island is open they are received straight away in a small card (**Pause**, **Decline**; tap
   anywhere else to hide it). **Save files to** picks a folder where Chrome allows it; otherwise Chrome
   saves to Downloads (Chrome › Settings › Downloads › “Ask where to save files” asks every time).
5. Share any file → **Island** → **Send to PC** (the tap is deliberate, so no website can send files from your
   phone on its own).
