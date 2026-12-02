package org.campusreader.reader;

import android.app.Application;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseLockedException;
import android.database.sqlite.SQLiteException;
import org.campusreader.notices.CachedNotice;
import org.campusreader.notices.CampusNotice;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.notices.NoticeQuery;
import org.campusreader.notices.NoticeTag;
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
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/**
 * Multi-threaded stress and isolation tests for the per-account shared WAL CampusNoticeStore.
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
        CampusNoticeStore init = CampusNoticeStore.forProfile(context, profile);
        init.setRetentionPolicy(new RetentionPolicy(500, 20L << 20, -1));
        init.upsert(seed, now);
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
            int writerThreads, int readerThreads, int iterationsPerThread, int batchSize)
            throws Exception {
        CampusNoticeStore probe = CampusNoticeStore.forProfile(context, profile);
        String journalMode = pragma(probe, "PRAGMA journal_mode");
        String busyTimeout = pragma(probe, "PRAGMA busy_timeout");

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
                    try {
                        CampusNoticeStore store = CampusNoticeStore.forProfile(context, profile);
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

    @Test public void concurrentSharedStoreReadAndWriteStress() throws Exception {
        StressReport report = runConcurrentStress(4, 4, 25, 10);
        assertEquals("wal", report.journalMode.toLowerCase(Locale.ROOT));
        assertEquals("Lock errors occurred: " + report.sampleErrors, 0, report.lockErrors);
        assertEquals("Unexpected errors: " + report.sampleErrors, 0, report.otherErrors);
        assertEquals(report.totalOps, report.succeeded);
        CampusNoticeStore verify = CampusNoticeStore.forProfile(context, profile);
        assertTrue(verify.count(NoticeQuery.builder("campus").build()) >= seedKeys.size());
    }

    @Test public void concurrentSharedStoreHeavyWriteContentionStress() throws Exception {
        StressReport report = runConcurrentStress(8, 4, 20, 20);
        assertEquals("wal", report.journalMode.toLowerCase(Locale.ROOT));
        assertEquals("Lock errors occurred: " + report.sampleErrors, 0, report.lockErrors);
        assertEquals("Unexpected errors: " + report.sampleErrors, 0, report.otherErrors);
        assertEquals(report.totalOps, report.succeeded);
    }

    @Test public void sustainedWriteTransactionQueuesWritersAndAllowsConcurrentWalReaders() throws Exception {
        // Hold a write transaction for 3.2s (> SQLite's 2.5s busy_timeout) on the shared store.
        // Before T-017, a second separate connection threw SQLiteDatabaseLockedException at ~2.7s.
        // With a shared per-account instance + WAL, concurrent reads succeed immediately and
        // concurrent writes queue cleanly on the connection pool with zero lock errors.
        CountDownLatch txOpen = new CountDownLatch(1);
        ExecutorService exec = Executors.newFixedThreadPool(2);
        Future<?> holder = exec.submit(() -> {
            CampusNoticeStore a = CampusNoticeStore.forProfile(context, profile);
            SQLiteDatabase db = a.getWritableDatabase();
            db.beginTransactionNonExclusive();
            try {
                txOpen.countDown();
                Thread.sleep(3200L);
                db.setTransactionSuccessful();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                db.endTransaction();
            }
        });
        assertTrue(txOpen.await(5, TimeUnit.SECONDS));

        AtomicReference<Long> readCount = new AtomicReference<>();
        Future<Long> concurrentReader = exec.submit(() -> {
            long tRead0 = System.nanoTime();
            long count = CampusNoticeStore.forProfile(context, profile)
                    .count(NoticeQuery.builder("campus").build());
            readCount.set(count);
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - tRead0);
        });

        long readerElapsedMs = concurrentReader.get(5, TimeUnit.SECONDS);
        assertEquals(Long.valueOf(seedKeys.size()), readCount.get());
        assertTrue("WAL reader should not wait behind 3.2s writer, took " + readerElapsedMs + "ms",
                readerElapsedMs < 2000L);

        CampusNoticeStore b = CampusNoticeStore.forProfile(context, profile);
        assertSame(CampusNoticeStore.forProfile(context, profile), b);
        boolean changed = b.setRead(seedKeys.get(0), true);
        holder.get(10, TimeUnit.SECONDS);
        exec.shutdown();
        assertTrue(exec.awaitTermination(5, TimeUnit.SECONDS));
        assertTrue(changed);
        assertTrue(b.find(seedKeys.get(0)).read);
    }

    @Test public void sharedStoreReusesInstanceEnforcesWalAndIgnoresCallerClose() throws Exception {
        CampusNoticeStore first = CampusNoticeStore.forProfile(context, profile);
        CampusNoticeStore second = CampusNoticeStore.forProfile(context, profile);
        assertSame(first, second);
        assertEquals("wal", pragma(first, "PRAGMA journal_mode").toLowerCase(Locale.ROOT));

        // Caller close() must be a safe no-op so one caller cannot close a shared store under other threads.
        first.close();
        assertTrue(second.setRead(seedKeys.get(1), true));
        assertTrue(first.find(seedKeys.get(1)).read);

        try {
            first.setWriteAheadLoggingEnabled(false);
            fail("Disabling WAL on shared CampusNoticeStore must be rejected");
        } catch (UnsupportedOperationException expected) {}

        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<CampusNoticeStore>> futures = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            futures.add(pool.submit(() -> CampusNoticeStore.forProfile(context, profile)));
        }
        for (Future<CampusNoticeStore> future : futures) {
            assertSame(first, future.get(5, TimeUnit.SECONDS));
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }

    @Test public void switchingAccountsUsesDistinctStoresAndNeverLeaksCachedNotices() {
        String profileA = "campus:" + String.join("", Collections.nCopies(64, "a"));
        String profileB = "campus:" + String.join("", Collections.nCopies(64, "b"));
        NoticeKey keyA = CampusNoticeStore.summaryKey("campus", "only-in-a");
        NoticeKey keyB = CampusNoticeStore.summaryKey("campus", "only-in-b");

        CampusNoticeStore storeA = CampusNoticeStore.forProfile(context, profileA);
        storeA.upsert(Collections.singletonList(new CampusNotice(
                keyA, "账号A专属通知", 1000L, "<p>账号A缓存正文</p>",
                "http://portal.example.org/a", Collections.emptyList(), Collections.emptyList())), 1000L);
        storeA.setLater(keyA, true);
        NoticeTag tagA = storeA.createTag("账号A标签");
        storeA.addTag(keyA, tagA.id);

        // Switch to account B: must receive a distinct store with zero rows/tags from account A.
        CampusNoticeStore storeB = CampusNoticeStore.forProfile(context, profileB);
        assertNotSame(storeA, storeB);
        assertEquals("wal", pragma(storeB, "PRAGMA journal_mode").toLowerCase(Locale.ROOT));
        assertEquals(0, storeB.count(NoticeQuery.builder(null).build()));
        assertNull(storeB.find(keyA));
        assertTrue(storeB.listTags().isEmpty());

        storeB.upsert(Collections.singletonList(new CampusNotice(
                keyB, "账号B专属通知", 2000L, "<p>账号B缓存正文</p>",
                "http://portal.example.org/b", Collections.emptyList(), Collections.emptyList())), 2000L);

        // Switch back to account A: must still see only account A's data, never account B's.
        CampusNoticeStore storeAAgain = CampusNoticeStore.forProfile(context, profileA);
        assertSame(storeA, storeAAgain);
        assertNull(storeAAgain.find(keyB));
        CachedNotice cachedA = storeAAgain.find(keyA);
        assertNotNull(cachedA);
        assertEquals("账号A专属通知", cachedA.content.title);
        assertTrue(cachedA.later);
        assertEquals(1, cachedA.tags.size());
        assertEquals("账号A标签", cachedA.tags.get(0).name);

        // Closing account A explicitly must not affect account B's live shared store.
        CampusNoticeStore.closeFor(context, profileA);
        assertNotNull(storeB.find(keyB));
        assertEquals("账号B专属通知", storeB.find(keyB).content.title);
    }
}
