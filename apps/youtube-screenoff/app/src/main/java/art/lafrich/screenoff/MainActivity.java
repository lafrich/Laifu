package art.lafrich.screenoff;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.content.res.ColorStateList;
import android.widget.ImageView;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;

import com.google.common.util.concurrent.ListenableFuture;
import org.json.JSONArray;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Browser tabs + one native Media3 mini-player.
 *
 * MediaController talks to PlaybackService; the WebView and Activity can be
 * backgrounded/hidden without stopping playback. One MediaSession powers the
 * Android lock-screen/media notification and this app's mini-player.
 */
public final class MainActivity extends Activity {
    private static final int YOUTUBE = 0;
    private static final int MUSIC = 1;
    private static final int PLAYER_TAB = 2;
    private static final int HISTORY_TAB = 3;
    // Windows XP-inspired classic palette.
    private static final int INK = 0xff202020;
    private static final int PAPER = 0xfff5f4ef;
    private static final int BG = 0xffece9d8;
    private static final int RED = 0xff245edb;
    private static final int MUTED = 0xff555555;
    private static final int LCD = INK;
    private static final int PANEL = PAPER;

    private final WebView[] pages = new WebView[2];
    private final String[] addressDrafts = {"", ""};
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private int currentTab = YOUTUBE;
    private int lastBrowserTab = YOUTUBE;
    private boolean musicLoaded;
    private boolean dragging;
    private boolean destroyed;
    private boolean tickerRunning;

    private EditText address;
    private TextView hint;
    private TextView miniTitle;
    private TextView miniQueue;
    private TextView timeInfo;
    private TextView detailTitle;
    private TextView queueDetails;
    private Button youtubeTab;
    private Button musicTab;
    private Button playerTab;
    private Button historyTab;
    private LinearLayout historyList;
    private ScrollView historyPage;
    private Button playButton;
    private Button playPauseBtn;
    private Button prevBtn;
    private Button nextBtn;
    private Button speedBtn;
    private SeekBar progress;
    private LinearLayout linkRow;
    private LinearLayout playRow;
    private FrameLayout browserHolder;
    private ScrollView detailPage;

    private ListenableFuture<MediaController> controllerFuture;
    private MediaController controller;

    private final Player.Listener listener = new Player.Listener() {
        @Override public void onEvents(Player player, Player.Events events) {
            refreshPlayer();
        }
    };
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!tickerRunning || destroyed) return;
            refreshProgress();
            uiHandler.postDelayed(this, 500);
        }
    };

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(7), dp(7), dp(7), dp(5));

        LinearLayout brandRow = new LinearLayout(this);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);
        brandRow.setPadding(dp(9), dp(5), dp(9), dp(5));
        brandRow.setBackground(classicSurface(0xff4286ed, 0xff1645a0, 0xff17438d));
        android.widget.ImageView brandIcon = new android.widget.ImageView(this);
        brandIcon.setImageResource(R.drawable.classic_player_icon);
        LinearLayout.LayoutParams brandIconParams = new LinearLayout.LayoutParams(dp(26), dp(26));
        brandIconParams.rightMargin = dp(6);
        brandRow.addView(brandIcon, brandIconParams);
        TextView heading = label("Free Youtube", 16, Color.WHITE, true);
        heading.setSingleLine(true);
        brandRow.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        brandRow.addView(label("by Lafrich", 10, 0xffe7efff, false));
        root.addView(brandRow, new LinearLayout.LayoutParams(-1, dp(35)));

        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setPadding(0, dp(5), 0, 0);
        youtubeTab = button("Video", PAPER);
        musicTab = button("Music", PAPER);
        playerTab = button("Player", PAPER);
        historyTab = button("History", PAPER);
        tabRow.addView(youtubeTab, tabParams(0));
        tabRow.addView(musicTab, tabParams(5));
        tabRow.addView(playerTab, tabParams(5));
        tabRow.addView(historyTab, tabParams(5));
        root.addView(tabRow);
        youtubeTab.setOnClickListener(v -> switchTo(YOUTUBE));
        musicTab.setOnClickListener(v -> switchTo(MUSIC));
        playerTab.setOnClickListener(v -> switchTo(PLAYER_TAB));
        historyTab.setOnClickListener(v -> switchTo(HISTORY_TAB));

        linkRow = new LinearLayout(this);
        linkRow.setOrientation(LinearLayout.HORIZONTAL);
        address = new EditText(this);
        address.setSingleLine(true);
        address.setTextColor(INK);
        address.setHintTextColor(MUTED);
        address.setTextSize(13);
        address.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        address.setHint("Search video, music, or paste link");
        address.setPadding(dp(12), 0, dp(8), 0);
        address.setBackground(lcd());
        linkRow.addView(address, new LinearLayout.LayoutParams(0, dp(48), 1));

        Button go = button("Go", RED);
        LinearLayout.LayoutParams goParams = new LinearLayout.LayoutParams(dp(72), dp(48));
        goParams.leftMargin = dp(8);
        linkRow.addView(go, goParams);
        go.setOnClickListener(v -> navigate());
        LinearLayout.LayoutParams linkParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        linkParams.topMargin = dp(10);
        root.addView(linkRow, linkParams);

        FrameLayout contentHost = new FrameLayout(this);
        LinearLayout.LayoutParams contentParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
        contentParams.topMargin = dp(10);
        root.addView(contentHost, contentParams);

        browserHolder = new FrameLayout(this);
        pages[YOUTUBE] = makeBrowser();
        pages[MUSIC] = makeBrowser();
        browserHolder.addView(pages[YOUTUBE], new FrameLayout.LayoutParams(-1, -1));
        browserHolder.addView(pages[MUSIC], new FrameLayout.LayoutParams(-1, -1));
        pages[MUSIC].setVisibility(View.GONE);
        contentHost.addView(browserHolder, new FrameLayout.LayoutParams(-1, -1));

        detailPage = makeDetailPage();
        detailPage.setVisibility(View.GONE);
        contentHost.addView(detailPage, new FrameLayout.LayoutParams(-1, -1));

        historyPage = makeHistoryPage();
        historyPage.setVisibility(View.GONE);
        contentHost.addView(historyPage, new FrameLayout.LayoutParams(-1, -1));

        playRow = new LinearLayout(this);
        playRow.setOrientation(LinearLayout.HORIZONTAL);
        playButton = button("Play now", RED);
        playRow.addView(playButton, new LinearLayout.LayoutParams(0, dp(50), 1));
        playButton.setOnClickListener(v -> playSelected(false));

        Button enqueueButton = button("+ Queue", 0xff303b50);
        LinearLayout.LayoutParams queueParams = new LinearLayout.LayoutParams(0, dp(50), 0.65f);
        queueParams.leftMargin = dp(8);
        playRow.addView(enqueueButton, queueParams);
        enqueueButton.setOnClickListener(v -> playSelected(true));
        Button albumButton = button("Album / list", PAPER);
        LinearLayout.LayoutParams albumParams = new LinearLayout.LayoutParams(0, dp(50), 0.85f);
        albumParams.leftMargin = dp(5);
        playRow.addView(albumButton, albumParams);
        albumButton.setOnClickListener(v -> chooseAlbumAction());
        LinearLayout.LayoutParams controlsParams = new LinearLayout.LayoutParams(-1, dp(50));
        controlsParams.topMargin = dp(8);
        root.addView(playRow, controlsParams);

        root.addView(makeMiniPlayer());

        hint = new TextView(this);
        hint.setTextColor(MUTED);
        hint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        hint.setTextSize(11);
        hint.setPadding(dp(3), dp(7), dp(3), dp(2));
        root.addView(hint);

        setContentView(root);
        updateTabs();
        refreshPlayer();
        pages[YOUTUBE].loadUrl("https://m.youtube.com/");
        consumeSharedIntent(getIntent());
        connectPlayer();
    }

    private LinearLayout.LayoutParams tabParams(int left) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(42), 1);
        p.leftMargin = dp(left);
        return p;
    }

    private ScrollView makeDetailPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout detail = new LinearLayout(this);
        detail.setOrientation(LinearLayout.VERTICAL);
        detail.setPadding(dp(16), dp(18), dp(16), dp(18));

        TextView eyebrow = label("Now playing", 17, RED, true);
        eyebrow.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        detail.addView(eyebrow);

        detailTitle = label("Nothing playing yet", 23, INK, true);
        detailTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        detailTitle.setBackground(lcd());
        detailTitle.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(-1, -2);
        titleParams.topMargin = dp(8);
        detail.addView(detailTitle, titleParams);

        TextView desc = label(
                "Kontrol player selalu tersedia di bagian bawah, termasuk saat kamu berpindah tab.",
                13, MUTED, false);
        LinearLayout.LayoutParams descParams = new LinearLayout.LayoutParams(-1, -2);
        descParams.topMargin = dp(8);
        detail.addView(desc, descParams);

        LinearLayout queueHeader = new LinearLayout(this);
        queueHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView upnext = label("Playlist", 15, INK, true);
        queueHeader.addView(upnext, new LinearLayout.LayoutParams(0, -2, 1));
        Button clearPlaylist = button("Clear playlist", PAPER);
        queueHeader.addView(clearPlaylist, new LinearLayout.LayoutParams(dp(112), dp(40)));
        clearPlaylist.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setTitle("Clear playlist?")
                .setMessage("Stop playback and remove all queued tracks? History will be kept.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear", (dialog, which) -> {
                    Intent intent = new Intent(this, PlaybackService.class);
                    intent.setAction(PlaybackService.ACTION_CLEAR_QUEUE);
                    startService(intent);
                }).show());
        LinearLayout.LayoutParams queueHeadingParams = new LinearLayout.LayoutParams(-1, -2);
        queueHeadingParams.topMargin = dp(16);
        detail.addView(queueHeader, queueHeadingParams);

        queueDetails = label("No tracks in queue", 14, INK, false);
        queueDetails.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        queueDetails.setBackground(lcd());
        queueDetails.setPadding(dp(12), dp(12), dp(12), dp(12));
        queueDetails.setLineSpacing(dp(6), 1);
        LinearLayout.LayoutParams queueListParams = new LinearLayout.LayoutParams(-1, -2);
        queueListParams.topMargin = dp(12);
        detail.addView(queueDetails, queueListParams);

        LinearLayout savedRow = new LinearLayout(this);
        Button savePlaylist = button("Save playlist", PAPER);
        Button savedPlaylists = button("Saved playlists", PAPER);
        savedRow.addView(savePlaylist, new LinearLayout.LayoutParams(0, dp(44), 1));
        LinearLayout.LayoutParams savedParams = new LinearLayout.LayoutParams(0, dp(44), 1);
        savedParams.leftMargin = dp(6);
        savedRow.addView(savedPlaylists, savedParams);
        LinearLayout.LayoutParams savedRowParams = new LinearLayout.LayoutParams(-1, -2);
        savedRowParams.topMargin = dp(10);
        detail.addView(savedRow, savedRowParams);
        savePlaylist.setOnClickListener(v -> saveCurrentPlaylist());
        savedPlaylists.setOnClickListener(v -> showSavedPlaylists());

        TextView note = label(
                "Add songs with + Queue, or import an entire album with Album / list. Save after all tracks finish loading.",
                12, MUTED, false);
        LinearLayout.LayoutParams noteParams = new LinearLayout.LayoutParams(-1, -2);
        noteParams.topMargin = dp(12);
        detail.addView(note, noteParams);
        scroll.addView(detail);
        return scroll;
    }

    private ScrollView makeHistoryPage() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(5), dp(10), dp(5), dp(10));

        LinearLayout headingRow = new LinearLayout(this);
        headingRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label("Recently played", 20, INK, true);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        headingRow.addView(title, new LinearLayout.LayoutParams(0, dp(44), 1));
        Button erase = button("CLEAR", 0xff3c4457);
        headingRow.addView(erase, new LinearLayout.LayoutParams(dp(76), dp(38)));
        erase.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setTitle("Hapus riwayat?")
                .setMessage("Semua riwayat pemutaran di HP ini akan dihapus.")
                .setNegativeButton("BATAL", null)
                .setPositiveButton("HAPUS", (dialog, which) -> {
                    PlaybackHistory.clear(this);
                    refreshHistory();
                }).show());
        outer.addView(headingRow);

        TextView explanation = label(
                "50 LAST TRACKS   /   SAVED ON THIS DEVICE\nRESUME: LANJUT  •  RESTART: AWAL",
                11, MUTED, false);
        explanation.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        explanation.setPadding(dp(3), dp(7), dp(3), dp(12));
        outer.addView(explanation);

        historyList = new LinearLayout(this);
        historyList.setOrientation(LinearLayout.VERTICAL);
        outer.addView(historyList);
        scroll.addView(outer);
        return scroll;
    }

    private void refreshHistory() {
        if (historyList == null) return;
        historyList.removeAllViews();
        java.util.List<PlaybackHistory.Entry> entries = PlaybackHistory.list(this);
        if (entries.isEmpty()) {
            TextView empty = label(
                    "NO HISTORY\n\nPutar video atau musik. Riwayat akan tercatat saat audio mulai diputar.",
                    13, LCD, false);
            empty.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            empty.setBackground(lcd());
            empty.setPadding(dp(16), dp(22), dp(16), dp(22));
            historyList.addView(empty);
            return;
        }
        java.text.SimpleDateFormat date =
                new java.text.SimpleDateFormat("dd MMM  HH:mm", Locale.getDefault());
        int number = 1;
        for (PlaybackHistory.Entry entry : entries) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(lcd());
            card.setPadding(dp(12), dp(10), dp(12), dp(12));

            TextView title = label(
                    String.format(Locale.US, "%02d  %s", number++, entry.title),
                    13, LCD, true);
            title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            title.setMaxLines(2);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            card.addView(title);

            String details = date.format(new java.util.Date(entry.playedAt))
                    + "   /   LAST POS " + formatTime(entry.positionMs);
            TextView info = label(details, 11, MUTED, false);
            info.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            LinearLayout.LayoutParams infoParams = new LinearLayout.LayoutParams(-1, -2);
            infoParams.topMargin = dp(5);
            card.addView(info, infoParams);

            LinearLayout actions = new LinearLayout(this);
            LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(-1, dp(40));
            actionsParams.topMargin = dp(9);
            Button resume = button("▶ LANJUT", 0xff416047);
            Button restart = button("↻ AWAL", 0xff39435a);
            Button queue = button("+ Queue", 0xff39435a);
            actions.addView(resume, new LinearLayout.LayoutParams(0, dp(40), 1));
            LinearLayout.LayoutParams restartParams = new LinearLayout.LayoutParams(0, dp(40), .8f);
            restartParams.leftMargin = dp(5);
            actions.addView(restart, restartParams);
            LinearLayout.LayoutParams queueParams = new LinearLayout.LayoutParams(0, dp(40), .85f);
            queueParams.leftMargin = dp(5);
            actions.addView(queue, queueParams);
            resume.setOnClickListener(v -> playHistory(entry, true, false));
            restart.setOnClickListener(v -> playHistory(entry, false, false));
            queue.setOnClickListener(v -> playHistory(entry, false, true));
            card.addView(actions, actionsParams);

            LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(-1, -2);
            cardParams.bottomMargin = dp(8);
            historyList.addView(card, cardParams);
        }
    }

    private void playHistory(PlaybackHistory.Entry entry, boolean resume, boolean queue) {
        Intent i = new Intent(this, PlaybackService.class);
        i.setAction(queue ? PlaybackService.ACTION_QUEUE_URL : PlaybackService.ACTION_PLAY_URL);
        i.putExtra(PlaybackService.EXTRA_URL, entry.url);
        if (resume && !queue) i.putExtra(
                PlaybackService.EXTRA_POSITION_MS, entry.positionMs);
        startService(i);
        toast(queue ? "Menambahkan ke antrean…" :
                resume ? "Melanjutkan lagu…" : "Memutar dari awal…");
    }

    private LinearLayout makeMiniPlayer() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(10), dp(9), dp(10), dp(10));
        card.setBackground(classicSurface(0xfff5f4ef, 0xffece9d8, 0xffaca899));
        LinearLayout.LayoutParams outerParams = new LinearLayout.LayoutParams(-1, -2);
        outerParams.topMargin = dp(8);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        miniTitle = label("Nothing playing", 15, INK, true);
        miniTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        miniTitle.setPadding(dp(8), dp(6), dp(8), dp(6));
        miniTitle.setSingleLine(true);
        miniTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(miniTitle, new LinearLayout.LayoutParams(0, -2, 1));
        miniQueue = label("0/0", 11, RED, false);
        miniQueue.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        miniQueue.setPadding(dp(4), dp(6), dp(8), dp(6));
        LinearLayout.LayoutParams queuePosition = new LinearLayout.LayoutParams(-2, -2);
        queuePosition.leftMargin = dp(8);
        head.addView(miniQueue, queuePosition);
        head.setBackground(lcd());
        card.addView(head);

        LinearLayout timeline = new LinearLayout(this);
        timeline.setOrientation(LinearLayout.HORIZONTAL);
        progress = new SeekBar(this);
        progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(RED));
        progress.setThumbTintList(ColorStateList.valueOf(RED));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(0xffb7b4a5));
        timeline.addView(progress, new LinearLayout.LayoutParams(0, dp(32), 1));
        timeInfo = label("00:00 / --:--", 11, INK, false);
        timeInfo.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        timeInfo.setGravity(Gravity.CENTER_VERTICAL);
        timeline.addView(timeInfo, new LinearLayout.LayoutParams(-2, dp(32)));
        card.addView(timeline);
        progress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar seekBar) {
                dragging = true;
            }
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                dragging = false;
                if (controller == null) return;
                long d = controller.getDuration();
                if (d > 0 && d != C.TIME_UNSET) {
                    controller.seekTo((long) ((double) d * seekBar.getProgress() / 1000.0));
                }
            }
            @Override public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) { }
        });

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Button backward = button("−15", PAPER);
        prevBtn = button("⏮", PAPER);
        playPauseBtn = button("▶", RED);
        nextBtn = button("⏭", PAPER);
        Button forward = button("+15", PAPER);
        speedBtn = button("1×", PAPER);
        Button[] all = {backward, prevBtn, playPauseBtn, nextBtn, forward, speedBtn};
        for (int i = 0; i < all.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(42), 1);
            if (i != 0) p.leftMargin = dp(4);
            buttons.addView(all[i], p);
        }
        backward.setOnClickListener(v -> jump(-15000));
        forward.setOnClickListener(v -> jump(15000));
        prevBtn.setOnClickListener(v -> previousTrack());
        nextBtn.setOnClickListener(v -> nextTrack());
        playPauseBtn.setOnClickListener(v -> togglePlayback());
        speedBtn.setOnClickListener(v -> cycleSpeed());
        card.addView(buttons);

        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.addView(card, outerParams);
        return wrapper;
    }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextColor(color);
        t.setTextSize(size);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private void connectPlayer() {
        SessionToken token = new SessionToken(
                this, new ComponentName(this, PlaybackService.class));
        controllerFuture = new MediaController.Builder(this, token).buildAsync();
        controllerFuture.addListener(() -> {
            if (destroyed) return;
            try {
                controller = controllerFuture.get();
                controller.addListener(listener);
                refreshPlayer();
            } catch (Exception e) {
                hint.setText("Gagal menghubungkan player. Coba tutup lalu buka lagi aplikasi.");
            }
        }, command -> runOnUiThread(command));
    }

    private void refreshPlayer() {
        if (miniTitle == null) return;

        boolean hasItem = controller != null && controller.getMediaItemCount() > 0;
        int count = hasItem ? controller.getMediaItemCount() : 0;
        int index = hasItem ? controller.getCurrentMediaItemIndex() : 0;
        MediaItem item = hasItem ? controller.getCurrentMediaItem() : null;
        CharSequence title = item == null ? null : item.mediaMetadata.title;
        String name = title == null || title.length() == 0
                ? (hasItem ? "Track " + (index + 1) : "Belum ada lagu") : title.toString();

        miniTitle.setText(name);
        miniQueue.setText(hasItem ? (index + 1) + "/" + count : "0/0");
        if (detailTitle != null) detailTitle.setText(name);

        if (playPauseBtn != null) {
            playPauseBtn.setText(controller != null && controller.getPlayWhenReady() ? "Ⅱ" : "▶");
            playPauseBtn.setEnabled(hasItem);
            prevBtn.setEnabled(hasItem && controller.hasPreviousMediaItem());
            nextBtn.setEnabled(hasItem && controller.hasNextMediaItem());
            speedBtn.setEnabled(hasItem);
        }
        if (speedBtn != null && hasItem) {
            speedBtn.setText(formatSpeed(controller.getPlaybackParameters().speed));
        }
        if (queueDetails != null) {
            if (!hasItem) {
                queueDetails.setText("Belum ada lagu dalam antrean.");
            } else {
                StringBuilder s = new StringBuilder();
                for (int i = 0; i < count; i++) {
                    CharSequence label = controller.getMediaItemAt(i).mediaMetadata.title;
                    s.append(i == index ? "▶ " : "    ");
                    s.append(i + 1).append(". ");
                    s.append(label == null ? "Lagu " + (i + 1) : label);
                    if (i + 1 < count) s.append("\n");
                }
                queueDetails.setText(s.toString());
            }
        }
        refreshProgress();
    }

    private void refreshProgress() {
        if (progress == null || timeInfo == null) return;
        if (controller == null || controller.getMediaItemCount() == 0) {
            progress.setEnabled(false);
            if (!dragging) progress.setProgress(0);
            timeInfo.setText("00:00 / --:--");
            return;
        }
        long duration = controller.getDuration();
        long position = Math.max(0, controller.getCurrentPosition());
        boolean canSeek = duration != C.TIME_UNSET && duration > 0;
        progress.setEnabled(canSeek);
        if (!dragging && canSeek) {
            progress.setProgress((int) Math.min(1000, position * 1000L / duration));
        }
        timeInfo.setText(formatTime(position) + " / " + (canSeek ? formatTime(duration) : "--:--"));
    }

    private String formatTime(long ms) {
        long total = Math.max(0, ms / 1000);
        if (total >= 3600) return String.format(Locale.US, "%d:%02d:%02d",
                total / 3600, (total / 60) % 60, total % 60);
        return String.format(Locale.US, "%02d:%02d", total / 60, total % 60);
    }

    private String formatSpeed(float value) {
        return (value == (int) value ? String.valueOf((int) value) : String.valueOf(value)) + "×";
    }

    private void togglePlayback() {
        if (controller == null || controller.getMediaItemCount() == 0) return;
        if (controller.getPlayWhenReady()) controller.pause();
        else controller.play();
        refreshPlayer();
    }

    private void previousTrack() {
        if (controller == null || controller.getMediaItemCount() == 0) return;
        if (controller.getCurrentPosition() > 3000L) controller.seekTo(0);
        else if (controller.hasPreviousMediaItem()) controller.seekToPreviousMediaItem();
        else controller.seekTo(0);
        refreshPlayer();
    }

    private void nextTrack() {
        if (controller == null) return;
        if (controller.hasNextMediaItem()) controller.seekToNextMediaItem();
        else toast("Antrean habis. Pilih lagu lain lalu tekan + ANTREAN.");
        refreshPlayer();
    }

    private void jump(long offset) {
        if (controller == null || controller.getMediaItemCount() == 0) return;
        long target = Math.max(0, controller.getCurrentPosition() + offset);
        long duration = controller.getDuration();
        if (duration > 0 && duration != C.TIME_UNSET) target = Math.min(target, duration);
        controller.seekTo(target);
        refreshProgress();
    }

    private void cycleSpeed() {
        if (controller == null || controller.getMediaItemCount() == 0) return;
        float current = controller.getPlaybackParameters().speed;
        float next = current < 1.25f ? 1.25f
                : current < 1.5f ? 1.5f : current < 2f ? 2f : 1f;
        controller.setPlaybackSpeed(next);
        speedBtn.setText(formatSpeed(next));
    }

    private WebView makeBrowser() {
        WebView w = new WebView(this);
        w.setBackgroundColor(PAPER);
        w.getSettings().setJavaScriptEnabled(true);
        w.getSettings().setDomStorageEnabled(true);
        w.getSettings().setMediaPlaybackRequiresUserGesture(true);
        w.setWebChromeClient(new WebChromeClient());
        w.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String scheme = request.getUrl().getScheme();
                return !("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme));
            }
            @Override public void onPageFinished(WebView view, String url) {
                int index = view == pages[MUSIC] ? MUSIC : YOUTUBE;
                if (address != null && !address.hasFocus()) {
                    addressDrafts[index] = url;
                    if (currentTab == index) address.setText(url);
                }
            }
        });
        return w;
    }

    private void switchTo(int tab) {
        if (tab < 0 || tab > HISTORY_TAB) return;
        if (tab != currentTab) {
            if (currentTab == YOUTUBE || currentTab == MUSIC) {
                addressDrafts[currentTab] = address.getText().toString();
                pauseWebAudio(pages[currentTab]);
                pages[currentTab].onPause();
            }
            currentTab = tab;
            if (tab == YOUTUBE || tab == MUSIC) {
                lastBrowserTab = tab;
                pages[tab].onResume();
                address.setText(addressDrafts[tab]);
            }
        }
        if (tab == MUSIC && !musicLoaded) {
            musicLoaded = true;
            pages[MUSIC].loadUrl("https://music.youtube.com/");
        }
        address.clearFocus();
        updateTabs();
        if (tab == HISTORY_TAB) refreshHistory();
    }

    private void updateTabs() {
        Button[] tabs = {youtubeTab, musicTab, playerTab, historyTab};
        for (int i = 0; i < tabs.length; i++) {
            boolean active = currentTab == i;
            tabs[i].setTextColor(active ? Color.WHITE : INK);
            tabs[i].setBackground(classicButton(active));
        }

        boolean browser = currentTab == YOUTUBE || currentTab == MUSIC;
        browserHolder.setVisibility(browser ? View.VISIBLE : View.GONE);
        detailPage.setVisibility(currentTab == PLAYER_TAB ? View.VISIBLE : View.GONE);
        historyPage.setVisibility(currentTab == HISTORY_TAB ? View.VISIBLE : View.GONE);
        linkRow.setVisibility(browser ? View.VISIBLE : View.GONE);
        playRow.setVisibility(browser ? View.VISIBLE : View.GONE);
        pages[YOUTUBE].setVisibility(currentTab == YOUTUBE ? View.VISIBLE : View.GONE);
        pages[MUSIC].setVisibility(currentTab == MUSIC ? View.VISIBLE : View.GONE);
        if (browser) {
            address.setHint(currentTab == MUSIC
                    ? "Search songs, albums or paste link"
                    : "Search videos, playlists or paste link");
        }
        hint.setText(currentTab == HISTORY_TAB
                ? "✎  Recent tracks saved on your phone • Resume anytime"
                : currentTab == PLAYER_TAB
                ? "Background audio • Screen off"
                : "Play a track or import an album / playlist");
    }

    private WebView activeBrowser() {
        return pages[(currentTab == YOUTUBE || currentTab == MUSIC)
                ? currentTab : lastBrowserTab];
    }

    private void navigate() {
        if (currentTab == PLAYER_TAB || currentTab == HISTORY_TAB) return;
        String value = address.getText().toString().trim();
        if (value.isEmpty()) return;
        if (!value.startsWith("https://") && !value.startsWith("http://")) {
            if (value.matches("(?i)^(www\\.)?(m\\.|music\\.)?youtube\\.com/.*")
                    || value.matches("(?i)^(www\\.)?youtu\\.be/.*")) {
                value = "https://" + value;
            } else {
                value = currentTab == MUSIC
                        ? "https://music.youtube.com/search?q=" + Uri.encode(value)
                        : "https://m.youtube.com/results?search_query=" + Uri.encode(value);
            }
        }
        Uri uri = Uri.parse(value);
        if (!"https".equalsIgnoreCase(uri.getScheme())
                && !"http".equalsIgnoreCase(uri.getScheme())) {
            toast("Alamat tidak didukung");
            return;
        }
        addressDrafts[currentTab] = value;
        ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(address.getWindowToken(), 0);
        address.clearFocus();
        activeBrowser().loadUrl(value);
    }

    private void playSelected(boolean enqueue) {
        if (currentTab == PLAYER_TAB || currentTab == HISTORY_TAB) {
            toast("Buka tab YouTube atau Music untuk memilih lagu.");
            return;
        }
        String typedLink = address.getText().toString().trim();
        WebView web = activeBrowser();
        if (address.hasFocus() && isPlaylistPage(typedLink)) {
            sendAlbumCommand(typedLink, enqueue);
            return;
        }
        if (address.hasFocus() && isYouTubeVideo(typedLink)) {
            sendAudioCommand(typedLink, enqueue);
            return;
        }
        web.evaluateJavascript("window.location.href", raw -> {
            String currentUrl = web.getUrl();
            try {
                currentUrl = new JSONArray("[" + raw + "]").getString(0);
            } catch (Exception ignored) { }
            if (isPlaylistPage(currentUrl)) {
                sendAlbumCommand(currentUrl, enqueue);
            } else if (isYouTubeVideo(currentUrl)) {
                sendAudioCommand(currentUrl, enqueue);
            } else if (isPlaylistPage(typedLink)) {
                sendAlbumCommand(typedLink, enqueue);
            } else if (isYouTubeVideo(typedLink)) {
                sendAudioCommand(typedLink, enqueue);
            } else {
                toast("Pilih satu video/lagu dulu atau tempel link YouTube watch.");
            }
        });
    }

    private String albumUrl(String link) {
        try {
            Uri uri = Uri.parse(link);
            String host = uri.getHost();
            if (host == null) return null;
            host = host.toLowerCase(Locale.ROOT);
            if (!host.equals("youtube.com") && !host.endsWith(".youtube.com") && !host.equals("youtu.be")) return null;
            String id = uri.getQueryParameter("list");
            if (id == null || !id.matches("[A-Za-z0-9_-]+")) return null;
            return "https://www.youtube.com/playlist?list=" + id;
        } catch (Exception e) { return null; }
    }

    private boolean isPlaylistPage(String link) {
        try {
            return "/playlist".equals(Uri.parse(link).getPath()) && albumUrl(link) != null;
        } catch (Exception e) { return false; }
    }

    private void chooseAlbumAction() {
        String typed = address.getText().toString().trim();
        WebView web = activeBrowser();
        if (address.hasFocus() && albumUrl(typed) != null) {
            showAlbumActions(typed);
            return;
        }
        web.evaluateJavascript("window.location.href", raw -> {
            String current = web.getUrl();
            try { current = new JSONArray("[" + raw + "]").getString(0); }
            catch (Exception ignored) { }
            if (albumUrl(current) != null) {
                showAlbumActions(current);
            } else if (albumUrl(typed) != null) {
                showAlbumActions(typed);
            } else {
                web.evaluateJavascript("(function(){var a=document.querySelectorAll('a[href]');for(var i=0;i<a.length;i++){try{var u=new URL(a[i].href,location.href);var id=u.searchParams.get('list');if(id&&id.indexOf('OLAK5uy_')===0)return 'https://www.youtube.com/playlist?list='+id;}catch(e){}}return '';})()", found -> {
                    String link = "";
                    try { link = new JSONArray("[" + found + "]").getString(0); }
                    catch (Exception ignored) { }
                    if (albumUrl(link) != null) showAlbumActions(link);
                    else promptAlbumLink();
                });
            }
        });
    }

    private void promptAlbumLink() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("YouTube / YouTube Music playlist link");
        new android.app.AlertDialog.Builder(this)
                .setTitle("Import album / playlist")
                .setMessage("Open an album or paste its public Share link containing list=.")
                .setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Continue", (d,w) -> {
                    String link = input.getText().toString().trim();
                    if (albumUrl(link) != null) showAlbumActions(link);
                    else toast("Link album/playlist tidak valid.");
                }).show();
    }

    private void showAlbumActions(String link) {
        new android.app.AlertDialog.Builder(this)
                .setTitle("Import album / playlist")
                .setItems(new String[]{"Play all now", "Add all to queue"}, (d,w) -> sendAlbumCommand(link, w == 1))
                .setNegativeButton("Cancel", null).show();
    }

    private void sendAlbumCommand(String link, boolean append) {
        String url = albumUrl(link);
        if (url == null) { toast("Link album/playlist tidak valid."); return; }
        pauseWebAudio(activeBrowser());
        Intent intent = new Intent(this, PlaybackService.class);
        intent.setAction(append ? PlaybackService.ACTION_QUEUE_ALBUM : PlaybackService.ACTION_PLAY_ALBUM);
        intent.putExtra(PlaybackService.EXTRA_URL, url);
        startService(intent);
        switchTo(PLAYER_TAB);
        toast("Loading album tracks in order…");
    }

    private android.content.SharedPreferences playlistPrefs() {
        return getSharedPreferences("saved_playlists_v1", MODE_PRIVATE);
    }

    private JSONArray readSavedPlaylists() {
        try { return new JSONArray(playlistPrefs().getString("lists", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    private void writeSavedPlaylists(JSONArray lists) {
        playlistPrefs().edit().putString("lists", lists.toString()).apply();
    }

    private void saveCurrentPlaylist() {
        if (controller == null || controller.getMediaItemCount() == 0) {
            toast("Playlist masih kosong.");
            return;
        }
        JSONArray tracks = new JSONArray();
        for (int i = 0; i < controller.getMediaItemCount(); i++) {
            MediaItem item = controller.getMediaItemAt(i);
            if (isYouTubeVideo(item.mediaId)) tracks.put(item.mediaId);
        }
        if (tracks.length() == 0) { toast("Tidak ada track untuk disimpan."); return; }
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("Playlist name");
        new android.app.AlertDialog.Builder(this)
                .setTitle("Save playlist (" + tracks.length() + " tracks)")
                .setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d,w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) name = "Playlist " + new java.text.SimpleDateFormat("dd MMM HH:mm", Locale.US).format(new java.util.Date());
                    try {
                        org.json.JSONObject entry = new org.json.JSONObject();
                        entry.put("name", name);
                        entry.put("tracks", tracks);
                        JSONArray lists = readSavedPlaylists();
                        lists.put(entry);
                        writeSavedPlaylists(lists);
                        toast("Saved: " + name);
                    } catch (Exception e) { toast("Could not save playlist."); }
                }).show();
    }

    private void showSavedPlaylists() {
        JSONArray lists = readSavedPlaylists();
        if (lists.length() == 0) {
            new android.app.AlertDialog.Builder(this).setTitle("Saved playlists")
                    .setMessage("No saved playlists. Add tracks, then choose Save playlist.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        String[] names = new String[lists.length()];
        for (int i = 0; i < names.length; i++) {
            org.json.JSONObject entry = lists.optJSONObject(i);
            JSONArray tracks = entry == null ? null : entry.optJSONArray("tracks");
            names[i] = (entry == null ? "Playlist" : entry.optString("name", "Playlist"))
                    + "  (" + (tracks == null ? 0 : tracks.length()) + " tracks)";
        }
        new android.app.AlertDialog.Builder(this).setTitle("Saved playlists")
                .setItems(names, (d,w) -> savedPlaylistActions(lists, w))
                .setNegativeButton("Close", null).show();
    }

    private void savedPlaylistActions(JSONArray lists, int index) {
        org.json.JSONObject entry = lists.optJSONObject(index);
        if (entry == null) return;
        new android.app.AlertDialog.Builder(this).setTitle(entry.optString("name", "Playlist"))
                .setItems(new String[]{"Play all now", "Add all to queue", "Rename", "Delete"}, (d,w) -> {
                    if (w == 0 || w == 1) {
                        JSONArray tracks = entry.optJSONArray("tracks");
                        java.util.ArrayList<String> urls = new java.util.ArrayList<>();
                        if (tracks != null) for (int i = 0; i < tracks.length(); i++) {
                            String url = tracks.optString(i);
                            if (isYouTubeVideo(url)) urls.add(url);
                        }
                        if (urls.isEmpty()) { toast("Playlist kosong."); return; }
                        Intent intent = new Intent(this, PlaybackService.class);
                        intent.setAction(w == 0 ? PlaybackService.ACTION_PLAY_LIST : PlaybackService.ACTION_QUEUE_LIST);
                        intent.putStringArrayListExtra(PlaybackService.EXTRA_URLS, urls);
                        startService(intent);
                        toast("Loading saved playlist…");
                    } else if (w == 2) {
                        EditText input = new EditText(this);
                        input.setSingleLine(true);
                        input.setText(entry.optString("name"));
                        new android.app.AlertDialog.Builder(this).setTitle("Rename playlist").setView(input)
                                .setNegativeButton("Cancel", null).setPositiveButton("Save", (dialog,which) -> {
                                    String name = input.getText().toString().trim();
                                    if (!name.isEmpty()) try {
                                        entry.put("name", name);
                                        writeSavedPlaylists(lists);
                                    } catch (Exception ignored) { }
                                    showSavedPlaylists();
                                }).show();
                    } else {
                        new android.app.AlertDialog.Builder(this).setTitle("Delete saved playlist?")
                                .setMessage("This removes the saved list, not the current queue or history.")
                                .setNegativeButton("Cancel", null).setPositiveButton("Delete", (dialog,which) -> {
                                    lists.remove(index);
                                    writeSavedPlaylists(lists);
                                    showSavedPlaylists();
                                }).show();
                    }
                }).setNegativeButton("Back", (d,w) -> showSavedPlaylists()).show();
    }

    private boolean isYouTubeVideo(String link) {
        try {
            Uri uri = Uri.parse(link);
            String host = uri.getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            if ("youtu.be".equals(host)) return !uri.getPathSegments().isEmpty();
            if (!host.equals("youtube.com") && !host.endsWith(".youtube.com")) return false;
            String path = uri.getPath();
            return ("/watch".equals(path) && uri.getQueryParameter("v") != null)
                    || (path != null && (path.startsWith("/shorts/") || path.startsWith("/live/")));
        } catch (Exception e) {
            return false;
        }
    }

    private String normalizeForExtractor(String link) {
        Uri uri = Uri.parse(link);
        String host = uri.getHost();
        if (host != null && "music.youtube.com".equalsIgnoreCase(host)) {
            String id = uri.getQueryParameter("v");
            if (id != null && id.matches("[A-Za-z0-9_-]{11}")) {
                return "https://www.youtube.com/watch?v=" + id;
            }
            return uri.buildUpon().authority("www.youtube.com").build().toString();
        }
        return link;
    }

    private void sendAudioCommand(String source, boolean enqueue) {
        if (!isYouTubeVideo(source)) {
            toast("Link video/lagu tidak valid");
            return;
        }
        pauseWebAudio(activeBrowser());
        Intent intent = new Intent(this, PlaybackService.class);
        intent.setAction(enqueue ? PlaybackService.ACTION_QUEUE_URL : PlaybackService.ACTION_PLAY_URL);
        intent.putExtra(PlaybackService.EXTRA_URL, normalizeForExtractor(source));
        startService(intent);
        toast(enqueue ? "Memuat lagu ke antrean…" : "Memuat audio di background…");
    }

    private void pauseWebAudio(WebView web) {
        if (web == null) return;
        web.evaluateJavascript("(function(){document.querySelectorAll('video,audio').forEach(function(el){el.pause()})})()", null);
    }

    private void consumeSharedIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())
                || !"text/plain".equals(intent.getType())) return;
        String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (shared == null) return;
        Matcher matcher = Pattern.compile("https?://[^\\s]+").matcher(shared);
        if (matcher.find()) shared = matcher.group();
        shared = shared.replaceAll("[),.]+$", "");
        Uri uri = Uri.parse(shared);
        if ("music.youtube.com".equalsIgnoreCase(uri.getHost())) switchTo(MUSIC);
        else if (currentTab == PLAYER_TAB || currentTab == HISTORY_TAB)
            switchTo(lastBrowserTab);
        address.setText(shared);
        addressDrafts[currentTab] = shared;
        if (isYouTubeVideo(shared) || isPlaylistPage(shared)) activeBrowser().loadUrl(shared);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        consumeSharedIntent(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        if (currentTab == HISTORY_TAB) refreshHistory();
    }

    @Override protected void onStart() {
        super.onStart();
        tickerRunning = true;
        uiHandler.removeCallbacks(ticker);
        uiHandler.post(ticker);
    }

    @Override protected void onStop() {
        tickerRunning = false;
        uiHandler.removeCallbacks(ticker);
        // Browser videos should not cause a second audio stream when screen is locked.
        pauseWebAudio(pages[YOUTUBE]);
        pauseWebAudio(pages[MUSIC]);
        super.onStop();
    }

    @Override public void onBackPressed() {
        if (currentTab == PLAYER_TAB || currentTab == HISTORY_TAB) {
            switchTo(lastBrowserTab);
        } else if (activeBrowser().canGoBack()) {
            activeBrowser().goBack();
        } else if (currentTab == MUSIC) {
            switchTo(YOUTUBE);
        } else {
            super.onBackPressed();
        }
    }

    @Override protected void onDestroy() {
        destroyed = true;
        tickerRunning = false;
        uiHandler.removeCallbacks(ticker);
        if (controller != null) controller.removeListener(listener);
        if (controllerFuture != null) MediaController.releaseFuture(controllerFuture);
        for (WebView web : pages) {
            if (web != null) web.destroy();
        }
        super.onDestroy();
    }

    private Button button(String label, int color) {
        Button b = new Button(this);
        b.setText(label);
        boolean accented = color == RED || color == 0xff416047;
        b.setTextColor(accented ? Color.WHITE : INK);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        b.setElevation(0f);
        b.setPadding(dp(3), 0, dp(3), 0);
        b.setBackground(classicButton(accented));
        b.setTextColor(new ColorStateList(
                new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
                new int[]{0xff888888, accented ? Color.WHITE : INK}));
        b.setGravity(Gravity.CENTER);
        return b;
    }

    private android.graphics.drawable.Drawable lcd() {
        return classicSurface(Color.WHITE, Color.WHITE, 0xff7f9db9);
    }

    private GradientDrawable classicSurface(int top, int bottom, int border) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, bottom});
        d.setCornerRadius(dp(2));
        d.setStroke(dp(1), border);
        return d;
    }

    private android.graphics.drawable.Drawable classicButton(boolean accent) {
        android.graphics.drawable.StateListDrawable states =
                new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled},
                classicSurface(0xffefede5, 0xffe2dfd4, 0xffb9b5a7));
        states.addState(new int[]{android.R.attr.state_pressed},
                accent ? classicSurface(0xff1746a1, 0xff3477de, 0xff16438c)
                       : classicSurface(0xffd6d9dc, 0xfff4f5f6, 0xff516e96));
        states.addState(new int[]{},
                accent ? classicSurface(0xff4689f0, 0xff245edb, 0xff17458b)
                       : classicSurface(0xffffffff, 0xffe7e6df, 0xff7f9db9));
        return states;
    }

    private GradientDrawable round(int color, int r) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(r));
        return d;
    }

    private int dp(float v) {
        return (int) (getResources().getDisplayMetrics().density * v + .5f);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }
}
