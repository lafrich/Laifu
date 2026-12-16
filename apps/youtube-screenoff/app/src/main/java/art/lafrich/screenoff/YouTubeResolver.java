package art.lafrich.screenoff;

import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.AudioTrackType;
import org.schabi.newpipe.extractor.stream.StreamExtractor;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.RequestBody;

/**
 * Extracts a public YouTube video/audio stream for foreground Media3 playback.
 * Extraction can fail if the provider changes its API or blocks unauthenticated access.
 */
public final class YouTubeResolver {
    private static boolean initialized;
    private YouTubeResolver() { }

    public static final class Result {
        public final String title;
        public final String audioUrl;
        Result(String title, String audioUrl) {
            this.title = title;
            this.audioUrl = audioUrl;
        }
    }

    public static synchronized Result resolve(String youtubeUrl) throws Exception {
        if (!initialized) {
            NewPipe.init(new HttpDownloader());
            initialized = true;
        }

        StreamExtractor extractor = ServiceList.YouTube.getStreamExtractor(canonicalVideoUrl(youtubeUrl));
        extractor.fetchPage();
        List<AudioStream> streams = extractor.getAudioStreams();
        AudioStream best = null;

        for (AudioStream stream : streams) {
            String uri = stream.getContent();
            if (uri == null || !uri.startsWith("https://")) continue;
            if (best == null) {
                best = stream;
                continue;
            }

            int currentRank = trackRank(stream);
            int bestRank = trackRank(best);
            if (currentRank != bestRank) {
                if (currentRank > bestRank) best = stream;
                continue;
            }
            int currentBitrate = stream.getAverageBitrate();
            int bestBitrate = best.getAverageBitrate();
            // Prefer a moderate-quality audio-only stream rather than very high bitrate;
            // all values are kbps as returned by NewPipeExtractor.
            boolean currentPreferred = currentBitrate > 0 && currentBitrate <= 160;
            boolean bestPreferred = bestBitrate > 0 && bestBitrate <= 160;
            if ((currentPreferred && !bestPreferred)
                    || (currentPreferred == bestPreferred && currentBitrate > bestBitrate)) {
                best = stream;
            }
        }

        if (best == null) {
            throw new IOException("Tidak ada stream audio publik yang dapat diputar.");
        }
        return new Result(extractor.getName(), best.getContent());
    }

    public static synchronized java.util.ArrayList<String> playlistUrls(String url) throws Exception {
        if (!initialized) {
            NewPipe.init(new HttpDownloader());
            initialized = true;
        }
        org.schabi.newpipe.extractor.playlist.PlaylistExtractor extractor =
                ServiceList.YouTube.getPlaylistExtractor(url);
        extractor.fetchPage();
        java.util.ArrayList<String> urls = new java.util.ArrayList<>();
        org.schabi.newpipe.extractor.ListExtractor.InfoItemsPage<org.schabi.newpipe.extractor.stream.StreamInfoItem> page =
                extractor.getInitialPage();
        int pages = 0;
        while (page != null) {
            for (org.schabi.newpipe.extractor.stream.StreamInfoItem item : page.getItems()) {
                String link = item.getUrl();
                if (link != null && !link.isEmpty()) urls.add(link);
            }
            if (!page.hasNextPage()) break;
            if (++pages >= 100) throw new IOException("Playlist terlalu panjang");
            page = extractor.getPage(page.getNextPage());
        }
        if (urls.isEmpty()) throw new IOException("Album/playlist tidak berisi track publik");
        return urls;
    }

    // Video and Music tabs may supply mobile, share, Shorts or Live URLs.
    // Keep saved playlist IDs unchanged, but use a consistent watch URL for extraction.
    private static String canonicalVideoUrl(String raw) {
        try {
            android.net.Uri uri = android.net.Uri.parse(raw);
            String host = uri.getHost();
            if (host == null) return raw;
            host = host.toLowerCase(java.util.Locale.ROOT);
            String id = null;
            java.util.List<String> segments = uri.getPathSegments();
            if ("youtu.be".equals(host) && !segments.isEmpty()) {
                id = segments.get(0);
            } else if ("youtube.com".equals(host) || host.endsWith(".youtube.com")) {
                id = uri.getQueryParameter("v");
                if (id == null && segments.size() >= 2
                        && ("shorts".equals(segments.get(0)) || "live".equals(segments.get(0))
                        || "embed".equals(segments.get(0)))) id = segments.get(1);
            }
            if (id != null && id.matches("[A-Za-z0-9_-]{11}"))
                return "https://www.youtube.com/watch?v=" + id;
        } catch (Exception ignored) { }
        return raw;
    }

    private static int trackRank(AudioStream stream) {
        AudioTrackType type = stream.getAudioTrackType();
        if (type == AudioTrackType.ORIGINAL) return 3;
        if (type == null) return 2;
        if (type == AudioTrackType.DUBBED) return 1;
        return 0;
    }

    /**
     * Match NewPipe's downloader behavior. The previous version sent OkHttp's generic
     * user-agent and forced application/octet-stream on JSON POST requests, which
     * may cause the YouTube API to respond with unparsable content.
     */
    private static final class HttpDownloader extends Downloader {
        private static final String USER_AGENT =
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0";
        private final OkHttpClient client = new OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .build();

        @Override public Response execute(Request request)
                throws IOException, ReCaptchaException {
            String method = request.httpMethod().toUpperCase(java.util.Locale.ROOT);
            byte[] bytes = request.dataToSend();
            RequestBody body = bytes == null ? null : RequestBody.create(bytes);
            if ("POST".equals(method) && body == null) {
                body = RequestBody.create(new byte[0]);
            }
            okhttp3.Request.Builder builder = new okhttp3.Request.Builder()
                    .url(request.url())
                    .method(method, body)
                    .header("User-Agent", USER_AGENT);

            // Preserve headers supplied by NewPipeExtractor, including Content-Type.
            // Using RequestBody.create(data, application/octet-stream) overwrote
            // Content-Type: application/json on YouTube's Innertube POST requests.
            for (Map.Entry<String, List<String>> entry : request.headers().entrySet()) {
                builder.removeHeader(entry.getKey());
                for (String value : entry.getValue()) {
                    builder.addHeader(entry.getKey(), value);
                }
            }

            try (okhttp3.Response response = client.newCall(builder.build()).execute()) {
                if (response.code() == 429) {
                    throw new ReCaptchaException("YouTube meminta verifikasi anti-bot", request.url());
                }
                String responseText = response.body() == null ? "" : response.body().string();
                return new Response(response.code(), response.message(),
                        response.headers().toMultimap(), responseText,
                        response.request().url().toString());
            }
        }
    }
}
