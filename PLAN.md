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
