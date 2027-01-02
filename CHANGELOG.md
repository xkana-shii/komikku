# Changelog

All notable changes to this project will be documented in this file.

The format is a modified version of [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).
- `Added` - for new features.
- `Changed ` - for changes in existing functionality.
- `Improved` - for enhancement or optimization in existing functionality.
- `Removed` - for now removed features.
- `Fixed` - for any bug fixes.
- `Other` - for technical stuff.

## [Unreleased]

### Added

- From the final version of Mihon #4480 and the Mihon commits it builds on. The version in this fork was the draft of
  19-20 December; Mihon rewrote it before merging it:
  - Volumes read: trackers that count volumes show and save them, in the tracking sheet and in the editor that changes
    all trackers at once. Reading updates them, they are kept in backups and sync, and the preferred tracker copies them
    to the others.
  - Entries that only have volumes are tracked, get their dates and status, count in the missing chapter counts, and keep
    their progress in a migration.
  - Library and History search also look at the other titles of an entry.
  - A tracker search suggests the other titles of the entry, and selects the result that matches an ID from the source.
  - A chapter that is locked opens a page in the reader that says why, with a button to load it anyway and one to open it
    in the WebView. This also works for merged entries.
  - Downloading a locked chapter by hand asks first.
  - Settings → Appearance has the setting for chapter thumbnails.

- From Komi-kun #133 (its December sync of Mihon, TachiyomiSY and Komikku):
  - Kitsu and Hikka, which keep the time of reading dates, ask for a time as well as a day. The editor that changes all
    trackers at once still only asks for the day, since the others don't keep the time.
  - Page previews and page thumbnails work for merged entries.
  - Data saver can use a self-hosted Imagor server, and has image qualities from 1% to 9%.
  - Migration can carry over your edited details ("Custom manga info"), including this fork's edited alternative titles
    and score.
- Backup before every sync (SyncYomi, Google Drive and WebDAV): the library is saved to a normal `.tachibk` file named
  `<app id>_presync_<date>` in the automatic backups folder before a sync changes anything. The last 10 are kept, plus
  the newest of each of the last 7 days. The sync doesn't run when the backup can't be saved. Settings → Data and
  storage → Back up before syncing turns it off. With Google Drive a copy also goes to a "Komikku backups" folder in the
  user's Drive whenever the sync changes the synced library.
- Google Drive sync has SyncYomi's protections, with the merge done on the device:
  - Removed entries, chapters, reads, categories, source categories, trackers, saved searches, feeds and extension
    stores stay removed on every device. Only a newer change brings one back, something merely missing from an upload is
    never treated as removed, and a device clock that is ahead counts as now.
  - Entries, chapters, categories, history and trackers are merged one by one by version, then by time. For settings,
    only one changed on this device since its last sync replaces the value in Drive.
  - Details written by another version of the app that this one doesn't know are kept.
  - The file in Drive is checked again right before it is written, and merged again if another device changed it.
    Downloads and uploads are checked against Drive's checksum. A damaged or oversized file stops the sync instead of
    being overwritten, and a failed file listing is no longer taken for an empty Drive.
  - The last 10 older copies are kept in Drive, at most one every 15 minutes. Settings → Data and storage → Older
    copies, devices and log can download one as a backup file or restore it. Restoring replaces the library in Drive and
    on this device. Other devices stop syncing until the user agrees to replace theirs too, or to merge instead.
  - The same screen lists the devices that sync and what each sync changed.
  - A device that is out of step with the file, such as after a purge, sends everything again.
  - Pinned sources can be synced through Google Drive.

- The app comes back where it was left after Android or the phone's battery manager closes it in the background: the
  open screen, a source's listing with its search, filters and loaded entries, global search results, search queries in
  the library, history, sources, extensions and source feeds, and the reader's chapter and page. A copy of the place is
  kept on the device while the app is in the background, for phones that drop the whole task, and it survives an update
  of the app. Swiping the app away still starts it fresh, and incognito reading isn't kept in the copy.
- The library, updates, history, chapter lists and global search return to the entries that were on screen, not to the
  same row number, so new, moved or removed entries above them don't shift the place.
- Settings → Advanced → Update extensions without asking (Android 12+): shows how many extensions Android still asks about on every update, and reinstalls those over themselves, in the version already installed, so this app becomes their recorded installer and later updates need no confirmation. Meant for a new phone or extensions that came from elsewhere. The system confirms each one once, or not at all with the Shizuku installer; cancelling one stops the rest. Needs the PackageInstaller or Shizuku installer.
- Settings → Advanced → Keep app open in background (on by default): a silent foreground service keeps the app in memory after you switch away, so browse results, searches and the reader are not reloaded. Swiping the app from recents stops it. Android or a phone maker's battery manager can still close the app when memory is very low.
- Edit info has a field for alternative titles (one per line) and can take the score from a tracker; the score has no field of its own. Like the other edits they stay when the source refreshes, can be reset, are included in backups and sync, and are used wherever the source's values are (search, migration, duplicates, ComicInfo). "Fill from tracker" and "Automatically use priority tracker metadata" fill them in: titles are added to the ones shown, the score is replaced.
- From Mihon #4480 (tachiyomix 1.7 UI): an About card and sheet on the entry screen with other titles, ratings, content rating, original language, views/likes/followers, external links and links to the entry on its trackers; the entry banner behind the header; a chapter info sheet (Info action in the chapter selection menu); a lock mark and a Locked filter for chapters that can't be read yet, in the chapter list, Updates and History; locked chapters are skipped when picking the next chapter to read and can't be opened from Updates, library unread counts leave out locked chapters unless they are downloaded, and a chapter counts as new again once the source frees it.

- Also from Mihon #4480:
  - Chapter languages: chapters show their language when an entry has several, and the chapter filter sheet can limit an entry to chosen languages. The choice also applies to unread counts, Updates, History and the reader, and is included in backups and sync.
  - Views and likes next to chapters, as a display setting in the chapter sheet and in the default chapter settings.
  - Other titles listed by the source are used when matching entries in migration, in library search (plain and `title:` searches) and for possible duplicates, where they count only when identical. Entries given the same tracker id by their sources are also offered as duplicates. The library matching behind recommendations looks at other titles too.
  - The library's language badge shows the entry's own language when it differs from its source's. A language search finds an entry by either one.
  - An Auto reading mode, for a single entry or as the default: it follows the reading direction the source suggests, then the existing automatic webtoon detection, then the default mode.
  - ComicInfo files of downloads and local entries carry the content rating, community rating, other titles and, for downloads, the chapter's note; the local source reads them back.
  - Chapter music: chapters with music are marked in the chapter list and info sheet, the reader plays each page's track (switch in the reader's top bar, reader settings and Settings → Reader → Play chapter music, on by default), and downloads include the tracks, also as CBZ. Works for merged entries, whose chapters come from different sources.
  - Settings → Browse → Show content rating on covers (off by default), for Browse, global and migration search, feeds, MangaDex follows and recommendations. Covers there also show an entry's language when it differs from its source's.

- From Mihon #4466: extension updates install on their own when no confirmation is needed. With the session installer on Android 12+, an extension this app installed (or, on Android 14+, one it owns updates for) is updated unattended during the update check; with Shizuku every shared extension is. An extension that can't be updated that way, or whose install fails, still gets the update notification. A second update of an extension already being auto-updated is skipped, so it can't cancel the running install. Signature checks and store verification are unchanged, and the Private and Legacy installers keep notifying only.
- Ported Komi-kun #125. The title filter now runs once at the search entry (global, browse, migration, tracker and library searches), and what is searched downstream is sent verbatim. The per-source title-filter overrides live inside each source's settings screen, which opens for every source, and no longer have a screen of their own. Per-source title-filter preferences sync and back up with the source settings option, while the global ones stay with app settings. Hitomi galleries are identified by their numeric gallery id across the source, database, restore, sync and library UI, a favourite filed under another Hitomi language source hides its listing in Browse, feeds, global search and recommendations, and migration cleans up rows from before.
- Ported Komi-kun #124 (upstream sync 2026-12b), without its remove-from-library menu in the duplicate dialog and with the fork's own bottom sheet kept. It carries Mihon's tachiyomix 1.7 source API: chapters have several scanlators, a volume and a number as text, a language, content access, a note, a thumbnail, stats and music, and manga have alternative titles, a banner, language, content rating, rating, reading mode, external links, extra info, trackers and stats. It also brings the chapter-number recognition rework, thumbnails next to chapters and multi-chapter page previews, Lanraragi TANK support, saved-search ordering in backups and the saved-search reordering UI, copying read states between same chapters of a merged manga, MangaBaka's default list and total chapters for completed series, MangaUpdates wish-list fixes, the sync fixes for clearing a manga's categories, predictive back, and the title-filter settings screens.
- Interactive Cloudflare verification: when a request in the foreground (browse, search, details, chapter lists, reader pages) meets a challenge that needs a human, a dialog titled "Cloudflare verification" ("<host> wants to verify you're human.") hosts the challenge WebView with Cancel, Expand and Retry. Each verification is one forward-only state machine (the first terminal state wins, so a late success after Cancel is ignored), challenges that need the user go through a bounded FIFO queue with one dialog at a time and never replace each other, and one monotonic 150 s deadline covers queue wait plus interaction (30 s for the automatic phase). Requests that were waiting on a host the user cancelled fail with it instead of opening another dialog. The dialog follows the activity in the foreground (main screen or reader), survives switching between them and rotation, and has no fixed sizes. A challenge detected by `cf-mitigated` that neither finishes nor announces itself is handed to the user after 12 s. A clearance that is rejected on the retried request fails it instead of looping. In the background nothing changes: the request fails. Covered by unit tests of the state machine, queue and host ownership; not tried on a device.
- The Cloudflare check dialog now shows only the verification widget instead of the whole challenge page: the challenge page reports the widget's position through the existing message channel and the WebView is cropped and scrolled to it (title "Cloudflare check", "<host> wants to check you're human."; Expand and Collapse are text buttons because the icon set has no fullscreen icon). When the widget can't be located, as with a full-page interstitial or before the page reported it, the page is shown and Expand gives it the whole screen. The report is parsed by `WidgetBounds`, covered by unit tests; not tried on a device.
- The Cloudflare check dialog now isolates the widget on full-page managed challenges too (for example myreadingmanga.info's notice, instructions and Ray ID around "Verify you are human"). The widget is found by its challenge iframe (also inside open shadow roots), the known wrappers, or the container of the hidden response input / `data-sitekey` element, which covers closed shadow roots and cross-origin iframes. Everything else on the page is hidden with `display: none`, never removed, so the challenge's own scripts keep working, and the box is centred. If the widget cannot be found nothing is hidden and the full page is shown, so verification is never blocked. Checked against HTML fixtures with jsdom by hand and by script-content unit tests; not tried on a device.
- Tracking setting "Automatically use priority tracker metadata" (off by default). When on, the metadata of the manga's preferred tracker (its own preferred tracker, else the global priority tracker, among the trackers linked to it) is applied through the same edited-details columns as the manual "Fill from tracker", so source refreshes cannot overwrite it. It runs after a tracker is linked, after a source update (manual refresh, pull-to-refresh and library updates), after tracking info is refreshed, and when the preferred tracker changes. Only fields the tracker provides are applied, nothing is written when the details would not change, fetched metadata is reused for 6 hours, overlapping requests share one run, and a tracker that fails changes nothing and is not replaced by another. Enabling it does not touch the library; entries are processed on their next eligible event.
- The "Possible duplicates" dialog now compares the manga being added with your library: the library matches stay on the left in a horizontally scrolling row (tap one to migrate to it, long press to open it, as before) and the manga being added is shown on the right as a card of the same kind, with its cover, chapter count, title, author, artist, status and source. Missing fields are left out instead of showing placeholders, and the new strings are in `i18n-kmk`.
- Swipe left or right on the bottom navigation bar to move to the next or previous enabled tab (idea from TachiyomiSY-with-discord-RPC). A swipe needs 48 dp of mostly horizontal travel, moves exactly one tab per gesture, does nothing at the first and last tab, skips disabled tabs, and leaves taps, long presses and reselecting a tab as they were. It exists only on the phone bottom bar, not on the tablet rail or elsewhere on screen. The tab choice is covered by `BottomBarSwipeTest`.
- The preferred tracker (the manga's own, else the priority tracker) is now authoritative for the other logged-in trackers linked to the same manga: their status (as the equivalent status they have), chapters read, score (through the ten-point scale to the closest score they offer) and, where both support them, start and finish dates are brought in step with it, an explicit date removal included. It runs when trackers are refreshed (opening the tracker dialog or the manga page, so changes made on the preferred tracker's website are picked up), after an edit in the unified tracker editor and after chapters are tracked. A destination is refreshed and written only when a field really differs, the preferred tracker is never written, one failing tracker does not stop the others (it gets the usual warning badge and is retried on the next trigger), a failed edit of the preferred tracker pauses the sync so it is not undone, and progress is not lowered while an update is still queued. Syncing never marks a series completed by itself: the MangaBaka publishing-status check is untouched.
- A logged-in tracker with no linked entry now wears a small neutral plus badge on its icon, in the unified card and in the single-tracker list, with the description "Not tracked on <tracker>. Tap to link." Tapping it still opens the link search. A failed refresh never counts as untracked.
- From Komi-kun #96: a category filter in History's filter dialog, mirroring Updates (tap a category to include it, again to exclude it, a third time to clear it; excluded wins unless the new switch lets included categories take precedence, and Reset filter clears both lists). The category list is shared with Updates, deleted categories are removed from every stored category filter by one pruning step, and the History filter stays on the device (it is not backed up or synced). Strings went to `i18n-kmk` with Komi-kun's translations; the fork's own `DeleteCategory` hierarchy handling and tests were kept.
- Long press the chapter header on a manga page to reset its chapter filters, sort and display to the defaults, with haptic feedback; a tap still opens the filter dialog. This is the same action as the dialog's reset button (idea from TachiyomiSY-with-discord-RPC, implemented here on the existing reset).
- Startup splash follows the selected appearance. On Android 12+ the system splash uses a per-theme style (background and icon) that is saved whenever the app theme, light/dark mode or AMOLED setting changes, so the next cold start already matches it, including a mode that differs from the device's. Named themes use their exact background, Monet uses the system dynamic background, AMOLED is black, and Custom keeps the original pink/burgundy splash because its colours are computed at runtime and a static style cannot express them. Before Android 12 the first system frame still comes from the manifest theme; only the AndroidX compat splash drawn afterwards follows the selection. `SplashThemesTest` checks the fixed colours against the Compose palettes.
- From Komi-kun #80: manual merging of library entries; merged-manga settings, edit info, the recommendation search sheet and extension source preferences are now Compose screens (edit info gains tag reordering, tag collation for merged entries, cover editing and a Cancel button). The fork's tracker autofill (MangaBaka/AniList/MAL/MangaUpdates tags and status, eligible trackers only) and the panorama cover are kept in the new edit sheet.
- From Komi-kun #80: the app checks for updates every 6 hours while open, downloads an update from the update screen and offers Install for an already-downloaded APK; Sui is recognised as a Shizuku provider; a failed extension replacement keeps the installed one; the second page can be set as the cover in double-page mode; AniList requests staff edge ids.
- Ported Komi-kun/TachiyomiSY PR #70's delegated-source and reader work: LANraragi metadata,
  NineHentai and HentaiNexus support, delegated Hitomi with previews, source feed-tab integration,
  high-quality wide-page handling, and the SY icon modules. The fork's app identity and existing
  source settings remain intact.
- Settings → Library → Excluded sources is back from the previous personal fork (same key and stored source names): library update runs, scheduled or started by hand, skip entries from the chosen sources, alongside category intervals, update restrictions and the category scope. Names excluded earlier stay listed even when that source is no longer installed, so they can be cleared. Refreshing a single entry is not affected.
- Settings → Downloads → Trigger chapter rename is back (same key, on by default) and works again: when a source renames a chapter that is downloaded, its download folder is renamed to match only while it is on. The previous fork kept the switch after its effect had been removed; now it controls the existing rename.
- E-Hentai/ExHentai → Remove special characters from titles is back (key `use_clean_title`, on by default as before): gallery titles fetched from E-Hentai/ExHentai, in search results and gallery details, have their [bracketed], (parenthesised) and {braced} tags removed. Other sources and custom titles are untouched; entries already in the library change on their next metadata refresh.
- The reader's page preload amount offers 100 pages again. The default stays 10, and downloads remain limited by the reader thread count into the page cache, so more pages are queued ahead without more running at once.
- Settings → Library → Automatically refresh opened manga is back from the previous personal fork (same saved keys, off by default): opening an entry that is already set up refreshes its details and chapters once, in the background, while the stored details show; the chapters are not downloaded. With it on, "Also reset chapter flags to default" appears and, separately, resets the entry's chapter sort and filters to the defaults when it is opened.
- Nested categories (storage and logic): a category can sit below another at any depth, and names only have to be unique among siblings, so `Shounen / Reading` and `Josei / Reading` are separate categories with their own sync identity. Creating, renaming, moving, merging and deleting categories respect the hierarchy: moves that would put a category below itself are refused, a deleted parent's subcategories move up one level instead of being orphaned, and a merge keeps every manga's other categories.
- Category manager for nested categories: categories are shown as a tree with expand/collapse (and expand/collapse all), search that shows matches with their parent path, sorting (manual, name, manga count, date added, date modified), manga counts that include subcategories, and per-category actions to create a subcategory, rename, move to another parent, set the Smart Category tracker status or an update interval, hide/show and delete. Selection mode (long-press or the toolbar) hides, shows, moves, merges or deletes several categories at once. Dragging reorders categories among their siblings and saves once per drop.
- Library tabs for nested categories: each top-level category is one tab that includes the manga of all its subcategories (counted once), with subcategory chips above the list to narrow it down to a branch. Libraries without subcategories look and behave as before.
- The Set categories dialog shows categories as an indented tree, and choosing a subcategory also files the manga under its parent categories.
- Smart Categories: a category can be bound to a tracker status, and a manga is moved into the matching status category after a tracker change has been saved (never on a failed update). A status category inside a parent only applies to manga that are already in that parent's branch (directly or through a subcategory, at any depth), so a manga filed under Shounen never lands in `Josei / Reading`; categories outside the branch are not touched at all, and status categories without a parent apply to the whole library. A category is bound from its menu in the category manager (Tracker status).
- Chapter blacklist: selected chapters can be hidden per manga from the chapter list's selection bar. Each entry identifies exactly the chosen source chapter (by URL, falling back to its number, scanlator and name), so blacklisting an extra or a chapter named like a number never hides another chapter. Hidden chapters are left out of the chapter list, the reader's chapter navigation and chapter list, continue reading in the library and manga screen, History continuation, automatic and bulk downloads, unread and bookmark counts in the library, and the Updates feed. The blacklist view of the Scanlator preferences dialog (chapter filters → Scanlator) lists every entry with the chapters it hides (or marks it unavailable when the source no longer lists the chapter), removes entries, and can reveal blacklisted chapters in the list, where they are dimmed and marked so they can be selected and un-blacklisted.
- Smart Scanlator Merge: when a chapter is published by several scanlators, only one copy is shown, picked by the manga's scanlator priority, and gaps one group did not cover are filled from the others. It applies to the same places as the blacklist. It is off by default and is switched on globally in Settings → Library, or per manga (follow the global setting, always on, always off) from Scanlator preferences (chapter filters → Scanlator), which also orders the scanlators. Opening a hidden duplicate from a link or notification opens the chapter that represents it.
- Colored bookmarks: bookmarked chapters can carry a color (red, orange, yellow, green, blue or purple). A long press on Bookmark or Remove bookmark in the chapter selection bar (manga screen and Updates) or on the reader's bookmark button opens a color menu that bookmarks the chapters with the chosen color. The color is shown on the bookmark icon in the manga's chapter list, the reader's chapter list and the reader's top bar. Bookmarking or unbookmarking a chapter the usual way gives an ordinary bookmark.
- Bookmark-color filters: the library filter sheet can show only manga with bookmarks of chosen colors (a merged entry counts its members' bookmarks), and a manga's chapter filter sheet can list only bookmarks of chosen colors. Both show the chosen colors next to the filter and mark the filter as active; the manga filter is kept per manga on the device.
- Library search fields `category:`/`cat:`, `tracker:` and `status:` from the previous personal fork, on top of the existing search syntax (negation with `-`, `||`, parentheses and the other fields keep working). `category:` matches a manga's categories and their parents by name or id, so `category:Shounen` also finds manga in `Shounen / Reading` but never in `Josei / Reading` (`category:default` finds manga without categories); `tracker:` matches the name of a tracker the manga is tracked with or its status there; `status:` matches the publishing status by name or code.
- Unified tracker editing: when a manga is linked with several trackers, the tracking sheet has an All trackers panel that changes the status, chapters, score or start/finish date on every linked tracker at once. Each tracker gets the change in its own terms (equivalent status, score converted to its scale); trackers without scores or reading dates, or without an equivalent status, are left alone. Edits are queued so they never overlap, each tracker is updated from its current remote state, and a tracker that fails is reported with its error and marked in the sheet while the others keep their update.
- Preferred tracker: each manga can have a preferred tracker (chosen in the All trackers panel), with a global priority tracker in Settings → Tracking for the rest. Unified edits start from the preferred tracker's values, and when trackers disagree on reading progress the panel offers to set all of them to the preferred (or furthest) progress. The preference is kept on the device.
- Related titles from trackers: with Settings → Browse → Related titles from trackers turned on, the entry screen shows the sequels, prequels, side stories and other related titles that AniList or MangaBaka list for the manga's linked entry (the preferred tracker first, then the others), with MangaDex's own relations as a fallback for MangaDex entries. Light novels are left out. A related title already in the app opens directly and is marked when it is in the library; any other one offers a Global Search or its web page. Lookups are cached for a day and never create tracker bindings or library entries.
- Reader automation: long strips can scroll by themselves and paged modes can flip pages automatically (Settings → Reader → Automation, both off by default). When enabled, the reader menu shows slower / start-stop / faster buttons. Scrolling speed is set in seconds per screen and adapts to the display's refresh rate; flips happen every few seconds. A run keeps the screen on and stops on a tap, when the reader leaves the screen or the screen turns off, after an optional maximum duration or number of chapters, and when the last page is reached. It works in the paged, Webtoon/long strip and WebGPU readers and runs nothing while stopped. This is separate from the existing E-Hentai auto-scroll, which is unchanged.
- Category update intervals now apply to the automatic library update: a category set to update every N days (or a subcategory inheriting it from a parent) is only included in a scheduled update when N days have passed since a scheduled update last covered it. A manga in several categories follows its most frequent one, and manga in categories without an interval are updated on every run as before. Manual refreshes always update everything they cover.
- Subcategory refresh scope (Settings → Library): refreshing a category tab while a subcategory chip is selected can update the whole category (default) or only the selected subcategory.
- History date headers show how many different manga were read that day.
- Auto Reread: finishing a chapter of an entry that is completed on its trackers can start a reread (Settings → Tracking: ask, always or never; asks by default). Starting it marks chapters unread (all of them, or the ones after the current chapter) and moves every linked tracker that has a rereading status (MyAnimeList, AniList, MangaBaka, Shikimori, Hikka, MangaDex) to rereading with the matching progress. Trackers without a rereading status are left alone, and it never happens in incognito mode.
- Webhooks (Settings → Connections → Webhooks): send chosen events to a Discord webhook and/or a generic JSON endpoint — chapter started or read, new manga started, caught up, finished, added to or removed from the library, library update finished, downloads finished, backup created or restored — with a test button. Delivery runs in the background through a bounded queue and never blocks the app; incognito sources, privately tracked entries and excluded categories never send manga events, Discord mentions are disabled, and the URLs are private settings that are not backed up.
- Storage overview (Settings → Data and storage): lists how much space each library entry's downloads (or its local folder) use, largest first, with the total as a chart, a category picker (a parent category includes its subcategories) and per-entry deletion that can also remove the entry from the library (off by default). Merged entries count and delete only their members' downloads, never local files. Shows its progress while sizes are calculated.
- Chapter ranges in Scanlator preferences: a scanlator can be preferred for a range of chapter numbers (for example chapters 1–50 from one group), overriding the priority order inside that range; the last matching range wins. Ranges are listed, added and removed in the dialog.
- Remove trackers from the All trackers panel: unlink several trackers at once, optionally also removing the entries on the services; failures are reported per tracker.
- Entries updated at once (Settings → Library): limits how many entries the library and metadata updates refresh at the same time (1–10, default 5 as before), using the previous personal fork's setting.
- Discord Rich Presence uses the previous personal fork's own status images.
- [Hikka](https://hikka.io/) tracker support ([@Lorg0n](https://github.com/Lorg0n)) ([#1386](https://github.com/mihonapp/mihon/pull/1386))
  - Fix Hikka not defaulting to "Plan to Read" for unread titles ([@MajorTanya](https://github.com/MajorTanya)) ([#3534](https://github.com/mihonapp/mihon/pull/3534))
  - Fix Hikka search throwing error due to unclosed response ([@MajorTanya](https://github.com/MajorTanya)) ([#3548](https://github.com/mihonapp/mihon/pull/3548))
- Add support for [MangaBaka](https://mangabaka.org) tracker ([@MajorTanya](https://github.com/MajorTanya)) ([#3047](https://github.com/mihonapp/mihon/pull/3047))
- Support resumable image downloads if supported by source ([@xMohnad](https://github.com/xMohnad)) ([#3167](https://github.com/mihonapp/mihon/pull/3167))
- Display authors and description in Shikimori search results ([@MajorTanya](https://github.com/MajorTanya)) ([#3499](https://github.com/mihonapp/mihon/pull/3499))
- Invalidate download cache after backup restore ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3096](https://github.com/mihonapp/mihon/pull/3096))
- Add setting to control vertical chapter navigator height ([@AntsyLich](https://github.com/AntsyLich)) ([#3528](https://github.com/mihonapp/mihon/pull/3528))
- Add option to set which readers use vertical chapter navigator ([@AntsyLich](https://github.com/AntsyLich)) ([#3528](https://github.com/mihonapp/mihon/pull/3528))

### Changed

- Changed with the final version of Mihon #4480:
  - Auto is the default reading mode of new installs. Existing installs keep the one they have.
  - Automatic downloads skip a volume released as one chapter when that volume was already read.
  - Views and likes of a chapter moved from the chapter list to its info sheet, and their display setting is gone.
  - The status bar icons switch between light and dark at another brightness, which suits more theme colors.

- Tracker reading dates, from Komi-kun #133:
  - They are kept as days, so they no longer move by a day when the time zone changes (Kitsu and Hikka keep the exact
    time). The next expected update of an entry is a day too.
  - A missing start date is set when reading starts at any chapter, also when the chapter is set by hand. A missing finish
    date is also set when an entry is marked as completed, and chapters read offline keep the day they were read on.
  - As before in this fork, finishing a reread keeps the date the entry was first finished, and only a series MangaBaka
    lists as completed is finished by its last chapter.
- Cloudflare checks, from Komi-kun #133: they are solved from the same IP address the app's requests use, and solved again
  as an Android phone when the site refuses the source's user agent. The fork's dialog that asks you to pass a check only
  opens after that second try.
- ComicInfo files hold more of what the source lists (other titles, ratings, language, links, statistics and more), in the
  format Mihon now uses. Files written by earlier versions of this fork are still read.
- Possible duplicates also match an entry you track with the tracker id another entry's source lists. Migration searches
  with an entry's other titles.
- Sync shows its real progress in the notification and banner: preparing the library, sending, waiting for the server, downloading, comparing and checking for removed entries.
- Automatic app updates no longer close the app while it is open, on screen or in the background. The update is downloaded
  and offered in a notification, and installs by itself after the app has been closed.
- Markdown in an entry's description is spaced out: a gap between paragraphs and list items, more room above headings, and bold headings close to the text size instead of very large ones. Release notes look as before.
- The score on the entry screen and in the About sheet is shown out of 10 instead of 5, so 86% reads 8.6 rather than 4.3. The stars still show five steps.
- History (ported from Komi-kun #98, #99 and #100): every read chapter is listed under day headers that stick while scrolling, with a fast scroller that names the day, an entry per manga again, and reselecting the History tab resumes the first visible entry. The "Reset all chapters of this manga" string moved to `i18n-kmk`. The fork's per-day count of different manga is kept and shows as the same count badge in the day header as on the Updates screen.
- Backup creation and library updates never run at the same time any more: whichever starts second (scheduled or manual) waits for the first to finish, then starts.
- Duplicate check: concurrent checks of the same entry share one source request that survives a dismissed dialog, an empty chapter list that was fetched is not requested again in the same session, and a failed or timed out load is reported as inconclusive (`DuplicateCheck.complete`).
- Bulk add: duplicate checks for the whole selection are prepared in the background (at most 3 source requests at once) and reused after each Skip/Allow decision instead of restarting.
- Adding a manga from browse, search, MangaDex follows, recommendations, history or bulk selection now loads its details and chapters from the source first (once: an entry that already has them is not fetched again, a slow or failing source is given up on after 15 seconds and the check carries on with what is known), so the duplicates dialog shows accurate data and the library is compared against it. A progress dialog with a Cancel button is shown meanwhile on browse and MangaDex follows; in bulk selection only entries with a likely duplicate are loaded, not the whole selection. The manga screen already has its details and is not fetched again.
- Duplicate detection no longer rests on a library title merely containing the new title. Titles are compared with case, accents, punctuation and spacing ignored (so "Mr.A's Farm" finds "Mr A's Farm"), against both the custom and the source title of each library entry; an identical title always matches, a title that only contains the other is only a match when the authors do not disagree, and tracker matches still count. Candidates are listed best match first (tracker, identical title and author, identical title, similar title) and then by closeness of chapter count, each entry once. A one or two character title never matches by containment.
- The reader is drawn through Compose, on Mihon's and Komi-kun's new reader architecture (Komi-kun #81): the reader screen owns its viewer, settings reach the open reader reactively instead of through listeners, and the navigation overlay, loading UI and viewer content are Compose. Komi-kun's follow-up fixes are included (reading mode resolved like the viewer, the settings sheet following the viewer actually built, WebGPU fallback, webtoon zoom settings once the strip exists, dual page decided from the viewer's own area, page colour filters, the loading chrome, cover-coloured chrome). The fork's reader layout, action row, colored bookmarks, automation, zoom restrictions and 100-page preload are kept; the High Quality zoom settings now come from the new settings plane, and its double tap gate keeps holding the WebGPU surface.
- Manga metadata overrides (title, author, artist, cover, description, genres and status) are now
  stored in the manga row and used throughout the app. Legacy `edits.json` data imports into those
  fields; backups retain their legacy next-update fallback.
- Sync (from Komi-kun): clearing every custom title/author/cover/description override and editing a merged entry's references now sync. A winning sync replaces the stored overrides exactly (an all-empty set clears them) and reconciles the merge's references (new ones added, missing ones removed); manual restores and losing payloads only add, as before. History resets, custom-info edits and reference edits mark the entry for the next delta sync.
- Sync (from Komi-kun): a new, default-off setting under Data → Sync makes the synced pinned sources replace this device's pins, so un-pinning on one device propagates. The setting itself stays on the device and is never synced or restored; manual backup restores keep merging pins as before.
- The reader's top area is laid out as in the previous personal fork in both the classic and the High Quality reader: the top bar holds the title and the overflow menu, and a row under it holds Bookmark (a tap toggles it, a long press opens the bookmark color menu), Retry all and Boost page. The collapsible E-Hentai tools panel with its own autoscroll switch, interval field and help buttons is gone; reader automation has its own controls.
- Reader automation controls are a column at the end of the screen again (faster, start/stop, slower), in the reader bars' color, and sit beside the chapter navigator when it is shown vertically.
- Tracking with two or more linked trackers uses the previous personal fork's unified card: a row of tracker icons, then status, score, chapters with -/+ buttons and the reading dates of the preferred tracker, and a button that unlinks a chosen set of trackers. Every edit applies to all linked trackers. A red dot marks a tracker whose progress differs from the preferred one, a warning one whose last update failed, and a star the preferred tracker; the edit button switches the icons from opening (tap) and copying the link (long press) to changing the entry (tap) and making the tracker preferred (long press). When progress differs, "Set all to …" aligns it. Trackers not linked yet are shown as icons that start a search, also under a single linked tracker. This replaces the foundation's "All trackers" chip panel and its preferred-tracker drop-down.
- Edit categories rows look like the previous personal fork's again: drag handle, expand arrow, a folder with the number of subcategories, the name with its manga count, and the actions as icons (rename, add subcategory, move, hide, Smart Category status, update interval, delete), collapsing into a menu with icons on narrow screens. Expand all and Collapse all are buttons under the sort selector again. Nesting at any depth, subtree counts, Smart Category details, long-press selection and the bulk actions are unchanged.
- Scanlator preferences show, under each scanlator, how many chapters it released and which chapter numbers they cover (as in the previous personal fork), counted over all of the entry's chapters so hidden duplicates and blacklisted chapters are included.
- Library: tapping the selected category tab hides its subcategory row, and tapping it again shows it. The row keeps that state while you switch categories, instead of reappearing on every switch.
- Tracking settings again use the main-style preferred-tracker interaction: long-pressing a logged-in tracker selects or clears it as the global preferred tracker, and the selected row shows the current filled-star icon. Login, logout and profile refresh controls remain unchanged.
- Auto Reread configuration is again presented on its dedicated settings screen, retaining the existing reset modes and date-preservation behavior.
- The Library subcategory row now expands and collapses with the standard vertical-and-fade transition when the selected category tab is tapped, while retaining its visibility state when switching categories.
- Saving a source filter under the name of an existing saved search (the feeds' searches) asks whether to replace it, as in the previous personal fork; confirming updates that saved search in place, so feeds built on it follow, and cancelling changes nothing.
- Global Search can again be limited to one Sources-tab category: a Source category chip next to Pinned and All picks the category, and only its sources are searched. The choice is remembered.
- The chapter selection bar shows Blacklist and Remove from blacklist directly after the bookmark actions again.
- The entry screen's "Related titles" section is now called "Related".
- MangaBaka metadata autofill uses the original cover image when MangaBaka has one, and the 250px version only otherwise.
- Create backup can again back up only some categories (a feature of the previous personal fork). The Categories section is collapsed by default, showing what is selected (All, None or how many); expanding it lists All categories, Default and every category as an indented tree. Selecting or clearing a category does the same to its subcategories, so a branch can be chosen exactly, and same-named subcategories under different parents are separate. A selective backup contains the library entries filed in a selected category (each once), the members a selected merged entry needs, the selected categories and their parent categories, and files each entry only under its selected categories, so a restore does not add unwanted category assignments. Read entries outside the library are only included in full backups. Automatic backups always contain everything.
- Autofill from tracker in the metadata editor also fills genres/tags and the publication status for MangaBaka, AniList, MyAnimeList and MangaUpdates. Fetched tags are added to the tags already in the editor (case-insensitive duplicates skipped), and a known status is selected; unknown or missing values leave the editor as it is. Nothing is saved until Save, and the tracker's own reading status, progress, score and dates are not touched. MangaUpdates tags are its genres plus the categories readers voted up, and its status is the series' status in the country of origin.
- Autofill offers the bound trackers that can fetch series metadata and are logged in, so MangaBaka is offered again and trackers that cannot (Komga, Kavita, Suwayomi and others) are not.
- Scanlator preferences and the chapter blacklist are one dialog, opened from the Scanlator entry in the manga's chapter filters (which used to open a plain list of scanlators to hide) instead of two overflow-menu entries. An icon in the dialog's title switches between the two views without closing it. Scanlators are ordered by dragging (Mihon's layout) instead of up/down buttons, and an eye icon on each row excludes or includes the scanlator. The Smart Scanlator Merge override is a row of three icons (global default, on, off) and chapter ranges sit below the list as their own section; hiding blacklisted chapters is a checkbox icon. Every change is stored the moment it is made (a drag when it is dropped, a range when it is added), so the dialog only has a Close button and closing it never undoes anything. Smart Merge, range, blacklist and exclusion behavior is unchanged.
- Bookmark colors are chosen from the previous personal fork's long-press menu everywhere: holding Bookmark or Remove bookmark in the manga and Updates selection bars, or the reader's bookmark button (in every reader mode, including the WebGPU renderer), opens a compact menu anchored to the button with each color as a rounded square and its name, and a check on the current color when the selection shares one. Choosing a color applies it at once and bookmarks unbookmarked chapters; dismissing changes nothing. The separate Palette button in the manga selection bar and the bookmark color dialog (used by that button and the reader) are gone.
- Bookmark-color filters now use the same Bookmarked row and Edit-button tri-state editor as category filters in Library, Updates and each manga's chapter settings. Colors can be included, excluded or ignored independently; existing saved Library and per-manga selections are retained as included colors. Color filtering only refines the Bookmarked state, so disabled and Not bookmarked filters keep their prior behavior.
- The library's include/exclude category filters now cover subcategories: excluding a parent also excludes manga filed only in its subcategories, and same-named subcategories under other parents are never matched.
- Refreshing a category tab also updates the manga filed only in its subcategories.
- History's unfinished-manga filter now counts only the chapters the chapter list shows, so a manga whose remaining chapters are all blacklisted or hidden duplicates counts as finished.
- The library's download badge and Downloaded filter count only downloads of the chapters the chapter list shows for entries with a blacklist or Smart Merge.
- Tapping the manga title in the reader now goes back like the arrow, to the screen the reader was opened from, instead of opening the entry in a new main screen.
- Restoring a backup of the previous personal fork no longer turns its last-update time into the next expected update: that fork stored the next update in another field, which is now read.
- Discord account tokens and connection passwords are no longer written into backups: they were stored as ordinary settings and are now private ones (included only when private settings are backed up on purpose). Existing logins are moved over on the next start, and the public copies are removed, also when an older backup brings them back.
- Discord Rich Presence no longer crashes the app when Android refuses to start its foreground service (for example when started from the background); it stops instead.
- Manga with blacklisted chapters or Smart Scanlator Merge show chapter, unread and bookmark counts and continue-reading targets for the chapters actually listed. Manga without these rules are counted exactly as before and cost nothing extra.
- Don't use GMS to detect if GMS is available ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3525](https://github.com/mihonapp/mihon/pull/3525))

### Improved

- Show usernames in Tracking settings ([@MajorTanya](https://github.com/MajorTanya)) ([#3533](https://github.com/mihonapp/mihon/pull/3533))

### Fixed

- From Komi-kun #133 and #134:
  - Dates removed on MyAnimeList are cleared here too, updating Hikka keeps its read volumes and note, and a finished entry
    is set to completed when a tracker is added.
  - Read time and the app lock's delay no longer depend on the device's clock.
  - Refreshing only an entry's chapters keeps its details, and only ordinary digits are read as chapter numbers.
  - Merged entries follow the incognito setting of the extensions they are made of.
  - A Cloudflare check no longer hangs, crashes the app or drops a clearance you just earned in the WebView screen.
  - Saving an image or exporting the library over an existing file replaces all of it, and a failed export keeps the old one.
  - The log file is closed while idle, so the app isn't killed when Android restarts its storage service, and today's log
    is kept when the app starts again.
  - Big E-Hentai galleries no longer overflow when their page list loads, invalid cookies no longer break the favorites
    sync, and a gallery update no longer adds its new chapters twice.
  - EPUB dates that end in Z or have no time are read, and a new cover for a local entry is read before the old one is opened.
  - The predictive back animation works on ColorOS 17, and a crash of the Discord login page no longer closes the app.
- Library updates no longer rewrite the settings file for every entry with changed chapters, which kept the processor busy. The
  new chapter count and the chapter deletions waiting for sync are kept in memory during the update and saved every 30
  seconds and when it ends or is cancelled. The deletions are also looked up instead of read through for every entry.
  What is updated, and how many sources at a time, stays the same.
- MangaBaka titles follow the original language MangaBaka lists: English, then the romanized title, then the original one. A
  Korean or Chinese series without an English title no longer shows its Japanese title.
- The sync notification no longer freezes on "Preparing your library": a download of unknown size posted an update for every chunk, which Android dropped and which slowed it down. Packing the upload and reading the server's answer now show as stages too.
- A large library's sync no longer spends many minutes after the server has answered: checking for removed entries now reads only the favorite state, not every entry's chapters.
- High Quality reader: holding the page with two fingers and dragging no longer pulls it away from the screen edges or sideways. It moves only as far as its zoom allows, as with one finger.

- Opening the app from its icon after a longer time in the background no longer closes the reader (Android clears screens
  above the main one after about half an hour unless told not to).
- The reader comes back to the page that was open after Android closes the app in the background, instead of the page it
  was first opened at from a bookmark or page preview.
- A source opened from a genre no longer searches again, losing the scroll position, when returning from an entry.
- Ported Komi-kun #131: sync streams the library to and from temporary files instead of holding it all in memory, for uploads, server responses, restores and force pushes. Komi-kun #132 then removed #131's 24-hour pause after a failed full sync, so a full sync can be retried right away. The fork's rules stay: only a fully applied restore counts as success, snapshot deletions happen before the sync position advances, and scheduled and manual runs never overlap.
- Descriptions fetched from MangaBaka, MangaUpdates, AniList and Kitsu ("Fill from tracker" and the automatic priority tracker metadata) keep their paragraphs, headings and lists. Every line break used to become a space, so markdown such as "## Notes" and its bullets ran together in one paragraph. Descriptions already saved that way need to be filled again.
- "Fill from tracker" now also fetches alternative titles and the average score, from every tracker it supports; before, they were never requested.
- The library's unread sort uses the same count as the unread badge and filter, so an entry with downloaded locked chapters is no longer sorted as if they were read.
- Locked chapters: downloads of an entry with a custom title were not recognised, so its downloaded locked chapters counted as unreadable; chapters of merged entries were looked up under the merged entry instead of their own; continuing from the History tab could open a locked chapter; and library unread counts also subtracted locked chapters that a blacklist or Smart Scanlator Merge hides, or added downloaded ones while counting by bookmark.
- Ported Komi-kun #130 (library performance, startup and downloads), without its OCR parts:
  - Large libraries open faster: the library, history and updates views skip the per-chapter scanlator JSON work when a manga excludes nothing, split favourites from non-library entries, and use new covering indexes. Opening an entry no longer rewrites unchanged chapter flags, tracker rows or manga details. Hidden tabs stop running their queries.
  - Startup migrations always clear their "migrating" state, survive Activity recreation, and a failing always-run migration no longer blocks the normal ones.
  - The download queue is recovered after a failed restore instead of being dropped, keeps its order, and restarts when the Wi-Fi-only setting changes. Wi-Fi-only now uses a connected constraint plus a runtime check, so metered Wi-Fi works.
  - A library update cancelled by an extension no longer counts as a success, and cancellation is respected by merged sources.
  - Fixed `Page.getNumber()` compatibility for older extensions.
- Ported Komi-kun #129 (fast Hitomi browsing): a partial index and a cheaper legacy-alias lookup for Hitomi sources.
- Ported Komi-kun #128, which bounds memory use during library sync.

- Restored the Komikku name in the launcher label, Discord description, redundant-extension message and Korean security/WebView messages after an upstream resource update reintroduced Komikun branding. The application ID and SyncYomi request name were already Komikku and remain unchanged.
- The "Sync completed" notification now shows how long the whole sync took. It timed only the last step, applying the server's answer on the device, so a sync that spent minutes uploading and merging on the server showed "00 min, 00 sec".
- SyncYomi now reports the app as Komikku instead of Komikun, so the server and its notifications (such as Discord's "Sync started") name the right app.
- Double-tapping the History tab again continues reading past finished manga. It used to look only at the top entry and showed "no next chapter" whenever that manga was finished; it now walks the whole History the tab shows (search and filters included, one row per manga, newest first, with no entry limit), resumes an unfinished chapter or opens the next unread one under the manga's chapter rules, never reopens a read chapter, and stops at the first hit. Finished manga are skipped from their counts without a chapter query, a second reselect while searching is ignored, and nothing is written while searching.
- History now updates right after reading instead of lagging behind. Every page of reading progress re-runs the History query, and each emission recomputed the visible-chapter counts for every manga with a blacklist or Smart Scanlator Merge, one manga lookup at a time, with each recount queued behind the previous one. The counts are now cached per manga and recomputed only for manga whose row or counts changed, the manga are loaded in one batched query, rows are collapsed to one per manga first, and an obsolete recount is dropped when a newer emission arrives.
- The app no longer crashes on launch after updating to 1.28.0 when the database holds rows whose manga, chapter, category or saved search is gone (seen as `manga_track` foreign key violations). The database driver checks foreign keys after every upgrade and rolled migration 72 back on any violation; 72 now removes those orphaned rows first. They were invisible leftovers, such as trackers of deleted manga, so no library entry is lost. The statements were added to the already released 72, which is safe because any database that completed 72 had no orphans; a regression test covers it.
- From Komi-kun #121: retrying a reader page whose image downloaded but failed to decode now actually retries it. The broken page stayed marked as ready, so neither retry path picked it up and the retry did nothing. SQLCipher is bumped to 4.21.0.
- SyncYomi no longer records a successful worker run when its probe, transfer, cache write, or restore fails. Transient failures receive bounded WorkManager retries, permanent rejections and memory exhaustion fail visibly, and cancellation remains cancellation. The server cursor and local watermark now advance only after snapshot deletions and history resets finish; a failed history reset propagates instead of being silently logged.
- SyncYomi errors keep the original transport or HTTP cause instead of being replaced with the generic “failed to get remote data” notification. Scheduled and manual sync workers now share a run gate, while a requested force sync can queue after an active run.
- Ported Komi-kun #118 so SyncYomi merge, snapshot and deletion requests may use the server's ten-minute sync budget while connection and capabilities checks still fail quickly. A sync run now reuses its HTTP clients.
- Restored GitHub APK SHA-256 verification through release selection, update navigation, foreground and scheduled downloads, notifications, retries, cached files, and installation. Notification Install actions now recheck the current file after a delay or process restart. Invalid checksums or wrong application packages block installation; preview APKs use the preview package ID.
- Preserved the fork's bookmark-color chapter filter, incoming chapter counts, nested local and genre searches, and reactive preferred-tracker selection after the Navigation 3 migration.
- A failed duplicate check in source browsing and MangaDex follows now asks for a retry instead of adding an unchecked title. Library refresh preflight failures now clear progress and foreground state.
- The source-feed sort action now follows collected screen state, so it becomes available when saved searches arrive without reading a StateFlow value directly during composition.
- Debug-menu toggle labels now follow the current UI locale when it changes.
- Applied the upstream reader action-bar landscape insets while keeping the fork's reader controls.
- Completed the Navigation 3 conversion for the fork's unified tracker editor and auto-reread settings. Tracker edits again reach every linked tracker through the shared update queue, with failure feedback.
- Restored swipe navigation between enabled phone bottom-bar tabs, and restored local-open, search and browser actions for sequel/prequel titles.
- Restored webhook settings navigation and search discovery, incoming chapter counts in History and MangaDex duplicate dialogs, and the fork's GitHub link in About.
- Restored the duplicate-check progress dialog in MangaDex follows so the checking state remains visible and cancelable.
- Reused the manga already loaded for E-Hentai chapter continuation, avoiding a second lookup during refresh.
- Reconnected colored bookmarks in Updates and corrected update-route arguments after the navigation migration.
- Restored library subcategory navigation and category refresh targeting, the custom splash treatment, and the Cloudflare verification host lifecycle after the navigation port.
- Restored category selection when creating a backup, source-category filtering in global search, and duplicate-check feedback and incoming chapter counts in source browsing.
- Restored the duplicate check before adding a single manga from source browsing or MangaDex follows.
- Corrected the app name shown in onboarding and other strings to Komikku, including the Discord description and Korean security messages.
- Ported Komi-kun #120 (upstream sync 2026-12) without its OCR and dictionary changes: reader and loader fixes (the page being read loads first, an entry opens from a reader launched on its own), tracker fixes (Komga requests go through the Komga source, Kitsu rate limit, decimal Comick ratings), Mihon and Komikku fixes, and Komi-kun's SyncYomi changes (extra proxy headers, retrying transport, settings settlement, source-category and chapter-action sync).
- Reader auto scroll is now Mihon's: a scroller that holds its speed at any refresh rate, speed buttons above the bottom bar, the long-strip gestures (swipe to speed up or stop, tap to pause) and a smooth/step choice. The fork's own reader automation (auto flip, the maximum minutes and chapters stop limits, separate scroll and flip speeds) is retired; a settings migration turns the new controls on for anyone who had it enabled and carries their speed over. Mihon's activity-level key and mouse-wheel easing is not adopted: key and wheel handling and the WebGPU double-tap gate stay the fork's.
- The long-strip (webtoon) viewer now uses Komi-kun's core: `WebtoonPageTracker` tracks the current page, menu hiding and chapter preloading, and `WebtoonItems`/`viewerItems` build the page list. The fork's tap zones, key and volume-button handling, mouse-wheel routing, pinch and double-tap scale fixes and the auto scroll hooks are rebuilt on top of it; Komi-kun's OCR hooks and activity-level wheel input are left out. Page and transition holders are unchanged.
- Chapters without a scanlator are stored with an empty scanlator (Komi-kun #120, from Mihon). The scanlator preferences dialog shows them as an italic "Unknown" row instead of a blank one, in the priority list, the range rules and the range picker.
- Ported Komi-kun #123: SY metadata (E-Hentai, NHentai, MangaDex and the other metadata sources' tags, titles and uploader) now lives in each entry's memo instead of three separate tables, so it travels with the entry through backups and sync. New backups no longer write the separate metadata field; older backups that carry it still restore, and local metadata wins when an incoming entry has none.
- Source categories and saved searches are now stored in the database, as in Komi-kun. Saved-search names are unique per source and can be renamed and reordered. Global Search keeps its source-category filter, now driven by the database-backed categories. Saving a search under an existing name still asks to overwrite it, and replaces that search in place (the match ignores case), keeping its position and feeds.
- Ported the Maven Central androidx exclusion from Komi-kun #122 so androidx dependencies resolve straight from Google Maven. The rest of #122 (dictionary and OCR dependencies, the vendored OCR-accessors webgpuviewer AAR) is not part of this fork.
- From Komi-kun #106–#110: history removals now reach other devices through the SyncYomi v2 tombstone protocol. The sync delta's explicit tombstone list (protobuf field 11000 in the backup envelope) is applied, history removals are sent as tombstones with the time they happened so a delayed delete cannot beat a later read, and the queue of removals still owed to the server lives in its own `pending_history_deletion` table, so a library prune, a manga delete or a source dropping a chapter no longer drops a queued deletion. "Clear all history" propagates too. Komi-kun's migrations for this arrive renumbered as `65.sqm`–`67.sqm` (schema 68) after this fork's own `63`/`64`.
- From Komi-kun #97: stale category ids are repaired in every preference that stores them. Deleting a category now also resets the default category and removes the id from the Discord incognito set, a one-time migration repairs existing installs (including the Updates, History and Upcoming tab filters), and restoring a backup remaps those tab filters and the Discord set to this device's categories by name path. The fork's name-path aware restore was kept.
- From Komi-kun #102 (the 2026-10-24+ upstream window and dependency bumps): extension-store refresh and signing-key handling, page previews and their cache, the library settings and manga dialogs, category restore ordering for synced devices, the cherrypick-log tooling and newer library versions (Gradle 9.9.1, kotest 6.2.7, mockk 1.14.12). The fork's own `KNS` versions were kept where both sides changed the same code (search/recommendation updates, category restore, `AGENTS.md`, `CI_SETUP.md`, `cherrypick_log.md`). Komi-kun's OCR/dictionary crop plumbing in that commit was dropped because this fork has no OCR feature.
- The manga count badge in History's day headers now uses the Updates screen's heading, so the gap between the date and the badge matches it instead of being wider.
- Global search no longer drops a source from the results when two sources share a name and language (the sort now breaks ties by source id), and recommendation results that finish at the same moment no longer overwrite each other and leave a source loading forever (from Komikku 07f6b434e8, adapted to this fork's view models). The ScreenModel thread-pool parts of that commit and Komikku's search race fix were already covered by Komi-kun's view models.
- From Komi-kun #101: history rows with a zero or negative read date, left behind by an older restore path, no longer survive as hidden bad data. A new migration nulls them (read duration and the rest of the row are kept); the 1970-entry guard in the history view stays as a backstop. Komi-kun numbered it `62.sqm`, which this fork already uses, so it is `64.sqm` here (schema version 65). A migration test covers the zero, negative, positive and NULL cases.
- Adding a manga to the library no longer lags. The duplicate check before the dialog only uses local data: a stored chapter count (a count query instead of loading every chapter) and a match against the library run off the main thread. Loading the incoming entry's details and chapters from its source, which could take up to 15 seconds before the dialog or the add, now happens inside the duplicate dialog and updates the incoming card in place. Concurrent loads of one entry are still shared, results stay persisted, and a race that could leave a finished load in the shared map is fixed.
- Bulk adds no longer fetch every selected entry from its source or start one check per entry at once. The library is loaded and normalized once per run, entries are checked in order as the dialogs are answered, and each result is reused.
- Duplicate matching is much faster on large libraries. Names are normalized in one pass without regexes, and each library entry's normalized names are kept for the session. On an emulator with a 20,163-entry library, the local check went from about 1.4–1.8 s to about 0.17 s once warm. The first check after the app starts still takes about 1.5 s.
- Duplicate matching also normalizes the incoming titles and authors once instead of for every library entry.
- The "In your library" carousel of the duplicate dialog now scrolls to the sheet's edge like the Feed and related-entries rows; the headings, the incoming card and the buttons stay in place.
- Possible duplicates dialog: the library candidates scroll with the same list setup as Feed rows (kept position, Feed spacing), the incoming card has a fixed width so it stays put, and tapping or long pressing the incoming card opens its details without adding or migrating it.
- Reader: the page being viewed no longer waits behind prefetched pages for a download slot. A prefetch of that page still queued for a slot is dropped and the page loads at once; slow waits are logged at debug level.
- MangaBaka tracking: the series' chapter count is now read from MangaBaka (it was never read, so the count stayed as first bound) and kept current on refresh, on bind and in search results. Reaching that count now completes an entry only when MangaBaka lists the series as completed; a releasing, hiatus or upcoming series stays Reading however many chapters you have read, including past the count MangaBaka had so far. Covered by `MangaBakaChapterCountTest`.
- Migrating a manga to another source now carries each bookmarked chapter's bookmark color with its bookmark. Only the bookmark flag was copied, so colored bookmarks came out as ordinary ones. The color follows the same matched chapter as the bookmark, an unbookmarked source chapter resets a color on the destination, and nothing changes when chapter migration is off. Covered by `MigrateMangaBookmarkColorTest`.
- The paged reader no longer jumps to an arbitrary page - typically the same-numbered page of the next chapter - while reading right-to-left or in double-page mode, which could also flip several chapters ahead in a cascade when opening a chapter near its end and record wrong reading progress for the chapters it landed on. The pager's position was being restored through the adapter's reading-order list while the pager itself indexes the display list (reversed for R2L, paired for double pages), so any item-list rebuild - an adjacent chapter finishing preload, a chapter crossing - could re-aim at the wrong page. The restore now runs only in the display-list space, as upstream TachiyomiSY and Komikku already do.
- Legacy reader zoom settings (ported from Houri `f7ae110`, zoom changes only): in the long-strip viewer a pinch begun on the held second tap of a double tap can no longer zoom with pinch-to-zoom off, because the gesture is now classified by finger count (one finger is a quick scale, two or more a pinch) and every scale step is checked against it, including a quick scale that gains a second finger. In the pager, double-tap zoom off now also disables double-tap-and-drag zoom, and zoom in is re-enabled when the setting is switched back off instead of staying locked on a reused view. Animated GIF pages now follow Disable zoom in and Double tap to zoom, applied on every bind. The HQ/WebGPU reader, the onboarding change in the same Houri commit and the KNS zoom-out restriction are untouched.
- Bottom sheets (filters, tracking, source filters and the other dialogs sharing `AdaptiveSheet`) dismiss with a swipe again when the gesture starts on scrollable content or the sheet body. Those gestures were settled on the closest anchor by distance only, so the sheet had to be dragged past half the screen and a flick was ignored; they now settle with the fling velocity and the 56 dp / 125 dp/s thresholds that `v1.24.8` used. Dragging the header already worked and is unchanged. Covered by `AdaptiveSheetGesturesTest`, which also adds unit-test support to `presentation-core`.
- From Komi-kun #80: SyncYomi now syncs library removals, unread chapters and lower progress, history-only changes and category deletions (tombstones); merged entries no longer count or list chapters their sort mode hides in the library and Updates; feed tabs no longer refresh repeatedly; tab badges stay visible with long labels; duplicate downloaded chapters are deleted after being marked read; merged entries cannot be migrated; cancelling a backup no longer reports it as invalid.
- Merged chapter continuation now applies the fork's blacklist and Smart Scanlator Merge visibility
  rules before choosing the next chapter, while retaining the preferred scanlator where applicable.
- Restores preserve authoritative chapter timestamps and bookmarked-color state, restored stub
  sources display their saved names, and MangaBaka accepts search results without an unscaled cover.
- Source feeds avoid collecting while offscreen and discard superseded search work; metadata and
  chapter changes from the port keep the fork's existing selective-backup, restore and sync behavior.
- MyAnimeList tokens issued to another OAuth client are invalidated before tracker work starts, and
  replacing a source saved search now uses the ViewModel's current saved-search flow.
- Scanlator-priority drags are committed as a row is crossed rather than after the drop animation. Releasing
  quickly and immediately closing Scanlator preferences can no longer lose the new order. Remote manga refreshes
  continue to leave the manually saved priority untouched.
- Dragging a scanlator in Scanlator preferences no longer undoes a Smart Merge choice (Global, Enabled or Disabled), an exclusion or a range rule made earlier in the same dialog. The priority list keeps its drop handler until the order changes, and that handler applied the drop to the dialog's state from before those edits, then stored the old values again. Every edit in the dialog now applies to its current state.
- Scanlator preferences are stored more reliably. Each change (Smart Merge Global/Enabled/Disabled, priority, exclusions, ranges, blacklist removals) is now written through one app-wide queue instead of the entry screen's, so closing the dialog and leaving the entry right away no longer cancels a change still waiting to be written. Reopening the dialog waits for earlier changes and reads the stored values from the database, instead of values the screen may not have caught up with. A change the database rejects shows a message instead of looking saved. Global keeps being stored as "follow the global setting", and the dialog's Effective line now follows changes of the global setting while it is open.
- Reordering scanlators no longer drops the saved place of scanlators that have no chapters at that moment (for example while chapters are refreshing, or when a source temporarily lists fewer). They keep their position number in the stored priority and appear there again when they come back; new scanlators are listed after the saved ones. The dialog also lists scanlators whose chapters are hidden by a filter, so they can be ordered.
- Restoring app settings no longer applies device-local app state (sync cursors and similar) from an older or hand-edited backup.
- Automatic scrolling in the High Quality long-strip reader no longer stops at the end of a chapter while the next chapter is still loading; it waits for it and only stops after the last chapter.
- History day headers now use the shared Updates-style date heading and count badge. The badge continues to show the number of distinct manga read in the currently displayed entries for that day.
- Smart Scanlator Merge no longer treats dated notices such as “March 6th” as a chapter release, and never hides uploads from the selected scanlator—even byte-for-byte duplicates. Blacklisting one upload still affects only that record.
- Automatic tracker progress updates now preserve existing start and finish dates during rereads, filling only a missing date.
- Legacy long-strip scaling no longer treats a disabled double-tap sequence as quick scale when another pointer is added, so combined double-tap/pinch input cannot bypass both disabled zoom settings.
- High Quality reader double taps remain recognized without becoming navigation ghost taps when their zoom is disabled; moved second taps fall back to normal gesture handling, and disabled pinch input no longer translates content at its home scale. Single-finger navigation, enabled pinch zoom and panning already-zoomed content remain available.
- Global and source feeds now apply an overwritten saved search immediately while open, refresh only affected rows with the new query and serialized filters/sort options, and prevent canceled or older requests from replacing newer results. Reopening a feed also resolves the latest saved-search configuration.
- The High Quality reader now blocks disabled double-tap gesture sequences before they reach the WebGPU renderer, adapting Houri's host-side gesture handling. Adding another finger after a double tap no longer causes unwanted image movement when the gesture is disabled. The existing WebGPU v53 renderer and its optimizations are retained.
- The classic reader's scale detector now respects disabled zoom gestures when a double tap is followed by a second-finger pinch, preventing the combined gesture from bypassing the reader's zoom preferences while preserving allowed touch interactions.
- Feeds now invalidate their active search configuration when a referenced saved search is overwritten, updating results without restarting the app. Search requests retain the source, query, filters and generation used to start them, so results from an outdated request cannot replace those produced by the updated saved search.
- Backups now record each category's parent, Smart Category status and update interval, and restoring keeps same-named subcategories apart instead of merging them by name. Backups of the previous personal fork restore their category nesting as well. A manga's categories in a backup resolve to the right subcategory.
- SyncYomi no longer merges two same-named categories that sit under different parents into one, which could also delete one of them on servers using the older sync protocol. A sync payload without parent information (for example from a server that drops fields it does not know) keeps the local parent and Smart Category settings.
- Continuing a manga from History when its last-read chapter is hidden (blacklisted or a merged duplicate) now continues after that chapter instead of from the wrong position; the next-chapter lookup no longer treats an unknown chapter as the start of the list.
- The library's continue-reading button now looks at all chapters of a merged entry; the merged-source check compared the manga id instead of its source.
- Reading a chapter no longer moves a tracker backwards when it is already further ahead (for example after reading on another device), and chapter numbers that are negative or not finite are never sent to a tracker.
- After binding a tracker, sending reading progress or syncing progress from a tracker, the app now saves the record the tracker returned (which can carry an adjusted status or dates) instead of the values it sent.
- A chapter's bookmark color survives a source re-uploading the chapter (removed and re-added under the same number), like the bookmark itself.
- Backups and SyncYomi carry the chapter blacklist, scanlator priority, scanlator range rules, the per-manga Smart Scanlator Merge setting and chapter bookmark colors. A newer sync side replaces these values; an older or ordinary restore only adds blacklist entries and never clears a chapter's color, and a backup without the fields leaves the device's values untouched. Backups of the previous personal fork restore their blacklist, scanlator settings, colors and Fillermarks (as blacklist entries).
- Fix Shikimori tracking not working ([@MajorTanya](https://github.com/MajorTanya)) ([#3497](https://github.com/mihonapp/mihon/pull/3497))
- Fix crash trying to select text in notes screen ([@AntsyLich](https://github.com/AntsyLich)) ([#3516](https://github.com/mihonapp/mihon/pull/3516))
- Fix crash when putting app in background ([@AntsyLich](https://github.com/AntsyLich)) ([#3523](https://github.com/mihonapp/mihon/pull/3523))
- Fix support for non-system SAF providers ([@AntsyLich](https://github.com/AntsyLich)) ([#3530](https://github.com/mihonapp/mihon/pull/3530))
- Fix chapter's `memo` field not being updated for existing chapters ([@cuong-tran](https://github.com/cuong-tran)) ([#3538](https://github.com/mihonapp/mihon/pull/3538))
- Fix app not reading `tachiyomix.extensionLib` extension metadata ([@AntsyLich](https://github.com/AntsyLich)) ([#3545](https://github.com/mihonapp/mihon/pull/3545), [#3559](https://github.com/mihonapp/mihon/pull/3559))
- Fix reader navigator slider steps not updating after changing chapter ([@AntsyLich](https://github.com/AntsyLich)) ([#3549](https://github.com/mihonapp/mihon/pull/3549))
- Fixed Shizuku extension installer being unavailable with Sui ([@AntsyLich](https://github.com/AntsyLich))
- Fix extension settings showing duplicate entries after the app is restored from the background ([@AntsyLich](https://github.com/AntsyLich))
- Replace the chapter cache with a disk cache whose entries expire, and stop reading the disk synchronously ([@AntsyLich](https://github.com/AntsyLich))
- Restore TachiyomiSY's EH/NHentai metadata search in the library. `artist:`, `group:`, `parody:`, `character:`, `uploader:`, `female:`, `male:`, `reclass:` and the short aliases `a:`, `c:`/`char:`, `f:`, `g:`/`creator:`/`circle:`, `l:`, `m:`, `p:`/`series:`, `r:` now match the stored EH metadata; they previously matched unrelated manga fields (`artist:`) or nothing. `language:`/`lang:` keep matching the source language. The other Mihon fields (`id:`, `src:`, wildcards, ...) are unchanged.
- Fixed a crash when displaying the Storage Overview empty state.
- Fixed a database migration crash caused by an obsolete chapter-history trigger referencing a removed table.
- History's unread dot no longer appears for chapters hidden by the blacklist or Smart Scanlator Merge: chapters of excluded scanlators are now left out before Smart Merge picks the visible release, so a merge can no longer pick an excluded release that is unread. History also updates when the global Smart Merge switch changes.
- Browse respects "Show language flags" again: the setting (Appearance) and its saved value were lost in the port, so flags always showed. It hides flags in the source, extension, migration and language lists and in source names with a language mark.
- The High Quality reader now honours the zoom settings the classic reader does: double tap to zoom (paged and long strip), pinch to zoom (long strip) and disable zoom in (paged, which turns off pinch and double tap zoom).
- Retrying a failed download from the reader's chapter list updates its icon right away; the icon used to stay on the error state.
- Restoring a backup with App settings enabled no longer runs out of memory and crashes. Backups of the previous personal fork store one "hide blacklisted chapters" setting per entry (more than 20,000 in a large library), and each was written separately, making the app copy all of its settings once per value. These per-entry settings are now skipped (they are keyed by the old installation's database ids, so they would have landed on the wrong entries; the fork's own `main` skipped them too), and all other settings are written in one step. Category-based settings (default category, update and filter categories) are matched by the category's full path, so same-named subcategories under different parents no longer get mixed up.
- Autofill from MangaBaka works again: it failed with an error because the MangaBaka tracker did not implement series metadata. A series merged into another is followed to it; a deleted or missing series shows an error. Autofill also reports when a tracker returned nothing to fill in, and closing the editor while it loads no longer shows an error.
- Removing a bookmark from the Updates screen now also clears its color, so a chapter bookmarked again later is an ordinary bookmark instead of getting its old color back (the manga screen and reader already did this).
- Library category tabs now count what they show: when a subcategory is selected, the parent tab's badge shows that subcategory's count (including its own subcategories) instead of the whole parent's total, and choosing All restores the full count. Each tab keeps its own selection and count while another tab is open. With category tabs hidden, the toolbar count follows the same rule. A selection whose subcategory was deleted or moved elsewhere now shows the whole tab, and grouping by source, status or tracker ignores subcategory selections.
- The Updates screen now shows each chapter's bookmark in its saved color (red, orange, yellow, green, blue or purple), the same way the manga's chapter list does; ordinary bookmarks keep the theme color. Changing a color refreshes the Updates list right away.
- Databases created before bookmark colors reached the Updates list no longer break the Updates screen: database migration 58 recreates the Updates view with the color column. A view stores no data, so no user data is changed.

### Technical

- Database migration 84 adds `last_read_volume` and `total_volumes` to `manga_track`, renames `last_chapter_read` to
  `last_read_chapter`, adds an index for unread locked chapters and recreates `historyView` and `updatesView` (Mihon's
  migrations, renumbered; the schema version is now 85). It doesn't mark entries as changed for sync. Older versions of
  the app can't open the upgraded database.
- Chapter volumes and numbers are `MangaOrdinal`s, compared as written instead of as rounded decimals.
- Backups carry tracker volumes in Mihon's fields 103 and 104. Included chapter languages stay in this fork's field
  20000, and Mihon's field 129 is read when restoring a Mihon backup.
- App migration 94 (`DefaultReadingModeMigration`, 43 in Mihon) saves the previous default reading mode on existing
  installs.
- Trackers give the ID of a source's link themselves; `TrackerUrlResolver` is gone. The chapter music player, which the
  final #4480 no longer has, is kept as code of this fork.

- Komi-kun #133 and #134 (`90cccb71b8`, `ac1f328db9`) were cherry-picked. Left out: its reader text recognition builds of
  the WebGPU viewer and image decoder (this fork stays on the `ca.mpreg` 53 and 17 releases), its Google Drive lookup (this
  fork has its own Drive sync) and its internal docs.
- Database migration 82 turns the tracker dates into text (`YYYY-MM-DD`, or the exact time for Kitsu and Hikka), and 83
  the next expected update into a day; Komi-kun has them as 78 and 79. Neither marks entries as changed for sync. The
  converter for databases of the previous personal fork does the same. A database opened by this version can't be opened
  by an older one.
- Backups and sync: the next expected update moved from `BackupManga` field 113 to 128, and `BackupTracking` has the exact
  dates in 101 and 102 next to the old fields 10 and 11. Older backups restore as before; older versions of the app read
  the old date fields and don't get the next expected update.
- Dependencies: activity-compose 1.13.1, kotlinx-datetime 0.9.1, okio 3.19.0, webkit 1.18.0, kotest 6.3.0 and a newer
  UniFile, plus newer GitHub Actions.
- A unit test that failed now and then in the preview build: the Hitomi membership tests now stop their screens' background work before removing the test main thread.
- Added `PlaceStore` (saved state on disk), `SavedPlace`, `KeepScrollPlace` and `ResumablePagingSource`, with unit tests
  for the scroll anchors, resumed listings and resumed searches. No database, backup or sync format changes.
- Database migration 81 adds the edited alternative titles and score to the entry (`user_alt_titles`, `user_score`). Backups and sync carry them as `BackupManga` fields 20001 and 20002; older backups restore as before, and older versions of the app ignore the new fields.
- Database migration 79 recreates `libraryView`, `nonLibraryView`, `historyView` and `updatesView` with the chapter's content access and unlock time and a `lockedUnreadCount` for the library (Mihon #4480's migration 23, renumbered; the schema version is now 80). `HistoryWithRelations` and `UpdatesWithRelations` default `contentAccess` to `Open`.
- Database migration 80 adds the `included_language` table, rebuilds `chapter_manga_id_stats_index` with the content access, unlock time and language, and recreates the four library, history and updates views with the language filter (schema version 81).
- Backup format: `BackupManga.includedLanguages` uses field 20000 from this fork's range, because Mihon's number for it is in an unmerged pull request. Backups of Mihon with a language filter therefore don't restore that filter here, and the reverse.
- New dependency: AndroidX Media3 1.11.1 (ExoPlayer and its OkHttp data source) for chapter music. Music in a downloaded archive is read under a lock shared with closing the archive, because reading an archive after it is unmapped would crash the app.
- Ported Mihon #4179: trackers no longer look their dependencies up through Injekt but get them from the Metro graph, as do the local source, the download cache, the cover keyer, the display refresh host and the names of sources; "Downloaded only" is passed to the chapter filters instead of being read inside them. The fork's MangaDex tracker, Komga's support for merged entries, merged source names and flags in source names work the same way. Tracker ids, logins and stored tokens are unchanged.
- Mihon #4480's tracker links use Mihon's own resolver of each tracker, and its reader music player is taken as it is apart from a guard against extension errors. The Coil `ChapterThumbnailImage` is renamed `SourceImage`. Adapted for this fork: merged entries, custom titles, the scanlator, blacklist and bookmark-color filters, the automatic webtoon mode, the duplicate matcher and the History continuation.

- Database migrations 77 and 78 (Komi-kun's 76 and 77, renumbered because 76 is already the Hitomi cleanup): `77` adds the Hitomi legacy-alias partial index; `78` recreates `libraryView`, `nonLibraryView`, `historyView` and `updatesView` (the last keeps the fork's `bookmarkColor`) and adds the chapter, history and manga lookup indexes. The schema version is now 79. Excluded scanlators on a merge entry still apply, and the ones set on a member entry now apply too.
- Updated the mockk and Metro dependencies (Komi-kun #126). The OCR-related tests and constructor parameters from #130 were dropped; the `BackupCopies` helpers now also copy the fork's own backup fields (scanlator settings, bookmark colour, fillermark, category hierarchy), which Komi-kun's copies did not know about.

- Added an opt-in two-device SyncYomi v1.7.4 integration test and disposable Docker runner for wire merge, snapshot, and legacy deletion acknowledgement checks. The container test has not run locally because Docker is unavailable.
- SyncYomi v2 merge and force-push snapshot responses now use the existing entry-by-entry protobuf reader, avoiding a second full-response byte array. Added a decoder regression test and opt-in deterministic serialization benchmark scenarios, including the 20,362-manga target size.
- Adapted the upstream APK digest model to the fork's release service and resumable downloader, added integrity, package, and route regression tests, and removed empty KNS compatibility-bridge comment blocks from the app build script and version catalog.
- Recorded the PR #116 source and pre-migration preservation audit in `docs/komikun-pr116-audit.md`.
- Removed the Voyager compatibility bridge and app dependency. Added route registration and architecture checks for fork destinations.
- Updated chapter continuation test fixtures for the visibility and chapter lookup dependencies used by the migrated domain implementation.
- Updated MyAnimeList and remote-update test fixtures for the current OAuth client accessor and tracker-metadata dependency.
- Database migrations 68–71 (Komi-kun's 67–70, renumbered): empty-string `remote_scanlator`, `extension_store.icon_url`, saved-search order and unique index, and the `source_category` tables. The schema version is now 72, and the migration test that targeted Komi-kun's 67 now targets 68.
- Database migration 72 (Komi-kun's 71, renumbered) folds `search_metadata`, `search_tags` and `search_titles` into `manga.remote_memo` and drops them; the schema version is now 73. The converter for databases from the previous personal fork does the same fold, so their metadata is not lost, with a regression test.
- Reader files from #120 were merged by hand because the fork's viewers predate Komi-kun's activity-owned input and webtoon page tracker: the fork's viewer-owned key and wheel handling, `WebtoonScaleGesture` pinch fixes and the WebGPU double-tap gate are kept, and Mihon's autoscroll is grafted on (`Viewer.moveForward`, `isScrollable`, `scrollBy`). `SyncRunOutcome` stays the worker outcome model with Komi-kun's settlement logic merged in; MetadataUpdateWorker stays.

### Other

- App migrations: Komi-kun's `DelegateHitomiMigration` (90) and `HitomiCleanupMigration` (91) run at 91 and 92 here, because this fork already shipped `MoveAutoScrollSettingsMigration` at 90.
- Backup format: Mihon's tachiyomix 1.7 now owns `BackupManga` field 114 (alternative titles), so the previous personal fork's read-only `legacyNextUpdate` at 114 is retired. Its next-update value is no longer read from field 114, and a backup of that fork that carries it has not been tested against the new wire type.
- Sync: the `known-fields` header now lists the fork's `BackupManga` fields 614-620 as well, because the upload writes them.
- A database migration converts the fork's per-manga lists (chapter blacklist, scanlator priority and range rules) from comma-separated text to JSON in migration 73, and the old-fork converter does the same, because the shared string-list column adapter now stores JSON (the genre columns were already converted).
- Tests: `InMemoryPreferenceStore` is Komi-kun's write-through version, so a preference written through a fresh handle is read back; the tests of the new chapter model, the title filter and the Hitomi membership flows were adapted to the fork's constructors. The remove-from-library menu test was not carried over because that menu is not ported.
- Database migrations 73-76 (Komi-kun's 72-75 renumbered after the fork's 72): 73 rebuilds `manga` and `chapter` for the tachiyomix 1.7 columns and keeps the fork's columns (`user_blacklisted_chapters`, `user_scanlator_priority`, `user_scanlator_range_rules`, `user_smart_merge_override`, `user_bookmark_color`) and its final triggers and views; 74 adds `merge.copy_read_state`; 75 adds two chapter indexes; 76 is the Hitomi canonical-gallery cleanup. The schema version is now 77.
- Backup format: Komi-kun's new `BackupChapter` fields (volume, number, scanlators, language, content access, note, unlock time, thumbnail, thumbnail ratio, views, likes, music) are written at `10100-10111` instead of `14-25`, because `14` and `15` are this fork's shipped `bookmarkColor` and `fillermark`. Backups of this fork and of Komi-kun therefore do not carry each other's tachiyomix chapter details.
- Komi-kun's strings used by the title-filter screens moved into `i18n-kmk` (`KMR`, with the Japanese and Chinese translations); the `i18n-kun` module is not adopted.
- Not ported from #124: the remove-from-library menu in the duplicate dialog (the fork's duplicate dialog is kept), Mihon's `ModalBottomSheet` `AdaptiveSheet` and its tablet-sheet fixes (the fork's swipe-settle sheet is kept), the outdated-WebView toast fix in the Cloudflare interceptor (the fork's coordinator is kept), and Komi-kun's download-filter and orphaned-download tests (those features are not in the fork).
- Technical: this fork's migration chain now runs `57`–`67`, with Komi-kun's `63`/`64`/`65` (#108–#110) renumbered to `65`/`66`/`67`. `getMangaByIds` also selects the fork's own manga columns. `BackupProtoNumberTest` gained Komi-kun's uniqueness check, extended with this fork's shipped numbers (`14`, `15`, `114`, `614`–`620`, `901`–`907`) and its `20000`–`20999` block. Komi-kun's OCR/dictionary graph entries in #108 were not imported, the fork has no such feature.
- Duplicate detection moved from one SQL `LIKE` query into `DuplicateMatcher` (domain). `getDuplicateLibraryManga` was replaced by three queries (`getDuplicateCandidateKeys`, `getTrackDuplicateMangaIds`, `getLibraryMangaWithChapterCountByIds`) that read slim rows for the library and then load only the likely matches; no schema change and no migration. The app-side `CheckDuplicateLibraryManga` loads the incoming manga before matching. Covered by `DuplicateMatcherTest` and `CheckDuplicateLibraryMangaTest`.
- TachiyomiSY's old reader autoscroll (its loop, help dialog and the "Smooth auto scroll" switch in the reader settings sheet), which nothing could start any more; the reader's only automation is this fork's.
- Komi-kun #80's TachiyomiSY long-strip autoscroll gestures are not included: the reader keeps a single automation, this fork's.
- Database: migrations 61–63 (Komi-kun's 59–61): library-removal tombstones, merge-deduped views, and `merged` split into `merge` + `merged_entry` (one entry per merge and manga, the self-reference and its sort mode moved to the merge). Colored bookmarks, edited details, blacklist and scanlator settings, excluded scanlators, reading progress and history are kept, and the old-fork database converter now converts merges as well. Backups gain `mergeSettings` (field 10002); older backups restore their merges unchanged.
- The chapter cache is a TTL disk cache (old cache directory removed once); the encrypted database uses the AndroidX SQLite driver; backups decode only the needed fields and restore entries in one pass; seven Weblate translation updates.
- Integrated the 47 chronological commits from Komi-kun PR #70, plus its subsequent tracking-log
  refresh and restored-stub-source-name fixes, using `git cherry-pick -x` on the local integration
  branch. The three PR merge commits are retained as verified, provenance-only empty picks.
- Database migrations 59 and 60 reconcile PR #70 with the fork's released migrations: refreshed
  library/update/history views retain bookmark colors and merged members, and user-edit metadata
  columns are added. The fresh schema now matches the released-column order from upgrades; the
  generated SQLDelight projections use that same order, and the schema version is 61.
- Database migration compatibility: corrected the `merged.manga_source` column definition in `3.sqm` (it was created as `COL_MANGA_SOURCE`), fixing upgrades of older databases that failed when migration 13 referenced that column.
- History migration recovery: `49.sqm` now runs `DROP TABLE IF EXISTS history_temp;` before renaming `history`, preventing upgrade failures when migration 14 left a temporary history table behind. Both fixes come from TachiyomiSY `cf3f4eddbf`, integrated through `12883ac684`; databases already past these versions do not rerun them.
- Backup format: two new manga fields from Komi-kun (`customInfoIncluded` = 10000, `mergedMangaReferencesIncluded` = 10001) in its reserved 10000–10999 block. Older backups decode unchanged (both fields absent → add-only restore). A test now also pins this fork's shipped numbers (manga 614–616, 618, 620; chapter 14–15), and new fork fields use 20000–20999.
- Rebuilt the fork's foundation on official Komikku `master` (`1656575e8f`) with Komi-kun's architecture (`2c6743696d`): Metro DI, AndroidX ViewModels, async SQLDelight on the AndroidX bundled driver with the Mihon schema rework, SyncYomi v2, the WebGPU reader and the Mihon/TachiyomiSY backlog Komi-kun ported. Keeps the `app.komikku.kns` identity, signing and release workflows. Personal features from the previous `main` are re-implemented separately (`features.md`); see `docs/komikun-foundation-progress.md`.
- Fixed the database upgrade of fresh-installed Komikku databases through migration 49 (`mangas_categories.last_modified_at` missing).
- Imported Komi-kun's SyncYomi fixes: category tabs no longer flicker or lose the selection on restore, a confirmed force-push repair for devices whose sync versions fell behind, and restored chapter metadata (title, number, scanlator, fetch date) on existing chapters.
- Database migration 57 adds the storage for the fork's own features: category parents, Smart Category tracker status, per-category update interval and category dates; chapter bookmark colors; per-manga chapter blacklist, scanlator priority, scanlator range rules and Smart Scanlator Merge override. Existing entries keep their current behavior (root categories, ordinary bookmarks, nothing hidden). Changing any of these values bumps the SyncYomi version so it can be synced.
- A database left by the previous personal fork (same schema version 57, different migrations) is now converted on first open instead of being opened with the wrong schema: every table is rebuilt into the current definition with its rows, sync columns are renamed, the old chapter sort flags are remapped, Fillermarks become exact chapter blacklist entries, and categories get sync identities that keep same-named subcategories apart. The conversion runs in one transaction and leaves the old data untouched if it fails. It is covered by unit tests against the old fork's schema; it has not yet been tried on a real device database, and old-fork preferences and backups are not converted yet.
- Backup format: manga fields #614 (scanlator priority), #615 (chapter blacklist), #616 (range rules), #618 (Smart Merge override as `enabled`/`disabled`/`global`) and #620 (whether the scanlator fields are present), and chapter field #14 (bookmark color). Field #15 (old-fork Fillermarks) is only read. An app preference migration moves the previous fork's per-manga Smart Merge preference into the manga's override.
- One chapter-visibility rule (`ChapterVisibility`) is shared by every screen and worker that lists, counts, continues or downloads chapters, with tests for the blacklist identities, Smart Merge selection, History continuation, library counts, the Updates filter, restore merging and the backup fields.

## [v0.20.0] - 2026-06-27
### Added
- Add support for `tachiyomix` 1.6 extensions ([@AntsyLich](https://github.com/AntsyLich))
- Add support for `tachiyomix` extension index format ([@AntsyLich](https://github.com/AntsyLich)) ([#3349](https://github.com/mihonapp/mihon/pull/3349))
- Add vertical chapter navigator for long strip mode ([@AntsyLich](https://github.com/AntsyLich)) ([#3377](https://github.com/mihonapp/mihon/pull/3377))
- Add option to open app settings from system settings ([@JFronny](https://github.com/JFronny)) ([#3180](https://github.com/mihonapp/mihon/pull/3180))

### Changed
- Change the term "extension repo" to "extension store" ([@AntsyLich](https://github.com/AntsyLich)) ([#3349](https://github.com/mihonapp/mihon/pull/3349))
- Change the term "Obsolete" to "Orphaned" for extensions ([@AntsyLich](https://github.com/AntsyLich)) ([#3383](https://github.com/mihonapp/mihon/pull/3383))
- Remove text limit of manga notes ([@AntsyLich](https://github.com/AntsyLich)) ([#3410](https://github.com/mihonapp/mihon/pull/3410))
- Tweak Catppuccin color scheme for clarity ([@xenitane](https://github.com/xenitane)) ([#3436](https://github.com/mihonapp/mihon/pull/3436))
- Update app shortcuts to use app icon color scheme ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#2835](https://github.com/mihonapp/mihon/pull/2835))

### Improved
- Batch database operations during backup restore for improved performance ([@Lolle2000la](https://github.com/Lolle2000la)) ([#3267](https://github.com/mihonapp/mihon/pull/3267))

### Fixed
- Add missing `outlineVariant` color to Nord theme ([@CompileConnected](https://github.com/CompileConnected)) ([#3184](https://github.com/mihonapp/mihon/pull/3184))
- Continue reading button missing when unread filter is off ([@AntsyLich](https://github.com/AntsyLich)) ([#3382](https://github.com/mihonapp/mihon/pull/3382))
- Fix random `FileNotFoundException` when reading chapters ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3154](https://github.com/mihonapp/mihon/pull/3154))

## [v0.19.9] - 2026-04-11
### Fixed
- Regression with installing/updating extension ([@AntsyLich](https://github.com/AntsyLich))

## [v0.19.8] - 2026-04-11
### Added
- Add dedicated "Support Us" screen ([@AntsyLich](https://github.com/AntsyLich)) ([#3200](https://github.com/mihonapp/mihon/pull/3200))
- Add a one time popup asking for donation from long time users ([@AntsyLich](https://github.com/AntsyLich)) ([#3203](https://github.com/mihonapp/mihon/pull/3203))

### Changed
- Don't prompt users to enable Google Play services if disabled or unavailable ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3152](https://github.com/mihonapp/mihon/pull/3152))
- Make "Support Us" more prominent in More screen ([@AntsyLich](https://github.com/AntsyLich)) ([#3196](https://github.com/mihonapp/mihon/pull/3196))

### Improved
- Show informative error when trying to add unapproved titles to list on MAL ([@MajorTanya](https://github.com/MajorTanya)) ([#3155](https://github.com/mihonapp/mihon/pull/3155))
- Show AniList publishing type based on country of origin ([@zweimach](https://github.com/zweimach)) ([#3100](https://github.com/mihonapp/mihon/pull/3100))

### Fixed
- Fix app trying to split long strip when not needed ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3121](https://github.com/mihonapp/mihon/pull/3121))

### Removed
- Remove the empty "Updated to X.Y.Z" popup after app update ([@AntsyLich](https://github.com/AntsyLich)) ([#3203](https://github.com/mihonapp/mihon/pull/3203))

## [v0.19.7] - 2026-03-23
Same as v0.19.6

## [v0.19.6] - 2026-03-23
### Fixed
- Fix app crashing when trying to add extension repo with existing signature ([@AntsyLich](https://github.com/AntsyLich)) ([`cb0e329`](https://github.com/mihonapp/mihon/commit/cb0e329))
- Potentially fix 'database is locked' crash ([@AntsyLich](https://github.com/AntsyLich)) ([`f8e82b9`](https://github.com/mihonapp/mihon/commit/f8e82b9))
- Fix occasional crash when mass installing/uninstalling extension using `PackageManager` ([@AntsyLich](https://github.com/AntsyLich)) ([`42daa3f`](https://github.com/mihonapp/mihon/commit/42daa3f))
- Fix app crash on startup on some Android TV ([@AntsyLich](https://github.com/AntsyLich)) ([`b40f1d3`](https://github.com/mihonapp/mihon/commit/b40f1d3))

## [v0.19.5] - 2026-03-20
### Changed
- Retry in reader now redownloads image ([@AntsyLich](https://github.com/AntsyLich)) ([#3089](https://github.com/mihonapp/mihon/pull/3089))

### Fixed
- Fix performance regression introduced in v0.19.4 ([@AntsyLich](https://github.com/AntsyLich)) ([#3082](https://github.com/mihonapp/mihon/pull/3082))
- Fix duplicate key crash in duplicate detection ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3040](https://github.com/mihonapp/mihon/pull/3040))
- Fix MangaUpdates HTTP 4XX errors ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3021](https://github.com/mihonapp/mihon/pull/3021))
- Fix WebView JavaScript dialogs popup after screen is closed ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3041](https://github.com/mihonapp/mihon/pull/3041))
- Fix extension actions disappearing after installing and uninstalling in same session ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3049](https://github.com/mihonapp/mihon/pull/3049))

## [v0.19.4] - 2026-02-25
### Added
- Automatically remove downloads on Suwayomi after reading, configurable via extension settings ([@cpiber](https://github.com/cpiber)) ([#2673](https://github.com/mihonapp/mihon/pull/2673))
- Display author & artist name in MAL search results ([@MajorTanya](https://github.com/MajorTanya)) ([#2833](https://github.com/mihonapp/mihon/pull/2833))
- Add filter options to Updates tab ([@MajorTanya](https://github.com/MajorTanya)) ([#2851](https://github.com/mihonapp/mihon/pull/2851))
- Add bookmarked chapters to chapter download options ([@NarwhalHorns](https://github.com/NarwhalHorns)) ([#2891](https://github.com/mihonapp/mihon/pull/2891))
- Add `src:` prefix to search the library by source ID ([@MajorTanya](https://github.com/MajorTanya)) ([#2927](https://github.com/mihonapp/mihon/pull/2927))
  - Add `src:local` as a way to search for Local Source entries ([@MajorTanya](https://github.com/MajorTanya)) ([#2928](https://github.com/mihonapp/mihon/pull/2928))

### Improved
- Minimize memory usage by reducing in-memory cover cache size ([@Lolle2000la](https://github.com/Lolle2000la)) ([#2266](https://github.com/mihonapp/mihon/pull/2266))
- Optimize MAL search queries ([@MajorTanya](https://github.com/MajorTanya)) ([#2832](https://github.com/mihonapp/mihon/pull/2832))
- Reword download reindexing message to avoid confusion ([@MajorTanya](https://github.com/MajorTanya)) ([#2874](https://github.com/mihonapp/mihon/pull/2874))
- Optimize tracked library filter ([@NarwhalHorns](https://github.com/NarwhalHorns)) ([#2977](https://github.com/mihonapp/mihon/pull/2977))
- Utilize tracker for library duplicate detection ([@NarwhalHorns](https://github.com/NarwhalHorns)) ([#2978](https://github.com/mihonapp/mihon/pull/2978))

### Changed
- Update tracker icons ([@AntsyLich](https://github.com/AntsyLich)) ([#2773](https://github.com/mihonapp/mihon/pull/2773))
- Add a small increment to chapter number before comparison to fix progress sync issues for Suwayomi ([@cpiber](https://github.com/cpiber)) ([#2657](https://github.com/mihonapp/mihon/pull/2675))
- Add all pages of adjacent chapters in the UI instead of only the first or last three ([@AntsyLich](https://github.com/AntsyLich)) ([#2995](https://github.com/mihonapp/mihon/pull/2995))
- Going back now first clears search query on browse extension tab ([@cuong-tran](https://github.com/cuong-tran)) ([#2906](https://github.com/mihonapp/mihon/pull/2906))
- Automatic library updates now run even when connected to a VPN ([@AntsyLich](https://github.com/AntsyLich)) ([#2773](https://github.com/mihonapp/mihon/pull/2773))

### Fixed
- Fix reader tap zones triggering after scrolling is stopped by tapping ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#2680](https://github.com/mihonapp/mihon/pull/2680))
- Fix shizuku installer not updating installed extensions ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#2697](https://github.com/mihonapp/mihon/pull/2697))
- Fix mass migration not using the same search queries as individual migration ([@AntsyLich](https://github.com/AntsyLich)) ([#2736](https://github.com/mihonapp/mihon/pull/2736))
- Fix reader not saving read duration when changing chapter ([@AntsyLich](https://github.com/AntsyLich), [@KotlinHero](https://github.com/KotlinHero)) ([#2784](https://github.com/mihonapp/mihon/pull/2784))
- Fix pre-1970 upload date display in chapter list ([@MajorTanya](https://github.com/MajorTanya)) ([#2779](https://github.com/mihonapp/mihon/pull/2779))
- Fix crash when trying to install/update extensions while shizuku is not running ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#2837](https://github.com/mihonapp/mihon/pull/2837))
- Fix Add Repo input not taking up the full dialog width ([@cuong-tran](https://github.com/cuong-tran)) ([#2816](https://github.com/mihonapp/mihon/pull/2816))
- Fix migration's selected sources order not preserved ([@AntsyLich](https://github.com/AntsyLich)) ([#2993](https://github.com/mihonapp/mihon/pull/2993))
- Fix migration dialog not showing for consecutive prompts from the same screen ([@AntsyLich](https://github.com/AntsyLich)) ([#2994](https://github.com/mihonapp/mihon/pull/2994))
- Fix extension install/update stuck at pending ([@AntsyLich](https://github.com/AntsyLich)) ([#3000](https://github.com/mihonapp/mihon/pull/3000))
- Fix crash when downloading multiple chapters with Arabic locale ([@MajorTanya](https://github.com/MajorTanya)) ([#2676](https://github.com/mihonapp/mihon/pull/2676))

### Other
- Enable logcat logging on stable and debug builds without enabling verbose logging ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#2836](https://github.com/mihonapp/mihon/pull/2836))

## [v0.19.3] - 2025-11-07
### Improved
- Improved various aspects of the WebView multi window support ([@TheUnlocked](https://github.com/TheUnlocked)) ([#2662](https://github.com/mihonapp/mihon/pull/2662))

### Removed
- Revert "Fix reader tap zones triggering after scrolling was stopped by the user" due to introduction of regression ([@AntsyLich](https://github.com/AntsyLich)) ([#2670](https://github.com/mihonapp/mihon/pull/2670))

### Fixed
- Fix WebView crash introduced in 0.19.2 ([@bapeey](https://github.com/bapeey)) ([#2649](https://github.com/mihonapp/mihon/pull/2649))
- Fix extra padding appearing in reader after user interactions ([@AntsyLich](https://github.com/AntsyLich)) ([#2669](https://github.com/mihonapp/mihon/pull/2669))
- Fix long strip reader not scrolling on consecutive taps ([@AntsyLich](https://github.com/AntsyLich)) ([#2670](https://github.com/mihonapp/mihon/pull/2670))

## [v0.19.2] - 2025-11-02
### Added
- Advanced setting to limit download filenames to ASCII characters. This is provided only as a workaround for OSes that do not properly handle standard Unicode filenames. This setting is generally not recommended and should only be used as a last resort ([@raxod502](https://github.com/radian-software)) ([#2305](https://github.com/mihonapp/mihon/pull/2305))
- Option to customize the number of concurrent source and page downloads ([@AntsyLich](https://github.com/AntsyLich)) ([#2637](https://github.com/mihonapp/mihon/pull/2637))

### Changed
- Increased default concurrent page downloads to 5 ([@AntsyLich](https://github.com/AntsyLich)) ([#2637](https://github.com/mihonapp/mihon/pull/2637))

### Improved
- Spoofing of `X-Requested-With` header to support newer WebView versions ([@Guzmazow](https://github.com/Guzmazow)) ([#2491](https://github.com/mihonapp/mihon/pull/2491))
- Download support for chapters with the same metadata. Now a hash based on chapter's url is appended to download filename to tell them apart, letting you download both. Existing downloaded chapters will continue to work normally ([@raxod502](https://github.com/radian-software)) ([#2305](https://github.com/mihonapp/mihon/pull/2305))
- Auto refresh extension list whenever a repository is added or removed ([@c2y5](https://github.com/c2y5)) ([#2483](https://github.com/mihonapp/mihon/pull/2483))
- Added proper multi window support in WebView instead of treating everything as a redirect ([@TheUnlocked](https://github.com/TheUnlocked)) ([#2584](https://github.com/mihonapp/mihon/pull/2584))

### Fixed
- Fix height of description not being calculated correctly if images are present ([@Secozzi](https://github.com/Secozzi)) ([#2382](https://github.com/mihonapp/mihon/pull/2382))
- Fix migration progress not updating after manual search ([@Secozzi](https://github.com/Secozzi)) ([#2484](https://github.com/mihonapp/mihon/pull/2484))
- Fix category migration flag being ignored due to incorrect check against chapter flag ([@Secozzi](https://github.com/Secozzi)) ([#2484](https://github.com/mihonapp/mihon/pull/2484))
- Fix disabling incognito mode from notification ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#2512](https://github.com/mihonapp/mihon/pull/2512))
- Fix mass migration advanced search query building ([@AntsyLich](https://github.com/AntsyLich)) ([#2629](https://github.com/mihonapp/mihon/pull/2629))
- Fix migration dialog migrating to wrong entry ([@AntsyLich](https://github.com/AntsyLich)) ([#2631](https://github.com/mihonapp/mihon/pull/2631))
- Fix migration "Attempt to invoke virtual method" crash ([@AntsyLich](https://github.com/AntsyLich)) ([#2632](https://github.com/mihonapp/mihon/pull/2632))
- Fix reader "Unable to edit key" error ([@AntsyLich](https://github.com/AntsyLich)) ([#2634](https://github.com/mihonapp/mihon/pull/2634))
- Fix extension download stuck in pending state in some cases ([@c2y5](https://github.com/c2y5)) ([#2483](https://github.com/mihonapp/mihon/pull/2483))
- Fix scrollbar not showing when animator duration scale animation is turned off ([@anirudhsnayak](https://github.com/anirudhsnayak)) ([#2398](https://github.com/mihonapp/mihon/pull/2398))
- Fix date picker not allowing the same start and finish date in negative time zones ([@AntsyLich](https://github.com/AntsyLich), [@kashish-aggarwal21](https://github.com/kashish-aggarwal21)) ([#2617](https://github.com/mihonapp/mihon/pull/2617))
- Fix reader tap zones triggering after scrolling was stopped by the user ([@Naputt1](https://github.com/Naputt1), [@AntsyLich](https://github.com/AntsyLich)) ([#2518](https://github.com/mihonapp/mihon/pull/2518))
- Fix reader page indicator being partially visible on some devices ([@AntsyLich](https://github.com/AntsyLich)) ([#1908](https://github.com/mihonapp/mihon/pull/1908))
- Fix inconsistent system bar and reader app bar background ([@AntsyLich](https://github.com/AntsyLich)) ([#1908](https://github.com/mihonapp/mihon/pull/1908))
- Fix transparent system bar background in reader on Android 15+ ([@AntsyLich](https://github.com/AntsyLich)) ([#1908](https://github.com/mihonapp/mihon/pull/1908))

### Other
- Delegate Suwayomi tracker authentication to extension ([@cpiber](https://github.com/cpiber)) ([#2476](https://github.com/mihonapp/mihon/pull/2476))
- Fix Kitsu tracker to conform to tracker data structure properly ([@cpiber](https://github.com/cpiber)) ([#2609](https://github.com/mihonapp/mihon/pull/2609))
- Update Suwayomi tracker to use GraphQL API instead of REST API ([@cpiber](https://github.com/cpiber)) ([#2585](https://github.com/mihonapp/mihon/pull/2585))

## [v0.19.1] - 2025-08-07
### Changed
- LocalSource now reads ComicInfo.xml file for chapter (if available) to display chapter title, number and scanlator ([@raxod502](https://github.com/radian-software)) ([#2332](https://github.com/mihonapp/mihon/pull/2332))

### Removed
- Predictive back support ([@AntsyLich](https://github.com/AntsyLich)) ([#2362](https://github.com/mihonapp/mihon/pull/2362))

### Fixed
- Fix scrollbar sometimes not showing during scroll or not reaching the bottom with few items ([@anirudhsnayak](https://github.com/anirudhsnayak)) ([#2304](https://github.com/mihonapp/mihon/pull/2304))
- Fix local source EPUB files not loading ([@AntsyLich](https://github.com/AntsyLich)) ([#2369](https://github.com/mihonapp/mihon/pull/2369))
- Fix title text color in light mode on mass migration list ([@AntsyLich](https://github.com/AntsyLich)) ([#2370](https://github.com/mihonapp/mihon/pull/2370))
- Fix 'Default' category showing in library with no user-added categories ([@AntsyLich](https://github.com/AntsyLich)) ([#2371](https://github.com/mihonapp/mihon/pull/2371))
- Fix crash when opening filter sheet with an empty library ([@krysanify](https://github.com/krysanify/)) ([#2355](https://github.com/mihonapp/mihon/pull/2355))
- Fix mark as read/unread not working for selected library items ([@krysanify](https://github.com/krysanify/)) ([#2355](https://github.com/mihonapp/mihon/pull/2355))

### Removed
- Predictive back support ([@AntsyLich](https://github.com/AntsyLich)) ([#2362](https://github.com/mihonapp/mihon/pull/2362))

## [v0.19.0] - 2025-08-04
### Added
- Add more Kaomoji for empty/error screens ([@ianfhunter](https://github.com/ianfhunter/)) ([#1909](https://github.com/mihonapp/mihon/pull/1909))
- Add user manga notes ([@imkunet](https://github.com/imkunet), [@AntsyLich](https://github.com/AntsyLich)) ([#428](https://github.com/mihonapp/mihon/pull/428))
  - Fix user notes not restoring when manga doesn't exist in DB ([@AntsyLich](https://github.com/AntsyLich)) ([#1945](https://github.com/mihonapp/mihon/pull/1945))
- Add markdown support for manga descriptions ([@Secozzi](https://github.com/Secozzi)) ([#1948](https://github.com/mihonapp/mihon/pull/1948))
  - Use simpler markdown flavour ([@Secozzi](https://github.com/Secozzi)) ([#2000](https://github.com/mihonapp/mihon/pull/2000))
  - Use Github markdown flavour for Github releases & fix bullet list alignment ([@Secozzi](https://github.com/Secozzi)) ([#2024](https://github.com/mihonapp/mihon/pull/2024))
  - Add option to toggle image loading ([@Secozzi](https://github.com/Secozzi)) ([#2076](https://github.com/mihonapp/mihon/pull/2076))
- Add Nord Theme ([@Riztard](https://github.com/Riztard)) ([#1951](https://github.com/mihonapp/mihon/pull/1951))
- Option to keep read manga when clearing database ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#1979](https://github.com/mihonapp/mihon/pull/1979))
- Add advanced option to always update manga title from source ([@FlaminSarge](https://github.com/FlaminSarge)) ([#1182](https://github.com/mihonapp/mihon/pull/1182))
- Full predictive back support ([@AntsyLich](https://github.com/AntsyLich)) ([#2085](https://github.com/mihonapp/mihon/pull/2085))
- Add Catppuccin theme (mocha for dark and latte for light, mauve accent) ([@claymorwan](https://github.com/claymorwan/)) ([#2117](https://github.com/mihonapp/mihon/pull/2117))
- Manga mass migration ([@AntsyLich](https://github.com/AntsyLich), [@jobobby04](https://github.com/jobobby04)) ([#2110](https://github.com/mihonapp/mihon/pull/2110), [#2336](https://github.com/mihonapp/mihon/pull/2336), [#2338](https://github.com/mihonapp/mihon/pull/2338), [`f119386`](https://github.com/mihonapp/mihon/commit/f119386))

### Improved
- Significantly improve browsing speed (near instantaneous) ([@AntsyLich](https://github.com/AntsyLich)) ([#1946](https://github.com/mihonapp/mihon/pull/1946))
- Deduplicate entries when browsing ([@AntsyLich](https://github.com/AntsyLich)) ([#1957](https://github.com/mihonapp/mihon/pull/1957))
- Update non-library manga data when browsing ([@AntsyLich](https://github.com/AntsyLich)) ([#1967](https://github.com/mihonapp/mihon/pull/1967))
- Surface image loading error in Reader ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#1981](https://github.com/mihonapp/mihon/pull/1981))
- Include source headers when opening failed images from reader ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#2004](https://github.com/mihonapp/mihon/pull/2004))
- Added autofill support to tracker login dialog ([@AntsyLich](https://github.com/AntsyLich)) ([#2069](https://github.com/mihonapp/mihon/pull/2069))
- Added option to hide missing chapter count ([@User826](https://github.com/User826), [@AntsyLich](https://github.com/AntsyLich)) ([#2108](https://github.com/mihonapp/mihon/pull/2108))
- Use median to determine smart update interval, making it more resilient to long hiatuses ([@Kladki](https://github.com/Kladki)) ([#2251](https://github.com/mihonapp/mihon/pull/2251))
- Optimize library code to potentially better handle big user libraries ([@AntsyLich](https://github.com/AntsyLich)) ([#2329](https://github.com/mihonapp/mihon/pull/2329), [#2341](https://github.com/mihonapp/mihon/pull/2341))

### Changed
- Display all similarly named duplicates in duplicate manga dialogue ([@NarwhalHorns](https://github.com/NarwhalHorns), [@AntsyLich](https://github.com/AntsyLich)) ([#1861](https://github.com/mihonapp/mihon/pull/1861))
  - Display chapter count on items in duplicate manga dialogue ([@NarwhalHorns](https://github.com/NarwhalHorns)) ([#1963](https://github.com/mihonapp/mihon/pull/1963))
- Update Facebook and Reddit icons ([@Joehuu](https://github.com/Joehuu)) ([#1994](https://github.com/mihonapp/mihon/pull/1994))
- Switch default user agent to Android Chrome ([@AntsyLich](https://github.com/AntsyLich)) ([#2048](https://github.com/mihonapp/mihon/pull/2048))
- Changed log in button text when processing tracker login ([@AntsyLich](https://github.com/AntsyLich)) ([#2069](https://github.com/mihonapp/mihon/pull/2069))
- Disable reader's 'Keep screen on' setting by default ([@AntsyLich](https://github.com/AntsyLich)) ([#2095](https://github.com/mihonapp/mihon/pull/2095))
- Update manga without chapters even if restricted by source ([@AntsyLich](https://github.com/AntsyLich)) ([#2224](https://github.com/mihonapp/mihon/pull/224))
- Make local source default chapter sorting match file explorer behavior ([@AntsyLich](https://github.com/AntsyLich)) ([#2224](https://github.com/mihonapp/mihon/pull/224))
- Include Manga `initialized` status in backup ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#2285](https://github.com/mihonapp/mihon/pull/2285))

### Fixed
- Fix Bangumi search results including novels ([@MajorTanya](https://github.com/MajorTanya)) ([#1885](https://github.com/mihonapp/mihon/pull/1885))
- Fix next chapter button occasionally jumping to the last page of the current chapter ([@perokhe](https://github.com/perokhe)) ([#1920](https://github.com/mihonapp/mihon/pull/1920))
  - Fix page number not appearing when opening chapter ([@perokhe](https://github.com/perokhe)) ([#1936](https://github.com/mihonapp/mihon/pull/1936))
- Fix backup sharing from notifications not working when app is in background ([@JaymanR](https://github.com/JaymanR))([#1929](https://github.com/mihonapp/mihon/pull/1929))
- Fix mark existing duplicate read chapters as read option not working in some cases ([@AntsyLich](https://github.com/AntsyLich)) ([#1944](https://github.com/mihonapp/mihon/pull/1944))
- Fix app bar action tooltips blocking clicks ([@Bartuzen](https://github.com/Bartuzen)) ([#1928](https://github.com/mihonapp/mihon/pull/1928))
- Fix unintended app permissions due to Firebase misconfiguration ([@AntsyLich](https://github.com/AntsyLich)) ([#1960](https://github.com/mihonapp/mihon/pull/1960))
- Fix navigation issue after migrating a duplicated entry from History tab ([@cuong-tran](https://github.com/cuong-tran)) ([#1980](https://github.com/mihonapp/mihon/pull/1980))
- Fix duplicate requests in WebView due to empty reasonPhrase ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#2003](https://github.com/mihonapp/mihon/pull/2003))
- Fix content under source browse screen top appbar is interactable ([@AntsyLich](https://github.com/AntsyLich)) ([#2026](https://github.com/mihonapp/mihon/pull/2026))
- Fix crash when trying use source sort filter without a pre-selection ([@AntsyLich](https://github.com/AntsyLich)) ([#2036](https://github.com/mihonapp/mihon/pull/2036))
- Fix empty layout not appearing in browse source screen in some cases ([@NarwhalHorns](https://github.com/NarwhalHorns)) ([#2043](https://github.com/mihonapp/mihon/pull/2043))
- Fix Pill not following the local text style ([@AntsyLich](https://github.com/AntsyLich)) ([`f8cb506`](https://github.com/mihonapp/mihon/commit/f8cb506))
- Fix downloader stopping after failing to create download directory of a manga ([@AntsyLich](https://github.com/AntsyLich)) ([#2068](https://github.com/mihonapp/mihon/pull/2068))
- Fix pressing `Enter` while searching also triggering navigation back on physical keyboards ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#2077](https://github.com/mihonapp/mihon/pull/2077))
- Ensure app waits for Cloudflare challenge to complete before continuing ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#2200](https://github.com/mihonapp/mihon/pull/2200))

### Removed
- Remove Okhttp networking from WebView Screen ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#2020](https://github.com/mihonapp/mihon/pull/2020))

## [v0.18.0] - 2025-03-20
### Added
- Add option to always decode long strip images with SSIV ([@AntsyLich](https://github.com/AntsyLich)) ([`c5655e8`](https://github.com/mihonapp/mihon/commit/c5655e8803bc32d0931657f0b7bc6afeab70feaf))
  - Change option label ([@AntsyLich](https://github.com/AntsyLich)) ([#1835](https://github.com/mihonapp/mihon/pull/1835))
- Added option to enable incognito per extension ([@sdaqo](https://github.com/sdaqo), [@AntsyLich](https://github.com/AntsyLich)) ([#157](https://github.com/mihonapp/mihon/pull/157))
- Add button to favorite manga from history screen ([@Animeboynz](https://github.com/Animeboynz)) ([#1733](https://github.com/mihonapp/mihon/pull/1733))
- Add Monochrome theme (made with e-ink displays in mind) ([@MajorTanya](https://github.com/MajorTanya)) ([#1752](https://github.com/mihonapp/mihon/pull/1752))
- Support for private tracking with AniList and Bangumi ([@NarwhalHorns](https://github.com/NarwhalHorns)) ([#1736](https://github.com/mihonapp/mihon/pull/1736))
  - Add private tracking support for Kitsu ([@MajorTanya](https://github.com/MajorTanya)) ([#1774](https://github.com/mihonapp/mihon/pull/1774))
- Add option to export minimal library information to a CSV file ([@Animeboynz](https://github.com/Animeboynz), [@AntsyLich](https://github.com/AntsyLich)) ([#1161](https://github.com/mihonapp/mihon/pull/1161))
- Add back support for drag-and-drop category reordering ([@cuong-tran](https://github.com/cuong-tran)) ([#1427](https://github.com/mihonapp/mihon/pull/1427))
- Add option to mark duplicate read chapters as read after library update or while reading ([@AntsyLich](https://github.com/AntsyLich)) ([#1785](https://github.com/mihonapp/mihon/pull/1785), [#1791](https://github.com/mihonapp/mihon/pull/1791), [#1870](https://github.com/mihonapp/mihon/pull/1870))
- Display staff information on Anilist tracker search results ([@NarwhalHorns](https://github.com/NarwhalHorns)) ([#1810](https://github.com/mihonapp/mihon/pull/1810))
- Add `id:` prefix search to library to search by internal DB ID ([@MajorTanya](https://github.com/MajorTanya)) ([#1856](https://github.com/mihonapp/mihon/pull/1856))
- Add back option to disable unread chapter badge in library ([@AntsyLich](https://github.com/AntsyLich)) ([#1871](https://github.com/mihonapp/mihon/pull/1871))

### Changed
- Sliders UI ([@AntsyLich](https://github.com/AntsyLich)) ([#1840](https://github.com/mihonapp/mihon/pull/1840))
- Apply "Downloaded only" filter to all entries regardless of favourite status ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#1603](https://github.com/mihonapp/mihon/pull/1603))
- Ignore hidden files/folders for Local Source chapter list ([@BrutuZ](https://github.com/BrutuZ)) ([#1763](https://github.com/mihonapp/mihon/pull/1763))
- Migrate to newer Bangumi API ([@MajorTanya](https://github.com/MajorTanya)) ([#1748](https://github.com/mihonapp/mihon/pull/1748))
  - Now showing manga starting dates in search
  - Reduced request load by 2-4x in certain situations
- Bump default user agent ([@AntsyLich](https://github.com/AntsyLich)) ([#1833](https://github.com/mihonapp/mihon/pull/1833))
- Changed the label of chapter swipe settings and renamed the group to "Behavior" ([@AntsyLich](https://github.com/AntsyLich)) ([#1870](https://github.com/mihonapp/mihon/pull/1870))

### Fixed
- Fix MAL `main_picture` nullability breaking search if a result doesn't have a cover set ([@MajorTanya](https://github.com/MajorTanya)) ([#1618](https://github.com/mihonapp/mihon/pull/1618))
- Fix Bangumi and MAL tracking 401 errors due to Mihon sending expired credentials ([@MajorTanya](https://github.com/MajorTanya)) ([#1681](https://github.com/mihonapp/mihon/pull/1681), [#1682](https://github.com/mihonapp/mihon/pull/1682))
- Fix certain Infinix, Xiaomi devices being unable to use any "Open link in browser" actions, including tracker setup ([@MajorTanya](https://github.com/MajorTanya)) ([#1684](https://github.com/mihonapp/mihon/pull/1684)) ([#1776](https://github.com/mihonapp/mihon/pull/1776))
- Fix App's preferences referencing deleted categories ([@cuong-tran](https://github.com/cuong-tran)) ([#1734](https://github.com/mihonapp/mihon/pull/1734))
- Fix backup/restore of category related preferences ([@cuong-tran](https://github.com/cuong-tran)) ([#1726](https://github.com/mihonapp/mihon/pull/1726))
- Fix WebView sending app's package name in `X-Requested-With` header, which led to sources blocking access ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#1812](https://github.com/mihonapp/mihon/pull/1812))
- Fix an issue where tracker reading progress is changed to a lower value ([@Animeboynz](https://github.com/Animeboynz)) ([#1795](https://github.com/mihonapp/mihon/pull/1795))
- Attempt to fix crash when migrating or removing entries from library ([@FlaminSarge](https://github.com/FlaminSarge)) ([#1828](https://github.com/mihonapp/mihon/pull/1828))

### Removed
- Remove alphabetical category sort option ([@AntsyLich](https://github.com/AntsyLich)) ([#1781](https://github.com/mihonapp/mihon/pull/1781))

### Other
- Add zoned "Current time" to debug info and include year & timezone in logcat output ([@MajorTanya](https://github.com/MajorTanya)) ([#1672](https://github.com/mihonapp/mihon/pull/1672))
- Add application package ID to debug info ([@MajorTanya](https://github.com/MajorTanya)) ([#1847](https://github.com/mihonapp/mihon/pull/1847))

## [v0.17.1] - 2024-12-06
### Changed
- Bump default user agent ([@AntsyLich](https://github.com/AntsyLich)) ([`76dcf90`](https://github.com/mihonapp/mihon/commit/76dcf903403d565056f44c66d965c1ea8affffc3))

### Improved
- Bangumi search now shows the score and summary of a search result ([@MajorTanya](https://github.com/MajorTanya)) ([#1396](https://github.com/mihonapp/mihon/pull/1396))
- Extension repo URLs are now auto-formatted ([@AntsyLich](https://github.com/AntsyLich), [@MajorTanya](https://github.com/MajorTanya)) ([`22d8aad`](https://github.com/mihonapp/mihon/commit/22d8aad598bea8f00f2831779e45a6645392ca0f))

### Fixed
- Fix "currentTab was used multiple times" ([@AntsyLich](https://github.com/AntsyLich)) ([`371c143`](https://github.com/mihonapp/mihon/commit/371c1432e218f6dcf129f05405dceb2cd351c647))
- Fix a rare crash when invoking "Mark previous as read" action ([@AntsyLich](https://github.com/AntsyLich)) ([`f508d10`](https://github.com/mihonapp/mihon/commit/f508d10ad13560d7316df8642bc93fe66c05b9a8))
- Fix long strip images not loading in some old devices ([@AntsyLich](https://github.com/AntsyLich)) ([`06efc3b`](https://github.com/mihonapp/mihon/commit/06efc3b25c5af51f42448af27a269ee459d9093d))
  - Switch to hardware bitmap in reader only if device can handle it ([@AntsyLich](https://github.com/AntsyLich)) ([`e6d96bd`](https://github.com/mihonapp/mihon/commit/e6d96bd348ea5d18a005d6465222ad5f5123103e))
  - Add option to lower the threshold for hardware bitmaps ([@AntsyLich](https://github.com/AntsyLich)) ([`dcddac5`](https://github.com/mihonapp/mihon/commit/dcddac5daaff3ec89c8507c35dc13d345ffdb6d7))
    - Improve hardware bitmap threshold option ([@AntsyLich](https://github.com/AntsyLich)) ([`d6dfd24`](https://github.com/mihonapp/mihon/commit/d6dfd24548eaa05a8c3e478068fe2e08f2ee4473))
  - Always use software bitmap on certain devices ([@MajorTanya](https://github.com/MajorTanya)) ([#1543](https://github.com/mihonapp/mihon/pull/1543))
- Fix crash after removing last category while it's active in library ([@cuong-tran](https://github.com/cuong-tran)) ([#1450](https://github.com/mihonapp/mihon/pull/1450))
- Fix reader transition color scheme in auto background mode ([@cuong-tran](https://github.com/cuong-tran)) ([#1487](https://github.com/mihonapp/mihon/pull/1487))
- Fix app update error notification disappearing ([@cuong-tran](https://github.com/cuong-tran)) ([#1476](https://github.com/mihonapp/mihon/pull/1476))
- Fix browser not opening in some cases in Honor devices ([@AntsyLich](https://github.com/AntsyLich), [@MajorTanya](https://github.com/MajorTanya)) ([#1520](https://github.com/mihonapp/mihon/pull/1520))

## [v0.17.0] - 2024-10-26
### Added
- Option to disable reader zoom out ([@Splintorien](https://github.com/Splintorien)) ([#302](https://github.com/mihonapp/mihon/pull/302))
- Source name and tracker urls to app generated `ComicInfo.xml` file ([@Shamicen](https://github.com/Shamicen)) ([#459](https://github.com/mihonapp/mihon/pull/459))
- Option to migrate in Duplicate entry dialog ([@sirlag](https://github.com/sirlag)) ([#492](https://github.com/mihonapp/mihon/pull/492))
- Upcoming screen to visualize expected update dates ([@sirlag](https://github.com/sirlag)) ([#420](https://github.com/mihonapp/mihon/pull/420))
  - Only show upcoming updates in the future ([@sirlag](https://github.com/sirlag)) ([#606](https://github.com/mihonapp/mihon/pull/606))
  - Add Quantity Badge to Upcoming Screen ([@Animeboynz](https://github.com/Animeboynz), [@AntsyLich](https://github.com/AntsyLich)) ([#1250](https://github.com/mihonapp/mihon/pull/1250))
- Crash screen error message to the top of the crash log generated from that screen ([@FooIbar](https://github.com/FooIbar)) ([#742](https://github.com/mihonapp/mihon/pull/742))
- Support for 7Zip and RAR5 archives ([@FooIbar](https://github.com/FooIbar)) ([#949](https://github.com/mihonapp/mihon/pull/949))
- Extra configuration options to e-ink page flashes ([@sirlag](https://github.com/sirlag)) ([#625](https://github.com/mihonapp/mihon/pull/625))
- 8-bit+ AVIF image support ([@WerctFourth](https://github.com/WerctFourth)) ([#971](https://github.com/mihonapp/mihon/pull/971))
- Smart update dialog message when no predicted released date exists ([@Animeboynz](https://github.com/Animeboynz)) ([#977](https://github.com/mihonapp/mihon/pull/977))
- Option to copy reader panel to clipboard ([@Animeboynz](https://github.com/Animeboynz)) ([#1003](https://github.com/mihonapp/mihon/pull/1003))
- Copy Tracker URL option to tracker sheet ([@mm12](https://github.com/mm12)) ([#1101](https://github.com/mihonapp/mihon/pull/1101))
- A button to exclude all scanlators in exclude scanlators dialog ([@AntsyLich](https://github.com/AntsyLich)) ([`84b2164`](https://github.com/mihonapp/mihon/commit/84b2164787a795f3fd757c325cbfb6ef660ac3a3))
- Open in browser option to reader menu ([@mm12](https://github.com/mm12)) ([#1110](https://github.com/mihonapp/mihon/pull/1110))
  - Reorder reader menu overflow items ([@AntsyLich](https://github.com/AntsyLich)) ([`788235f`](https://github.com/mihonapp/mihon/commit/788235feeca241228eac0561339dd07b5ea0b77d))
- Option to skip downloading duplicate read chapters ([@shabnix](https://github.com/shabnix)) ([#1125](https://github.com/mihonapp/mihon/pull/1125))
- Add confirmation dialog when adding repo via URI ([@Animeboynz](https://github.com/Animeboynz)) ([#1158](https://github.com/mihonapp/mihon/pull/1158))
- Add "show entry" action to download notifications ([@mm12](https://github.com/mm12), [@AntsyLich](https://github.com/AntsyLich)) ([#1159](https://github.com/mihonapp/mihon/pull/1159))
- Option to update trackers when chapter marked as read ([@Animeboynz](https://github.com/Animeboynz), [@AntsyLich](https://github.com/AntsyLich)) ([#1177](https://github.com/mihonapp/mihon/pull/1177), [#1365](https://github.com/mihonapp/mihon/pull/1365), [#1374](https://github.com/mihonapp/mihon/pull/1374))
- Toast to restart app when User-Agent is changed ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#1204](https://github.com/mihonapp/mihon/pull/1204))
- Added more profile compilation status (p) ([`c8bb78d`](https://github.com/mihonapp/mihon/commit/c8bb78d91afc2824baaca999f0095559c49d1306))
- Add option to opt out of Analytics and Crashlytics ([@Animeboynz](https://github.com/Animeboynz)) ([#1237](https://github.com/mihonapp/mihon/pull/1237))
  - Rework Firebase setup ([@AntsyLich](https://github.com/AntsyLich)) ([`15e3f28`](https://github.com/mihonapp/mihon/commit/15e3f28aa36bec3c31f212c572ab57ce960cc862))
- Added random library sort ([@jackhamilton](https://github.com/jackhamilton)) ([#1317](https://github.com/mihonapp/mihon/pull/1317))
  - Make sure random library sort is at the bottom ([@AntsyLich](https://github.com/AntsyLich)) ([`2e2c8d3`](https://github.com/mihonapp/mihon/commit/2e2c8d36c1e23bf274c7c19f1242e14b0c7afbc1))
- Confirmation dialog when removing privately installed extensions ([@Animeboynz](https://github.com/Animeboynz), [@AntsyLich](https://github.com/AntsyLich)) ([#1320](https://github.com/mihonapp/mihon/pull/1320))
- Option to backup non-library read entries ([@Animeboynz](https://github.com/Animeboynz), [@jobobby04](https://github.com/jobobby04), [@AntsyLich](https://github.com/AntsyLich)) ([#1324](https://github.com/mihonapp/mihon/pull/1324))

### Changed
- Read archive files from memory instead of temporarily extracting to internal storage ([@FooIbar](https://github.com/FooIbar)) ([#326](https://github.com/mihonapp/mihon/pull/326))
  - Fix dual page split ([@FooIbar](https://github.com/FooIbar)) ([#485](https://github.com/mihonapp/mihon/pull/485))
- Bump default user agent ([@AntsyLich](https://github.com/AntsyLich)) ([`8160b47`](https://github.com/mihonapp/mihon/commit/8160b47ff5fbbd9b32caeb462b5be881fabd3449))
- Wait for sources to be initialized before performing source related tasks ([@jobobby04](https://github.com/jobobby04)) ([`a08e03f`](https://github.com/mihonapp/mihon/commit/a08e03f5cbf3f4e6be1de35f97ef8ebb26a1210e))
- Duplicate entry dialog UI ([@sirlag](https://github.com/sirlag)) ([#492](https://github.com/mihonapp/mihon/pull/492))
- Extension trust system
  - Store extension repo details from `repo.json` in database ([@sirlag](https://github.com/sirlag)) ([#506](https://github.com/mihonapp/mihon/pull/506))
    - Fix extension repo migration not triggering ([@AntsyLich](https://github.com/AntsyLich)) ([`9672ea8`](https://github.com/mihonapp/mihon/commit/9672ea8b1b06f464800e310c96e060ead182f7ca))
    - Refactor the ExtensionRepoService to use DTOs ([@MajorTanya](https://github.com/MajorTanya)) ([#573](https://github.com/mihonapp/mihon/pull/573))
    - Fix extension repo name is used to construct URL instead of baseUrl ([@MajorTanya](https://github.com/MajorTanya)) ([#572](https://github.com/mihonapp/mihon/pull/572))
    - Fix crash with `TypeReference` issue when creating extension repo ([@AntsyLich](https://github.com/AntsyLich)) ([#574](https://github.com/mihonapp/mihon/pull/574), [`e020ae5`](https://github.com/mihonapp/mihon/commit/e020ae5ed558e80742ef0ad8bfa0f69af0959d5a))
      - Fix mishap in [`e020ae5`](https://github.com/mihonapp/mihon/commit/e020ae5ed558e80742ef0ad8bfa0f69af0959d5a) ([@AntsyLich](https://github.com/AntsyLich)) ([`6965e59`](https://github.com/mihonapp/mihon/commit/6965e59a643c67a2bf81b3c69ec70268e5da5797))
    - Backup and Restore ([@Animeboynz](https://github.com/Animeboynz)) ([#1057](https://github.com/mihonapp/mihon/pull/1057))
  - Trust extension by repo ([@AntsyLich](https://github.com/AntsyLich)) ([#570](https://github.com/mihonapp/mihon/pull/570))
- From M2 ripple to M3 ([@FooIbar](https://github.com/FooIbar)) ([#675](https://github.com/mihonapp/mihon/pull/675))
- Increased continue reading button size ([@AntsyLich](https://github.com/AntsyLich), [@Animeboynz](https://github.com/Animeboynz)) ([`e17f70f`](https://github.com/mihonapp/mihon/commit/e17f70f7226ea031fc1f962c9dfea3e404ba53ad))
- Global search "Has result" choice is now sticky ([@AntsyLich](https://github.com/AntsyLich)) ([`5a61ca5`](https://github.com/mihonapp/mihon/commit/5a61ca5535fe0d9e8e7bcb9e665ba2f9cb0cf649))
- Make category backup/restore not dependant on library backup ([@AntsyLich](https://github.com/AntsyLich)) ([`56fb4f6`](https://github.com/mihonapp/mihon/commit/56fb4f62a152e87a71892aa68c78cac51a2c8596))
- Rename backup restore error log file ([@AntsyLich](https://github.com/AntsyLich)) ([`2858ef8`](https://github.com/mihonapp/mihon/commit/2858ef835fec8d7278b1d0cad1b5664104d1e4b0))
- Keyboard type in add extension repo dialog ([@xbjfk](https://github.com/xbjfk)) ([#764](https://github.com/mihonapp/mihon/pull/764))
- Adjust collapse/open animation on manga description ([@AntsyLich](https://github.com/AntsyLich), [@ivaniskandar](https://github.com/ivaniskandar)) ([`1c16fc7`](https://github.com/mihonapp/mihon/commit/1c16fc79c2ac4c4be30308fed84ffb371dab5902))
- Kitsu domain to `kitsu.app` ([@MajorTanya](https://github.com/MajorTanya)) ([#1106](https://github.com/mihonapp/mihon/pull/1106))
- Respect privacy settings in extension update notification ([@Animeboynz](https://github.com/Animeboynz)) ([#1156](https://github.com/mihonapp/mihon/pull/1156))
- Hide keyboard when a Tracker SearchResultItem is clicked ([@Animeboynz](https://github.com/Animeboynz)) ([#1168](https://github.com/mihonapp/mihon/pull/1168))
- Enable 'Split Tall Images' by default ([@Smol-Ame](https://github.com/Smol-Ame)) ([#1185](https://github.com/mihonapp/mihon/pull/1185))
- Ignore "intent://" urls on webview ([@bapeey](https://github.com/bapeey)) ([#1193](https://github.com/mihonapp/mihon/pull/1193))
- Make reader chapter navigator slightly wider on small screens (p) ([#1202](https://github.com/mihonapp/mihon/pull/1202))
- Re-enable fetching chapters list for entries with licenced status ([@Animeboynz](https://github.com/Animeboynz)) ([#1230](https://github.com/mihonapp/mihon/pull/1230))
- Change casing for Extention Repos String ([@Animeboynz](https://github.com/Animeboynz)) ([#1248](https://github.com/mihonapp/mihon/pull/1248))
- Retain remote last chapter read if it's higher than the local one for EnhancedTracker ([@brewkunz](https://github.com/brewkunz)) ([#1301](https://github.com/mihonapp/mihon/pull/1301))
- Adjust expandable fab animation (p) ([`eb6092b`](https://github.com/mihonapp/mihon/commit/eb6092bd0cfa09694985a8bafdd8bbf2815190a1))
- "Invalidate downloads index" to "Reindex downloads" ([@AntsyLich](https://github.com/AntsyLich)) ([`d2afbfe`](https://github.com/mihonapp/mihon/commit/d2afbfe4ede283076aae40633c79c3f90b4390e7))

### Improved
- Reader performance
  - Avoid unnecessary copying when processing reader image ([@FooIbar](https://github.com/FooIbar)) ([#691](https://github.com/mihonapp/mihon/pull/691))
  - Significantly improve performance when loading extremely long images in long strip mode ([@FooIbar](https://github.com/FooIbar)) ([#692](https://github.com/mihonapp/mihon/pull/692))
  - Use `Bitmap.Config.HARDWARE` if possible to improve image loading speed ([@wwww-wwww](https://github.com/wwww-wwww)) ([#687](https://github.com/mihonapp/mihon/pull/687))
  - Improve preloading in long strip mode ([@FooIbar](https://github.com/FooIbar)) ([#1076](https://github.com/mihonapp/mihon/pull/1076))
- Performance when looking up specific files ([@raxod502](https://github.com/raxod502)) ([#728](https://github.com/mihonapp/mihon/pull/728))
- Chapter number parsing ([@Naputt1](https://github.com/Naputt1)) ([`6a80305`](https://github.com/mihonapp/mihon/commit/6a80305d6c572da6c08c0c69f5c25ff26ecf7383))
- Error message on restoring if backup decoding fails ([@vetleledaal](https://github.com/vetleledaal)) ([#1056](https://github.com/mihonapp/mihon/pull/1056))

### Removed
- Legacy download folder names no longer supported ([@AntsyLich](https://github.com/AntsyLich)) ([`e55e5f6`](https://github.com/mihonapp/mihon/commit/e55e5f6f64f872475d370d6ce0c186e2601776e4))
- Remove legacy broken source and history backup ([@AntsyLich](https://github.com/AntsyLich)) ([`518abf0`](https://github.com/mihonapp/mihon/commit/518abf032ccb9bb45d197927be2a5faca4167d29))
- Remove more unnecessary permissions from Firebase dependency ([@AntsyLich](https://github.com/AntsyLich)) ([`02af9b1`](https://github.com/mihonapp/mihon/commit/02af9b1acf9f590d29560bc3fc90d206e8e6e1af))
  - Fix mishap in `02af9b1` ([@AntsyLich](https://github.com/AntsyLich)) ([`f22767d`](https://github.com/mihonapp/mihon/commit/f22767d863a0fa001f93f24092cd5ade87350502))

### Fixed
- Extracting `ComicInfo.xml` from local source archives ([@FooIbar](https://github.com/FooIbar)) ([#325](https://github.com/mihonapp/mihon/pull/325))
- Chapter download indicator ([@ivaniskandar](https://github.com/ivaniskandar)) ([`d8b9a9f`](https://github.com/mihonapp/mihon/commit/d8b9a9f593911569ff2bceb49b4f020978d0d2e1))
- Issues with shizuku in a multi user setup ([@Redjard](https://github.com/Redjard)) ([#494](https://github.com/mihonapp/mihon/pull/494))
- Fix reader page image not being decoded until it's visible ([@FooIbar](https://github.com/FooIbar)) ([#563](https://github.com/mihonapp/mihon/pull/563))
- Reader chapter progress slider visuals ([@FooIbar](https://github.com/FooIbar)) ([#674](https://github.com/mihonapp/mihon/pull/674))
- Extension being marked as not installed instead of untrusted after updating with private installer ([@AntsyLich](https://github.com/AntsyLich)) ([`2114514`](https://github.com/mihonapp/mihon/commit/21145144cdf550aa775047603e06e261951ebc42))
- Extension update counter not updating due to extension being marked as untrusted ([@AntsyLich](https://github.com/AntsyLich)) ([`2114514`](https://github.com/mihonapp/mihon/commit/21145144cdf550aa775047603e06e261951ebc42))
- `Key "extension-XXX-YYY" was already used` crash ([@AntsyLich](https://github.com/AntsyLich)) ([`2114514`](https://github.com/mihonapp/mihon/commit/21145144cdf550aa775047603e06e261951ebc42))
- Navigation layout tap zones shifting after zooming out in webtoon readers ([@FooIbar](https://github.com/FooIbar)) ([#767](https://github.com/mihonapp/mihon/pull/767))
- Some extension not loading due to missing classes ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#783](https://github.com/mihonapp/mihon/pull/783))
- Theme colors in accordance to upstream changes ([@CrepeTF](https://github.com/CrepeTF), [@AntsyLich](https://github.com/AntsyLich)) ([#766](https://github.com/mihonapp/mihon/pull/766), [#963](https://github.com/mihonapp/mihon/pull/963), [#976](https://github.com/mihonapp/mihon/pull/976), [9a34ace](https://github.com/mihonapp/mihon/commit/9a34ace09c66274e6c2b3f9446058a0fa99d4bd0))
- Crash when requesting folder access on non-conforming devices ([@mainrs](https://github.com/mainrs)) ([#726](https://github.com/mihonapp/mihon/pull/726))
- Fix unexpected skips in strong skipping mode ([@FooIbar](https://github.com/FooIbar)) ([#940](https://github.com/mihonapp/mihon/pull/940))
- Bugged color for Date/Scanlator in chapter list for read chapters ([@ivaniskandar](https://github.com/ivaniskandar)) ([`15d9992`](https://github.com/mihonapp/mihon/commit/15d999229fcce865001d5fa77d0163e6e80e38db))
- Categories having same `order` after restoring backup ([@Cologler](https://github.com/Cologler)) ([`119bcbf`](https://github.com/mihonapp/mihon/commit/119bcbf8ed2415664922ea77fadf0da1165d1732))
- Filter by "Tracking" temporarily stuck after signing out of tracker ([@AntsyLich](https://github.com/AntsyLich)) ([#987](https://github.com/mihonapp/mihon/pull/987))
  - Fix login prompts despite being logged in to trackers in Manga screen ([@AntsyLich](https://github.com/AntsyLich)) ([`cbcd8bd`](https://github.com/mihonapp/mihon/commit/cbcd8bd6682023f728568f2b44da26124618aed7))
- JXL image downloading and loading ([@FooIbar](https://github.com/FooIbar)) ([#993](https://github.com/mihonapp/mihon/pull/993))
- Crash when using `%` in category name ([@Animeboynz](https://github.com/Animeboynz), [@FooIbar](https://github.com/FooIbar)) ([#1030](https://github.com/mihonapp/mihon/pull/1030))
- Fix item disappearing when fast scrolling ([@cuong-tran](https://github.com/cuong-tran)) ([#1035](https://github.com/mihonapp/mihon/pull/1035))
- Library is backed up while being disabled ([@AntsyLich](https://github.com/AntsyLich)) ([`56fb4f6`](https://github.com/mihonapp/mihon/commit/56fb4f62a152e87a71892aa68c78cac51a2c8596))
- Crash on list with only sticky header ([@cuong-tran](https://github.com/cuong-tran)) ([#1083](https://github.com/mihonapp/mihon/pull/1083))
- Crash when trying to clear cookies of some source ([@FooIbar](https://github.com/FooIbar)) ([#1084](https://github.com/mihonapp/mihon/pull/1084))
- MAL search results not showing start dates ([@MajorTanya](https://github.com/MajorTanya)) ([#1098](https://github.com/mihonapp/mihon/pull/1098))
- Android SDK 35 API collision ([@AntsyLich](https://github.com/AntsyLich)) ([`fdb9617`](https://github.com/mihonapp/mihon/commit/fdb96179c6373eb0a8e7d6daea671a315d5ce5f0))
- Manga next update calculation when considering custom fetch interval ([@cuong-tran](https://github.com/cuong-tran)) ([#1206](https://github.com/mihonapp/mihon/pull/1206))
- WheelPicker Manual Input ([@Animeboynz](https://github.com/Animeboynz)) ([#1209](https://github.com/mihonapp/mihon/pull/1209))
- EnhancedTracker not auto binding when adding manga to library ([@brewkunz](https://github.com/brewkunz)) ([#1298](https://github.com/mihonapp/mihon/pull/1298))
- Step count in settings slider ([@abdurisaq](https://github.com/abdurisaq)) ([#1356](https://github.com/mihonapp/mihon/pull/1356))
- Freezing in some screens due to blocking call ([@cuong-tran](https://github.com/cuong-tran)) ([#1364](https://github.com/mihonapp/mihon/pull/1364))
- Crash when removing non-existent tracked entry from tracker ([@cuong-tran](https://github.com/cuong-tran)) ([#1380](https://github.com/mihonapp/mihon/pull/1380))

### Other
- Code cleanup
  - Minor refactor of theming when expressions ([@MajorTanya](https://github.com/MajorTanya)) ([#396](https://github.com/mihonapp/mihon/pull/396))
  - Inside `WorkerInfoScreen` ([@AntsyLich](https://github.com/AntsyLich)) ([`5aec8f8`](https://github.com/mihonapp/mihon/commit/5aec8f8018236a38106483da08f9cbc28261ac9b))
  - Inside `ChapterDownloadIndicator`, `MangaChapterListItem` ([@AntsyLich](https://github.com/AntsyLich)) ([`b7e091d`](https://github.com/mihonapp/mihon/commit/b7e091d5d039e00cababc7daf555280df6cf9c03))
  - MangaCoverFetcher ([@ivaniskandar](https://github.com/ivaniskandar)) ([`1365695`](https://github.com/mihonapp/mihon/commit/13656959ae0606736f6ca9eb62699dc23e467c2f))
- Cleanup `LibraryScreenModel` `LibraryMap.applySort` and some more ([@AntsyLich](https://github.com/AntsyLich)) ([`2beb89d`](https://github.com/mihonapp/mihon/commit/2beb89d53163a6d288f8acdebe0f5d26fea8ab3e))
- Address `overridePendingTransition` deprecation ([@MajorTanya](https://github.com/MajorTanya)) ([#410](https://github.com/mihonapp/mihon/pull/410))
- Prioritize extension classes and files over app ([@beer-psi](https://github.com/beer-psi)) ([#433](https://github.com/mihonapp/mihon/pull/433))
- Use compose pager implementation ([@ivaniskandar](https://github.com/ivaniskandar)) ([`84984ef`](https://github.com/mihonapp/mihon/commit/84984ef7e1d7242924120cd2f171cb9dd75bc916))
- Switch to coil3 from coil2 ([@ivaniskandar](https://github.com/ivaniskandar)) ([`f72b6e4`](https://github.com/mihonapp/mihon/commit/f72b6e4d7c1f2f93d705402e4d80c94160bef54d))
  - Fix GIF not playing ([@jobobby04](https://github.com/jobobby04)) ([`59bedb3`](https://github.com/mihonapp/mihon/commit/59bedb33ff59ad5db1df2e93567a2266fb63eacc))
- Accommodate db for sync support ([@kaiserbh](https://github.com/kaiserbh)) ([#450](https://github.com/mihonapp/mihon/pull/450))
- Fix webtoon last visible item position calculation ([@FooIbar](https://github.com/FooIbar)) ([#562](https://github.com/mihonapp/mihon/pull/562))
- Migrate from `com.google.accompanist:accompanist-webview` to `io.github.kevinnzou:compose-webview` ([@sirlag](https://github.com/sirlag)) ([#569](https://github.com/mihonapp/mihon/pull/569))
- Rewrite migrations ([@ghostbear](https://github.com/ghostbear)) ([#577](https://github.com/mihonapp/mihon/pull/577))
  - Further improve migration ([@ghostbear](https://github.com/ghostbear)) ([#588](https://github.com/mihonapp/mihon/pull/588))
  - Fix migrations not running ([@ghostbear](https://github.com/ghostbear)) ([#604](https://github.com/mihonapp/mihon/pull/604))
  - Fix MigratorTest after updating to Kotlin 2 ([@cuong-tran](https://github.com/cuong-tran)) ([#896](https://github.com/mihonapp/mihon/pull/896))
  - Add MigratorTest to build script ([@cuong-tran](https://github.com/cuong-tran)) ([#896](https://github.com/mihonapp/mihon/pull/896))
  - Fix UI freeze after migration ([@AntsyLich](https://github.com/AntsyLich)) ([`3f1d28c`](https://github.com/mihonapp/mihon/commit/3f1d28c3833e6b868152149ed02b3fb8c54eccef))
  - Fix some migrations never running ([@MajorTanya](https://github.com/MajorTanya), [@AntsyLich](https://github.com/AntsyLich)) ([#1030](https://github.com/mihonapp/mihon/pull/1030))
- Add ProGuard rule to keep `mihon` namespace classes ([@MajorTanya](https://github.com/MajorTanya)) ([#605](https://github.com/mihonapp/mihon/pull/605))
- Use gradle plugins to share build configuration instead of subprojects ([@AntsyLich](https://github.com/AntsyLich)) ([`e448e40`](https://github.com/mihonapp/mihon/commit/e448e40406e8d9916120a278e42829a6f1b25a7a))
- Remove dependency on compose material 2 components ([@AntsyLich](https://github.com/AntsyLich)) ([`fb94230`](https://github.com/mihonapp/mihon/commit/fb9423028eb017c110cb805f2d0601e5b02e50f9))
- Upload PR build artifacts to GitHub ([@FooIbar](https://github.com/FooIbar)) ([#941](https://github.com/mihonapp/mihon/pull/941))
- Refactor archive support with libarchive ([@FooIbar](https://github.com/FooIbar)) ([#949](https://github.com/mihonapp/mihon/pull/949))
  - Add safeguard to prevent ArchiveInputStream from being closed twice ([@null2264](https://github.com/null2264)) ([#967](https://github.com/mihonapp/mihon/pull/967))
  - Move archive related code to :core:archive ([@AntsyLich](https://github.com/AntsyLich)) ([`bd7b354`](https://github.com/mihonapp/mihon/commit/bd7b35419861df6d426d6ec0a188391910d0f615))
- Replace detekt with ktlint via spotless ([@AntsyLich](https://github.com/AntsyLich)) ([#1130](https://github.com/mihonapp/mihon/pull/1130), [#1136](https://github.com/mihonapp/mihon/pull/1136), [#1138](https://github.com/mihonapp/mihon/pull/1138))
  - Refrain from running spotless on weblate files ([@AntsyLich](https://github.com/AntsyLich)) ([`32d2c2a`](https://github.com/mihonapp/mihon/commit/32d2c2ac1bc224cbda2f09a4023d7d120ea0e954))
- Use feature flags in compose compiler plugin ([@AntsyLich](https://github.com/AntsyLich)) ([`8f9a325`](https://github.com/mihonapp/mihon/commit/8f9a325895bb7b94c2ec92dd969094fc30b3b5e2))
- PagerPageHolder: lazy init loading indicator ([@AntsyLich](https://github.com/AntsyLich), [@ivaniskandar](https://github.com/ivaniskandar)) ([`a45eb5e`](https://github.com/mihonapp/mihon/commit/a45eb5e5288159dbbbbb5f92140ce0dd32a8f3ab))
- Collect MangaScreen state with lifecycle ([@AntsyLich](https://github.com/AntsyLich), [@ivaniskandar](https://github.com/ivaniskandar)) ([`03eb756`](https://github.com/mihonapp/mihon/commit/03eb756ecba0692d88d3a76254afc4c157fa225b))
- Add stable marker to Manga data class ([@AntsyLich](https://github.com/AntsyLich), [@ivaniskandar](https://github.com/ivaniskandar)) ([`03eb756`](https://github.com/mihonapp/mihon/commit/03eb756ecba0692d88d3a76254afc4c157fa225b))
- Use DTOs to parse tracking API responses ([@MajorTanya](https://github.com/MajorTanya)) ([#1103](https://github.com/mihonapp/mihon/pull/1103))
  - Fix Kitsu ratingTwenty being typed as String ([@MajorTanya](https://github.com/MajorTanya)) ([#1191](https://github.com/mihonapp/mihon/pull/1191))
  - Fix Kitsu `synopsis` nullability ([@MajorTanya](https://github.com/MajorTanya)) ([#1233](https://github.com/mihonapp/mihon/pull/1233))
  - Fix AniList `ALSearchItem.status` nullibility ([@Secozzi](https://github.com/Secozzi)) ([#1297](https://github.com/mihonapp/mihon/pull/1297))
- Migrate some classpaths to gradle plugins ([@AntsyLich](https://github.com/AntsyLich)) ([`fc1c804`](https://github.com/mihonapp/mihon/commit/fc1c804bfda1d76c0399bbb6214e75b3def951cc))
- Add crashlytics to standard builds ([@AntsyLich](https://github.com/AntsyLich)) ([`3c611b9`](https://github.com/mihonapp/mihon/commit/3c611b95fb79e5ac972019b76c7b24f46a3087fd))
- Switch to stable compose ([@AntsyLich](https://github.com/AntsyLich)) ([`2baffa6`](https://github.com/mihonapp/mihon/commit/2baffa62cade1abd978d5fd03151b47fc87fd31e))
- Switch from inorichi injekt to kohesive Injekt ([@AntsyLich](https://github.com/AntsyLich)) ([#1205](https://github.com/mihonapp/mihon/pull/1205))
  - Use custom injekt register with inorichi patch ([@AntsyLich](https://github.com/AntsyLich)) ([`83fd474`](https://github.com/mihonapp/mihon/commit/83fd4746eda1b99f35292b0c2211e606a421b3eb))
- Use TextFieldState in BasicTextField where applicable (p) ([#1201](https://github.com/mihonapp/mihon/pull/1201))
- Bump NDK version ([@AntsyLich](https://github.com/AntsyLich)) ([#1203](https://github.com/mihonapp/mihon/pull/1203))
- Move firebase permission removal to standard flavor ([@AntsyLich](https://github.com/AntsyLich)) ([`be671b4`](https://github.com/mihonapp/mihon/commit/be671b42cefd70180644e01bb065a18cb7701bf9))
- Adjust distinct checker in WidgetManager and run on default dispatcher (p) ([`9b8ab6a`](https://github.com/mihonapp/mihon/commit/9b8ab6acc25a5f99c9c5eebf9cc250975931c57c))
- Update resources exclusion rules (p) ([`481cfed`](https://github.com/mihonapp/mihon/commit/481cfedf08576cecfbb35616837bd8f627d8f959))
- Bump compile sdk to 35 (p) ([`37419cd`](https://github.com/mihonapp/mihon/commit/37419cdc26c2b5c4f8583fc2ba439b08fab42856))
- ChapterNavigator: dispatch page change only when needed (p) ([`f84d9a0`](https://github.com/mihonapp/mihon/commit/f84d9a08b4af768b1e9920c43cc445c86f5427fc))
- Remove usage of deprecated accompanist SystemUiController ([@AntsyLich](https://github.com/AntsyLich)) ([`2ba3f06`](https://github.com/mihonapp/mihon/commit/2ba3f0612c08c7021fed2f6d96cd538da2f34a13))
- Run PR check when base strings are changed ([@AntsyLich](https://github.com/AntsyLich)) ([`4051f18`](https://github.com/mihonapp/mihon/commit/4051f180a2e36e8a2cde6c55f0bea7952fdc4704))
  - Fix PR build check ([@AntsyLich](https://github.com/AntsyLich)) ([`9503082`](https://github.com/mihonapp/mihon/commit/9503082d44b5bd868ee1bfc42741dc978d1d9047))
- Cleanup .gitignore files ([@AntsyLich](https://github.com/AntsyLich)) ([`afa5002`](https://github.com/mihonapp/mihon/commit/afa50029882655af8d5eea40aed7644fce4564d8))
- Pass uncaught exception to default handler in GlobalExceptionHandler (so it's reported to crashlytics) ([@AntsyLich](https://github.com/AntsyLich)) ([`f3a2f56`](https://github.com/mihonapp/mihon/commit/f3a2f566c8a09ab862758ae69b43da2a2cd8f1db))

## [v0.16.5] - 2024-04-09
### Added
- Relative date for up to a week in the future ([@sirlag](https://github.com/sirlag)) ([#415](https://github.com/mihonapp/mihon/pull/415))
- Advance setting to install custom color profiles ([@wwww-wwww](https://github.com/wwww-wwww)) ([#523](https://github.com/mihonapp/mihon/pull/523))

### Changed
- Permanently enable 32-bit color mode ([@wwww-wwww](https://github.com/wwww-wwww)) ([#523](https://github.com/mihonapp/mihon/pull/523))

### Fixed
- Wrong dates in Updates and History tab due to time zone issues ([@sirlag](https://github.com/sirlag)) ([#402](https://github.com/mihonapp/mihon/pull/402))
  - Fix extra date header introduced by parent PR ([@sirlag](https://github.com/sirlag)) ([#415](https://github.com/mihonapp/mihon/pull/415))
  - Fix build time in about screen displayed in UTC ([@AntsyLich](https://github.com/AntsyLich)) ([`aed53d3`](https://github.com/mihonapp/mihon/commit/aed53d3bdc85ce0e899fbb90b9f9cad0f1b86480))
- App infinitely retries tracker update instead of failing after 3 tries ([@MajorTanya](https://github.com/MajorTanya)) ([#411](https://github.com/mihonapp/mihon/pull/411))
- Crash on Pixel devices (was introduced due to compose update) ([@AntsyLich](https://github.com/AntsyLich)) ([`ab06720`](https://github.com/mihonapp/mihon/commit/ab067209661eceefc04c65f6bdbfcaa8a1264651))
- Crash when opening some heif/heic images ([@az4521](https://github.com/az4521)) ([#466](https://github.com/mihonapp/mihon/pull/466))
- Crash when putting app in background while track date selection dialog is open ([@ivaniskandar](https://github.com/ivaniskandar)) ([`c348fac`](https://github.com/mihonapp/mihon/commit/c348fac78fac479fb123bd617c01c78b9ca851d5))
- Dates for saved images not following the specification (fixes date issue mainly on Samsung devices) ([@MajorTanya](https://github.com/MajorTanya)) ([#552](https://github.com/mihonapp/mihon/pull/552))
- Colors getting distorted when opening CMYK jpeg images ([@wwww-wwww](https://github.com/wwww-wwww)) ([#523](https://github.com/mihonapp/mihon/pull/523))

## [v0.16.4] - 2024-02-27
### Changed
- Don't include custom user agent for MAL (circumvents MAL block) ([@AntsyLich](https://github.com/AntsyLich)) ([`085ad8d`](https://github.com/mihonapp/mihon/commit/085ad8d44637c375a8ed24aba3a6f75f5b0cc9ee))

## [v0.16.3] - 2024-01-30
### Added
- Copy extension debug info when clicking logo or name in the extension details screen ([@MajorTanya](https://github.com/MajorTanya)) ([#271](https://github.com/mihonapp/mihon/pull/271))

### Changed
- Hide display cutoff setting in reader settings sheet if fullscreen is disabled ([@Riztard](https://github.com/Riztard)) ([#241](https://github.com/mihonapp/mihon/pull/241))
- Library update error filename to `mihon_update_errors.txt` from `tachiyomi_update_errors.txt` ([@mjishnu](https://github.com/mjishnu)) ([#253](https://github.com/mihonapp/mihon/pull/253))

### Fixed
- Bottom sheet UI issues on non-tablet devices ([@theolm](https://github.com/theolm)) ([#182](https://github.com/mihonapp/mihon/pull/182))
- Crash when switching screen while a list is scrolling ([@theolm](https://github.com/theolm)) ([#272](https://github.com/mihonapp/mihon/pull/272))
- Newly installed extensions not being recognized by Mihon ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#275](https://github.com/mihonapp/mihon/pull/275))
- Failing to refresh MAL token being inferred as token expiration ([@AntsyLich](https://github.com/AntsyLich)) ([`0f4de03`](https://github.com/mihonapp/mihon/commit/0f4de03d7a77b52490dc9a95e96a308b93b26e4f))

### Other
- Add `detekt` (kotlin code analyzer) to the project ([@theolm](https://github.com/theolm)) ([#216](https://github.com/mihonapp/mihon/pull/216))

## [v0.16.2] - 2024-01-28
### Changed
- Backup now contains scanlator filter of a series ([@jobobby04](https://github.com/jobobby04)) ([#166](https://github.com/mihonapp/mihon/pull/166))
- App icon scaling ([@AntsyLich](https://github.com/AntsyLich)) ([`26815c7`](https://github.com/mihonapp/mihon/commit/26815c7356111394665467c1e81255ac9ee33c1a))
- Tracker OAuth client to Mihon's (fixes login issue for Shikimori tracker) ([@AntsyLich](https://github.com/AntsyLich)) ([`e3f33e2`](https://github.com/mihonapp/mihon/commit/e3f33e24f5e928ac8a85d1f500fd42d4715fc6b5))
- Tracker user agents ([@AntsyLich](https://github.com/AntsyLich), [@kitsumed](https://github.com/kitsumed)) ([`e3f33e2`](https://github.com/mihonapp/mihon/commit/e3f33e24f5e928ac8a85d1f500fd42d4715fc6b5))
- Crash log filename to `mihon_crash_logs.txt` from `tachiyomi_crash_logs.txt` ([@MajorTanya](https://github.com/MajorTanya)) ([#234](https://github.com/mihonapp/mihon/pull/234))
- Don't try to refresh MAL token after refresh token expires ([@AntsyLich](https://github.com/AntsyLich)) ([`32188f9`](https://github.com/mihonapp/mihon/commit/32188f9f65009a18250674ef1bd6e57d351c1fba))

### Fixed
- "Flash screen on page change" making the screen full black ([@AntsyLich](https://github.com/AntsyLich)) ([`38d6ab8`](https://github.com/mihonapp/mihon/commit/38d6ab80ce868707829dbc81de4170afe3c2f2a5))
- Faulty MangaUpdates score in database ([@AntsyLich](https://github.com/AntsyLich)) ([`a024218`](https://github.com/mihonapp/mihon/commit/a024218410953a389b8af4880fa7ae6cc30124a2))
- Updating extension not reflecting correctly ([@AntsyLich](https://github.com/AntsyLich)) ([`cb06898`](https://github.com/mihonapp/mihon/commit/cb068984303f811692531bf6f14902ae118d8ac7))
- Inconsistent button height in "Data and storage" for some languages ([@theolm](https://github.com/theolm)) ([#202](https://github.com/mihonapp/mihon/pull/202))
- Chapter not being marked as read locally when refreshing Enhanced Trackers ([@Secozzi](https://github.com/Secozzi)) ([#219](https://github.com/mihonapp/mihon/pull/219))

### Other
- Make `last_modified_at` field in database be `0` on insert ([@kaiserbh](https://github.com/kaiserbh)) ([#113](https://github.com/mihonapp/mihon/pull/113))
- Remove usage of `.not()` where possible in code ([@AntsyLich](https://github.com/AntsyLich)) ([`3940740`](https://github.com/mihonapp/mihon/commit/39407407f282dbb7fa972b12053c26b3e3bd66d8))
- Use type-safe project accessors ([@theolm](https://github.com/theolm)) ([#194](https://github.com/mihonapp/mihon/pull/194))
- Legacy tracker model properties now has the same type as the domain ones ([@AntsyLich](https://github.com/AntsyLich)) ([#245](https://github.com/mihonapp/mihon/pull/245))

## [v0.16.1] - 2024-01-18
### Changed
- Branding to Mihon (for references we missed) ([@AntsyLich](https://github.com/AntsyLich)) ([`6539406`](https://github.com/mihonapp/mihon/commit/653940613d661eb371aab3b3c3a8181e4e308c43))
- Preview builds are now called Beta builds ([@AntsyLich](https://github.com/AntsyLich)) ([`3c3a1cd`](https://github.com/mihonapp/mihon/commit/3c3a1cd448ab1f653ddd12b2afe0cba38968d1b9))

### Fixed
- App icon not following the [specification](https://developer.android.com/develop/ui/views/launch/icon_design_adaptive) ([@AntsyLich](https://github.com/AntsyLich)) ([`1849715`](https://github.com/mihonapp/mihon/commit/18497154183356bb0d469b27827f9f7d6b7a3130))
- MangaUpdates default score being set to -1.0 ([@AntsyLich](https://github.com/AntsyLich)) ([`99fd273`](https://github.com/mihonapp/mihon/commit/99fd2731f5d9d374700e89fa67d4d5bf611bbafa))

## [v0.16.0] - 2024-01-16
### Changed
- Branding to Mihon ([@AntsyLich](https://github.com/AntsyLich))
- Minimum supported Android version to 8 ([@AntsyLich](https://github.com/AntsyLich)) ([`dfb3091`](https://github.com/mihonapp/mihon/commit/dfb3091e380dda3e9bfb64bf5c9a685cf3a03d0e))

[unreleased]: https://github.com/mihonapp/mihon/compare/v0.20.0...main
[v0.20.0]: https://github.com/mihonapp/mihon/compare/v0.19.9...v0.20.0
[v0.19.9]: https://github.com/mihonapp/mihon/compare/v0.19.8...v0.19.9
[v0.19.8]: https://github.com/mihonapp/mihon/compare/v0.19.7...v0.19.8
[v0.19.7]: https://github.com/mihonapp/mihon/compare/v0.19.6...v0.19.7
[v0.19.6]: https://github.com/mihonapp/mihon/compare/v0.19.5...v0.19.6
[v0.19.5]: https://github.com/mihonapp/mihon/compare/v0.19.4...v0.19.5
[v0.19.4]: https://github.com/mihonapp/mihon/compare/v0.19.3...v0.19.4
[v0.19.3]: https://github.com/mihonapp/mihon/compare/v0.19.2...v0.19.3
[v0.19.2]: https://github.com/mihonapp/mihon/compare/v0.19.1...v0.19.2
[v0.19.1]: https://github.com/mihonapp/mihon/compare/v0.19.0...v0.19.1
[v0.19.0]: https://github.com/mihonapp/mihon/compare/v0.18.0...v0.19.0
[v0.18.0]: https://github.com/mihonapp/mihon/compare/v0.17.1...v0.18.0
[v0.17.1]: https://github.com/mihonapp/mihon/compare/v0.17.0...v0.17.1
[v0.17.0]: https://github.com/mihonapp/mihon/compare/v0.16.5...v0.17.0
[v0.16.5]: https://github.com/mihonapp/mihon/compare/v0.16.4...v0.16.5
[v0.16.4]: https://github.com/mihonapp/mihon/compare/v0.16.3...v0.16.4
[v0.16.3]: https://github.com/mihonapp/mihon/compare/v0.16.2...v0.16.3
[v0.16.2]: https://github.com/mihonapp/mihon/compare/v0.16.1...v0.16.2
[v0.16.1]: https://github.com/mihonapp/mihon/compare/v0.16.0...v0.16.1
[v0.16.0]: https://github.com/mihonapp/mihon/compare/a9c7cbf...v0.16.0
