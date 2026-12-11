# Free Youtube v0.9.0 — Music Edition

Android app by Lafrich, inside apps/youtube-screenoff.
- Dark native player UI, Music and Video browsers, Library and History bottom navigation.
- Compact player with tap-to-expand Now Playing, YouTube thumbnail, seek, track navigation, speed and ±15s.
- Shuffle toggle and Repeat off / all / one, remembered by the playback service.
- Import public albums and playlists; save queue locally, play, append, rename or delete saved lists.
- Background audio and lock-screen controls; original audio preferred where available.
- Queue tracks can be tapped to jump directly to them.

Android 8+, application ID art.lafrich.screenoff. Existing saved playlists and history use the same preferences.
Build using GitHub Actions → YouTube Screen Off APK; artifact youtube-screenoff-debug-apk.
Debug APK signing may differ between builds; an uninstall can delete local data.
Online playback requires internet. Offline tracks can be imported from local audio files or saved from content the user owns or is permitted to download. Offline playback uses private validated local audio files and skips unsaved tracks when offline. Downloading requires a connection; keep the app open until completion. No DRM or private content support. Public YouTube/YouTube Music extraction can fail after provider changes; private/protected content is unsupported. Embedded browser pages remain YouTube's own UI. This is an independent app, not Spotify.
