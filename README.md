# HeaDuck Patches

Morphe patches for the HeaDuck Call Blocker Android app (`com.headuck.headuckblocker.dev`).

## Patches

| Patch | Type | What it does |
|---|---|---|
| Auto-append CN to Wangiri blacklist | Bytecode | After every server update of the Wangiri (one-ring) region blacklist, automatically appends CN (China, +86) to the stored lists, so +86 calls stay blocked by default. |

Compatible with HeaDuck Call Blocker **0.2.27** (versionCode `36`) only.
Fingerprints are pinned to that version; an app update will require re-verification.

## Build

Trigger the `Release` workflow (Actions → Release → Run workflow) with a
version number. It builds `patches/build/libs/patches-<version>.mpp` and
publishes it as a GitHub Release asset.

## How it works

HeaDuck blocks one-ring (Wangiri) calls from a list of 14 regions that is
hardcoded in the APK as the default value of SharedPreferences key
`app_duck_wangiri_blacklist` (`TN,MR,LR,TD,UG,KM,NR,PG,TO,VU,CK,WS,SC,881`).
The user cannot add a region in the app — the selection screen
(`MultiSelectWangiriActivity`) only has checkboxes, no add-region entry.
New regions can only arrive via a server JSON push, and that JSON is
Ed25519-signed, so it cannot be modified in transit.

The patch hooks `UserDbService.r(String, String)` — the method that applies
each server key/value update to local storage — and runs after the
`wangiri_blacklist` update is saved:

1. Appends `CN` to `app_duck_wangiri_blacklist` (the master list, so CN
   appears in the selection screen as a 15th region, shown as 中國 (+86)).
2. Appends `CN` to `multi_filter_wangiri_whitelist` (the user's selection),
   unless it is `ALL` (which already covers every region).
3. Appends `CN` to `app_filter_wangiri_blacklist` (the effective list the
   blocking engine loads into its in-memory HashSet).
4. Clears the `F0/v` region cache and reloads it, so the selection screen
   shows CN immediately.

All three appends are idempotent (checked before appending), so repeated
syncs never duplicate `CN`. The signature check is unaffected: it verifies
the downloaded JSON before parsing, and this patch only touches local
SharedPreferences after parsing.

Default behaviour (as requested): +86 is blocked at all times. Untick
CN in the selection screen only when you actually need to receive a +86
call — it is a temporary manual override that lasts until the next server
sync, when the patch ticks CN back on automatically.

## Changelog

- **v1.0.2** (2026-12-06): also append CN on app launch. v1.0.1 only hooked
  `UserDbService.r`, so CN was added only when the server actually pushed
  a `wangiri_blacklist` update — the server does not send that key on every
  update check, so after installing the module and rebooting, the XML still
  had no CN (real-device report 2026-12-06 19:50). v1.0.2 adds a second hook
  in `LaunchActivity.onCreate` (just before `return-void`) that calls the
  same `morpheAppendCN()` helper, so CN is added every time the app opens.
  The sync hook is kept, so an untick is still reverted on the next sync.
- **v1.0.1** (2026-12-06): fingerprint fix. v1.0.0's fingerprint used
  `methodCall("LF0/v;->j()V")` as a filter; Build Modules #75 failed with
  `Failed to match the fingerprint`. `F0/v.j()` is a no-parameter method
  and the same class `F0/v` also has a field named `j` (int[]), which
  likely confused Morphe's methodCall matcher. v1.0.1 replaces that filter
  with `string("wangiri_blacklist")`, a const-string verified (via
  androguard `dx.get_strings()` xref) to occur in exactly one method in
  the whole app: `UserDbService.r(String, String)`.
- **v1.0.0** (2026-12-06): initial release.

## Limitations

This patch was written from verified decompiled bytecode (HeaDuck Call
Blocker 0.2.27). It still needs a real-phone test: install the module,
check the selection screen shows 15 regions including 中國 (+86) ticked,
and confirm a +86 call is blocked (and that unticking CN lets one through
until the next sync).
