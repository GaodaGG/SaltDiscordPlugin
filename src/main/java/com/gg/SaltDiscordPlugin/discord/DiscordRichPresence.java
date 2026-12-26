package com.gg.SaltDiscordPlugin.discord;

import de.jcm.discordgamesdk.activity.Activity;
import de.jcm.discordgamesdk.activity.ActivityType;

import java.time.Instant;
import java.util.function.LongFunction;

/**
 * 管理 Discord 连接和音乐播放器的 Rich Presence。
 *
 * @author GaodaGG
 * @since 2025-08-05
 */
public class DiscordRichPresence {
    private static final long[] RETRY_MS = {1000, 2000, 5000, 10000, 15000};
    private static final int CALLBACK_MS = 50;
    private static final int CHECK_EVERY = 1000 / CALLBACK_MS;
    private static final DiscordRichPresence INSTANCE = new DiscordRichPresence(DiscordSession::new, Thread::sleep);

    private final LongFunction<Session> openSession;
    private final Delay delay;
    private final Thread shutdownHook = new Thread(this::shutdown, "Discord-Shutdown");
    private volatile Thread worker;
    private boolean connected;

    // 切换连接时清除上次发送的歌曲信息，保留播放器在离线期间报告的进度和播放状态。
    private String currentSong = "";
    private String currentArtist = "";
    private String currentAlbum = "";
    private String currentCoverUrl = "";
    private long songDuration;
    private long currentPosition;
    private boolean isPlaying = true;
    private boolean pending;

    DiscordRichPresence(LongFunction<Session> openSession, Delay delay) {
        this.openSession = openSession;
        this.delay = delay;
    }

    public static DiscordRichPresence getInstance() {
        return INSTANCE;
    }

    public synchronized void initialize(long clientId, InitializeCallback callback) {
        if (worker != null) {
            callback.onFailure("Discord 已初始化，无需重复初始化。");
            return;
        }
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        worker = Thread.ofPlatform().daemon().name("Discord-Callbacks")
                .unstarted(() -> runWorker(clientId, callback));
        worker.start();
    }

    public void initialize(InitializeCallback callback) {
        initialize(1402153571725873203L, callback);
    }

    /** 等待 Discord 启动期间，插件仍处于已初始化状态。 */
    public boolean isInitialized() {
        return worker != null;
    }

    public synchronized boolean isDiscordRunning() {
        return connected;
    }

    private boolean isActive() {
        return worker == Thread.currentThread() && !Thread.currentThread().isInterrupted();
    }

    private void runWorker(long clientId, InitializeCallback callback) {
        int retry = 0;
        try {
            while (isActive()) {
                String reason = "Discord 尚未就绪";
                // runCallbacks 不会为失效的 Core 重建通道，每轮都需要重新握手。
                try (Session session = openSession.apply(clientId)) {
                    if (session.isReady() && markConnected()) {
                        retry = 0;
                        System.out.println("Discord 已连接");
                        try {
                            callback.onSuccess();
                        } catch (RuntimeException e) {
                            // 宿主通知失败不代表 IPC 已断开。
                            System.err.println("Discord 连接成功回调失败: " + e);
                        }
                        processEvents(session);
                        reason = "Discord 已断开";
                    }
                } catch (RuntimeException e) {
                    reason = "Discord 连接异常: " + e;
                } finally {
                    synchronized (this) {
                        if (worker == Thread.currentThread()) {
                            clearSession();
                        }
                    }
                }
                if (!isActive()) {
                    return;
                }
                if (retry == 0) {
                    System.out.println(reason + "，等待重新连接");
                }
                delay.sleep(RETRY_MS[retry]);
                retry = Math.min(retry + 1, RETRY_MS.length - 1);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (this) {
                if (worker == Thread.currentThread()) {
                    clearWorker();
                }
            }
        }
    }

    private synchronized boolean markConnected() {
        if (!isActive()) {
            return false;
        }
        connected = true;
        return true;
    }

    private void processEvents(Session session) throws InterruptedException {
        int ticks = 0;
        while (isActive()) {
            session.runCallbacks();
            Activity activity = takeActivity();
            if (activity != null) {
                session.send(activity);
            }
            delay.sleep(CALLBACK_MS);
            // 检查 Windows 命名管道需要系统调用，不必每次处理回调都去探测。
            if (++ticks == CHECK_EVERY) {
                ticks = 0;
                if (!session.isReady()) {
                    return;
                }
            }
        }
    }

    public synchronized void setListeningActivity(String songName, String artist, String album, boolean playing) {
        if (!connected) {
            return;
        }
        String song = normalized(songName, "Unknown Song");
        String singer = normalized(artist, "Unknown Artist");
        String albumName = normalized(album, "Unknown Album");
        if (!song.equals(currentSong) || !singer.equals(currentArtist) || !albumName.equals(currentAlbum)) {
            currentSong = song;
            currentArtist = singer;
            currentAlbum = albumName;
            currentCoverUrl = "";
            songDuration = 0;
            pending = true;
        }
        updatePlayingState(playing);
    }

    private static String normalized(String text, String fallback) {
        return text == null || text.isBlank() ? fallback : text.trim();
    }

    public synchronized void setListeningActivity(String songName, String artist, String album) {
        setListeningActivity(songName, artist, album, isPlaying);
    }

    public synchronized void updatePlayingState(boolean playing) {
        if (isPlaying != playing) {
            isPlaying = playing;
            pending = true;
        }
    }

    public synchronized void updatePlaybackPosition(long position) {
        currentPosition = position;
        if (isPlaying) {
            pending = true;
        }
    }

    public synchronized void setSongDuration(long duration) {
        if (songDuration != duration) {
            songDuration = duration;
            pending = true;
        }
    }

    public synchronized void setCoverUrl(String coverUrl) {
        if (coverUrl != null && !coverUrl.equals(currentCoverUrl)) {
            currentCoverUrl = coverUrl;
            pending = true;
        }
    }

    /** 合并同一轮的歌曲、时长、封面和进度变更，锁外发送快照。 */
    private synchronized Activity takeActivity() {
        if (!isActive() || !pending || currentSong.isEmpty()) {
            return null;
        }
        pending = false;
        Activity activity = new Activity();
        activity.setType(ActivityType.LISTENING);
        activity.setInstance(true);
        activity.setDetails(currentSong);
        activity.setState(currentArtist);
        activity.assets().setLargeImage(currentCoverUrl.isBlank() ? "app_icon" : currentCoverUrl);
        activity.assets().setLargeText(currentAlbum);
        activity.assets().setSmallImage(isPlaying ? "play_icon" : "pause_icon");
        activity.assets().setSmallText(isPlaying ? "正在播放" : "已暂停");
        if (isPlaying) {
            Instant start = Instant.now().minusMillis(currentPosition);
            activity.timestamps().setStart(start);
            if (songDuration > 0) {
                activity.timestamps().setEnd(start.plusMillis(songDuration));
            }
        }
        return activity;
    }

    private void clearSession() {
        connected = false;
        currentSong = "";
        currentArtist = "";
        currentAlbum = "";
        currentCoverUrl = "";
        songDuration = 0;
        pending = false;
    }

    private void clearWorker() {
        worker = null;
        clearSession();
        currentPosition = 0;
        isPlaying = true;
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (IllegalStateException ignored) {
            // JVM 已在退出。
        }
    }

    public void shutdown() {
        Thread previous;
        synchronized (this) {
            previous = worker;
            if (previous == null) {
                return;
            }
            clearWorker();
        }
        previous.interrupt();
        if (previous != Thread.currentThread()) {
            try {
                previous.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        System.out.println("Discord Rich Presence 已关闭");
    }

    interface Session extends AutoCloseable {
        boolean isReady();

        void runCallbacks();

        void send(Activity activity);

        @Override
        void close();
    }

    @FunctionalInterface
    interface Delay {
        void sleep(long millis) throws InterruptedException;
    }

    public interface InitializeCallback {
        /** 每次新连接握手成功后调用一次。 */
        void onSuccess();

        void onFailure(String errorMessage);
    }
}
