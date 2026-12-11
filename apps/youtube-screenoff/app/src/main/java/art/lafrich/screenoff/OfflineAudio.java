package art.lafrich.screenoff;

import android.content.Context;
import android.net.Uri;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.media.MediaMetadataRetriever;
import org.json.JSONObject;
import java.io.*;
import java.util.*;
import java.security.MessageDigest;

/** Private, persistent offline audio storage. Only complete validated audio files are indexed. */
public final class OfflineAudio {
    public static final java.util.concurrent.atomic.AtomicLong REVISION = new java.util.concurrent.atomic.AtomicLong();
    public static volatile String saving = "";
    public static volatile int percent = -1;
    public static volatile String lastSavedTitle = "";
    public static volatile long lastSavedAt = 0;
    public static volatile String batch = "";
    public static volatile String lastError = "";
    private static final long MAX_BYTES = 150L * 1024 * 1024;
    private static final okhttp3.OkHttpClient HTTP = new okhttp3.OkHttpClient.Builder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(35, java.util.concurrent.TimeUnit.SECONDS).build();
    public static final class Entry {
        public final String id, title, artist;
        public final File file;
        Entry(String id, String title, String artist, File file) {
            this.id = id; this.title = title; this.artist = artist; this.file = file;
        }
    }
    private static File dir(Context c) {
        File folder = new File(c.getFilesDir(), "offline_audio");
        folder.mkdirs(); return folder;
    }
    private static String key(String id) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(id.getBytes("UTF-8"));
            StringBuilder s = new StringBuilder();
            for (byte b : hash) s.append(String.format(Locale.US, "%02x", b & 255));
            return s.toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    private static File audio(Context c, String id) { return new File(dir(c), key(id) + ".audio"); }
    private static File meta(Context c, String id) { return new File(dir(c), key(id) + ".json"); }
    private static Entry read(Context c, File f) {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[4096]; int n;
            while ((n = in.read(b)) != -1) out.write(b, 0, n);
            JSONObject j = new JSONObject(out.toString("UTF-8"));
            String id = j.getString("id");
            File a = audio(c, id);
            if (!a.isFile() || a.length() == 0 || (j.has("bytes") && j.optLong("bytes") != a.length())) return null;
            return new Entry(id, j.getString("title"), j.optString("artist", "Offline"), a);
        } catch (Exception e) { return null; }
    }
    public static Entry find(Context c, String id) {
        return id == null ? null : read(c, meta(c, id));
    }
    public static List<Entry> list(Context c) {
        ArrayList<Entry> entries = new ArrayList<>();
        File[] files = dir(c).listFiles((d,n) -> n.endsWith(".json"));
        if (files != null) for (File f : files) {
            Entry e = read(c, f); if (e != null) entries.add(e);
        }
        entries.sort((a,b) -> a.title.compareToIgnoreCase(b.title));
        return entries;
    }
    public static synchronized void remove(Context c, String id) {
        meta(c,id).delete(); audio(c,id).delete(); REVISION.incrementAndGet();
    }
    private static Entry save(Context c, String id, String title, String artist, InputStream in, long expectedBytes) throws Exception {
        File target = audio(c,id), temp = new File(dir(c), key(id)+".part");
        File mt = new File(dir(c), key(id)+".meta-part");
        try {
            long total = 0;
            int lastPercent = -1;
            try (FileOutputStream out = new FileOutputStream(temp)) {
                byte[] buffer = new byte[65536]; int n;
                while ((n = in.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
                    total += n;
                    if (total > MAX_BYTES) throw new IOException("Track exceeds 150 MB");
                    out.write(buffer,0,n);
                    if (!id.startsWith("local:") && expectedBytes > 0) {
                        int percent = (int)Math.min(99, 100L * total / expectedBytes);
                        if (percent != lastPercent) { OfflineAudio.percent = percent; saving = "Saving audio offline " + percent + "%"; lastPercent = percent; }
                    }
                }
                out.getFD().sync();
            }
            if (total == 0 || (expectedBytes >= 0 && total != expectedBytes)) throw new IOException("Incomplete audio");
            if (!id.startsWith("local:")) { saving = "Checking saved audio…"; percent = 99; }
            // MediaExtractor checks for an actual audio track. Some WebM audio files
            // have no HAS_AUDIO metadata tag despite having a valid audio stream.
            android.media.MediaExtractor extractor = new android.media.MediaExtractor();
            boolean hasAudio = false;
            try {
                extractor.setDataSource(temp.getAbsolutePath());
                for (int i = 0; i < extractor.getTrackCount(); i++) {
                    String mime = extractor.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME);
                    if (mime != null && mime.startsWith("audio/")) {
                        extractor.selectTrack(i);
                        hasAudio = extractor.getSampleTrackIndex() >= 0;
                        if (hasAudio) break;
                        extractor.unselectTrack(i);
                    }
                }
            } finally { extractor.release(); }
            if (!hasAudio) throw new IOException("Saved file does not contain playable audio");
            MediaMetadataRetriever mm = new MediaMetadataRetriever();
            try {
                mm.setDataSource(temp.getAbsolutePath());
                String name = mm.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
                String by = mm.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
                if (id.startsWith("local:") && name != null && !name.trim().isEmpty()) title = name;
                if (by != null && !by.trim().isEmpty()) artist = by;
            } catch (RuntimeException ignored) {
                // Metadata is optional after checking the real audio track.
            } finally { mm.release(); }
            JSONObject j = new JSONObject();
            j.put("id",id); j.put("title",title); j.put("artist",artist); j.put("bytes",total);
            try (FileOutputStream out = new FileOutputStream(mt)) {
                out.write(j.toString().getBytes("UTF-8"));
                out.getFD().sync();
            }
            if (!temp.renameTo(target)) throw new IOException("Cannot store audio");
            if (!mt.renameTo(meta(c,id))) { target.delete(); throw new IOException("Cannot index audio"); }
            lastSavedTitle = title;
            lastSavedAt = android.os.SystemClock.elapsedRealtime();
            REVISION.incrementAndGet();
            return new Entry(id,title,artist,target);
        } finally { temp.delete(); mt.delete(); }
    }
    public static synchronized Entry importFile(Context c, Uri uri) throws Exception {
        String name = "Local audio";
        try (Cursor cursor = c.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null,null,null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        }
        if (name == null) name = "Local audio";
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("Cannot open file");
            return save(c, "local:"+UUID.randomUUID(), name, "Local audio", in, -1);
        }
    }
    public static synchronized Entry downloadAuthorized(Context c, String id) throws Exception {
        Entry existing = find(c,id);
        if (existing != null) return existing;
        if (id.startsWith("local:")) throw new IOException("Local file missing");
        saving = "Finding audio…"; percent = -1;
        YouTubeResolver.Result r = YouTubeResolver.resolve(id);
        saving = "Connecting to audio…";
        okhttp3.Request req = new okhttp3.Request.Builder().url(r.audioUrl).build();
        try (okhttp3.Response response = HTTP.newCall(req).execute()) {
            if (response.code() != 200 || response.body() == null) throw new IOException("Audio source returned HTTP "+response.code()+"; no offline copy saved");
            okhttp3.ResponseBody body = response.body();
            if (body.contentLength() > MAX_BYTES) throw new IOException("Track exceeds 150 MB");
            saving = "Saving audio offline…"; percent = body.contentLength() > 0 ? 0 : -1;
            try (InputStream in = body.byteStream()) {
                return save(c,id,r.title,"YouTube / Music",in,body.contentLength());
            }
        }
    }
    public static boolean connected(Context c) {
        android.net.ConnectivityManager manager = (android.net.ConnectivityManager)c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (manager == null) return false;
        android.net.Network network = manager.getActiveNetwork();
        android.net.NetworkCapabilities caps = manager.getNetworkCapabilities(network);
        return caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }
}
