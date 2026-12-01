package org.campusreader.plugin.host;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.CachedNotice;
import org.campusreader.notices.NoticeKey;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.security.MessageDigest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * v3→v4 migration: pre-plugin databases must upgrade in place, keep every row, and expose
 * the three plugin tables (BCPP D-03/D-06 persistence layer).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class CampusNoticeStoreV4MigrationTest {

    private static String sha256Hex(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes("UTF-8"));
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) hex.append(String.format("%02x", b & 255));
        return hex.toString();
    }

    /** Rebuilds exactly the v3 schema (what a 0.9.1 install produced) without plugin tables. */
    private static void createV3Schema(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE campus_notices (source TEXT NOT NULL,stable_id TEXT NOT NULL,title TEXT NOT NULL,published_ms INTEGER NOT NULL,body_html TEXT NOT NULL,original_url TEXT NOT NULL,images_json TEXT NOT NULL,attachments_json TEXT NOT NULL,is_read INTEGER NOT NULL DEFAULT 0 CHECK(is_read IN (0,1)),is_later INTEGER NOT NULL DEFAULT 0 CHECK(is_later IN (0,1)),refreshed_ms INTEGER NOT NULL,body_cached INTEGER NOT NULL DEFAULT 0 CHECK(body_cached IN (0,1)),body_text TEXT NOT NULL DEFAULT '',body_bytes INTEGER NOT NULL DEFAULT 0,read_at_ms INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(source,stable_id))");
        db.execSQL("CREATE INDEX campus_publication ON campus_notices(source,published_ms DESC,stable_id ASC)");
        db.execSQL("CREATE TABLE campus_connections (source TEXT PRIMARY KEY NOT NULL,state TEXT NOT NULL CHECK(state IN ('UNKNOWN','AVAILABLE','REAUTH_REQUIRED')))");
        db.execSQL("CREATE TABLE tags (id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT NOT NULL COLLATE NOCASE UNIQUE)");
        db.execSQL("CREATE TABLE notice_tags (source TEXT NOT NULL,stable_id TEXT NOT NULL,tag_id INTEGER NOT NULL,PRIMARY KEY(source,stable_id,tag_id),FOREIGN KEY(source,stable_id) REFERENCES campus_notices(source,stable_id) ON DELETE CASCADE,FOREIGN KEY(tag_id) REFERENCES tags(id) ON DELETE CASCADE)");
        db.execSQL("CREATE INDEX notice_tags_by_tag ON notice_tags(tag_id,source,stable_id)");
        db.execSQL("CREATE TABLE cache_policy (singleton INTEGER PRIMARY KEY CHECK(singleton=1),max_entries INTEGER NOT NULL,max_body_bytes INTEGER NOT NULL,read_retention_ms INTEGER NOT NULL)");
        db.execSQL("INSERT INTO cache_policy VALUES(1,300,20971520,86400000)");
        db.execSQL("CREATE TABLE summary_control (singleton INTEGER PRIMARY KEY CHECK(singleton=1),generation INTEGER NOT NULL)");
        db.execSQL("INSERT INTO summary_control VALUES(1,0)");
        db.execSQL("CREATE TABLE notice_summaries (source TEXT NOT NULL,stable_id TEXT NOT NULL,content_hash TEXT NOT NULL,config_hash TEXT NOT NULL,result_json TEXT NOT NULL CHECK(length(CAST(result_json AS BLOB))<=16384),generated_ms INTEGER NOT NULL,PRIMARY KEY(source,stable_id),FOREIGN KEY(source,stable_id) REFERENCES campus_notices(source,stable_id) ON DELETE CASCADE)");
        db.setVersion(3);
    }

    @Test
    public void v3DatabaseUpgradesWithoutDataLoss() throws Exception {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        String profile = "local";
        File dbFile = context.getDatabasePath("campus-notices-" + sha256Hex(profile) + ".db");
        SQLiteDatabase fixture = SQLiteDatabase.openOrCreateDatabase(dbFile.getPath(), null);
        createV3Schema(fixture);
        fixture.execSQL("INSERT INTO campus_notices (source,stable_id,title,published_ms,body_html,original_url,images_json,attachments_json,is_read,is_later,refreshed_ms,body_cached,body_text,body_bytes,read_at_ms) VALUES ('rss:feed1','id:a1','关于2026年寒假放假安排的通知',1700000000000,'<p>正文</p>','https://example.com/a','[]','[]',0,0,1700000000000,1,'寒假通知正文',20,0)");
        fixture.execSQL("INSERT INTO tags (name) VALUES ('保留')");
        fixture.close();

        CampusNoticeStore store = new CampusNoticeStore(context, profile);
        try {
            NoticeKey key = CampusNoticeStore.summaryKey("rss:feed1", "id:a1");

            CachedNotice cached = store.find(key);
            assertNotNull("v3 row must survive the upgrade", cached);
            assertEquals("关于2026年寒假放假安排的通知", cached.content.title);
            assertEquals("寒假通知正文", store.bodyTextOf(key));

            // The plugin tables are live: claims are unique per (plugin,key), state round-trips.
            assertTrue(store.recordDedupeClaim("plugin-a", "claim-1", 1000L));
            assertFalse(store.recordDedupeClaim("plugin-a", "claim-1", 2000L));
            assertTrue(store.recordDedupeClaim("plugin-b", "claim-1", 2000L));
            store.putPluginState("plugin-a", "cursor", "o:12", 1000L);
            assertEquals("o:12", store.pluginState("plugin-a", "cursor"));

            // revisionOf is deterministic for unchanged content (BCPP D-01 key stability).
            long first = store.revisionOf(key);
            long second = store.revisionOf(key);
            assertEquals(first, second);
            assertTrue(first > 0);
        } finally {
            store.close();
            context.dispose();
        }
    }
}
