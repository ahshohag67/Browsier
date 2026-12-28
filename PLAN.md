# Browsier plan

Free, open-source Android browser for a worldwide audience. Kotlin + Android WebView, built by GitHub Actions.

Interactive design preview (layout is not final): https://claude.ai/artifact/Wj8uibACLiuB78aHyM8mRF

## Design rules
- The bottom Pull Bar is the main attraction. Pull the middle button up: tabs below, menu from the top.
- Middle button is a flat rectangle. Tap: search. Push left/right: change tab, with a soft bounce.
- Soft animations; opening or switching a tab must be clearly visible.
- Narrow side gaps.
- One home for each feature, no duplicates.
- No language-specific features; normal translation is fine.

## Version 1 (in code, not yet tested on a phone)
- [ ] Pull Bar, tabs, search, Back/Forward/Reload
- [ ] Home with your own shortcuts (long-press to remove)
- [ ] Bookmarks, history
- [ ] Simple downloads (Downloading / Finished / Failed)
- [ ] Find in page, desktop site, share
- [ ] Data used today, with details
- [ ] Changeable side buttons and six quick buttons above the pulled bar (long-press)

Tick a box only after it works on a real phone.

## Version 2
- Download manager with pause, resume, retry, multiple parts, speed limit
- Ad and tracker blocker using open filter lists (e.g. EasyList, after checking licences)

## Later
- Pinned home features: task spaces (name undecided, AH finds "Missions" complex), Library, Add-ons, Data meter
- Translation, reader, privacy controls, passwords and the rest of the feature list

## Open
- Licence: GPL-3.0 or Apache-2.0 (no LICENSE file until decided)
- Release signing key: keep it in GitHub Secrets, never in the repo

## Rule for anyone (person or AI) continuing this
Work in small steps, keep the build green, update this file after each step.

## Current state (2026-12-28, version 0.3)
- Branch `v1`. Gemini's four modules reviewed, fixed and wired in. Added Settings, add-on switches, private window
  (Android 9+), offline library, translation (Google Translate), autofill (phone's password manager), site
  permissions, data clearing, start-page pins. Not yet tested on a phone.
- Left: task spaces (discuss name and flow with AH first), licence, release signing key.
- Code: `app/src/main/java/app/browsier/`, modules in `features/`. No external libraries.

## Who writes what
Gemini writes self-contained modules in `app/src/main/java/app/browsier/features/` (package `app.browsier.features`).
Claude wires them into MainActivity and owns every file outside `features/`. Task brief: Notion AI Desk.

| File | Contract |
| --- | --- |
| `DownloadEngine.kt` (+ service) | `class DownloadEngine(context: Context)`: `add(url, userAgent?, cookie?, fileName): Long`, `pause(id)`, `resume(id)`, `retry(id)`, `remove(id)`, `items(): List<DownloadItem>`, `var listener: (() -> Unit)?`; `data class DownloadItem(id, name, url, state (RUNNING/PAUSED/FINISHED/FAILED), doneBytes, totalBytes, bytesPerSecond)` |
| `AdBlocker.kt` | `class AdBlocker(context: Context)`: `var enabled`, `shouldBlock(requestUrl, pageUrl): Boolean` (fast, called off the main thread), `update(onDone: (Boolean) -> Unit)` |
| `ReaderMode.kt` | `object ReaderMode { val SCRIPT: String }` JavaScript that toggles a clean reading view |
| `PageScripts.kt` | `object PageScripts { val HIGHLIGHTER: String; val COOKIE_REJECT: String; val DARK_PAGES: String }` |

## Remaining work
Task spaces, then fixes from AH's phone testing.

## Not possible or later
Chrome extensions (WebView cannot run them), VPN, YouTube downloading, server-side compression, account sync (needs a server).
