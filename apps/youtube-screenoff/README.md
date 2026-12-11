# Free Youtube v0.10.0 — Auto Offline Edition

Native Android audio player by Lafrich. Use only audio you own or have permission to download.

- Local-first playback: every new authorized online track is downloaded and checked before it is added to the player. Existing offline copies are reused. No separate save-offline button.
- Playlist/album tracks are processed in order; successful tracks can play immediately while the remaining tracks are saved. Failed tracks are not queued. Keep the app open and connected until saving is complete.
- Offline availability shown in Now Playing, mini-player, queue, history and saved playlist rows. Library displays saving progress and local track count.
- Local audio file import, offline library, saved playlists, shuffle/repeat and background audio.
- Refined dark native controls, custom vector-style icons, expanded player with separate seek and playback controls.
- Existing local storage and preferences retained across compatible installs. Old saved playlists are cached when played again online; no automatic bulk migration on launch.
- Download failures, network limits, unsupported media, and storage limits can prevent saving. No DRM or private content support. No streaming fallback for a failed save.
- Debug APK signing can differ across CI builds; uninstalling may erase app-private audio and preferences.
- Build: GitHub Actions → YouTube Screen Off APK.
