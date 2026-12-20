# HeaDuck Patches

Morphe patches for the HeaDuck Call Blocker Android app (`com.headuck.headuckblocker.dev`).

## Patches

| Patch | Type | What it does |
|---|---|---|
| Auto-append CN to Wangiri blacklist | Bytecode | After every server update of the Wangiri (one-ring) region blacklist, automatically appends CN (China, +86) to the stored lists, so +86 calls stay blocked by default. |
| Records search and consistent search tabs | Bytecode | Adds a phone-number search box to the Records tab (prefix search, same behaviour as the ads and organisation lists) and fixes the cross-tab search inconsistency so all three tabs behave the same when switching. |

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

1. Reads the region list from SharedPreferences key `morphe_wangiri_region`
   (comma-separated ISO region codes, default `CN`). If the key does not
   exist yet, it is created with the default `CN` on first run, so it
   shows up in the XML and can be edited directly. To add a region, edit
   this key in the app's SharedPreferences XML — no module rebuild needed.
2. Appends each region to `app_duck_wangiri_blacklist` (the master list, so
   it appears in the selection screen, shown e.g. as 中國 (+86) for CN).
3. Appends each region to `app_filter_wangiri_blacklist` (the effective
   list the blocking engine loads into its in-memory HashSet).
4. Clears the `F0/v` region cache and reloads it, so the selection screen
   shows the new region immediately.

The patch deliberately does NOT touch `multi_filter_wangiri_whitelist`:
that key holds the regions the user has *unticked* (exempted) — verified
on a real phone (unticking VU (+678) adds VU to the whitelist). Writing
a region there would mark it as exempt, the opposite of blocking, and the
selection screen would show it unticked. The whitelist stays entirely
user-managed.

All appends are idempotent (checked before appending), so repeated
syncs never duplicate a region. The signature check is unaffected: it verifies
the downloaded JSON before parsing, and this patch only touches local
SharedPreferences after parsing.

Default behaviour (as requested): +86 is blocked at all times. Untick
CN in the selection screen only when you actually need to receive a +86
call — it is a temporary manual override that lasts until the next server
sync or app launch, when the patch adds CN back to the master and
effective lists automatically.

## Changelog

- **v1.1.1** (2026-12-21): fix two cross-tab search bugs found on
  device with v1.1.0. Clearing the search text and switching tabs
  could resurrect the old text, because the ads and organisation
  tabs restored the previous loader bundle's `FilterText` back into
  the shared search text; that restore is now removed. Switching to
  the ads tab could also intermittently show the search text with an
  unfiltered list, because the tab recorded the current text as
  "already queried" on loader init even when the existing loader
  redelivered its old unfiltered result; the tab now only records
  the text when it actually restarts its query, so the tab-switch
  sync corrects the list. The ads and organisation tabs also gain
  the overflow (three-dot) button the Records tab already has — a
  Settings item in the overflow menu — so the search box sits in
  the same position on all three tabs instead of shifting right on
  the two tabs that had no overflow menu.
- **v1.1.0** (2026-12-20): new patch, "Records search and consistent
  search tabs". The Records tab gains the same phone-number search box
  the ads and organisation lists already have: prefix search on the
  history phone-number index (`histidx.db`), paginated 50 at a time,
  newest first. Stored numbers are matched exactly as stored — local
  numbers are bare (type `9`), spoofed `+852` numbers are stored with
  the prefix (type `+852`), overseas numbers type `+86`. The patch also
  fixes the stock cross-tab inconsistency: the search text is shared
  across tabs, but switching tabs did not re-run the new tab's query,
  so the box could show text the list was not filtered by (or the
  mirror image after clearing). Switching tabs now re-queries only when
  the text differs from what that tab last used; unchanged text leaves
  the list and scroll position untouched.
- **v1.0.4** (2026-12-06): the `morphe_wangiri_region` key is now created
  in the XML on first run if absent. v1.0.3 read it with
  `getString(key, "CN")`, which returns the default in memory but never
  writes it — so upgrading straight from 1.0.2 to 1.0.3 never put the key
  in the XML, and adding a region later would have meant creating the
  whole key by hand. v1.0.4 reads with a null default; on null it writes
  `morphe_wangiri_region` = `CN` first, then proceeds. After one app
  launch the key is in the XML and can be edited directly.
- **v1.0.3** (2026-12-06): two changes in one release, no split.
  (a) Stop writing `multi_filter_wangiri_whitelist`. v1.0.0–v1.0.2 wrote CN
  into the whitelist as well, on the assumption that it was the user's
  selection (ticked regions). Real-device testing proved the opposite:
  the whitelist holds the regions the user has *unticked* (exempted) —
  unticking VU (+678) adds VU to it. Writing CN there marked CN as exempt,
  showed it unticked in the selection screen, and the app overwrote it
  from the UI tick state on the next visit to that screen. The whitelist
  was never something the user asked the patch to touch. v1.0.3 writes
  only the master list (`app_duck_wangiri_blacklist`) and the effective
  blocking list (`app_filter_wangiri_blacklist`); the whitelist stays
  user-managed. Blocking itself was never affected — master and effective
  lists always had CN, so +86 stayed blocked throughout.
  (b) Regions are no longer hardcoded. The helper now reads
  SharedPreferences key `morphe_wangiri_region` (comma-separated, default
  `CN`) and appends each region in the list. To add a region, edit that
  key in the app's SharedPreferences XML — no module rebuild needed.
  For now the only region is CN; the configurability is for future use.
  Also verified this evening (user experiment): the module mount itself
  works — after manually deleting CN from the XML, installing the module
  and rebooting brought CN back in all three keys. Earlier claims that
  the mount was broken were based on flawed checks (grep on a compressed
  APK, and `su -c` instead of `su -M -c` for /proc/mounts, which hides
  Magisk's global-namespace bind-mount).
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
