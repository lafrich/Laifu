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
    private static final int LIBRARY_TAB = 4;
    // Dark music-player palette, with Lafrich's own app identity.
    private static final int INK = 0xfff5f5f5;
    private static final int PAPER = 0xff242424;
    private static final int BG = 0xff121212;
    private static final int RED = 0xff1ed760;
    private static final int MUTED = 0xffb3b3b3;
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
    private ScrollView libraryPage;
    private static final int IMPORT_AUDIO = 911;
    private final java.util.concurrent.ExecutorService offlineWorker = java.util.concurrent.Executors.newSingleThreadExecutor();
    private boolean offlineBusy;
    private TextView offlineStatus;
    private TextView nowOffline, miniOffline, autoSaveNotice;
    private Button playbackModeButton;
    private boolean onlineMode() {
        return getSharedPreferences("playback_modes", MODE_PRIVATE).getBoolean("online", true);
    }
    private String modeNotice() {
        return onlineMode()
                ? "Online mode: stream without saving. Previously saved tracks still work offline."
                : "Offline mode: save audio before playback. Only save audio you own or have permission to download.";
    }
    private void updatePlaybackMode() {
        if (playbackModeButton != null) playbackModeButton.setText(onlineMode() ? "Online ▾" : "Offline ▾");
        if (autoSaveNotice != null) autoSaveNotice.setText(modeNotice());
        refreshOfflineIndicators();
    }
    private void choosePlaybackMode() {
        new android.app.AlertDialog.Builder(this).setTitle("Playback mode")
                .setSingleChoiceItems(new String[]{"Online — stream, no download", "Offline — save before playing"},
                        onlineMode() ? 0 : 1, (dialog, which) -> {
                    getSharedPreferences("playback_modes", MODE_PRIVATE).edit()
                            .putBoolean("online", which == 0).apply();
                    updatePlaybackMode();
                    dialog.dismiss();
                    toast(which == 0 ? "Online mode: no automatic download" : "Offline mode: auto-save enabled");
                }).setNegativeButton("Cancel", null).show();
    }
    private TextView saveBannerText;
    private LinearLayout saveBanner;
    private android.widget.ProgressBar saveProgress;
    private LinearLayout detailControlsHost, miniWrapper, navBar, brandBar;
    private long offlineRevision = -1;
    private String previousSaveStatus = "";
    private LinearLayout libraryList, fullControls, fullTimeline, queueRows, compactHead;
    private Button libraryTab, compactPlay, compactNext, shuffleBtn, repeatBtn;
    private android.widget.ImageView artwork, miniArtwork;
    private android.widget.ProgressBar miniProgress;
    private TextView artistLabel;
    private int playerReturnTab = MUSIC;
    private String artworkKey = "", queueSignature = "";
    private final java.util.concurrent.ExecutorService artworkWorker =
            java.util.concurrent.Executors.newSingleThreadExecutor();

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
            refreshOfflineIndicators();
            uiHandler.postDelayed(this, 500);
        }
    };

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (android.os.Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().getDecorView().setSystemUiVisibility(
                0);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(12), dp(8), dp(12), dp(4));
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                android.graphics.Insets keyboard = insets.getInsets(android.view.WindowInsets.Type.ime());
                view.setPadding(dp(12) + safe.left, dp(6) + safe.top,
                        dp(12) + safe.right, dp(8) + Math.max(safe.bottom, keyboard.bottom));
                boolean ime = insets.isVisible(android.view.WindowInsets.Type.ime());
                if (navBar != null) navBar.setVisibility(!ime && currentTab != PLAYER_TAB ? View.VISIBLE : View.GONE);
                if (miniWrapper != null) miniWrapper.setVisibility(!ime && currentTab != PLAYER_TAB ? View.VISIBLE : View.GONE);
                return insets;
            });
        }

        LinearLayout brandRow = new LinearLayout(this);
        brandBar = brandRow;
        brandRow.setGravity(Gravity.CENTER_VERTICAL);
        brandRow.setPadding(dp(9), dp(5), dp(9), dp(5));
        brandRow.setBackground(round(BG, 12));
        android.widget.ImageView brandIcon = new android.widget.ImageView(this);
        brandIcon.setImageResource(R.drawable.classic_player_icon);
        LinearLayout.LayoutParams brandIconParams = new LinearLayout.LayoutParams(dp(26), dp(26));
        brandIconParams.rightMargin = dp(6);
        brandRow.addView(brandIcon, brandIconParams);
        TextView heading = label("Free Youtube", 22, Color.WHITE, true);
        heading.setSingleLine(true);
        brandRow.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        playbackModeButton = button(onlineMode() ? "Online ▾" : "Offline ▾", PAPER);
        playbackModeButton.setTextSize(12);
        playbackModeButton.setOnClickListener(v -> choosePlaybackMode());
        brandRow.addView(playbackModeButton, new LinearLayout.LayoutParams(dp(96), dp(38)));
        root.addView(brandRow, new LinearLayout.LayoutParams(-1, dp(48)));

        LinearLayout tabRow = new LinearLayout(this);
        navBar = tabRow;
        tabRow.setPadding(0, dp(5), 0, 0);
        youtubeTab = navButton("Video", "video");
        musicTab = navButton("Music", "music");
        playerTab = button("Now playing", PAPER);
        historyTab = navButton("History", "history");
        libraryTab = navButton("Library", "library");
        tabRow.addView(musicTab, tabParams(0));
        tabRow.addView(youtubeTab, tabParams(4));
        tabRow.addView(libraryTab, tabParams(4));
        tabRow.addView(historyTab, tabParams(4));
        libraryTab.setOnClickListener(v -> switchTo(LIBRARY_TAB));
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

        Button go = playerIcon("search", "Search or open link", false);
        LinearLayout.LayoutParams goParams = new LinearLayout.LayoutParams(dp(48), dp(48));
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
        libraryPage = makeLibraryPage();
        libraryPage.setVisibility(View.GONE);
        contentHost.addView(libraryPage, new FrameLayout.LayoutParams(-1, -1));

        playRow = new LinearLayout(this);
        playRow.setOrientation(LinearLayout.HORIZONTAL);
        playButton = button("▶  Play", RED);
        playRow.addView(playButton, new LinearLayout.LayoutParams(0, dp(50), 1));
        playButton.setOnClickListener(v -> playSelected(false));

        Button enqueueButton = button("+ Queue", PAPER);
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

        saveBanner = new LinearLayout(this);
        saveBanner.setOrientation(LinearLayout.VERTICAL);
        saveBanner.setPadding(dp(12),dp(8),dp(12),dp(8));
        saveBanner.setBackground(round(PAPER, 10));
        saveBannerText = label("",12,INK,true);
        saveBannerText.setMaxLines(3);
        saveBanner.addView(saveBannerText);
        saveProgress = new android.widget.ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        saveProgress.setMax(100);
        saveProgress.setProgressTintList(ColorStateList.valueOf(RED));
        saveProgress.setIndeterminateTintList(ColorStateList.valueOf(RED));
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(-1,dp(5));
        saveParams.topMargin = dp(6);
        saveBanner.addView(saveProgress,saveParams);
        LinearLayout.LayoutParams bannerParams = new LinearLayout.LayoutParams(-1,-2);
        bannerParams.topMargin = dp(5);
        root.addView(saveBanner,bannerParams);
        saveBanner.setVisibility(View.GONE);
        root.addView(makeMiniPlayer());

        hint = new TextView(this);
        hint.setTextColor(MUTED);
        hint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        hint.setTextSize(11);
        hint.setPadding(dp(3), dp(7), dp(3), dp(2));
        root.addView(hint);
        hint.setVisibility(View.GONE);
        root.addView(tabRow);

        setContentView(root);
        root.requestApplyInsets();
        updateTabs();
        refreshPlayer();
        pages[YOUTUBE].loadUrl("https://m.youtube.com/");
        switchTo(OfflineAudio.connected(this) ? MUSIC : LIBRARY_TAB);
        consumeSharedIntent(getIntent());
        connectPlayer();
    }

    private LinearLayout.LayoutParams tabParams(int left) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(56), 1);
        p.leftMargin = dp(left);
        return p;
    }

    private ScrollView makeDetailPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout detail = new LinearLayout(this);
        detail.setOrientation(LinearLayout.VERTICAL);
        detail.setPadding(dp(16), dp(18), dp(16), dp(18));

        LinearLayout playerHeading = new LinearLayout(this);
        Button closePlayer = playerIcon("down", "Close now playing", false);
        closePlayer.setTextSize(24);
        closePlayer.setContentDescription("Close now playing");
        closePlayer.setOnClickListener(v -> switchTo(playerReturnTab));
        playerHeading.addView(closePlayer, new LinearLayout.LayoutParams(dp(48), dp(44)));
        TextView eyebrow = label("NOW PLAYING", 13, MUTED, true);
        eyebrow.setGravity(Gravity.CENTER);
        playerHeading.addView(eyebrow, new LinearLayout.LayoutParams(0, dp(44), 1));
        playerHeading.addView(new View(this), new LinearLayout.LayoutParams(dp(48), dp(44)));
        detail.addView(playerHeading);
        artwork = new android.widget.ImageView(this);
        artwork.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        artwork.setImageResource(R.drawable.classic_player_icon);
        artwork.setBackground(round(PAPER, 12));
        artwork.setClipToOutline(true);
        int artSize = Math.min(dp(290), Math.min(Math.max(dp(120),getResources().getDisplayMetrics().widthPixels - dp(64)),Math.max(dp(120),getResources().getDisplayMetrics().heightPixels / 3)));
        LinearLayout.LayoutParams artParams = new LinearLayout.LayoutParams(artSize, artSize);
        artParams.gravity = Gravity.CENTER_HORIZONTAL;
        artParams.topMargin = dp(12);
        detail.addView(artwork, artParams);

        detailTitle = label("Nothing playing yet", 23, INK, true);
        detailTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        detailTitle.setBackgroundColor(Color.TRANSPARENT);
        detailTitle.setPadding(0, dp(12), 0, dp(2));
        detailTitle.setMaxLines(2);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(-1, -2);
        titleParams.topMargin = dp(8);
        detail.addView(detailTitle, titleParams);

        artistLabel = label("YouTube / Music", 14, MUTED, false);
        TextView desc = artistLabel;
        LinearLayout.LayoutParams descParams = new LinearLayout.LayoutParams(-1, -2);
        descParams.topMargin = dp(2);
        detail.addView(desc, descParams);
        nowOffline = label("", 13, RED, true);
        nowOffline.setPadding(0, dp(7), 0, dp(4));
        detail.addView(nowOffline);
        detailControlsHost = new LinearLayout(this);
        detailControlsHost.setOrientation(LinearLayout.VERTICAL);
        detailControlsHost.setPadding(0, dp(8), 0, dp(8));
        detail.addView(detailControlsHost);

        LinearLayout queueHeader = new LinearLayout(this);
        queueHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView upnext = label("Play queue", 19, INK, true);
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
        queueDetails.setVisibility(View.GONE);
        queueRows = new LinearLayout(this);
        queueRows.setOrientation(LinearLayout.VERTICAL);
        detail.addView(queueRows);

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
        savedPlaylists.setOnClickListener(v -> switchTo(LIBRARY_TAB));

        TextView note = label(
                "Audio is saved automatically before it plays. Save a playlist after all its tracks finish loading.",
                12, MUTED, false);
        LinearLayout.LayoutParams noteParams = new LinearLayout.LayoutParams(-1, -2);
        noteParams.topMargin = dp(12);
        detail.addView(note, noteParams);
        scroll.addView(detail);
        return scroll;
    }

    private ScrollView makeLibraryPage() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(4), dp(10), dp(4), dp(16));
        LinearLayout header = new LinearLayout(this);
        TextView title = label("Your library", 27, INK, true);
        title.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(48), 1));
        Button add = button("+ Save queue", RED);
        header.addView(add, new LinearLayout.LayoutParams(dp(110), dp(44)));
        add.setOnClickListener(v -> saveCurrentPlaylist());
        outer.addView(header);
        LinearLayout offlineActions = new LinearLayout(this);
        Button offline = button("Offline tracks", RED);
        Button importLocal = button("+ Import audio", PAPER);
        offlineActions.addView(offline, new LinearLayout.LayoutParams(0, dp(46), 1));
        LinearLayout.LayoutParams importParams = new LinearLayout.LayoutParams(0, dp(46), 1);
        importParams.leftMargin = dp(8);
        offlineActions.addView(importLocal, importParams);
        offline.setOnClickListener(v -> showOfflineTracks());
        importLocal.setOnClickListener(v -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("audio/*");
            pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(pick, IMPORT_AUDIO);
        });
        outer.addView(offlineActions);
        offlineStatus = label("", 12, MUTED, false);
        offlineStatus.setPadding(dp(4), dp(8), dp(4), dp(8));
        outer.addView(offlineStatus);
        autoSaveNotice = label(modeNotice(), 12, MUTED, false);
        autoSaveNotice.setPadding(dp(4), 0, dp(4), dp(10));
        outer.addView(autoSaveNotice);
        TextView subtitle = label("PLAYLISTS  •  SAVED ON THIS DEVICE", 11, MUTED, true);
        subtitle.setPadding(0, dp(12), 0, dp(12));
        outer.addView(subtitle);
        libraryList = new LinearLayout(this);
        libraryList.setOrientation(LinearLayout.VERTICAL);
        outer.addView(libraryList);
        scroll.addView(outer);
        return scroll;
    }

    private void refreshLibrary() {
        if (libraryList == null) return;
        libraryList.removeAllViews();
        updateLibraryStatus();
        JSONArray lists = readSavedPlaylists();
        if (lists.length() == 0) {
            TextView empty = label("Your playlists live here.\nAdd songs or an album, then save your queue.", 15, MUTED, false);
            empty.setPadding(dp(8), dp(18), dp(8), dp(18));
            libraryList.addView(empty);
            return;
        }
        for (int i = 0; i < lists.length(); i++) {
            final int index = i;
            org.json.JSONObject entry = lists.optJSONObject(i);
            if (entry == null) continue;
            JSONArray tracks = entry.optJSONArray("tracks");
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(4), dp(7), dp(4), dp(7));
            TextView tile = label("♫", 28, INK, true);
            tile.setGravity(Gravity.CENTER);
            tile.setBackground(round(0xff35465a, 6));
            row.addView(tile, new LinearLayout.LayoutParams(dp(58), dp(58)));
            LinearLayout titles = new LinearLayout(this);
            titles.setOrientation(LinearLayout.VERTICAL);
            titles.setPadding(dp(12), 0, dp(4), 0);
            TextView name = label(entry.optString("name", "Playlist"), 16, INK, true);
            name.setMaxLines(2);
            titles.addView(name);
            int total = tracks == null ? 0 : tracks.length(), saved = 0;
            if (tracks != null) for (int k = 0; k < total; k++)
                if (OfflineAudio.find(this, tracks.optString(k)) != null) saved++;
            titles.addView(label("Playlist  •  " + total + " tracks", 12, MUTED, false));
            titles.addView(label(saved == total && total > 0 ? "✓ Available offline" : saved + "/" + total + " saved offline", 12, saved == total && total > 0 ? RED : MUTED, true));
            row.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
            Button play = playerIcon("play", "Play playlist", true);
            play.setContentDescription("Play " + entry.optString("name"));
            play.setOnClickListener(v -> playSavedEntry(entry, false));
            row.addView(play, new LinearLayout.LayoutParams(dp(44), dp(44)));
            Button more = playerIcon("more", "Playlist options", false);
            more.setContentDescription("Playlist options");
            more.setOnClickListener(v -> savedPlaylistActions(lists, index));
            row.addView(more, new LinearLayout.LayoutParams(dp(40), dp(44)));
            titles.setOnClickListener(v -> savedPlaylistActions(lists, index));
            tile.setOnClickListener(v -> savedPlaylistActions(lists, index));
            libraryList.addView(row);
        }
    }

    private void playSavedEntry(org.json.JSONObject entry, boolean append) {
        JSONArray tracks = entry.optJSONArray("tracks");
        java.util.ArrayList<String> urls = new java.util.ArrayList<>();
        if (tracks != null) for (int i = 0; i < tracks.length(); i++) {
            String url = tracks.optString(i);
            if ((isYouTubeVideo(url) || OfflineAudio.find(this, url) != null) && (OfflineAudio.connected(this) || OfflineAudio.find(this, url) != null)) urls.add(url);
        }
        if (urls.isEmpty()) { toast("No playable tracks. Connect to the internet or use saved offline tracks."); return; }
        pauseWebAudio(activeBrowser());
        Intent intent = new Intent(this, PlaybackService.class);
        intent.setAction(append ? PlaybackService.ACTION_QUEUE_LIST : PlaybackService.ACTION_PLAY_LIST);
        intent.putStringArrayListExtra(PlaybackService.EXTRA_URLS, urls);
        startService(intent);
        if (!append) switchTo(PLAYER_TAB);
        toast("Loading saved playlist…");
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
                    + "  •  " + formatTime(entry.positionMs)
                    + (OfflineAudio.find(this, entry.url) != null ? "  •  ✓ Offline" : "  •  Not saved");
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
        card.setBackground(round(0xff303030, 12));
        LinearLayout.LayoutParams outerParams = new LinearLayout.LayoutParams(-1, -2);
        outerParams.topMargin = dp(8);

        LinearLayout head = new LinearLayout(this);
        compactHead = head;
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        miniArtwork = new android.widget.ImageView(this);
        miniArtwork.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        miniArtwork.setImageResource(R.drawable.classic_player_icon);
        miniArtwork.setBackground(round(PAPER, 5));
        miniArtwork.setClipToOutline(true);
        miniArtwork.setOnClickListener(v -> switchTo(PLAYER_TAB));
        head.addView(miniArtwork, new LinearLayout.LayoutParams(dp(44), dp(44)));
        miniTitle = label("Nothing playing", 15, INK, true);
        miniTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        miniTitle.setPadding(dp(8), dp(6), dp(8), dp(6));
        miniTitle.setSingleLine(true);
        miniTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout miniText = new LinearLayout(this);
        miniText.setOrientation(LinearLayout.VERTICAL);
        miniText.setPadding(dp(8), 0, dp(4), 0);
        miniTitle.setPadding(0,0,0,0);
        miniText.addView(miniTitle);
        miniOffline = label("", 11, RED, false);
        miniOffline.setSingleLine(true);
        miniOffline.setEllipsize(android.text.TextUtils.TruncateAt.END);
        miniText.addView(miniOffline);
        miniOffline.setOnClickListener(v -> switchTo(PLAYER_TAB));
        head.addView(miniText, new LinearLayout.LayoutParams(0, -2, 1));
        miniQueue = label("0/0", 11, RED, false);
        miniQueue.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        miniQueue.setPadding(dp(4), dp(6), dp(8), dp(6));
        LinearLayout.LayoutParams queuePosition = new LinearLayout.LayoutParams(-2, -2);
        queuePosition.leftMargin = dp(8);
        head.addView(miniQueue, queuePosition);
        miniTitle.setOnClickListener(v -> switchTo(PLAYER_TAB));
        miniQueue.setVisibility(View.GONE);
        compactPlay = playerIcon("play", "Play or pause", false);
        compactPlay.setContentDescription("Play or pause");
        compactPlay.setTextSize(22);
        compactPlay.setOnClickListener(v -> togglePlayback());
        head.addView(compactPlay, new LinearLayout.LayoutParams(dp(42), dp(44)));
        compactNext = playerIcon("next", "Next track", false);
        compactNext.setContentDescription("Next track");
        compactNext.setTextSize(19);
        compactNext.setOnClickListener(v -> nextTrack());
        head.addView(compactNext, new LinearLayout.LayoutParams(dp(42), dp(44)));
        card.addView(head);
        miniProgress = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        miniProgress.setMax(1000);
        miniProgress.setProgressTintList(ColorStateList.valueOf(RED));
        card.addView(miniProgress, new LinearLayout.LayoutParams(-1, dp(3)));

        LinearLayout timeline = new LinearLayout(this);
        fullTimeline = timeline;
        timeline.setOrientation(LinearLayout.VERTICAL);
        progress = new SeekBar(this);
        progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(RED));
        progress.setThumbTintList(ColorStateList.valueOf(RED));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(0xff555555));
        timeline.addView(progress, new LinearLayout.LayoutParams(-1, dp(32)));
        timeInfo = label("00:00 / --:--", 11, INK, false);
        timeInfo.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        timeInfo.setGravity(Gravity.CENTER);
        timeline.addView(timeInfo, new LinearLayout.LayoutParams(-1, dp(24)));
        detailControlsHost.addView(timeline);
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
        fullControls = new LinearLayout(this);
        fullControls.setOrientation(LinearLayout.VERTICAL);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Button backward = button("−15", PAPER);
        prevBtn = playerIcon("prev", "Previous track", false);
        playPauseBtn = playerIcon("play", "Play or pause", true);
        nextBtn = playerIcon("next", "Next track", false);
        Button forward = button("+15", PAPER);
        speedBtn = button("1×", PAPER);
        shuffleBtn = playerIcon("shuffle", "Shuffle off", false);
        repeatBtn = playerIcon("repeat", "Repeat off", false);
        shuffleBtn.setOnClickListener(v -> {
            if (controller != null && controller.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE))
                controller.setShuffleModeEnabled(!controller.getShuffleModeEnabled());
        });
        repeatBtn.setOnClickListener(v -> {
            if (controller != null && controller.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE)) {
                int mode = controller.getRepeatMode();
                controller.setRepeatMode(mode == Player.REPEAT_MODE_OFF ? Player.REPEAT_MODE_ALL :
                        mode == Player.REPEAT_MODE_ALL ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
            }
        });
        playPauseBtn.setTextSize(25);
        prevBtn.setTextSize(22);
        nextBtn.setTextSize(22);
        Button[] all = {shuffleBtn, prevBtn, playPauseBtn, nextBtn, repeatBtn};
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < all.length; i++) {
            LinearLayout.LayoutParams p = i == 2
                    ? new LinearLayout.LayoutParams(dp(62), dp(62))
                    : new LinearLayout.LayoutParams(0, dp(52), 1);
            buttons.addView(all[i], p);
        }
        backward.setOnClickListener(v -> jump(-15000));
        forward.setOnClickListener(v -> jump(15000));
        prevBtn.setOnClickListener(v -> previousTrack());
        nextBtn.setOnClickListener(v -> nextTrack());
        playPauseBtn.setOnClickListener(v -> togglePlayback());
        speedBtn.setOnClickListener(v -> cycleSpeed());
        fullControls.addView(buttons);
        LinearLayout extras = new LinearLayout(this);
        for (Button b : new Button[]{backward, speedBtn, forward})
            extras.addView(b, new LinearLayout.LayoutParams(0, dp(34), 1));
        fullControls.addView(extras);
        detailControlsHost.addView(fullControls);

        LinearLayout wrapper = new LinearLayout(this);
        miniWrapper = wrapper;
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
        if (artistLabel != null) {
            CharSequence artist = item == null ? null : item.mediaMetadata.artist;
            artistLabel.setText(artist == null ? "YouTube / Music" : artist);
        }
        refreshArtwork(item);
        refreshOfflineIndicators();
        if (compactPlay != null) {
            changeIcon(compactPlay, isPlayingNow() ? "pause" : "play", INK);
            compactPlay.setEnabled(hasItem);
            compactNext.setEnabled(hasItem && controller.hasNextMediaItem());
        }
        if (shuffleBtn != null && controller != null) {
            boolean shuffled = controller.getShuffleModeEnabled();
            changeIcon(shuffleBtn, "shuffle", shuffled ? RED : MUTED);
            shuffleBtn.setContentDescription(shuffled ? "Shuffle on" : "Shuffle off");
            int mode = controller.getRepeatMode();
            changeIcon(repeatBtn, mode == Player.REPEAT_MODE_ONE ? "repeat1" : "repeat", mode == Player.REPEAT_MODE_OFF ? MUTED : RED);
            repeatBtn.setContentDescription(mode == Player.REPEAT_MODE_ONE ? "Repeat one" :
                    mode == Player.REPEAT_MODE_ALL ? "Repeat all" : "Repeat off");
        }
        refreshQueueRows(hasItem, count, index);

        if (playPauseBtn != null) {
            changeIcon(playPauseBtn, isPlayingNow() ? "pause" : "play", BG);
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

    private boolean isPlayingNow() {
        return controller != null && controller.getPlayerError() == null
                && controller.getPlayWhenReady()
                && controller.getPlaybackState() != Player.STATE_IDLE
                && controller.getPlaybackState() != Player.STATE_ENDED;
    }

    private void updateLibraryStatus() {
        if (offlineStatus == null) return;
        String saving = !OfflineAudio.batch.isEmpty() ? OfflineAudio.batch + (OfflineAudio.saving.isEmpty() ? "" : " • " + OfflineAudio.saving) : OfflineAudio.saving;
        String error = OfflineAudio.lastError;
        if (!saving.isEmpty()) {
            offlineStatus.setText(saving);
            offlineStatus.setTextColor(MUTED);
        } else if (!error.isEmpty()) {
            offlineStatus.setText(error);
            offlineStatus.setTextColor(0xffffb86c);
        } else {
            offlineStatus.setText("✓ " + OfflineAudio.list(this).size() + " tracks available offline");
            offlineStatus.setTextColor(RED);
        }
    }

    private void renderSaveBanner() {
        if (saveBanner == null) return;
        String busy = OfflineAudio.saving;
        String batch = OfflineAudio.batch;
        String error = OfflineAudio.lastError;
        boolean active = !busy.isEmpty() || !batch.isEmpty();
        boolean recent = OfflineAudio.lastSavedAt > 0
                && android.os.SystemClock.elapsedRealtime() - OfflineAudio.lastSavedAt < 6000;
        if (!active && error.isEmpty() && !recent) {
            saveBanner.setVisibility(View.GONE);
            return;
        }
        saveBanner.setVisibility(View.VISIBLE);
        if (active) {
            saveBannerText.setText(batch.isEmpty() ? busy : batch + (busy.isEmpty() ? "" : "\n" + busy));
            saveBannerText.setTextColor(INK);
            saveProgress.setVisibility(View.VISIBLE);
            int percent = OfflineAudio.percent;
            saveProgress.setIndeterminate(percent < 0);
            if (percent >= 0) saveProgress.setProgress(percent);
        } else if (!error.isEmpty()) {
            saveBannerText.setText(error);
            saveBannerText.setTextColor(0xffffb86c);
            saveProgress.setVisibility(View.GONE);
        } else {
            saveBannerText.setText("✓ Saved offline: " + OfflineAudio.lastSavedTitle);
            saveBannerText.setTextColor(RED);
            saveProgress.setIndeterminate(false);
            saveProgress.setProgress(100);
            saveProgress.setVisibility(View.VISIBLE);
        }
    }

    private void refreshOfflineIndicators() {
        long rev = OfflineAudio.REVISION.get();
        String status = OfflineAudio.batch + "|" + OfflineAudio.saving + "|" + OfflineAudio.lastError;
        renderSaveBanner();
        if (rev != offlineRevision || !status.equals(previousSaveStatus)) {
            boolean changed = rev != offlineRevision;
            offlineRevision = rev;
            previousSaveStatus = status;
            if (changed && currentTab == LIBRARY_TAB) refreshLibrary();
            else updateLibraryStatus();
            if (changed && currentTab == HISTORY_TAB) refreshHistory();
            if (changed) queueSignature = "";
        }
        MediaItem item = controller == null ? null : controller.getCurrentMediaItem();
        boolean saved = item != null && OfflineAudio.find(this, item.mediaId) != null;
        String ongoing = !OfflineAudio.batch.isEmpty() ? OfflineAudio.batch : OfflineAudio.saving;
        String message = !ongoing.isEmpty() ? (saved ? "✓ Offline  •  " + ongoing : ongoing)
                : !OfflineAudio.lastError.isEmpty() ? OfflineAudio.lastError
                : saved ? "✓ Available offline" : item != null ? "Online • streaming" : onlineMode() ? "Online mode" : "Offline auto-save on";
        int color = ongoing.isEmpty() && !OfflineAudio.lastError.isEmpty() ? 0xffffb86c : saved ? RED : MUTED;
        if (nowOffline != null) { nowOffline.setText(message); nowOffline.setTextColor(color); }
        if (miniOffline != null) { miniOffline.setText(message); miniOffline.setTextColor(color); }
        if (controller != null) refreshQueueRows(controller.getMediaItemCount() > 0,
                controller.getMediaItemCount(), controller.getCurrentMediaItemIndex());
    }

    private void finishOffline(int done, int failures) {
        runOnUiThread(() -> {
            offlineBusy = false;
            if (destroyed) return;
            refreshLibrary();
            refreshPlayer();
            toast(done + " audio saved offline" + (failures > 0 ? ", " + failures + " failed" : ""));
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != IMPORT_AUDIO || result != RESULT_OK || data == null) return;
        if (offlineBusy) { toast("An offline import is already running."); return; }
        java.util.ArrayList<Uri> files = new java.util.ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++)
                files.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) files.add(data.getData());
        if (files.isEmpty()) return;
        offlineBusy = true;
        offlineWorker.execute(() -> {
            int done = 0, failures = 0;
            for (Uri uri : files) {
                if (Thread.currentThread().isInterrupted()) break;
                try { OfflineAudio.importFile(this,uri); done++; }
                catch (Exception e) { failures++; }
            }
            finishOffline(done, failures);
        });
    }

    private void playOffline(java.util.ArrayList<String> ids, boolean append) {
        if (ids.isEmpty()) { toast("No offline tracks"); return; }
        pauseWebAudio(activeBrowser());
        Intent intent = new Intent(this, PlaybackService.class);
        intent.setAction(append ? PlaybackService.ACTION_QUEUE_LIST : PlaybackService.ACTION_PLAY_LIST);
        intent.putStringArrayListExtra(PlaybackService.EXTRA_URLS, ids);
        startService(intent);
        if (!append) switchTo(PLAYER_TAB);
    }

    private void showOfflineTracks() {
        java.util.List<OfflineAudio.Entry> entries = OfflineAudio.list(this);
        if (entries.isEmpty()) { toast("Play authorized audio or import files first."); return; }
        String[] titles = new String[entries.size()+1];
        titles[0] = "▶ Play all offline (" + entries.size() + ")";
        for (int i = 0; i < entries.size(); i++) titles[i+1] = entries.get(i).title;
        new android.app.AlertDialog.Builder(this).setTitle("Offline tracks")
                .setItems(titles, (d,w) -> {
                    java.util.ArrayList<String> ids = new java.util.ArrayList<>();
                    if (w == 0) {
                        for (OfflineAudio.Entry e : entries) ids.add(e.id);
                        playOffline(ids,false);
                    } else {
                        OfflineAudio.Entry entry = entries.get(w-1);
                        ids.add(entry.id);
                        new android.app.AlertDialog.Builder(this).setTitle(entry.title)
                                .setItems(new String[]{"Play","Add to queue","Remove offline copy"}, (dialog, which) -> {
                                    if (which < 2) playOffline(ids,which == 1);
                                    else {
                                        new android.app.AlertDialog.Builder(this).setTitle("Remove offline copy?")
                                            .setNegativeButton("Cancel",null)
                                            .setPositiveButton("Remove",(dd,ww) -> {
                                                if (controller != null) for (int i = 0; i < controller.getMediaItemCount(); i++) {
                                                    if (entry.id.equals(controller.getMediaItemAt(i).mediaId)) { toast("Clear the current queue before removing this audio."); return; }
                                                }
                                                offlineWorker.execute(() -> {
                                                    OfflineAudio.remove(this,entry.id);
                                                    runOnUiThread(() -> { if (!destroyed) { refreshLibrary(); refreshPlayer(); } });
                                                });
                                            }).show();
                                    }
                                }).show();
                    }
                }).setNegativeButton("Close",null).show();
    }

    private void refreshQueueRows(boolean hasItem, int count, int index) {
        if (queueRows == null) return;
        StringBuilder signature = new StringBuilder().append(index).append(':').append(count);
        if (hasItem) for (int i = 0; i < count; i++)
            signature.append('|').append(controller.getMediaItemAt(i).mediaId);
        signature.append(':').append(OfflineAudio.REVISION.get());
        if (signature.toString().equals(queueSignature)) return;
        queueSignature = signature.toString();
        queueRows.removeAllViews();
        if (!hasItem) {
            queueRows.addView(label("Nothing queued yet", 14, MUTED, false));
            return;
        }
        for (int i = 0; i < count; i++) {
            final int target = i;
            CharSequence name = controller.getMediaItemAt(i).mediaMetadata.title;
            LinearLayout trackRow = new LinearLayout(this);
            trackRow.setGravity(Gravity.CENTER_VERTICAL);
            trackRow.setPadding(dp(2), dp(10), dp(2), dp(10));
            TextView track = label((i == index ? "▶  " : (i + 1) + ".  ") +
                    (name == null ? "Track " + (i + 1) : name), 14, i == index ? RED : INK, i == index);
            track.setMaxLines(2);
            trackRow.addView(track, new LinearLayout.LayoutParams(0, -2, 1));
            boolean saved = OfflineAudio.find(this, controller.getMediaItemAt(i).mediaId) != null;
            TextView mark = label(saved ? "✓ Offline" : "Online", 11, saved ? RED : MUTED, true);
            mark.setPadding(dp(8),0,0,0);
            trackRow.addView(mark);
            trackRow.setOnClickListener(v -> {
                if (controller != null && target < controller.getMediaItemCount()) {
                    controller.seekTo(target, 0);
                    controller.play();
                }
            });
            queueRows.addView(trackRow);
        }
    }

    private void refreshArtwork(MediaItem item) {
        if (artwork == null || miniArtwork == null) return;
        String key = item == null ? "" : item.mediaId;
        if (key.equals(artworkKey)) return;
        artworkKey = key;
        artwork.setImageResource(R.drawable.classic_player_icon);
        miniArtwork.setImageResource(R.drawable.classic_player_icon);
        String id = null;
        try {
            Uri uri = Uri.parse(key);
            id = uri.getQueryParameter("v");
            if (id == null && !uri.getPathSegments().isEmpty())
                id = uri.getLastPathSegment();
        } catch (Exception ignored) { }
        if (!OfflineAudio.connected(this) || id == null || !id.matches("[A-Za-z0-9_-]{11}")) return;
        final String url = "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg";
        artworkWorker.execute(() -> {
            try {
                java.net.URLConnection c = new java.net.URL(url).openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(5000);
                android.graphics.Bitmap bitmap;
                try (java.io.InputStream in = c.getInputStream()) {
                    bitmap = android.graphics.BitmapFactory.decodeStream(in);
                }
                if (bitmap != null) runOnUiThread(() -> {
                    if (!destroyed && key.equals(artworkKey)) {
                        artwork.setImageBitmap(bitmap);
                        miniArtwork.setImageBitmap(bitmap);
                    }
                });
            } catch (Exception ignored) { }
        });
    }

    private void refreshProgress() {
        if (progress == null || timeInfo == null) return;
        if (controller == null || controller.getMediaItemCount() == 0) {
            progress.setEnabled(false);
            if (!dragging) progress.setProgress(0);
            if (miniProgress != null) miniProgress.setProgress(0);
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
        if (miniProgress != null) miniProgress.setProgress(canSeek ?
                (int) Math.min(1000, position * 1000L / duration) : 0);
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
        if (controller.getPlayerError() != null || controller.getPlaybackState() == Player.STATE_IDLE) {
            OfflineAudio.lastError = "";
            controller.prepare();
            controller.play();
        } else if (controller.getPlaybackState() == Player.STATE_ENDED) {
            controller.seekTo(0);
            controller.play();
        } else if (controller.getPlayWhenReady()) controller.pause();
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
        if (tab < 0 || tab > LIBRARY_TAB) return;
        if (tab == PLAYER_TAB && currentTab != PLAYER_TAB) playerReturnTab = currentTab;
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
        if (tab == LIBRARY_TAB) refreshLibrary();
    }

    private void updateTabs() {
        Button[] tabs = {youtubeTab, musicTab, playerTab, historyTab, libraryTab};
        for (int i = 0; i < tabs.length; i++) {
            boolean active = currentTab == i;
            tabs[i].setTextColor(active ? RED : MUTED);
            if (tabs[i] instanceof GlyphButton) changeIcon(tabs[i], ((GlyphButton)tabs[i]).glyph, active ? INK : MUTED);
            tabs[i].setBackground(round(BG, 8));
        }

        boolean browser = currentTab == YOUTUBE || currentTab == MUSIC;
        browserHolder.setVisibility(browser ? View.VISIBLE : View.GONE);
        detailPage.setVisibility(currentTab == PLAYER_TAB ? View.VISIBLE : View.GONE);
        historyPage.setVisibility(currentTab == HISTORY_TAB ? View.VISIBLE : View.GONE);
        libraryPage.setVisibility(currentTab == LIBRARY_TAB ? View.VISIBLE : View.GONE);
        boolean full = currentTab == PLAYER_TAB;
        miniWrapper.setVisibility(full ? View.GONE : View.VISIBLE);
        navBar.setVisibility(full ? View.GONE : View.VISIBLE);
        brandBar.setVisibility(full ? View.GONE : View.VISIBLE);
        compactHead.setVisibility(full ? View.GONE : View.VISIBLE);
        fullControls.setVisibility(full ? View.VISIBLE : View.GONE);
        fullTimeline.setVisibility(full ? View.VISIBLE : View.GONE);
        miniProgress.setVisibility(full ? View.GONE : View.VISIBLE);
        compactPlay.setVisibility(full ? View.GONE : View.VISIBLE);
        compactNext.setVisibility(full ? View.GONE : View.VISIBLE);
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
        if (currentTab == PLAYER_TAB || currentTab == HISTORY_TAB || currentTab == LIBRARY_TAB) return;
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
        if (currentTab == PLAYER_TAB || currentTab == HISTORY_TAB || currentTab == LIBRARY_TAB) {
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
        toast(onlineMode() ? "Adding album to online queue…" : "Saving album tracks offline in order…");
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
        refreshLibrary();
    }

    private void saveCurrentPlaylist() {
        if (controller == null || controller.getMediaItemCount() == 0) {
            toast("Playlist masih kosong.");
            return;
        }
        JSONArray tracks = new JSONArray();
        for (int i = 0; i < controller.getMediaItemCount(); i++) {
            MediaItem item = controller.getMediaItemAt(i);
            if (isYouTubeVideo(item.mediaId) || OfflineAudio.find(this, item.mediaId) != null) tracks.put(item.mediaId);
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
                        playSavedEntry(entry, w == 1);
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
                                    if (currentTab == LIBRARY_TAB) refreshLibrary(); else showSavedPlaylists();
                                }).show();
                    } else {
                        new android.app.AlertDialog.Builder(this).setTitle("Delete saved playlist?")
                                .setMessage("This removes the saved list, not the current queue or history.")
                                .setNegativeButton("Cancel", null).setPositiveButton("Delete", (dialog,which) -> {
                                    lists.remove(index);
                                    writeSavedPlaylists(lists);
                                    if (currentTab == LIBRARY_TAB) refreshLibrary(); else showSavedPlaylists();
                                }).show();
                    }
                }).setNegativeButton("Back", (d,w) -> { if (currentTab != LIBRARY_TAB) showSavedPlaylists(); }).show();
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
        if (!enqueue) switchTo(PLAYER_TAB);
        toast(onlineMode() ? (enqueue ? "Adding to online queue…" : "Opening stream…") : (enqueue ? "Saving to offline queue…" : "Preparing offline audio…"));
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
        else if (currentTab == PLAYER_TAB || currentTab == HISTORY_TAB || currentTab == LIBRARY_TAB)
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
        if (currentTab == LIBRARY_TAB) refreshLibrary();
        refreshOfflineIndicators();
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
        if (currentTab == PLAYER_TAB) {
            switchTo(playerReturnTab);
        } else if (currentTab == HISTORY_TAB || currentTab == LIBRARY_TAB) {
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
        artworkWorker.shutdownNow();
        offlineWorker.shutdownNow();
        tickerRunning = false;
        uiHandler.removeCallbacks(ticker);
        if (controller != null) controller.removeListener(listener);
        if (controllerFuture != null) MediaController.releaseFuture(controllerFuture);
        for (WebView web : pages) {
            if (web != null) web.destroy();
        }
        super.onDestroy();
    }

    private Button playerIcon(String name, String description, boolean primary) {
        GlyphButton b = new GlyphButton(name, "", primary ? BG : INK);
        b.setContentDescription(description);
        b.setBackground(primary ? round(Color.WHITE, 40) : round(Color.TRANSPARENT, 26));
        return b;
    }

    private Button navButton(String label, String glyph) {
        GlyphButton b = new GlyphButton(glyph, label, MUTED);
        b.setContentDescription(label);
        return b;
    }

    private void changeIcon(Button b, String glyph, int color) {
        if (b instanceof GlyphButton) {
            GlyphButton g = (GlyphButton)b;
            g.glyph = glyph;
            g.tint = color;
            g.invalidate();
        }
    }

    private final class GlyphButton extends Button {
        String glyph;
        final String caption;
        int tint;
        final android.graphics.Paint pen = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        GlyphButton(String glyph, String caption, int tint) {
            super(MainActivity.this);
            this.glyph = glyph; this.caption = caption; this.tint = tint;
            setText("");
            setMinWidth(0); setMinimumWidth(0); setMinHeight(0); setMinimumHeight(0);
            setPadding(0,0,0,0); setStateListAnimator(null); setElevation(0);
            setBackground(round(Color.TRANSPARENT, 20));
        }
        void line(android.graphics.Canvas c, float x1, float y1, float x2, float y2) {
            c.drawLine(x1,y1,x2,y2,pen);
        }
        void path(android.graphics.Canvas c, float... coords) {
            android.graphics.Path p = new android.graphics.Path();
            p.moveTo(coords[0],coords[1]);
            for(int i=2;i<coords.length;i+=2) p.lineTo(coords[i],coords[i+1]);
            c.drawPath(p,pen);
        }
        @Override protected void onDraw(android.graphics.Canvas c) {
            super.onDraw(c);
            int color = isEnabled() ? tint : 0xff656565;
            pen.setColor(color); pen.setStyle(android.graphics.Paint.Style.STROKE);
            pen.setStrokeWidth(1.9f); pen.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            pen.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            float size = dp(caption.isEmpty() ? (getWidth() >= dp(60) ? 30 : 24) : 22);
            float centerY = caption.isEmpty() ? getHeight()/2f : dp(17);
            c.save(); c.translate((getWidth()-size)/2f,centerY-size/2f); c.scale(size/24f,size/24f);
            switch(glyph) {
                case "play":
                    pen.setStyle(android.graphics.Paint.Style.FILL); path(c,8,4,21,12,8,20,8,4); break;
                case "pause":
                    pen.setStyle(android.graphics.Paint.Style.FILL);
                    c.drawRoundRect(6,4,10,20,1,1,pen); c.drawRoundRect(14,4,18,20,1,1,pen); break;
                case "next":
                    pen.setStyle(android.graphics.Paint.Style.FILL); path(c,5,5,17,12,5,19,5,5);
                    c.drawRoundRect(18,5,20,19,1,1,pen); break;
                case "prev":
                    pen.setStyle(android.graphics.Paint.Style.FILL); path(c,19,5,7,12,19,19,19,5);
                    c.drawRoundRect(4,5,6,19,1,1,pen); break;
                case "shuffle":
                    path(c,3,6,6,6,17,18,21,18); path(c,17,14,21,18,17,22);
                    path(c,3,18,6,18,17,6,21,6); path(c,17,2,21,6,17,10); break;
                case "repeat": case "repeat1":
                    path(c,3,11,3,6,19,6); path(c,16,3,19,6,16,9);
                    path(c,21,13,21,18,5,18); path(c,8,15,5,18,8,21);
                    if ("repeat1".equals(glyph)) {
                        pen.setStyle(android.graphics.Paint.Style.FILL); pen.setTextSize(8); pen.setTextAlign(android.graphics.Paint.Align.CENTER);
                        c.drawText("1",12,15,pen);
                    } break;
                case "search":
                    c.drawCircle(10,10,6,pen); line(c,15,15,21,21); break;
                case "down": path(c,5,9,12,16,19,9); break;
                case "more":
                    pen.setStyle(android.graphics.Paint.Style.FILL); c.drawCircle(12,5,1.7f,pen);c.drawCircle(12,12,1.7f,pen);c.drawCircle(12,19,1.7f,pen);break;
                case "video":
                    c.drawRoundRect(3,5,21,19,3,3,pen);pen.setStyle(android.graphics.Paint.Style.FILL);path(c,10,8,16,12,10,16,10,8);break;
                case "music":
                    path(c,9,18,9,5,20,3,20,15);pen.setStyle(android.graphics.Paint.Style.FILL);c.drawOval(3,15,10,21,pen);c.drawOval(14,12,21,18,pen);break;
                case "library":
                    line(c,4,4,4,20);line(c,9,4,9,20);path(c,14,5,19,4,22,19,17,20,14,5);break;
                case "history":
                    c.drawArc(4,4,21,21,-135,305,false,pen);path(c,3,3,3,10,10,10);path(c,12,8,12,13,16,15);break;
            }
            c.restore();
            if (!caption.isEmpty()) {
                pen.setColor(color); pen.setStyle(android.graphics.Paint.Style.FILL);
                pen.setTextSize(dp(11)); pen.setTextAlign(android.graphics.Paint.Align.CENTER);
                pen.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
                c.drawText(caption,getWidth()/2f,dp(44),pen);
            }
        }
    }

    private Button button(String label, int color) {
        Button b = new Button(this);
        b.setText(label);
        boolean accented = color == RED || color == 0xff416047;
        b.setTextColor(accented ? BG : INK);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setStateListAnimator(null);
        b.setElevation(0f);
        b.setPadding(dp(8), 0, dp(8), 0);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setBackground(classicButton(accented));
        b.setTextColor(new ColorStateList(
                new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
                new int[]{0xff888888, accented ? BG : INK}));
        b.setGravity(Gravity.CENTER);
        return b;
    }

    private android.graphics.drawable.Drawable lcd() {
        return round(PAPER, 8);
    }

    private GradientDrawable classicSurface(int top, int bottom, int border) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, bottom});
        d.setCornerRadius(dp(2));
        d.setStroke(dp(1), border);
        return d;
    }

    private android.graphics.drawable.Drawable classicButton(boolean accent) {
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, round(PAPER, 22));
        states.addState(new int[]{android.R.attr.state_pressed}, round(accent ? 0xff15ad4b : 0xff444444, 22));
        states.addState(new int[]{}, round(accent ? RED : PAPER, 22));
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
