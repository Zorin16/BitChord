# BitChord fork log (Zorin16/BitChord, by Zayn Stark)

Base: TeamBitChord/BitChord v1.12 (7709344), forked 2026-12-25.
Branch: `loda-features`. Version: 1.13 (49).

Loda's feature list, built in batches with a green compile after each:

## Batch 1 — OTA + offline romanization (8d6f8c5)
- `AppUpdateChecker.RELEASE_REPO` repointed TeamBitChord/BitChord ->
  Zorin16/BitChord. The existing updater (launch check, download with
  progress + SHA-256 verify, system installer, install-unknown-apps
  handling) is reused; it must never offer upstream builds (different
  signing key, no fork features). Manual "Check for updates" row added
  in Settings.
- Romanization: online Google path unchanged, always tried first,
  cache unchanged. Only when it cannot answer (offline/failure) does
  `OfflineRomanizer` run locally on the saved/embedded lyrics —
  romanizers ported from Loda's ArchiveTune fork (GPL-3.0):
  Urdu/Arabic dictionary+vowel insertion, Indic schwa deletion,
  Cyrillic/Greek/Hebrew/Thai/Armenian/Georgian maps, Korean Hangul,
  Japanese kana. Offline results are never written into the online
  cache. Translation untouched.
  - Known gap: Chinese characters and Japanese kanji have no local
    reading; a pure-Chinese line still reports unavailable offline.
- Signing: new stable keystore outside the repo
  (`~/workspace/bitchord-signing/`, never committed). Package stays
  `com.music.bitchord`, so the official app must be uninstalled first
  (different signing key); app data/settings reset on that uninstall.
  Future fork builds install over each other and update via OTA.

## Batch 2 — Local Music tile + lyrics fullscreen auto-hide (e9434df)
- Bottom bar gains a "Local music" tile (6th) opening the device
  folder page directly with only Songs + Folders tabs
  (`LocalFolderTab.SONGS_FOLDERS`).
- Library route unchanged: Local Music there keeps all five tabs.
  Origin is tracked (`localMusicFromTile`); back from the tile page
  lands on Home.
- Lyrics fullscreen: after 4s idle (existing controls auto-hide),
  album-art thumb, song title header and the bottom navigation bar
  fade/stand down, leaving only lyrics. Touch reveals; back closes
  lyrics as before.

## Batch 3 — Lyrics/poster search + embed
- Song menu (local files only, list + player): "Find lyrics and
  embed", "Find poster and embed".
- Lyrics: each enabled non-YouTube source asked individually,
  results badged Word-by-word / Time-synced / Plain, preview, embed
  exactly the displayed result as LRC. (Word timings are embedded as
  line-synced LRC in the standard field; the app's private
  word-timed field is not written by these writers.)
- Poster: iTunes / Deezer / MusicBrainz-Cover Art Archive, editable
  query, grid, preview, embed only the picked poster.
- `TagEmbedder` + writers ported from the ArchiveTune fork (GPL-3.0):
  MP3 (mp3agic), FLAC, OGG Vorbis, Opus, M4A/MP4, WAV detected by
  magic bytes; backup of the earliest original, temp-copy edit,
  read-back verify, undo, scoped-storage write consent. Unsupported
  formats (e.g. WMA, RF64 WAV, fragmented MP4, chained OGG) are
  refused untouched with a clear message.
- Existing lyrics/poster/tags are never touched until the user picks
  a result and taps Embed.

## Not done / not asked
- No new lyrics sources added (no Paxsenix etc.) — comparison only.
- Translation: untouched, works exactly as upstream.
- Rename: not asked; BitChord name kept for now.

## Release / OTA status
- OTA code points at Zorin16/BitChord GitHub Releases and expects an
  asset named `BitChord-v<version>_arm64-v8a.apk` (or universal
  `BitChord-v<version>.apk`), tag `v<version>`.
- Publishing the first release needs GitHub push/release access from
  this machine (no `gh` auth here at build time) — see delivery notes.

## Batch 4 — review fixes
- Glass nav bar: collapsed standalone circle stays Search (the Local
  tile appended after it no longer steals that spot).
- Process-death restore onto the Local tile reopens its page instead
  of showing Library under a Local highlight.
- Lyrics fullscreen: viewport grows into the faded header's space.
- Embedded lyrics now read back from OGG/Opus (Vorbis comment) and
  WAV (`id3 ` chunk), matching what embed writes.
- Poster embed busts Coil's cached albumart (same URI before/after);
  embedding the currently-playing file pauses playback first.

## Batch 5 — side-by-side install (v1.13.1)
- Loda asked only for alongside install with the official app.
- prod applicationId com.music.bitchord -> com.zaynstark.bitchord
  (phone + embedded wear app; dev flavor unchanged). Label stays
  "BitChord". Manifest authorities already derive from
  ${applicationId} (fileprovider/carart/androidx-startup) and code
  uses context.packageName for them, so they follow automatically.
  Custom intent-action strings stay as-is (explicit/internal use).
- Version 1.13.1 (50). Same stable signing key as v1.13.
- Fresh separate install: data/settings are separate from the
  official app, and the v1.13 fork build (old package id) cannot
  OTA into this package id.

## Batch 6 — device-test fixes (v1.13.2)
Loda tested v1.13.1 alongside the official app; lyrics search and
romanized fullscreen worked. His feedback, fixed:
- Local Music tile switch jerked beside the other tabs: its page is a
  detail page in the stack, so it got the pushed-page crossfade
  through a dim frame. It now gets the tab treatment both ways (bar
  pill movement, page swap outright), matching Home/Explore/Radio/
  Library/Search exactly.
- Song no longer stops while searching/previewing lyrics or poster.
  Playback pauses only around the actual embed/undo file write, only
  when that file is the one playing, and resumes after (including
  after the scoped-storage consent retry). A failed write no longer
  leaves the Embed button stuck on "Embedding".
- Animations on everything the fork added, in the app's 180/300ms
  style: embed dialogs fade/rise/scale in and fade out, results and
  poster candidates animate in, lyrics preview rises in, poster
  preview crossfades, Songs/Folders rows animate on tab switch, and
  the bottom bar fades/slides down with the lyrics chrome instead of
  vanishing.
- Embed dialogs were transparent over bright album art with dark
  text (unreadable in his screenshot): now an opaque surface with
  on-surface text, result cards, and readable source/type badges.
- Lyrics fullscreen also auto-hides the system status bar
  (clock/notifications/battery) and navigation buttons (immersive,
  transient-by-swipe), restored on touch/exit/dispose. Only in
  lyrics fullscreen, not app-wide.
- App label is now "BitChord ++" (package unchanged
  com.zaynstark.bitchord, so this OTAs over v1.13.1 keeping data).
- Version 1.13.2 (51), same stable signing key.

## Batch 7 — lyrics system bars + cached songs folder (v1.13.3)
Loda tested v1.13.2: in lyrics fullscreen the in-app header/bottom bar
hid, but the system status bar (signal/battery/clock) and navigation
buttons stayed. Root cause: the player sheet is a modal dialog with
its own window; v1.13.2 hid the *activity* window's bars underneath
it. Fix: hide from inside the player via the existing HideSystemBars
(which resolves the dialog window), coordinated with the player's
hide-status-bar setting so leaving immersive restores exactly that
setting; the ineffective activity-window code in MainActivity is
removed. HideSystemBars also gained the cutout guard HideStatusBar
already had, plus legacy immersive flags (restored verbatim) for
older/OEM Android such as vivo Funtouch. Touch reveals, exit restores;
lyrics fullscreen only.

Cached songs: Loda reported the cache-music option gone after the
update. Nothing was removed — upstream's "Cached songs" Library
folder is gated by Settings -> Storage -> "Show cached songs folder",
default OFF upstream, and the v1.13.1 side-by-side package change
started with fresh data, resetting the toggle and emptying the cache.
Caching itself never stopped (always on, 512 MB default limit; only
played YouTube/JioSaavn tracks are listed, never local files). Fork
now defaults the folder ON so it is visible again after the OTA; the
toggle still turns it off. Songs played in BitChord ++ since install
should already be listed; the old package's cache does not carry over.

- Version 1.13.3 (52), same stable signing key, label "BitChord ++".

## Batch 8 — raw TTML in embedded lyrics (v1.13.4)
Loda reported some offline (mostly word-synced) songs showing lyrics as
raw TTML markup (`begin="9.446" ... <span ...>`) instead of words.
Root cause: files from outside the app (Apple downloads, other
taggers) can hold TTML in the standard lyrics field, and
`EmbeddedLyrics.linesOf` only understood LRC or plain text, so the
markup fell through as plain lines. The provider sniff had the same
blind spot for TTML fragments with no `<tt>` root.
Fix: `TtmlLyrics.looksLike` recognises whole documents, bare
`<p>`/`<span>` fragments (itunes:key / ttm:agent attributes), and
HTML-escaped forms; `TtmlLyrics.parse` now parses all three (fragment
wrapped in the root it lacks, prefixes declared), with a tag-level
fallback that keeps line/word timing if the XML parser refuses the
document. Embedded lyrics, ProviderLyrics and Unison all route
TTML-looking text through it, and the plain-text fallbacks strip any
remaining tags — markup is never shown as lyrics. Our own embed and
the download tagger already write LRC/enhanced LRC, so no writer
change was needed. Fixture test with screenshot-shaped Arabic TTML
(document, fragment, escaped) in EmbeddedLyricsTest.
- Version 1.13.4 (53), same stable signing key, label "BitChord ++".

## Batch 9 — share lyrics video audio offline (v1.13.5)
Loda reported the Share lyrics video (up to 9 picked lines) has audio for
online songs but is silent for offline, cached and downloaded songs. Root
cause: the exporter only ever cut audio from the YouTube Opus
(`shareOpusFor` -> YouTube search-match -> `AudioCache.opusShareSource`);
the local file was never consulted, and when the match/opus failed offline
it silently fell back to a silent video.
Fix: audio candidates in order — the device file first (`song.localPath`,
`song.localUri`, `Downloads.verifiedSavedUri`, `content://`/`file://`
videoId) via `DefaultDataSource`, decoded and re-encoded to AAC by the
Transformer (FLAC/Opus/MP3/M4A alike), then the existing cached/online
Opus path unchanged; a candidate that fails falls through to the next.
Synced lines with no usable audio now present exactly two choices in a
dialog — "Share silent video" (proceeds with the Save/Share the user
tapped, silent) or "Close" (cancels the whole share) — instead of
producing a silent video behind their back; unsynced/clip-only silent
video is unchanged.
- Version 1.13.5 (54), same stable signing key, label "BitChord ++".

## Batch 10 — share lyrics export starts without network wait (v1.13.6)
Loda noted Share lyrics video generation is slow and picked speed option 2
only (fps/resolution/bitrate unchanged): skip the YouTube match search when
a local audio candidate already exists. `shareAudioFor` always called
`youTubeIdOf(song)` even after finding the local/downloaded file, so an
offline song could wait on a network search before its export started.
Fix: split into `localShareAudioFor` (device file candidates, no network)
and `onlineShareAudioFor` (YouTube match + cached/online Opus), the latter
resolved lazily only when there is no local file or exporting from every
local candidate failed. Candidate order, AAC transcode, the
Share-silent-video/Close dialog, and online songs are unchanged.
- Version 1.13.6 (55), same stable signing key, label "BitChord ++".

## Batch 11 — "Lyrics" pill on rows with attached lyrics (v1.13.7)
Loda asked for a sign on offline/downloaded/cached song rows showing whether
lyrics are attached to the song, picked design 3 from concept mockups: a
small violet pill (lyrics-lines icon + "Lyrics") on the right of the row,
just before the ⋮, and nothing at all where no lyrics are attached.
- `AttachedLyricsPill` in the shared `SongRow`, so Local Music
  Songs/Folders, Library local sections, Downloads and Cached songs all
  carry it; title/artist stay clean and truncate as before. The pill
  fades/scales in (180ms) when its answer lands.
- Detection (`AttachedLyrics`, behind `AppUiHost.hasAttachedLyrics`):
  the file's own embedded lyrics via the existing `EmbeddedLyrics` reader,
  checked off-thread only for rows on screen, at most two files at a time,
  after a 200ms beat a fling scroll cancels, and remembered per file
  (+ modified time) for the process. Purely online rows are answered false
  without touching anything. A cached track counts through its downloaded
  copy — the cache itself is a raw stream with no tags, so a cached-only
  song correctly gets no pill.
- Embedding (or undoing) lyrics invalidates the remembered answers, so the
  pill follows the file without an app restart.
- Version 1.13.7 (56), same stable signing key, label "BitChord ++".

## Batch 12 — share limit, background render, quality options (v1.13.8)
Loda confirmed three changes to the selected-lyrics share (the full-song
share idea was dropped first, over file size):
- Character limit: was a fixed 250. Now the reader's own, 250–2000,
  default 500, set by tapping the count in the pick bar (slider dialog,
  persisted). The pick bar shows used/limit. Card/story type ladders run
  down to 20 so a 2000-character pick still fits the frame. The clip
  length guard rose 180s -> 360s, and a pick past it is warned about in
  the sheet instead of being cut quietly.
- Background render: Save/Share on a video now hands the job to
  `LyricsShareRenderService` (foreground service, adapted from the
  dropped full-song attempt in the stash) and closes the sheet — playback
  and browsing carry on. Progress notification with Cancel, one render
  at a time; ready notification carries Share (tap or action) and Save,
  and a Save tap saves to the gallery automatically when done. Audio
  failure still offers exactly "Share silent video" / "Close", now as
  notification actions; never a quiet silent fallback. Image share is
  unchanged and immediate.
- Quality options in the sheet (video only, animated in/out, persisted):
  a labelled Recommended preset (720p · 30 fps · 3 Mbps, acceptable
  anywhere, sensible file size) plus the reader's own resolution
  (720p/1080p), frame rate (30/60) and bitrate (2/3/4/10 Mbps), with an
  estimated file size and duration before rendering. The card is still
  drawn at 1080 and scaled down after the overlay for 720p. This
  replaces the old fixed 1080/60/10 Mbps encode; Recommended is the
  default until changed.
- No new dependency; APK +24 KB over v1.13.7.
- Version 1.13.8 (57), same stable signing key, label "BitChord ++".

## Batch 13 — OTA check failure no longer reads as "up to date" (v1.13.9)
Loda on v1.13.7 checked for updates ~5h after the v1.13.8 release went
live and was told he was on the latest version. The release, tag, asset
and version comparison were all correct (verified against the live API);
the flaw was in failure handling: every check failure — no network, or
GitHub's unauthenticated API refusing (60 requests/hour per address,
easily exhausted behind carrier NAT) — was swallowed and shown as
"No update found". Fixes:
- `AppUpdateChecker.check()` now returns UpToDate/Failed; the manual
  check shows "Couldn't check for updates…" on failure instead of
  claiming the latest version.
- When api.github.com won't answer, the checker falls back to the
  releases-page redirect (`github.com/Zorin16/BitChord/releases/latest`
  -> tag) and builds the APK address from this fork's asset naming, so
  OTA still works while the API is refusing. No notes/digest that way;
  package is still verified before installing.
- Version 1.13.9 (58), same stable signing key, label "BitChord ++".
  Note: a phone whose check is failing cannot receive this fix by OTA;
  one manual install from the release page is needed, then OTA works.

## Batch 14 — Morphe-style Canvas incl. Yandex (v1.13.10)
Loda confirmed using the Morphe animated-artwork technique throughout,
including Yandex. Approach adapted, code written for this codebase;
NOTICE carries the GPL-3.0 Section 7 terms and the ViviMusic Xten
lineage credit for the Apple scoring approach. No Morphe name/logo used.
- Matching softened everywhere: primary artist credited + title
  exact-or-containing + duration within 5s when both sides state one.
  The all-credited-artists and exact-album gates are gone (album is a
  scoring signal inside providers only) — collaborations and
  single/deluxe editions were being rejected while a clip existed.
  Wrong-clip risk accepted by Loda with the Morphe technique.
- Sources sequential, preferred first, first hit wins. Default order:
  Apple -> Yandex -> Tidal -> Community -> Spotify; Spotify-first
  setting puts Spotify ahead of Apple. Yandex Music video shots are a
  new no-account source (portrait MP4, scored search, best track
  decides); HTTP 451 region-block disables it for the process and is
  reported as such. Yandex has no album lookup, so album pages keep
  the previous four sources.
- Spotify: searchDesktop (title + primary artist, first duration
  match) ahead of the older searchTracks and REST paths; client token
  optional on every path. Token mint keeps the WebView harvest first,
  with a Morphe-style TOTP fallback whose secret refreshes hourly from
  the public spot-secrets dictionary. A refused session cookie is
  recorded and surfaced instead of silent grey.
- Apple: device storefront then US storefront, and a second pass
  without the album in the term; duration checked against
  durationInMillis.
- Cache: hits remembered on disk (40 lookups, canvas-lookups.json;
  clip bytes already in CanvasCache), misses only 10 minutes — a miss
  is never final until restart anymore.
- Share sheet: Apple/Spotify/Yandex buttons fill in independently as
  each search lands (no source waits on another); greyed sources show
  the reason underneath (connect Spotify / session refused / turned
  off / not found / search failed / not available in your country)
  with a Retry for failed searches, animated in/out.
- Version 1.13.10 (59), same stable signing key, label "BitChord ++".
  Yandex availability from Pakistan is untested (451 from the build
  machine's network); device test decides.

## Batch 15 — Player Canvas no longer stalls or fails silently (v1.13.11)
Loda played "Happier Than Ever" (Billie Eilish): Share Lyrics showed the
Apple button colourful — the clip exists and the share lookup found it —
but the player still showed the still sleeve a minute in. Apple motion
artwork for the album was verified live (PK + US storefronts, square
rendition, duration 298.9s vs the track's 4:58). The player path differed
from the share sheet in three ways, all fixed:
- Sequential preferred-first lookup had no per-source deadline: with
  Spotify prioritised, its token harvest (20s allowance) plus several
  searches sat in front of Apple indefinitely. Each source now gets 12s
  in the player/album lookup before the next is asked; a late answer is
  discarded. Share-sheet lookups were already independent.
- A failed Spotify token mint was retried in full on every track. It is
  now remembered for 5 minutes (cleared when the cookie changes).
- The cellular gate ("Play animated cover over cellular", off by
  default) blocked the player lookup silently while the ungated share
  sheet found the clip. The player now explains the gate once per
  session and names the switch.
- Version 1.13.11 (60), same stable signing key, label "BitChord ++".
  Which of the three bit Loda's phone is device-test territory: if the
  toast appears, it was the cellular gate; if Canvas now lands within
  ~12s, it was the Spotify-first stall.

## Batch 16 — Player Canvas slow-answer discard removed (v1.13.12)
Loda on Wi-Fi, v1.13.11, no cellular toast: "Happier Than Ever" still
showed the still sleeve at 2:38 while the share sheet showed Apple
colourful. The 12s per-source deadline from Batch 15 was itself the
bug: Apple's first lookup of a session pays a token scrape plus several
catalogue round trips and runs past 12s on the vivo, so the slow-but-
right answer was discarded, the other sources missed, and the miss was
remembered for 10 minutes — replaying stayed still while the sheet,
with no deadline and a warm token, found the clip. The deadline also
never moved on early, since it wrapped a blocking call in a
coroutineScope that waits for its child regardless.
- Sources are now staggered instead: preferred first, each next joins
  after a 4s head start, first accepted hit wins whenever it lands,
  60s overall ceiling. A hanging source delays only itself.
- A clip the share sheet finds now seeds the player's memory/disk
  cache; the two lookups were strangers before.
- The player re-checks the cache every 5s for a minute while it has
  no clip, so a sideways arrival (sheet lookup, late answer) paints
  without reopening the player.
- Apple clip verified live again: square HLS, AVC + HEVC variants,
  360–1080, HLS extension present in the release. Clip playback itself
  was not the failure; the clip never reached the player.
- Version 1.13.12 (61), same stable signing key, label "BitChord ++".

## Batch 17 — Opus embedded lyrics now read back offline (v1.13.13)
Loda embedded lyrics into an Opus file, got success, and offline playback
showed no lyrics. The writer was fine — LYRICS in the OpusTags comment,
pages and CRCs correct, and its read-back verify passed. The playback
reader was the disagreement: `EmbeddedLyrics.ogg` scanned the raw file
for the OpusTags marker and parsed the comment contiguously, but a page
holds at most ~65 KB, so any comment packet split across pages — every
file whose cover art sits in a METADATA_BLOCK_PICTURE entry ahead of the
lyrics — walked off the entry lengths at the first page boundary and
read as no lyrics. Reproduced offline: 200 KB picture entry before
LYRICS reads null, small cover reads fine. The Lyrics pill uses the same
reader, so it disagreed the same way.
- The reader now reassembles the header packets across pages (marker
  scan kept as fallback), and accepts UNSYNCEDLYRICS/SYNCEDLYRICS aliases
  when LYRICS is absent. Files embedded by older versions need no
  re-embed: the LYRICS entry was always written correctly, only unread.
- Same bug class fixed alongside: a lyrics embed now removes the
  BITCHORD_LYRICS word-timed field (FLAC/Ogg comment and MP4 freeform),
  which the reader prefers — leaving it kept showing the old lyrics after
  a successful embed.
- Embed verification for FLAC/Ogg now also requires the playback reader
  to see the lyrics, so writer/reader disagreement fails the embed
  instead of reporting success.
- Fixture tests: Opus comment packet spanning pages with a large cover
  entry, and the alias field.
- Version 1.13.13 (62), same stable signing key, label "BitChord ++".

## Batch 18 — AOD mode ported from ArchiveTune (v1.13.14)
Hybrid, as asked: the lock screen player is untouched, and ArchiveTune's
full AOD mode stands beside it as a separate surface. Ported in three
batches (player screen + host + settings; customisation screen with live
preview; tile + screen saver + screen-off autostart + lock shell), all
under `ui/aod/` with ArchiveTune's GPL-3.0 notice verbatim on the ported
files (see NOTICE) and no ArchiveTune branding in the UI.
- AOD player screen, clock widget, touch-lock overlay and the 42 `aod*`
  preferences (master switch off by default) on AppSettings; opened from
  the player ⋯ menu, which turns the master switch on. Customisation
  screen with live preview under Settings > AOD mode, after Lock screen.
- Shapes: ArchiveTune draws the artwork outlines with Material 3
  expressive `MaterialShapes`, which BitChord's material3 (BOM
  2024.12.01, 1.3.x) does not have — the expressive API arrived in 1.4.
  `AodShapeUtils` traces each shape instead (polar-radius polygons and
  scalloped discs, beziers for heart/ghost): close to the expressive
  originals, not identical. If material3 is bumped past 1.4 these can
  go back to `MaterialShapes`.
- Quick Settings tile ("AOD Mode"): a tap opens AOD and turns the master
  switch on, as upstream. Unlocked it routes through MainActivity;
  locked it opens the lock shell below.
- Screen saver: AOD as a DreamService (no Hilt; the host reads playback
  through its own media controller), picked under Android Settings >
  Display > Screen saver. Master switch gates it.
- Screen-off autostart ("Display AOD when screen turns off", on by
  default but gated by the master switch): rides the playback service's
  screen receiver, the lock screen player's mechanism. Actual playback
  only — the lock screen player's when-paused allowance does not apply.
  Precedence: with the lock screen player on and able to appear, it wins
  over the keyguard and AOD autostart stands down for that lock; the two
  never race. Needs the same "Display over other apps" access as the
  lock screen player (background activity start); Settings says so under
  AOD mode when it is missing instead of failing silently.
- Lock shell: over the keyguard AOD is its own activity
  (`showWhenLocked`/`turnScreenOn`, own task, out of Recents), not
  MainActivity with those flags as upstream — exiting AOD hands back to
  the system lock screen, never the library. PIN/pattern/biometric are
  untouched.
- Ships with Batch 17's Opus embedded-lyrics fix. Version 1.13.14 (63),
  same stable signing key, label "BitChord ++". Nothing device-verified
  yet: AOD entry, customisation preview, tile, screen saver selection,
  screen-off autostart, lock behaviour, battery/proximity, Opus lyrics
  offline and lock screen player regression all need the phone.
