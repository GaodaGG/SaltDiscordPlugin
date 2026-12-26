package com.gg.SaltDiscordPlugin.discord;

import de.jcm.discordgamesdk.activity.Activity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class DiscordRichPresenceTest {
    // 用信号量逐步推进连接线程，验证每次实际请求的等待时长。
    private final BlockingQueue<Long> pauses = new LinkedBlockingQueue<>();
    private final Semaphore advance = new Semaphore(0);
    private final List<Activity> sent = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();
    private boolean available;
    private boolean brokenPipe;
    private int opened;
    private int closed;
    private int callbacks;
    private int connected;

    private final DiscordRichPresence presence = new DiscordRichPresence(id -> {
        opened++;
        return new FakeSession();
    }, millis -> {
        pauses.add(millis);
        advance.acquire();
    });

    private final DiscordRichPresence.InitializeCallback listener = new DiscordRichPresence.InitializeCallback() {
        @Override
        public void onSuccess() {
            connected++;
            presence.setListeningActivity("Song", "Artist", "Album");
        }

        @Override
        public void onFailure(String message) {
            failures.add(message);
        }
    };

    @AfterEach
    void stop() {
        presence.shutdown();
        assertEquals(opened, closed);
    }

    @Test
    void waitsBeyondOneMinuteAndPublishesOnceWhenDiscordStarts() throws InterruptedException {
        presence.initialize(listener);
        for (long ms : new long[]{1000, 2000, 5000, 10000, 15000, 15000, 15000, 15000, 15000, 15000, 15000, 15000}) {
            expectPause(ms);
            assertTrue(presence.isInitialized());
            assertFalse(presence.isDiscordRunning());
            assertEquals(opened, closed);
            advance.release();
        }
        expectPause(15000);
        assertEquals(13, opened);
        assertEquals(0, connected);
        assertTrue(failures.isEmpty());

        presence.updatePlayingState(false);
        available = true;
        nextPause(50);
        assertEquals(14, opened);
        assertTrue(presence.isDiscordRunning());
        assertEquals("pause_icon", sent.getFirst().assets().getSmallImage());
        presence.setListeningActivity("Song", "Artist", "Album");
        nextPause(50);
        assertEquals(1, connected);
        assertEquals(1, sent.size());
        assertEquals(2, callbacks);
    }

    @Test
    void brokenPipeResetsBackoffAndResendsTheSameSongWithoutStaleArtwork() throws InterruptedException {
        presence.initialize(listener);
        expectPause(1000);
        nextPause(2000);
        available = true;
        nextPause(50);
        presence.setCoverUrl("old-cover");
        presence.setSongDuration(200000);
        nextPause(50);
        assertEquals("old-cover", sent.getLast().assets().getLargeImage());
        brokenPipe = true;
        nextPause(1000);
        assertFalse(presence.isDiscordRunning());
        assertEquals(3, closed);

        brokenPipe = false;
        presence.updatePlaybackPosition(70000);
        nextPause(50);
        assertEquals(2, connected);
        assertEquals(3, sent.size());
        Activity replay = sent.getLast();
        assertEquals("Song", replay.getDetails());
        assertEquals("app_icon", replay.assets().getLargeImage());
        assertEquals(70, java.time.Instant.now().getEpochSecond() - replay.timestamps().getStart().getEpochSecond(), 2);
    }

    @Test
    void idleDisconnectReturnsToWaitingAndShutdownCancelsRetry() throws InterruptedException {
        available = true;
        presence.initialize(listener);
        expectPause(50);
        available = false;
        for (int i = 1; i < 20; i++) {
            nextPause(50);
        }
        nextPause(1000);
        assertEquals(20, callbacks);
        assertEquals(1, connected);
        assertEquals(1, closed);
        assertFalse(presence.isDiscordRunning());
        presence.shutdown();
        assertFalse(presence.isInitialized());
        assertEquals(1, opened);
    }

    @Test
    void repeatedStartDoesNotSpawnASecondWorkerAndRestartIsClean() throws InterruptedException {
        available = true;
        presence.initialize(listener);
        expectPause(50);
        presence.initialize(listener);
        assertEquals(1, failures.size());
        assertEquals(1, opened);
        presence.shutdown();
        assertFalse(presence.isDiscordRunning());
        assertEquals(1, closed);
        presence.initialize(listener);
        expectPause(50);
        assertEquals(2, connected);
        assertEquals(2, sent.size());
    }

    @Test
    void notificationFailureDoesNotReconnectAHealthySession() throws InterruptedException {
        available = true;
        presence.initialize(new DiscordRichPresence.InitializeCallback() {
            @Override
            public void onSuccess() {
                connected++;
                throw new IllegalStateException("host notification failed");
            }

            @Override
            public void onFailure(String message) {
                failures.add(message);
            }
        });
        expectPause(50);
        presence.setListeningActivity("Next song", "Artist", "Album");
        nextPause(50);
        assertTrue(presence.isDiscordRunning());
        assertEquals(1, opened);
        assertEquals(1, connected);
        assertEquals("Next song", sent.getFirst().getDetails());
    }

    private void nextPause(long expected) throws InterruptedException {
        advance.release();
        expectPause(expected);
    }

    private void expectPause(long expected) throws InterruptedException {
        assertEquals(Long.valueOf(expected), pauses.poll(3, TimeUnit.SECONDS));
    }

    private class FakeSession implements DiscordRichPresence.Session {
        @Override
        public boolean isReady() {
            return available;
        }

        @Override
        public void runCallbacks() {
            callbacks++;
            if (brokenPipe) {
                throw new UncheckedIOException(new IOException("broken pipe"));
            }
        }

        @Override
        public void send(Activity activity) {
            sent.add(activity);
        }

        @Override
        public void close() {
            closed++;
        }
    }
}
