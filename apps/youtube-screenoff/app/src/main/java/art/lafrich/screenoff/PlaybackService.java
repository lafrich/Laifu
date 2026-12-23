package art.lafrich.screenoff;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One shared player for YouTube and YouTube Music.
 * Audio-only URLs are resolved on a serial background worker. Media3 owns
 * the foreground media notification, headset controls and lock-screen playback.
 */
public final class PlaybackService extends MediaSessionService {
    public static final String ACTION_PLAY_URL = "art.lafrich.screenoff.PLAY_URL";
    public static final String ACTION_QUEUE_URL = "art.lafrich.screenoff.QUEUE_URL";
    public static final String ACTION_CLEAR_QUEUE = "art.lafrich.screenoff.CLEAR_QUEUE";
    public static final String ACTION_PLAY_ALBUM = "art.lafrich.screenoff.PLAY_ALBUM";
    public static final String ACTION_QUEUE_ALBUM = "art.lafrich.screenoff.QUEUE_ALBUM";
    public static final String ACTION_PLAY_LIST = "art.lafrich.screenoff.PLAY_LIST";
    public static final String ACTION_QUEUE_LIST = "art.lafrich.screenoff.QUEUE_LIST";
    public static final String EXTRA_URLS = "urls";
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_POSITION_MS = "position_ms";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    // Invalidate queued resolver responses after a new Play Now request.
    private final AtomicInteger generation = new AtomicInteger();
    private ExoPlayer player;
    private String retriedStream = "";
    private static final long STREAM_TTL_MS = 15 * 60 * 1000L;
    private final java.util.LinkedHashMap<String, StreamSource> streams =
            new java.util.LinkedHashMap<String, StreamSource>(32, .75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, StreamSource> e) {
                    return size() > 100;
                }
            };
    private static final class StreamSource {
        final YouTubeResolver.Result result;
        final long resolvedAt = android.os.SystemClock.elapsedRealtime();
        StreamSource(YouTubeResolver.Result result) { this.result = result; }
    }
    private YouTubeResolver.Result streamFor(String link) throws Exception {
        synchronized (streams) {
            StreamSource cached = streams.get(link);
            if (cached != null && android.os.SystemClock.elapsedRealtime() - cached.resolvedAt < STREAM_TTL_MS)
                return cached.result;
        }
        YouTubeResolver.Result result = YouTubeResolver.resolve(link);
        synchronized (streams) { streams.put(link, new StreamSource(result)); }
        return result;
    }
    private android.net.Uri streamUri(String link) {
        return new android.net.Uri.Builder().scheme("ytstream").authority("audio")
                .appendQueryParameter("url", link).build();
    }
    private boolean onlineMode() {
        return getSharedPreferences("playback_modes", MODE_PRIVATE).getBoolean("online", true);
    }
    private MediaSession mediaSession;
    private final Runnable progressSaver = new Runnable() {
        @Override public void run() {
            persistCurrentPosition();
            main.postDelayed(this, 5000L);
        }
    };

    private void persistCurrentPosition() {
        if (player == null || player.getCurrentMediaItem() == null) return;
        PlaybackHistory.savePosition(this, player.getCurrentMediaItem().mediaId,
                Math.max(0L, player.getCurrentPosition()));
    }

    private void markCurrentAsPlayed() {
        if (player == null || !player.isPlaying()) return;
        MediaItem item = player.getCurrentMediaItem();
        if (item == null) return;
        CharSequence title = item.mediaMetadata.title;
        PlaybackHistory.record(this, item.mediaId,
                title == null ? "YouTube" : title.toString(),
                Math.max(0L, player.getCurrentPosition()));
    }

    @Override public void onCreate() {
        super.onCreate();
        androidx.media3.datasource.DataSource.Factory dataSource =
                new androidx.media3.datasource.ResolvingDataSource.Factory(
                        new androidx.media3.datasource.DefaultDataSource.Factory(this), spec -> {
                    if (!"ytstream".equals(spec.uri.getScheme())) return spec;
                    String link = spec.uri.getQueryParameter("url");
                    if (link == null) throw new java.io.IOException("Missing stream URL");
                    try {
                        return spec.withUri(android.net.Uri.parse(streamFor(link).audioUrl));
                    } catch (Exception e) {
                        throw new java.io.IOException("Could not open online stream", e);
                    }
                });
        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
                        .setDataSourceFactory(dataSource))
                .build();
        player.setAudioAttributes(
                new AudioAttributes.Builder()
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .setUsage(C.USAGE_MEDIA)
                        .build(), true);
        android.content.SharedPreferences modes = getSharedPreferences("playback_modes", MODE_PRIVATE);
        int repeat = modes.getInt("repeat", Player.REPEAT_MODE_OFF);
        player.setRepeatMode(repeat == Player.REPEAT_MODE_ONE || repeat == Player.REPEAT_MODE_ALL
                ? repeat : Player.REPEAT_MODE_OFF);
        player.setShuffleModeEnabled(modes.getBoolean("shuffle", false));
        player.addListener(new Player.Listener() {
            @Override public void onShuffleModeEnabledChanged(boolean enabled) {
                modes.edit().putBoolean("shuffle", enabled).apply();
            }
            @Override public void onRepeatModeChanged(int mode) {
                modes.edit().putInt("repeat", mode).apply();
            }
            @Override public void onPlayerError(androidx.media3.common.PlaybackException error) {
                MediaItem item = player.getCurrentMediaItem();
                boolean online = item != null && item.localConfiguration != null
                        && "ytstream".equals(item.localConfiguration.uri.getScheme());
                int itemIndex = player.getCurrentMediaItemIndex();
                String key = item == null ? "" : itemIndex + ":" + item.mediaId;
                String code = error.getErrorCodeName();
                int httpStatus = httpResponseStatus(error);
                boolean httpFailure = httpStatus > 0 ||
                        error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS;
                // A previously resolved URL may expire or become unavailable. Refresh it
                // once, without trying to bypass access restrictions or rate limits.
                boolean recoverable = code.contains("NETWORK_CONNECTION")
                        || code.contains("IO_UNSPECIFIED") || code.contains("TIMEOUT")
                        || (httpFailure && retryableHttpStatus(httpStatus));
                String detail = httpStatus > 0 ? "HTTP " + httpStatus : code;
                Log.w("YouTubeScreenOff", "Player error: " + detail);
                // Never reuse a stream URL that has already failed, even after the
                // automatic retry budget is exhausted and the user taps Play again.
                if (online && (recoverable || httpFailure)) {
                    synchronized (streams) { streams.remove(item.mediaId); }
                }
                if (online && recoverable && player.getPlayWhenReady()
                        && !key.equals(retriedStream)) {
                    retriedStream = key;
                    OfflineAudio.lastError = "Retrying stream: " + detail;
                    int requestId = generation.get();
                    main.postDelayed(() -> {
                        if (player == null || generation.get() != requestId
                                || player.getCurrentMediaItemIndex() != itemIndex
                                || player.getCurrentMediaItem() != item
                                || player.getPlayerError() != error
                                || !player.getPlayWhenReady()) return;
                        OfflineAudio.lastError = "";
                        // prepare preserves the current item and seek position. Do
                        // not call play(), since the user may have paused meanwhile.
                        player.prepare();
                    }, httpStatus >= 500 ? 1500L : 700L);
                    return;
                }
                OfflineAudio.lastError = "Playback failed: " + detail
                        + (httpStatus == 429 ? " (try again later)" : "");
                player.setPlayWhenReady(false);
            }
            @Override public void onIsPlayingChanged(boolean playing) {
                if (playing) {
                    OfflineAudio.lastError = "";
                    markCurrentAsPlayed();
                } else persistCurrentPosition();
            }
            @Override public void onMediaItemTransition(@Nullable MediaItem item, int reason) {
                if (player != null && item != null
                        && !retriedStream.equals(player.getCurrentMediaItemIndex() + ":" + item.mediaId))
                    retriedStream = "";
                if (player != null && player.isPlaying()) markCurrentAsPlayed();
            }
            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_ENDED && player != null
                        && player.getCurrentMediaItem() != null) {
                    PlaybackHistory.savePosition(PlaybackService.this,
                            player.getCurrentMediaItem().mediaId, 0);
                }
            }
        });
        mediaSession = new MediaSession.Builder(this, player).build();
        main.postDelayed(progressSaver, 5000L);
    }

    @Nullable @Override public MediaSession onGetSession(
            MediaSession.ControllerInfo controllerInfo) {
        return mediaSession;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            boolean playNow = ACTION_PLAY_URL.equals(intent.getAction());
            boolean queueNext = ACTION_QUEUE_URL.equals(intent.getAction());
            final boolean online = onlineMode();
            if (ACTION_CLEAR_QUEUE.equals(intent.getAction())) {
                generation.incrementAndGet();
                retriedStream = "";
                persistCurrentPosition();
                player.stop();
                player.clearMediaItems();
            } else if (ACTION_PLAY_ALBUM.equals(intent.getAction())
                    || ACTION_QUEUE_ALBUM.equals(intent.getAction())
                    || ACTION_PLAY_LIST.equals(intent.getAction())
                    || ACTION_QUEUE_LIST.equals(intent.getAction())) {
                boolean replace = ACTION_PLAY_ALBUM.equals(intent.getAction())
                        || ACTION_PLAY_LIST.equals(intent.getAction());
                int requestId = replace ? generation.incrementAndGet() : generation.get();
                String album = intent.getStringExtra(EXTRA_URL);
                java.util.ArrayList<String> saved = intent.getStringArrayListExtra(EXTRA_URLS);
                worker.execute(() -> {
                    try {
                        if (generation.get() != requestId) return;
                        OfflineAudio.batch = "Loading playlist…";
                        OfflineAudio.lastError = "";
                        java.util.ArrayList<String> urls = saved != null ? saved
                                : YouTubeResolver.playlistUrls(album);
                        boolean first = replace;
                        int savedCount = 0;
                        int failedCount = 0;
                        for (String link : urls) {
                            if (generation.get() != requestId) return;
                            OfflineAudio.batch = (online ? "Queuing online " : "Saving playlist ") + (savedCount+failedCount+1) + "/" + urls.size();
                            if (resolveAndApply(link, requestId, first, 0L, online)) { first = false; savedCount++; }
                            else failedCount++;
                        }
                        final int completed = savedCount, failures = failedCount;
                        OfflineAudio.lastError = failures == 0 ? "" : failures + (online ? " tracks could not be queued" : " tracks could not be saved offline");
                        main.post(() -> {
                            if (generation.get() == requestId)
                                Toast.makeText(this, completed + (online ? " tracks queued" : " tracks saved offline") + (failures > 0 ? ", " + failures + " failed" : ""), Toast.LENGTH_LONG).show();
                        });
                    } catch (Exception error) {
                        OfflineAudio.lastError = "Playlist failed: " + shortError(error);
                        main.post(() -> {
                            if (generation.get() == requestId)
                                Toast.makeText(this, "Gagal membuka album/playlist: " + error.getMessage(), Toast.LENGTH_LONG).show();
                        });
                    } finally {
                        OfflineAudio.batch = "";
                    }
                });
            } else if (playNow || queueNext) {
                String link = intent.getStringExtra(EXTRA_URL);
                if (link != null && !link.trim().isEmpty()) {
                    int requestId = playNow ? generation.incrementAndGet() : generation.get();
                    long resumeMs = playNow
                            ? Math.max(0L, intent.getLongExtra(EXTRA_POSITION_MS, 0L)) : 0L;
                    // Resolving serially preserves the queue order selected by the user.
                    worker.execute(() -> resolveAndApply(link, requestId, playNow, resumeMs, online));
                }
            }
        }
        super.onStartCommand(intent, flags, startId);
        return START_NOT_STICKY;
    }

    private boolean resolveAndApply(String link, int requestId, boolean playNow, long resumeMs, boolean online) {
        if (generation.get() != requestId) return false;
        try {
            OfflineAudio.lastError = "";
            OfflineAudio.Entry local = OfflineAudio.find(this, link);
            if (local == null && (link.startsWith("local:") || !OfflineAudio.connected(this)))
                throw new java.io.IOException("Track not saved offline");
            if (local == null && !online) {
                OfflineAudio.saving = "Preparing audio…";
                OfflineAudio.percent = -1;
                OfflineAudio.lastError = "";
                try {
                    local = OfflineAudio.downloadAuthorized(this, link);
                } finally {
                    OfflineAudio.saving = "";
                    OfflineAudio.percent = -1;
                }
            }
            // Reuse saved files in either mode. In Online mode, resolve metadata
            // without downloading audio; resolve the actual stream again when needed.
            final String title;
            final String artist;
            final android.net.Uri source;
            if (local != null) {
                title = local.title;
                artist = local.artist;
                source = android.net.Uri.fromFile(local.file);
            } else {
                YouTubeResolver.Result stream = streamFor(link);
                title = stream.title;
                artist = "YouTube";
                source = streamUri(link);
            }
            main.post(() -> {
                if (generation.get() != requestId || player == null) return;

                MediaMetadata metadata = new MediaMetadata.Builder()
                        .setTitle(title)
                        .setArtist(artist)
                        .build();
                MediaItem item = new MediaItem.Builder()
                        .setMediaId(link)
                        .setUri(source)
                        .setMediaMetadata(metadata)
                        .build();

                if (playNow) {
                    retriedStream = "";
                    // "Play now" replaces the old queue. "Queue" only appends.
                    player.setMediaItem(item);
                    if (resumeMs > 0L) player.seekTo(resumeMs);
                    player.prepare();
                    player.play();
                } else if (player.getMediaItemCount() == 0) {
                    player.setMediaItem(item);
                    player.prepare();
                    player.play();
                } else {
                    boolean ended = player.getPlaybackState() == Player.STATE_ENDED;
                    int appended = player.getMediaItemCount();
                    player.addMediaItem(item);
                    if (ended) {
                        player.seekTo(appended, 0);
                        player.prepare();
                        player.play();
                    }
                    // ExoPlayer automatically advances into the next queued item.
                    // The MediaSession publishes Next/Previous when available.
                }
            });
            return true;
        } catch (Exception error) {
            OfflineAudio.lastError = (online ? "Cannot stream: " : "Not saved: ") + shortError(error);
            Log.e("YouTubeScreenOff", "Cannot save/play audio: " + link, error);
            main.post(() -> {
                if (generation.get() != requestId) return;
                String details = shortError(error);
                if (details == null || details.trim().isEmpty()) details = "Tidak ada detail tambahan";
                if (details.length() > 120) details = details.substring(0, 120) + "…";
                Toast.makeText(this, "Gagal memuat lagu: "
                                + error.getClass().getSimpleName() + " — " + details,
                        Toast.LENGTH_LONG).show();
            });
            return false;
        }
    }

    private static int httpResponseStatus(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                return ((androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) cause).responseCode;
            }
            if (cause.getCause() == cause) break;
        }
        return 0;
    }

    private static boolean retryableHttpStatus(int status) {
        // 403/404/410 can also mean the cached signed URL has expired. One
        // refresh is allowed; persistent denial must be reported to the user.
        // 401/429 (authentication/rate limiting) are deliberately not retried.
        return status == 403 || status == 404 || status == 408 || status == 410
                || status == 500 || status == 502 || status == 503 || status == 504;
    }

    private static String shortError(Exception error) {
        String detail = error.getMessage();
        if (detail == null || detail.trim().isEmpty()) detail = error.getClass().getSimpleName();
        // Never display signed URLs or their query parameters.
        detail = detail.replaceAll("https?://[^\\s]+", "[audio source]");
        return detail.length() > 140 ? detail.substring(0,140) + "…" : detail;
    }

    @Override public void onDestroy() {
        generation.incrementAndGet();
        main.removeCallbacks(progressSaver);
        persistCurrentPosition();
        worker.shutdownNow();
        OfflineAudio.saving = "";
        OfflineAudio.batch = "";
        OfflineAudio.percent = -1;
        if (mediaSession != null) {
            mediaSession.release();
            mediaSession = null;
        }
        if (player != null) {
            player.release();
            player = null;
        }
        super.onDestroy();
    }
}
