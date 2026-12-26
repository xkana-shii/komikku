# Komikku sync ledger

Commits in `komikku/master` missing from `main` (2026-12-26). Statuses come from automated matching, not a line-by-line review.
Do not merge the history (`git merge -s ours komikku/master`) until every TO PORT / TO REVIEW row is settled.

- present: 78
- TO PORT: 34
- tooling/docs only: 28
- likely present: 26
- TO REVIEW: 25
- dependency bump: 14

| Commit | Status | Subject |
|---|---|---|
| a1166f3c23 | likely present (100% of added lines) | feat(smart-update): Allow custom smart-update intervals in all build types (#1656) |
| 290267dd4c | present (same pick, title or patch) | Fix LANraragi metadata failing to parse on newer servers |
| 032a40e7a0 | present (same pick, title or patch) | fix(cover): Fix cover fetch crash from concurrent reads of the network stream and harden cover metadata extraction (#1627) |
| adf2f6fb95 | present (same pick, title or patch) | feat(mangadex): auto-renew authentication without browser re-login (#1666) |
| 5d890f773f | present (same pick, title or patch) | fix(mangadex): send a non-browser User-Agent to avoid MangaDex's bot challenge (#1984) |
| 47cc1314c3 | present (same pick, title or patch) | fix(mangadex): stop a similarmanga 404 from breaking Similar titles (#1985) |
| 16aaa4b598 | present (same pick, title or patch) | fix(mangadex): keep covers when syncing MangaDex follows to the library (#1986) |
| e2407d1363 | present (same pick, title or patch) | fix(mangadex): stop syncing follows from re-downloading every cover (#1988) |
| ef7db639af | present (same pick, title or patch) | fix(cover): stop updates from overwriting the source cover URL with the custom one (#1987) |
| ba85053fa1 | present (same pick, title or patch) | fix(mangadex): stop syncing follows from logging a no-chapters error per new follow (#1990) |
| c13ed25141 | present (same pick, title or patch) | fix(mangadex): keep the login PKCE verifier across process death (#1991) |
| 5d3e2e23c9 | present (same pick, title or patch) | fix(myanimelist): keep the login PKCE verifier across process death (#1993) |
| 9cd0997bcf | present (same pick, title or patch) | fix(mangadex): send only the refresh grant's own fields when refreshing the token (#1997) |
| 920f28cb57 | TO REVIEW | chore(cherry-pick): Add cherry-pick skill and refresh the cherry-pick log (#1998) |
| 116f4b7040 | likely present (100% of added lines) | Ensure tachiyomix public API is not removed by R8 |
| 151f8a77e9 | TO PORT - conflicts, needs review against Mihon/SY | fix(source-api): Keep ResolvableSource, UriType and LoginSource.AuthSupport for extensions (#1999) |
| 3097c66e1b | TO PORT - conflicts, needs review against Mihon/SY | fix(history): Resume the top visible entry when double-tapping the History tab (#2000) |
| da411b870f | present (same pick, title or patch) | fix(history): Resume after the last-read chapter when chapter filters hide it (#2001) |
| ff5dd4a9e4 | present (same pick, title or patch) | fix(history): Resume from the first chapter when the last-read chapter is missing (#2003) |
| 1689aa3136 | present (same pick, title or patch) | fix(history): Resume from the first unread chapter when the last-read chapter is missing (#2005) |
| 0abd229c71 | present (same pick, title or patch) | fix(history): Resume from the latest E-Hentai version when the last-read chapter is missing (#2006) |
| 9dc8582247 | present (same pick, title or patch) | fix(history): Download ahead after a re-read chapter instead of from the first unread one (#2004) |
| a6979b714a | present (same pick, title or patch) | test(mangadex): cover the real MdList.logout() (#2007) |
| 084750b89b | present (same pick, title or patch) | feat(library): confirm before resetting info of selected entries (#2008) |
| 94fc13cd24 | present (same pick, title or patch) | Show the GitHub owner's avatar as the extension store icon (#2009) |
| 9860aef76b | present (same pick, title or patch) | feat(search): Make search fields' cursor and selection handles draggable (#2010) |
| a570cb8c7e | present (same pick, title or patch) | fix(search): Hide the soft keyboard after an IME search in the toolbar (#2011) |
| b226eea1c7 | TO PORT - conflicts, needs review against Mihon/SY | fix(reader): Keep chapter navigator clear of side navigation bar and cutout (#1660) |
| 3af18a1059 | present (same pick, title or patch) | fix(reader): Keep the E-Hentai utilities panel clear of side system bars (#2012) |
| 0ff5c7d099 | present (same pick, title or patch) | fix(source): Forward related mangas to delegated sources (#1975) |
| 6063c72f62 | tooling/docs only | chore(cherry-pick): Note pending upstream bug fixes and refine the cherry-pick skill |
| 7497e15d46 | TO PORT - conflicts, needs review against Mihon/SY | Fix infinite sync loops caused by metadata conflicts (jobobby04/TachiyomiSY#1594) |
| 3fbc05df51 | likely present (100% of added lines) | fix(sync): Carry the newer copy's notes and memo when restoring an existing manga |
| 97e5b471c6 | TO PORT - conflicts, needs review against Mihon/SY | fix(sync): Restore only what the sync settings include |
| 578a861506 | present (same pick, title or patch) | fix(sync): Keep library additions and removals made on the other device |
| f3154d890e | present (same pick, title or patch) | Fix app crash on startup on some Android TV |
| fb5ea5d07a | likely present (100% of added lines) | Fix WebView JavaScript dialogs popup after screen is closed (mihonapp/mihon#3041) |
| d3335d0944 | present (same pick, title or patch) | Improve WebView spoofing (mihonapp/mihon#3678) |
| b672f8028e | TO PORT - conflicts, needs review against Mihon/SY | Exit early in CloudflareInterceptor when cloudflare challenge is interactive (mihonapp/mihon#3842) |
| 87cb53a237 | TO PORT - conflicts, needs review against Mihon/SY | fix(r8): Keep the WebView JavaScript bridges |
| d67b3b39b5 | TO PORT - conflicts, needs review against Mihon/SY | Keep the app alive when a WebView renderer dies |
| f0fe8d5227 | present (same pick, title or patch) | fix(webview): Close the WebView screen only once when its renderer dies |
| 14c94f5cec | TO REVIEW (75% of added lines found) | Solve Cloudflare challenges of non-GET requests on the site's root |
| cd262d11d9 | TO REVIEW (79% of added lines found) | Fix concurrent Cloudflare challenges each opening a WebView |
| c0e91f4a99 | present (same pick, title or patch) | fix(cloudflare): Handle the fallback bridge's challenge events on the main thread |
| d86f93b9fe | present (same pick, title or patch) | fix(cloudflare): Don't solve a challenge again for requests queued behind a failed solve |
| 23d1bf7e2c | present (same pick, title or patch) | Fix WebView renderer being killed by sources setting an Origin header |
| 7558c97dba | present (same pick, title or patch) | fix(webview): Treat source header names case-insensitively in WebView |
| 0e9d5fe13b | likely present (100% of added lines) | Fix MAL error when list entries have partial dates (mihonapp/mihon#3573) |
| e132753820 | TO PORT - conflicts, needs review against Mihon/SY | Fixed entries being incorrectly marked as duplicates when tracked with some trackers (mihonapp/mihon#4008) |
| a933d47bea | likely present (100% of added lines) | Fix stored stub sources not loading and being rewritten on every reload |
| 481bfeb75a | likely present (100% of added lines) | Fix library range selection crash across categories |
| 17015ec32b | present (same pick, title or patch) | fix(selection): Keep long-press range selection in bounds after the list changes |
| ea178d79d1 | present (same pick, title or patch) | Fix tap navigation staying off after a cancelled button press (mihonapp/mihon#3655) |
| cbe9039802 | likely present (100% of added lines) | Fix startup crash on some Samsung Android 9 to 11 devices |
| 5f4d3f4564 | TO REVIEW (62% of added lines found) | Fix extension installer crash when cancelling off the main thread |
| d192e56614 | present (same pick, title or patch) | Update navigationevent to stop back gestures crashing closed screens |
| f06ddd2356 | TO PORT - conflicts, needs review against Mihon/SY | Fix tracker start date being shifted by the UTC offset (mihonapp/mihon#4049) |
| e6efa5cd63 | TO PORT - conflicts, needs review against Mihon/SY | Fix reading history being double counted |
| 2836e08ca7 | tooling/docs only | chore(cherry-pick): Keep fixes picked out of upstream order from being lost |
| cc7ab29f20 | tooling/docs only | chore(cherry-pick): Verify Komikku's own code before resolving conflicts over it |
| 3008d55077 | tooling/docs only | chore(cherry-pick): Advise on every review finding around a pick and fold only what corrects it |
| a222d3a220 | likely present (100% of added lines) | Show invalid filters from extensions instead of crashing |
| 72402008ea | likely present (100% of added lines) | Fail the install when nothing can confirm it instead of crashing |
| d52df8c6c2 | present (same pick, title or patch) | fix(extension): Close the install session on every failed confirmation and ignore stale session reports |
| df0bb4e5c3 | present (same pick, title or patch) | Fix downloads not being found for sources sharing a stored source's name |
| e7879d8219 | present (same pick, title or patch) | fix(download): Keep sources sharing a download folder linked after reading the disk cache |
| 57ad30cb4c | present (same pick, title or patch) | Keep the installed extension when replacing it fails |
| 624b289419 | TO PORT - conflicts, needs review against Mihon/SY | fix(reader): enforce split/double-pages exclusivity at toggle time (jobobby04/TachiyomiSY#1669) |
| 431a99525a | present (same pick, title or patch) | Only send source headers to the source in WebView |
| cbfe1756d5 | present (same pick, title or patch) | fix(webview): Compare the source host case-insensitively when sending headers |
| e171519daa | present (same pick, title or patch) | Keep page preview models for extensions (jobobby04/TachiyomiSY#1696) |
| 8dd0609e13 | present (same pick, title or patch) | Let R8 shrink and optimize app code |
| f69cd4d465 | likely present (100% of added lines) | Ensure R8 keeps methods called externally by Shizuku (mihonapp/mihon#3676) |
| 502b7a9363 | TO PORT - conflicts, needs review against Mihon/SY | fix(r8): Keep the delegated sources and EhBasedSource now that R8 shrinks app code |
| 10332ea315 | present (same pick, title or patch) | Fix extracting ComicInfo.xml files in local source (mihonapp/mihon#325) |
| 7e0b9f1d90 | present (same pick, title or patch) | Fix Shikimori URL (mihonapp/mihon#3497) |
| 2d8465ea63 | tooling/docs only | chore(cherry-pick): Mark reviewed upstream commits in the cherry-pick log |
| 8c67a3414f | TO REVIEW | docs: Track known unfixed issues in ISSUES.md |
| b8e066eca2 | tooling/docs only | chore(cherry-pick): Split find_rewriters.py's main function into helpers |
| 8ff6703d2f | TO REVIEW | chore(skills): Add a pull-request skill to open a PR and see it through review |
| d840a53c6e | present (same pick, title or patch) | Translations update from Hosted Weblate (#2016) |
| eb62037938 | present (same pick, title or patch) | Translations update from Hosted Weblate (mihonapp/mihon#3563) |
| f2f8683fbf | present (same pick, title or patch) | Translations update from Hosted Weblate (mihonapp/mihon#3677) |
| 2adfdc4f0d | present (same pick, title or patch) | Translations update from Hosted Weblate (mihonapp/mihon#3701) |
| b806417e73 | present (same pick, title or patch) | Translations update from Hosted Weblate (mihonapp/mihon#3938) |
| f87249014a | present (same pick, title or patch) | Translations update from Hosted Weblate (mihonapp/mihon#3950) |
| aecf312283 | present (same pick, title or patch) | Translations update from Hosted Weblate (mihonapp/mihon#3972) |
| 2f192de632 | present (same pick, title or patch) | Translations update from Hosted Weblate (mihonapp/mihon#3987) |
| c5dbeac07c | present (same pick, title or patch) | Translations update from Hosted Weblate (mihonapp/mihon#4095) |
| 4c3e889b3a | present (same pick, title or patch) | Translations update from Hosted Weblate (mihonapp/mihon#4135) |
| 10bab9c987 | present (same pick, title or patch) | Translations update from Hosted Weblate (jobobby04/TachiyomiSY#1620) |
| 967931595d | present (same pick, title or patch) | Translations update from Hosted Weblate (jobobby04/TachiyomiSY#1677) |
| afdbbcf9b4 | present (same pick, title or patch) | Translations update from Hosted Weblate (jobobby04/TachiyomiSY#1684) |
| 9efa981604 | tooling/docs only | chore(cherry-pick): Mark the picked Weblate translation updates in the cherry-pick log |
| 6ea5da7b5d | tooling/docs only | chore(deps): update github actions (#1925) |
| a43293a5e1 | dependency bump - compare versions | fix(deps): update dependency io.kotest:kotest-assertions-core to v6.2.7 (#1779) |
| 80233e3454 | dependency bump - compare versions | fix(deps): update dependency com.google.apis:google-api-services-drive to v3-rev20261106-2.9.2 (#1926) |
| 0a30cf2317 | present (same pick, title or patch) | fix(library-update): unblock library update stuck at 0% on Android 8 (TransactionTooLargeException) (#1953) |
| 15610e67e4 | present (same pick, title or patch) | Bump version |
| bb9480a9c1 | tooling/docs only | feat(cherrypick-log): check SY copies against their mihon originals before marking them O |
| 7fc1cb03a4 | tooling/docs only | chore(cherry-pick): Review and mark rows in the cherry-pick log |
| d50d6142c0 | tooling/docs only | feat(cherrypick-log): stop keeping SY copies next to settled mihon commits |
| c665c0e377 | tooling/docs only | chore(cherry-pick): Refresh & Reorder the cherry-pick log |
| 777e32622c | tooling/docs only | chore(cherry-pick): Refresh the cherry-pick log |
| 9eedc71cef | tooling/docs only | feat(cherrypick-log): place SY-only commits below the nearest newer SY copy, or by date |
| 164c92154f | tooling/docs only | chore(cherry-pick): Reorder the cherry-pick log |
| 1cfdc05649 | tooling/docs only | chore(cherry-pick): Mark lint, spotless and detekt upstream commits in the cherry-pick log |
| 6a42c989c2 | tooling/docs only | chore(cherry-pick): Mark upstream commits that cancel each other out as skipped in the cherry-pick log |
| f970740482 | tooling/docs only | chore(cherry-pick): Mark the remaining won't-pick upstream commits as skipped in the cherry-pick log |
| 9b29ed287f | TO REVIEW | chore(cherry-pick): Review and mark the remaining rows in the cherry-pick log |
| 39266fe04f | tooling/docs only | feat(cherry-pick): Move the pick's log rows and recount the summary in the pick commit |
| f688c2278f | tooling/docs only | fix(cherrypick-log): Compare squashes by their net change, count version lines as code outside build files, and recount only the main table |
| 290efe1bc9 | tooling/docs only | feat(skills): Show the cherry-pick skills' arguments in chat suggestions and explain each option |
| f7232ce71b | tooling/docs only | fix(cherry-pick): Keep touched rows out of the gone section, zero emptied summary rows, and check copies only on mark --status O |
| 0849965161 | likely present (100% of added lines) | Keep listing local chapters when one archive can't be read (mihonapp/mihon#3997) |
| 5e880dc5e6 | likely present (100% of added lines) | fix(local-source): skip unreadable archives when copying ComicInfo and close ComicInfo.cbm readers |
| 46e6a0e9c9 | present (same pick, title or patch) | Update Compose |
| fce1c60909 | present (same pick, title or patch) | Remove legacy settings sheet |
| 43ef0b09fc | likely present (100% of added lines) | Don't use animateItem's fade-in/fade-out in SourceFeedList |
| dde34a9cf2 | present (same pick, title or patch) | Use upstream's labels for the WebView overflow item and rotation button |
| 6c45cee4cf | tooling/docs only | Tweak build and release actions (mihonapp/mihon#2367) |
| eb2086acac | present (same pick, title or patch) | Optimize imports |
| 0e38414b85 | TO PORT - conflicts, needs review against Mihon/SY | Remove migrate button from merged manga |
| dea3d5bae9 | TO PORT - conflicts, needs review against Mihon/SY | Make retry in reader redownload image (mihonapp/mihon#3089) |
| 6b5e905755 | TO PORT - conflicts, needs review against Mihon/SY | fix(reader): Redownload the image on instant retry, one load per page at a time |
| e1622b99af | TO PORT - conflicts, needs review against Mihon/SY | fix(reader): Load a retried page only through its retry, also with instant retry off |
| 71bf108103 | present (same pick, title or patch) | Fix delegated sources not saving metadata |
| e5d124f46b | TO PORT - conflicts, needs review against Mihon/SY | fix(delegated): Ignore what the extension returns without being asked |
| 174d273c4e | TO PORT - conflicts, needs review against Mihon/SY | fix(mangadex): Update details and chapters through the delegated source's flags |
| 381257f1f3 | present (same pick, title or patch) | fix(ehentai): Restore the getMangaUpdate override from SY |
| fe290d8187 | TO PORT - conflicts, needs review against Mihon/SY | fix(reader): Load pages when reader threads is set to 0 |
| f5707cdc88 | tooling/docs only | fix(cherrypick-log): Place SY-only commits by date after a settled copy instead of under it |
| 486007e349 | tooling/docs only | chore(cherrypick-log): Reorder the log with SY-only commits placed by date after settled copies |
| bc7efdd184 | tooling/docs only | fix(cherrypick-log): Don't match a revert with the commit it reverts |
| eed6e21532 | tooling/docs only | chore(cherrypick-log): Regenerate the log with reverts no longer paired with their originals |
| c8aa208df1 | TO REVIEW (52% of added lines found) | Replace preference getter functions with properties (mihonapp/mihon#3091) |
| a882e032ec | TO REVIEW (53% of added lines found) | refactor(preferences): Replace Komikku preference getter functions with properties (#2031) |
| 09569d23e8 | TO REVIEW (3% of added lines found) | Merge and cleanup version catalogs (mihonapp/mihon#3103) |
| 593094c5c7 | TO REVIEW (34% of added lines found) | Cleanup and rework build logic (mihonapp/mihon#3113) |
| 51ce20ba03 | TO REVIEW | fix(build): Generate the locales config only in :i18n |
| d25449dd79 | TO REVIEW (0% of added lines found) | Address Gradle warning about `Task.project` (mihonapp/mihon#3118) |
| dacdfa0386 | likely present (88% of added lines) | Refactor GenerateLocalesConfigTask to run when string files updates |
| b76f0a8bb6 | TO REVIEW (38% of added lines found) | Add `gradle.properties` to `build-logic` synced with root `gradle.properties` (mihonapp/mihon#3159) |
| 09dbcbb457 | likely present (100% of added lines) | Enable Gradle Tooling parallelism explicitly |
| 52e489d1a6 | TO REVIEW | Cherry-pick log: list co-authored Renovate commits and judge them by their versions (#2049) |
| 7499d64069 | tooling/docs only | chore(cherrypick-log): Review Renovate, empty and pre-2024 rows, and trim pre-2024 rows |
| ef838f3420 | TO PORT - conflicts, needs review against Mihon/SY | feat(updater): Update the app one version at a time (#2051) |
| 79c978898f | TO PORT - conflicts, needs review against Mihon/SY | Check for app and extension update on every cold start (mihonapp/mihon#3658) |
| 9b90c8e285 | TO PORT - conflicts, needs review against Mihon/SY | Don't recheck for updates on configuration change (mihonapp/mihon#3708) |
| 39995a4c3f | TO PORT - conflicts, needs review against Mihon/SY | fix(updater): Don't restart or repeat an update download on every cold start |
| 82d21b542f | TO PORT - conflicts, needs review against Mihon/SY | fix(updater): Delete the downloaded update APK once the app is replaced |
| cef457effa | TO PORT - conflicts, needs review against Mihon/SY | test(updater): Cover the update checks and the queued download check |
| 9b0601fc9a | likely present (91% of added lines) | Send Komga tracker requests through the Komga source (mihonapp/mihon#4314) |
| 53d2f1f1d1 | likely present (83% of added lines) | fix(delegated): Reach delegated extensions through the suspend API |
| be4903788e | present (same pick, title or patch) | fix(8muses): Follow the site's move from /comics to /porn |
| 6e6b0b1086 | likely present (100% of added lines) | fix(mangadex): Fix the Latest tab and drop the page handler's reflection |
| dba417818f | likely present (100% of added lines) | fix(source): Find out whether a source has related mangas without reflection |
| df4533dc4b | likely present (93% of added lines) | fix(mangadex): Read the extension's current preferences and languages |
| 9dee07d4bc | likely present (93% of added lines) | fix(lanraragi): Load tankoubon entries through the extension |
| a76134ee19 | TO PORT - conflicts, needs review against Mihon/SY | fix(komga): Find a merged entry's Komga source through its merged references |
| 75966120e7 | likely present (92% of added lines) | fix(mangadex): Follow the title setting in followed and similar titles |
| 542825d97e | likely present (83% of added lines) | refactor(source): Match delegated and tracker sources by source ID (#2057) |
| 3c8cbe7536 | TO PORT - conflicts, needs review against Mihon/SY | fix(source): Treat every Pururin source like the English one (#2058) |
| adffb803ca | likely present (96% of added lines) | fix(kavita): Don't crash or stay logged out when a Kavita source or server is missing (#2059) |
| a4e8a62831 | present (same pick, title or patch) | fix(kavita): Fail a request that has no token instead of sending it |
| 10a3ff4dcc | TO REVIEW (0% of added lines found) | Rename preview build type to nightly and label FOSS builds (mihonapp/mihon#3760) |
| e9c5ea5a46 | TO REVIEW (0% of added lines found) | Update dependency image-decoder to e03b81e18a (mihonapp/mihon#3262) |
| 434b51bf0d | dependency bump - compare versions | Update Gradle to v9 |
| 4e0e18768f | TO REVIEW (50% of added lines found) | Update aboutLibraries to v15 (mihonapp/mihon#3553) |
| 60b83cf36d | TO REVIEW (6% of added lines found) | Enable `android.nonTransitiveRClass` |
| 1b48923d0d | TO REVIEW (47% of added lines found) | Reapply "Update android.gradle to v9 (major) (# 3105)" (mihonapp/mihon#3148) |
| e5f6d7ecf0 | present (same pick, title or patch) | Remove redundant KGP classpath in :app |
| 6baf05fcc2 | dependency bump - compare versions | Update Gradle to v9.5.0 |
| 2df5d9a044 | dependency bump - compare versions | Update Gradle to v9.6.0 |
| f0f0ccdb1c | likely present (100% of added lines) | Address gradle 9.6 deprecations (mihonapp/mihon#3452) |
| c75110d532 | dependency bump - compare versions | Update Gradle to v9.7.0 |
| 3c20b27c2e | dependency bump - compare versions | Update android.gradle to v9.3.0 (mihonapp/mihon#3593) |
| 8655a5a6e9 | TO REVIEW (25% of added lines found) | Bump compileSdk to 37.1 |
| 62c7546063 | TO REVIEW (0% of added lines found) | Bump compileSdk to 37.2 |
| a877f16a9a | dependency bump - compare versions | Update android.gradle to v9.4.1 |
| 26f0b731af | dependency bump - compare versions | Update dependency androidx.compose:compose-bom-alpha to v2026.09.00 (mihonapp/mihon#3752) |
| 01127b1559 | present (same pick, title or patch) | refactor(compose): Use state-based text fields in the source search box and password dialogs |
| 192ac4bc99 | present (same pick, title or patch) | fix(compose): Move the page preview slider to SliderState and allow single-value slider ranges |
| 6f6e54ac58 | TO REVIEW (60% of added lines found) | Use the beta Compose BOM |
| bc6afbcd9a | present (same pick, title or patch) | fix(related): Read the locale from composition for related titles |
| 3f30808c1e | dependency bump - compare versions | Switch to dependency androidx.compose:compose-bom (mihonapp/mihon#4317) |
| 54b84f2606 | dependency bump - compare versions | Update Gradle to v9.7.1 |
| d693ee5e0e | dependency bump - compare versions | Update dependency androidx.compose:compose-bom to v2026.12.00 |
| 2f0c649612 | dependency bump - compare versions | Update dependency com.materialkolor:material-kolor to v5.0.1 |
| 1b2f792515 | dependency bump - compare versions | Update Gradle to v9.8.2 |
| 01ef70abfd | TO PORT - conflicts, needs review against Mihon/SY | fix(database): Stop a burst of transactions from deadlocking Dispatchers.IO (#2063) |
| 68e81cb0fd | present (same pick, title or patch) | fix(security): Show the action on the CBZ password dialog's eye icon (#2064) |
| 3aff4b1b4f | present (same pick, title or patch) | fix(global-search): Stop re-sorting every result on every IO thread (#2065) |
| 12892ea7fa | present (same pick, title or patch) | fix(global-search): Keep a cancelled search's results out of the next search (#2066) |
| fe08057440 | present (same pick, title or patch) | perf(global-search): Check pinned and disabled sources without building strings (#2067) |
| 354246c79e | present (same pick, title or patch) | fix(source): Handle a failing extension instead of crashing the app (#2068) |
| 64cfa68257 | present (same pick, title or patch) | fix(release-notes): Stop What's new, What's coming and the update screen from stuttering on long release notes (#2069) |
| d8119342ea | TO REVIEW | chore(skills): Ship a branch one PR per commit with the pull-request skill (#2076) |
| 96011a9120 | TO PORT - conflicts, needs review against Mihon/SY | fix(sync): Sync library entries that came from a backup or a merge (#2110) |
| 5322fabdee | TO PORT - conflicts, needs review against Mihon/SY | fix(backup): Keep the date added when a restore merges an entry already in the database (#2111) |
| dd2325e629 | TO PORT - conflicts, needs review against Mihon/SY | fix(sync): Find the Google Drive sync file by name alone (#2112) |
| 069a7e98ae | TO PORT - conflicts, needs review against Mihon/SY | fix(sync): Reset library times that a library refresh stamped before migration 48 (#2114) |
| 0429094e74 | TO PORT - conflicts, needs review against Mihon/SY | fix(sync): Clear the library time on entries outside the library in migration 49 (#2115) |
| 1cda457c90 | TO REVIEW | chore(github): Close unattended AI pull requests automatically (#2113) |
