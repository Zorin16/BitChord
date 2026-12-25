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
