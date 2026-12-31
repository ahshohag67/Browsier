# Browsier plan

Free, open-source Android browser for a worldwide audience. Kotlin + Android WebView, built by GitHub Actions.

Interactive design preview (the app follows it): https://claude.ai/artifact/WmnWc8gJCHuSqtHCf1K8VU
Changes are tried in the preview first, then in the app.

## Design rules
- One bar, two buttons on each side of the middle button: Reload/Stop, Back, [middle], Downloads, New tab.
- Middle button: tap = full-screen search; hold = site menu from the top; drag up = tabs and menu;
  press and slide sideways = change tab, with faint neighbour names. Sliding never opens search.
- Hold a side button: it lifts and can be dropped on another button (swap) or on the shelf (replace).
- Bottom sheets close when swiped down, the site menu when swiped up, and Back closes each.
- Calm look: slate and amber, rounded cards, soft motion; a soft spring only for the bar and switches.
- UI is English only. One home for each feature, no duplicates.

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

## Current state (2026-12-31, version 0.6)
- Branch `v1`. New design (bar, gestures, search, site menu, grouped menu) and entrances are in the app.
  Not yet tested on a phone.
- Entrances (`Entrances.kt`, `EntranceScreens.kt`): own WebView profile, tabs, history, bookmarks, settings,
  buttons and saved pages. Types: Normal, Temporary (replaces Private), New identity (generic user agent,
  third-party cookies always blocked; IP address unchanged). PIN lock (screen lock only, not encryption).
  Needs a WebView with multi-profile support (`androidx.webkit`); older ones keep the separate private window.
- Shared by all entrances: download list and files, ad blocker, data meter.
- Settings are grouped by category and add theme, pop-up blocking, images, autoplay, desktop default,
  open-app links, clear on exit and backup export/import (backups are not encrypted).
- Tools: Save as PDF, screenshot, read aloud, voice search, quick notes, Time Machine, focus mode, add to home
  (`Tools.kt`, `ReadAloud.kt`, `Notes.kt`, `TimeMachine.kt`, `FocusMode.kt`, `AddToHome.kt`).
  Written by DeepSeek, reviewed by Claude.
- Font is the system sans (the preview's Manrope is not bundled).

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
- Stage 2: home page settings (fully customisable home), MISTPIER blog (off until a link is given).
- Saved passwords kept in Main and offered in other entrances.
- Then: download manager upgrades, media detection and audio+video join, merging duplicate features.
- Licence, release signing key, fixes from phone testing.

## Not possible or later
Chrome extensions (WebView cannot run them), VPN, YouTube downloading, server-side compression, account sync (needs a server).
