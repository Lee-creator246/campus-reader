package org.campusreader.reader;

import android.app.Application;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabaseLockedException;
import android.database.sqlite.SQLiteException;
import org.campusreader.notices.CampusNotice;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.notices.NoticeQuery;
import org.campusreader.notices.RetentionPolicy;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/**
 * Multi-threaded stress test probing concurrent separate CampusNoticeStore connections.
 * Each worker thread opens its own CampusNoticeStore instance per operation to mirror current app usage.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class, manifest = Config.NONE)
public class CampusNoticeStoreConcurrencyTest {
    private DatabaseTestContext context;
    private String profile;
    private final List<NoticeKey> seedKeys = new ArrayList<>();

    @Before public void setup() throws Exception {
        context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        profile = "stress-" + UUID.randomUUID();
        seedKeys.clear();
        long now = System.currentTimeMillis();
        List<CampusNotice> seed = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            NoticeKey key = CampusNoticeStore.summaryKey("campus", "seed-" + i);
            seedKeys.add(key);
            seed.add(new CampusNotice(
                    key,
                    "并发压力测试通知 " + i,
                    now - i * 1000L,
                    "<p>合成测试正文内容，用于测量多线程同时读写时的数据库锁行为。</p>",
                    "http://portal.example.org/info/seed-" + i,
                    Collections.emptyList(),
                    Collections.emptyList()));
        }
        try (CampusNoticeStore init = new CampusNoticeStore(context, profile)) {
            init.setRetentionPolicy(new RetentionPolicy(500, 20L << 20, -1));
            init.upsert(seed, now);
        }
    }

    @After public void teardown() {
        if (context != null) context.dispose();
    }

    static final class StressReport {
        final String journalMode;
        final String busyTimeout;
        final int threads;
        final int totalOps;
        final int succeeded;
        final int lockErrors;
        final int otherErrors;
        final List<String> sampleErrors;

        StressReport(String journalMode, String busyTimeout, int threads, int totalOps,
                     int succeeded, int lockErrors, int otherErrors, List<String> sampleErrors) {
            this.journalMode = journalMode;
            this.busyTimeout = busyTimeout;
            this.threads = threads;
            this.totalOps = totalOps;
            this.succeeded = succeeded;
            this.lockErrors = lockErrors;
            this.otherErrors = otherErrors;
            this.sampleErrors = sampleErrors;
        }
    }

    private static boolean isLockError(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            if (cur instanceof SQLiteDatabaseLockedException) return true;
            if (cur instanceof SQLiteException) {
                String msg = cur.getMessage();
                if (msg != null) {
                    String lower = msg.toLowerCase(Locale.ROOT);
                    if (lower.contains("locked") || lower.contains("busy") || lower.contains("code 5")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private StressReport runConcurrentStress(
            int writerThreads, int readerThreads, int iterationsPerThread, int batchSize, boolean disableWal)
            throws Exception {
        String journalMode;
        String busyTimeout;
        try (CampusNoticeStore probe = new CampusNoticeStore(context, profile)) {
            if (disableWal) probe.setWriteAheadLoggingEnabled(false);
            journalMode = pragma(probe, "PRAGMA journal_mode");
            busyTimeout = pragma(probe, "PRAGMA busy_timeout");
        }

        int totalThreads = writerThreads + readerThreads;
        ExecutorService pool = Executors.newFixedThreadPool(totalThreads);
        CountDownLatch ready = new CountDownLatch(totalThreads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger lockErrors = new AtomicInteger();
        AtomicInteger otherErrors = new AtomicInteger();
        List<String> samples = Collections.synchronizedList(new ArrayList<>());
        List<Future<?>> futures = new ArrayList<>();

        for (int t = 0; t < totalThreads; t++) {
            final int threadId = t;
            final boolean writer = t < writerThreads;
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    start.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                for (int i = 0; i < iterationsPerThread; i++) {
                    try (CampusNoticeStore store = new CampusNoticeStore(context, profile)) {
                        if (disableWal) store.setWriteAheadLoggingEnabled(false);
                        if (writer) {
                            if (i % 3 == 0) {
                                long now = System.currentTimeMillis();
                                List<CampusNotice> batch = new ArrayList<>(batchSize);
                                for (int b = 0; b < batchSize; b++) {
                                    NoticeKey k = CampusNoticeStore.summaryKey(
                                            "campus", "w-" + threadId + "-" + ((i + b) % 30));
                                    batch.add(new CampusNotice(
                                            k,
                                            "并发写入标题 " + threadId + "-" + i + "-" + b,
                                            now - b * 100L,
                                            "<p>并发写入正文内容 " + threadId + "-" + i + "-" + b + "</p>",
                                            "http://portal.example.org/info/w-" + threadId + "-" + b,
                                            Collections.emptyList(),
                                            Collections.emptyList()));
                                }
                                store.upsert(batch, now);
                            } else if (i % 3 == 1) {
                                NoticeKey target = seedKeys.get((threadId + i) % seedKeys.size());
                                store.setRead(target, (i & 1) == 0);
                            } else {
                                NoticeKey target = seedKeys.get((threadId + i) % seedKeys.size());
                                store.setLater(target, (i & 1) == 1);
                            }
                        } else {
                            if (i % 2 == 0) {
                                store.query(NoticeQuery.builder("campus").page(50, 0).build());
                            } else {
                                store.find(seedKeys.get((threadId + i) % seedKeys.size()));
                                store.count(NoticeQuery.builder("campus").unreadOnly(true).build());
                            }
                        }
                        succeeded.incrementAndGet();
                    } catch (Throwable error) {
                        if (isLockError(error)) {
                            lockErrors.incrementAndGet();
                        } else {
                            otherErrors.incrementAndGet();
                        }
                        if (samples.size() < 8) {
                            samples.add((writer ? "W" : "R") + threadId + "#" + i + ": "
                                    + error.getClass().getSimpleName() + ": " + error.getMessage());
                        }
                    }
                }
            }));
        }

        assertTrue("Workers failed to become ready", ready.await(10, TimeUnit.SECONDS));
        start.countDown();
        for (Future<?> f : futures) f.get(60, TimeUnit.SECONDS);
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));

        return new StressReport(
                journalMode,
                busyTimeout,
                totalThreads,
                totalThreads * iterationsPerThread,
                succeeded.get(),
                lockErrors.get(),
                otherErrors.get(),
                new ArrayList<>(samples));
    }

    private static String pragma(CampusNoticeStore store, String sql) {
        try (Cursor c = store.getReadableDatabase().rawQuery(sql, null)) {
            return c.moveToFirst() ? String.valueOf(c.getString(0)) : "";
        }
    }

    @Test public void concurrentSeparateConnectionsReadAndWriteStressProbe() throws Exception {
        StressReport report = runConcurrentStress(4, 4, 25, 10, false);
        System.out.println("CONCURRENCY_PROBE_DEFAULT journal_mode=" + report.journalMode
                + " busy_timeout=" + report.busyTimeout
                + " threads=" + report.threads
                + " totalOps=" + report.totalOps
                + " succeeded=" + report.succeeded
                + " lockErrors=" + report.lockErrors
                + " otherErrors=" + report.otherErrors);
        for (String sample : report.sampleErrors) {
            System.out.println("  SAMPLE_ERROR: " + sample);
        }
        assertEquals(report.totalOps, report.succeeded + report.lockErrors + report.otherErrors);
        assertEquals("Unexpected non-lock errors: " + report.sampleErrors, 0, report.otherErrors);
        assertTrue("At least some operations should complete", report.succeeded > 0);
        try (CampusNoticeStore verify = new CampusNoticeStore(context, profile)) {
            assertTrue(verify.count(NoticeQuery.builder("campus").build()) >= seedKeys.size());
        }
    }

    @Test public void concurrentSeparateConnectionsNonWalStressProbe() throws Exception {
        // Mirror Android API 23-27 rollback journal mode (setWriteAheadLoggingEnabled(false)).
        StressReport report = runConcurrentStress(4, 4, 20, 15, true);
        System.out.println("CONCURRENCY_PROBE_NON_WAL journal_mode=" + report.journalMode
                + " busy_timeout=" + report.busyTimeout
                + " threads=" + report.threads
                + " totalOps=" + report.totalOps
                + " succeeded=" + report.succeeded
                + " lockErrors=" + report.lockErrors
                + " otherErrors=" + report.otherErrors);
        for (String sample : report.sampleErrors) {
            System.out.println("  SAMPLE_ERROR: " + sample);
        }
        assertEquals(report.totalOps, report.succeeded + report.lockErrors + report.otherErrors);
        assertEquals("Unexpected non-lock errors: " + report.sampleErrors, 0, report.otherErrors);
        assertTrue("At least some operations should complete", report.succeeded > 0);
    }

    @Test public void concurrentSeparateConnectionsHeavyWriteContentionProbe() throws Exception {
        StressReport report = runConcurrentStress(8, 4, 20, 20, false);
        System.out.println("CONCURRENCY_PROBE_HEAVY_API28 journal_mode=" + report.journalMode
                + " busy_timeout=" + report.busyTimeout
                + " threads=" + report.threads
                + " totalOps=" + report.totalOps
                + " succeeded=" + report.succeeded
                + " lockErrors=" + report.lockErrors
                + " otherErrors=" + report.otherErrors);
        for (String sample : report.sampleErrors) {
            System.out.println("  SAMPLE_ERROR: " + sample);
        }
        assertEquals(report.totalOps, report.succeeded + report.lockErrors + report.otherErrors);
        assertEquals("Unexpected non-lock errors: " + report.sampleErrors, 0, report.otherErrors);
        assertTrue("At least some operations should complete", report.succeeded > 0);
    }

    @Test public void sustainedWriteTransactionVsSecondSeparateConnectionProbe() throws Exception {
        // Hold a write transaction for 3.2s (> SQLite's 2.5s busy_timeout) on Connection A
        // while Connection B (a separate CampusNoticeStore) attempts a concurrent write.
        CountDownLatch txOpen = new CountDownLatch(1);
        ExecutorService exec = Executors.newSingleThreadExecutor();
        Future<?> holder = exec.submit(() -> {
            try (CampusNoticeStore a = new CampusNoticeStore(context, profile)) {
                android.database.sqlite.SQLiteDatabase db = a.getWritableDatabase();
                db.beginTransaction();
                try {
                    txOpen.countDown();
                    Thread.sleep(3200L);
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(txOpen.await(5, TimeUnit.SECONDS));
        boolean sawLockError = false;
        long elapsedMs;
        long t0 = System.nanoTime();
        try (CampusNoticeStore b = new CampusNoticeStore(context, profile)) {
            b.setRead(seedKeys.get(0), true);
        } catch (Throwable error) {
            sawLockError = isLockError(error);
            System.out.println("HELD_TX_SECOND_CONN_ERROR: " + error.getClass().getSimpleName() + ": " + error.getMessage());
            assertTrue("Expected SQLite lock error, got: " + error, sawLockError);
        } finally {
            elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        }
        holder.get(10, TimeUnit.SECONDS);
        exec.shutdown();
        System.out.println("CONCURRENCY_PROBE_HELD_TX sawLockError=" + sawLockError + " elapsedMs=" + elapsedMs);
    }
}
