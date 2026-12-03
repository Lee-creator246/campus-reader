package org.campusreader.reader;

import android.app.Application;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import org.campusreader.notices.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=Application.class,manifest=Config.NONE)
public class AiSummaryStoreTest {
    private DatabaseTestContext context;private CampusNoticeStore store;private String profile;private NoticeKey key;
    private static final String CONFIG=SummaryInput.hash("synthetic-service-model-prompt");
    @Before public void before()throws Exception{context=new DatabaseTestContext(RuntimeEnvironment.getApplication());profile="summary-test-"+UUID.randomUUID();store=CampusNoticeStore.forProfile(context,profile);store.setRetentionPolicy(new RetentionPolicy(300,20L<<20,-1));key=CampusNoticeStore.summaryKey("fixture","id:1");store.upsert(Collections.singletonList(notice("活动报名","<p>11月5日截止报名，地点：中心。</p>")),100);}
    private CampusNotice notice(String title,String body){return new CampusNotice(key,title,10,body,"https://portal.example.org/notice/1",Collections.emptyList(),Collections.emptyList());}
    private boolean save(SummaryInput input){return store.saveSummaryIfCurrent(key,input.contentHash,input.cacheGeneration,CONFIG,"{\"synthetic\":true}",200);}
    @After public void after(){if(store!=null)store.close();if(context!=null)context.dispose();}
    @Test public void cachedSourceContainsNoMetadataAndDoesNotChangeReadingFlags(){
        NoticeTag tag=store.createTag("关注");store.addTag(key,tag.id);store.setLater(key,true);store.setRead(key,true);
        SummaryInput input=store.summaryInput(key);assertFalse(input.bodyText.contains("<p>"));assertFalse(input.bodyText.contains("https://"));assertTrue(save(input));assertEquals(1,store.summaryCount());
        assertNotNull(store.findSummary(key,input.contentHash,CONFIG));assertNull(store.findSummary(key,input.contentHash,SummaryInput.hash("other-model")));
        CachedNotice unchanged=store.find(key);assertTrue(unchanged.read);assertTrue(unchanged.later);assertEquals(tag.id,unchanged.tags.get(0).id);
    }
    @Test public void unchangedRefreshRetainsSummaryButTitleOrBodyChangesInvalidate(){
        SummaryInput original=store.summaryInput(key);assertTrue(save(original));store.upsert(Collections.singletonList(notice("活动报名","<p>11月5日截止报名，地点：中心。</p>")),300);assertEquals(1,store.summaryCount());
        store.upsertMetadata(Collections.singletonList(notice("活动更名","")),400);assertEquals(0,store.summaryCount());assertFalse(save(original));
        SummaryInput renamed=store.summaryInput(key);assertTrue(save(renamed));store.upsert(Collections.singletonList(notice("活动更名","<p>11月6日截止。</p>")),500);assertEquals(0,store.summaryCount());assertFalse(save(renamed));
    }
    @Test public void clearEpochRejectsLateResultsEvenWhenSourceIsUnchanged(){
        SummaryInput before=store.summaryInput(key);assertTrue(save(before));assertEquals(1,store.clearSummaries());assertFalse(save(before));assertEquals(0,store.summaryCount());
        SummaryInput after=store.summaryInput(key);assertTrue(after.cacheGeneration>before.cacheGeneration);assertTrue(save(after));assertEquals(1,store.summaryCount());
    }
    @Test public void bodyEvictionRemovesSummaryAndLateSaveCannotReviveIt(){SummaryInput input=store.summaryInput(key);assertTrue(save(input));store.clearBodies();assertNull(store.summaryInput(key));assertEquals(0,store.summaryCount());assertFalse(save(input));assertNotNull(store.find(key));}
    @Test public void cacheIsAccountScopedAndOneRecordPerBody(){SummaryInput input=store.summaryInput(key);assertTrue(save(input));assertTrue(save(input));assertEquals(1,store.summaryCount());CampusNoticeStore other=CampusNoticeStore.forProfile(context,profile+"-other");assertNotSame(store,other);assertEquals(0,other.summaryCount());assertNull(other.findSummary(key,input.contentHash,CONFIG));}
    @Test public void oversizeResultFailsWithoutChangingArticle(){SummaryInput input=store.summaryInput(key);char[] huge=new char[16385];Arrays.fill(huge,'a');try{store.saveSummaryIfCurrent(key,input.contentHash,input.cacheGeneration,CONFIG,new String(huge),200);fail();}catch(IllegalArgumentException expected){}assertEquals(0,store.summaryCount());assertNotNull(store.find(key));}
    @Test public void freshCreateIsV5AndIncludesAiTablesAndTrigger(){
        assertEquals(5,store.getReadableDatabase().getVersion());
        assertV4AiSchemaAndTrigger(store,key,"活动报名（新建库更新）");
        CampusNoticeStore.closeFor(context,profile);
        assertTrue(context.getDatabasePath("campus-notices-"+SummaryInput.hash(profile)+".db").delete());
        store=CampusNoticeStore.forProfile(context,profile);
        store.upsert(Collections.singletonList(notice("重建设通知","<p>11月5日截止报名。</p>")),150);
        assertEquals(5,store.getReadableDatabase().getVersion());
        assertV4AiSchemaAndTrigger(store,key,"重建设通知（更新）");
    }
    @Test public void v2MigrationRetainsExistingArticleAndFlags(){
        store.setRead(key,true);store.setLater(key,true);SQLiteDatabase db=store.getWritableDatabase();
        db.execSQL("DROP TRIGGER invalidate_ai_core");db.execSQL("DROP TABLE ai_core_summaries");db.execSQL("DROP TABLE ai_attempts");
        db.execSQL("DROP TRIGGER invalidate_notice_summary");db.execSQL("DROP TABLE notice_summaries");db.execSQL("DROP TABLE summary_control");
        db.setVersion(2);CampusNoticeStore.closeFor(context,profile);
        store=CampusNoticeStore.forProfile(context,profile);assertEquals(5,store.getReadableDatabase().getVersion());assertTrue(store.find(key).read);assertTrue(store.find(key).later);assertTrue(save(store.summaryInput(key)));
        assertAiSchemaMatchesMainline(store.getReadableDatabase());assertV4AiSchemaAndTrigger(store,key,"活动报名（v2迁移更新）");
    }
    @Test public void v1MigrationBuildsBothMetadataAndSummaryTables(){
        String legacy="legacy-summary-"+UUID.randomUUID();String name="campus-notices-"+SummaryInput.hash(legacy)+".db";
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name),null)){
            db.execSQL("CREATE TABLE campus_notices(source TEXT NOT NULL,stable_id TEXT NOT NULL,title TEXT NOT NULL,published_ms INTEGER NOT NULL,body_html TEXT NOT NULL,original_url TEXT NOT NULL,images_json TEXT NOT NULL,attachments_json TEXT NOT NULL,is_read INTEGER NOT NULL DEFAULT 0,is_later INTEGER NOT NULL DEFAULT 0,refreshed_ms INTEGER NOT NULL,PRIMARY KEY(source,stable_id))");
            db.execSQL("CREATE TABLE campus_connections(source TEXT PRIMARY KEY NOT NULL,state TEXT NOT NULL)");
            db.execSQL("INSERT INTO campus_notices VALUES('fixture','id:1','旧通知',10,'<p>仍保留正文</p>','https://portal.example.org/notice/1','[]','[]',1,1,20)");db.setVersion(1);
        }
        CampusNoticeStore upgraded=CampusNoticeStore.forProfile(context,legacy);assertEquals(5,upgraded.getReadableDatabase().getVersion());CachedNotice article=upgraded.find(key);assertTrue(article.read);assertTrue(article.later);assertTrue(article.bodyCached);SummaryInput input=upgraded.summaryInput(key);assertTrue(upgraded.saveSummaryIfCurrent(key,input.contentHash,input.cacheGeneration,CONFIG,"{}",300));assertAiSchemaMatchesMainline(upgraded.getReadableDatabase());assertV4AiSchemaAndTrigger(upgraded,key,"旧通知（v1迁移更新）");
    }
    @Test public void v3MigrationWithoutAiTablesCreatesThemAndPreservesSummaries(){
        store.setRead(key,true);store.setLater(key,true);SummaryInput input=store.summaryInput(key);assertTrue(save(input));
        SQLiteDatabase db=store.getWritableDatabase();
        db.execSQL("DROP TRIGGER invalidate_ai_core");db.execSQL("DROP TABLE ai_core_summaries");db.execSQL("DROP TABLE ai_attempts");
        db.setVersion(3);CampusNoticeStore.closeFor(context,profile);
        store=CampusNoticeStore.forProfile(context,profile);
        assertEquals(5,store.getReadableDatabase().getVersion());
        assertTrue(store.find(key).read);assertTrue(store.find(key).later);
        assertEquals(1,store.summaryCount());assertNotNull(store.findSummary(key,input.contentHash,CONFIG));
        assertAiSchemaMatchesMainline(store.getReadableDatabase());assertV4AiSchemaAndTrigger(store,key,"活动报名（v3无表迁移）");
    }
    @Test public void v3MigrationWithExistingAiTablesRetainsCoreSummaryData(){
        store.setRead(key,true);store.setLater(key,true);SummaryInput input=store.summaryInput(key);assertTrue(save(input));
        SQLiteDatabase db=store.getWritableDatabase();
        ContentValues attempt=new ContentValues();attempt.put("source",key.source);attempt.put("stable_id",key.stableId);attempt.put("content_hash",input.contentHash);attempt.put("state","done");attempt.put("owner","legacy-owner");attempt.put("attempted_ms",123L);
        assertTrue(db.insertOrThrow("ai_attempts",null,attempt)>=0);
        ContentValues core=new ContentValues();core.put("source",key.source);core.put("stable_id",key.stableId);core.put("content_hash",input.contentHash);core.put("config_hash",CONFIG);core.put("result_json","{\"core\":true}");core.put("generated_ms",456L);
        assertTrue(db.insertOrThrow("ai_core_summaries",null,core)>=0);
        db.setVersion(3);CampusNoticeStore.closeFor(context,profile);
        store=CampusNoticeStore.forProfile(context,profile);
        SQLiteDatabase upgradedDb=store.getReadableDatabase();
        assertEquals(5,upgradedDb.getVersion());
        assertTrue(store.find(key).read);assertTrue(store.find(key).later);
        assertEquals(1,store.summaryCount());assertNotNull(store.findSummary(key,input.contentHash,CONFIG));
        assertSchemaObject(upgradedDb,"table","ai_attempts");
        assertSchemaObject(upgradedDb,"table","ai_core_summaries");
        assertSchemaObject(upgradedDb,"trigger","invalidate_ai_core");
        assertAiSchemaMatchesMainline(upgradedDb);
        try(Cursor c=upgradedDb.query("ai_attempts",new String[]{"content_hash","state","owner","attempted_ms"},"source=? AND stable_id=?",new String[]{key.source,key.stableId},null,null,null)){
            assertTrue(c.moveToFirst());assertEquals(input.contentHash,c.getString(0));assertEquals("done",c.getString(1));assertEquals("legacy-owner",c.getString(2));assertEquals(123L,c.getLong(3));
        }
        try(Cursor c=upgradedDb.query("ai_core_summaries",new String[]{"content_hash","config_hash","result_json","generated_ms"},"source=? AND stable_id=?",new String[]{key.source,key.stableId},null,null,null)){
            assertTrue(c.moveToFirst());assertEquals(input.contentHash,c.getString(0));assertEquals(CONFIG,c.getString(1));assertEquals("{\"core\":true}",c.getString(2));assertEquals(456L,c.getLong(3));
        }
        store.upsertMetadata(Collections.singletonList(notice("活动报名（v3有表迁移触发失效）","")),600);
        assertEquals(0,DatabaseUtils.queryNumEntries(store.getReadableDatabase(),"ai_core_summaries","source=? AND stable_id=?",new String[]{key.source,key.stableId}));
    }
    @Test public void v4MainlineDatabaseWithAiTablesRetainsAiData(){
        store.setRead(key,true);store.setLater(key,true);NoticeTag tag=store.createTag("保留");store.addTag(key,tag.id);SummaryInput input=store.summaryInput(key);assertTrue(save(input));
        SQLiteDatabase db=store.getWritableDatabase();
        ContentValues attempt=new ContentValues();attempt.put("source",key.source);attempt.put("stable_id",key.stableId);attempt.put("content_hash",input.contentHash);attempt.put("state","done");attempt.put("owner","v4-owner");attempt.put("attempted_ms",321L);
        assertTrue(db.insertOrThrow("ai_attempts",null,attempt)>=0);
        ContentValues core=new ContentValues();core.put("source",key.source);core.put("stable_id",key.stableId);core.put("content_hash",input.contentHash);core.put("config_hash",CONFIG);core.put("result_json","{\"v4\":true}");core.put("generated_ms",654L);
        assertTrue(db.insertOrThrow("ai_core_summaries",null,core)>=0);
        db.setVersion(4);CampusNoticeStore.closeFor(context,profile);
        store=CampusNoticeStore.forProfile(context,profile);
        SQLiteDatabase upgraded=store.getReadableDatabase();
        assertEquals(5,upgraded.getVersion());
        CachedNotice article=store.find(key);assertTrue(article.read);assertTrue(article.later);assertEquals(1,article.tags.size());assertEquals("保留",article.tags.get(0).name);
        assertEquals(1,store.summaryCount());assertNotNull(store.findSummary(key,input.contentHash,CONFIG));
        try(Cursor c=upgraded.query("ai_attempts",new String[]{"owner","attempted_ms"},"source=? AND stable_id=?",new String[]{key.source,key.stableId},null,null,null)){
            assertTrue(c.moveToFirst());assertEquals("v4-owner",c.getString(0));assertEquals(321L,c.getLong(1));
        }
        try(Cursor c=upgraded.query("ai_core_summaries",new String[]{"result_json","generated_ms"},"source=? AND stable_id=?",new String[]{key.source,key.stableId},null,null,null)){
            assertTrue(c.moveToFirst());assertEquals("{\"v4\":true}",c.getString(0));assertEquals(654L,c.getLong(1));
        }
        assertAiSchemaMatchesMainline(upgraded);
        assertV4AiSchemaAndTrigger(store,key,"活动报名（主线v4迁移更新）");
    }
    @Test public void pluginBuildV4WithoutAiTablesGainsThemAndKeepsNotices(){
        String legacy=pluginBuildV4Database(false,false);
        CampusNoticeStore upgraded=CampusNoticeStore.forProfile(context,legacy);
        SQLiteDatabase db=upgraded.getReadableDatabase();
        assertEquals(5,db.getVersion());
        assertPluginBuildNoticeKept(upgraded,db);
        assertAiSchemaMatchesMainline(db);
        SummaryInput input=upgraded.summaryInput(key);assertNotNull(input);assertTrue(upgraded.saveSummaryIfCurrent(key,input.contentHash,input.cacheGeneration,CONFIG,"{}",300));
        assertV4AiSchemaAndTrigger(upgraded,key,"插件版通知（v4迁移更新）");
    }
    @Test public void pluginBuildV4WithOnlyAttemptTableGainsCoreCacheAndKeepsAttempts(){
        String legacy=pluginBuildV4Database(true,false);
        CampusNoticeStore upgraded=CampusNoticeStore.forProfile(context,legacy);
        SQLiteDatabase db=upgraded.getReadableDatabase();
        assertEquals(5,db.getVersion());
        assertPluginBuildNoticeKept(upgraded,db);
        try(Cursor c=db.query("ai_attempts",new String[]{"owner"},"source=? AND stable_id=?",new String[]{key.source,key.stableId},null,null,null)){assertTrue(c.moveToFirst());assertEquals("plugin-owner",c.getString(0));}
        assertAiSchemaMatchesMainline(db);
        assertV4AiSchemaAndTrigger(upgraded,key,"插件版通知（仅队列表迁移更新）");
    }
    @Test public void pluginBuildV4WithBothAiTablesKeepsAiData(){
        String legacy=pluginBuildV4Database(true,true);
        CampusNoticeStore upgraded=CampusNoticeStore.forProfile(context,legacy);
        SQLiteDatabase db=upgraded.getReadableDatabase();
        assertEquals(5,db.getVersion());
        assertPluginBuildNoticeKept(upgraded,db);
        try(Cursor c=db.query("ai_attempts",new String[]{"owner"},"source=? AND stable_id=?",new String[]{key.source,key.stableId},null,null,null)){assertTrue(c.moveToFirst());assertEquals("plugin-owner",c.getString(0));}
        try(Cursor c=db.query("ai_core_summaries",new String[]{"result_json"},"source=? AND stable_id=?",new String[]{key.source,key.stableId},null,null,null)){assertTrue(c.moveToFirst());assertEquals("{\"plugin\":true}",c.getString(0));}
        assertAiSchemaMatchesMainline(db);
        assertV4AiSchemaAndTrigger(upgraded,key,"插件版通知（有表迁移更新）");
    }
    @Test public void v4DatabaseWithDifferentAiSchemaIsRebuiltToMainline(){
        store.setRead(key,true);store.setLater(key,true);NoticeTag tag=store.createTag("保留");store.addTag(key,tag.id);
        SQLiteDatabase db=store.getWritableDatabase();
        db.execSQL("DROP TRIGGER invalidate_ai_core");db.execSQL("DROP TABLE ai_core_summaries");db.execSQL("DROP TABLE ai_attempts");
        db.execSQL("CREATE TABLE ai_attempts (source TEXT NOT NULL,stable_id TEXT NOT NULL,state TEXT NOT NULL,PRIMARY KEY(source,stable_id))");
        db.execSQL("INSERT INTO ai_attempts VALUES('fixture','id:1','pending')");
        db.execSQL("CREATE TABLE ai_core_summaries (source TEXT NOT NULL,stable_id TEXT NOT NULL,content_hash TEXT NOT NULL,config_hash TEXT NOT NULL,result_json TEXT NOT NULL,generated_ms INTEGER NOT NULL,extra TEXT,PRIMARY KEY(source,stable_id))");
        db.execSQL("INSERT INTO ai_core_summaries VALUES('fixture','id:1','h','c','{}',1,'x')");
        db.execSQL("CREATE TRIGGER invalidate_ai_core AFTER DELETE ON campus_notices BEGIN DELETE FROM ai_core_summaries WHERE source=OLD.source; END");
        db.setVersion(4);CampusNoticeStore.closeFor(context,profile);
        store=CampusNoticeStore.forProfile(context,profile);
        SQLiteDatabase upgraded=store.getReadableDatabase();
        assertEquals(5,upgraded.getVersion());
        CachedNotice article=store.find(key);assertTrue(article.read);assertTrue(article.later);assertTrue(article.bodyCached);assertEquals(1,article.tags.size());
        assertAiSchemaMatchesMainline(upgraded);
        assertEquals(0,DatabaseUtils.queryNumEntries(upgraded,"ai_attempts"));
        assertEquals(0,DatabaseUtils.queryNumEntries(upgraded,"ai_core_summaries"));
        assertV4AiSchemaAndTrigger(store,key,"活动报名（结构不同v4迁移更新）");
    }
    @Test public void unsupportedMigrationVersionsThrow(){
        SQLiteDatabase db=store.getWritableDatabase();
        for(int[] pair:new int[][]{{0,5},{5,5},{4,4},{4,6},{6,5},{3,4}}){
            try{store.onUpgrade(db,pair[0],pair[1]);fail();}catch(IllegalStateException expected){}
        }
    }
    /** Synthetic database shaped like the sealed 0.10 plugin build at version 4 (plugin tables; AI tables only if that build created them at run time). */
    private String pluginBuildV4Database(boolean withAttempts,boolean withCore){
        String legacy="plugin-build-"+UUID.randomUUID();String name="campus-notices-"+SummaryInput.hash(legacy)+".db";
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name),null)){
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
            db.execSQL("CREATE TRIGGER invalidate_notice_summary AFTER UPDATE OF title,body_html,body_text,body_cached ON campus_notices WHEN NEW.title<>OLD.title OR NEW.body_html<>OLD.body_html OR NEW.body_text<>OLD.body_text OR NEW.body_cached=0 BEGIN DELETE FROM notice_summaries WHERE source=NEW.source AND stable_id=NEW.stable_id; END");
            db.execSQL("CREATE TABLE plugin_event_claims (plugin_id TEXT NOT NULL,dedupe_key TEXT NOT NULL,recorded_ms INTEGER NOT NULL,PRIMARY KEY(plugin_id,dedupe_key))");
            db.execSQL("CREATE INDEX plugin_event_claims_time ON plugin_event_claims(recorded_ms)");
            db.execSQL("CREATE TABLE plugin_results (idempotency_key TEXT PRIMARY KEY NOT NULL,plugin_id TEXT NOT NULL,source TEXT NOT NULL,stable_id TEXT NOT NULL,revision INTEGER NOT NULL,result_hash TEXT NOT NULL,patch_json TEXT NOT NULL CHECK(length(CAST(patch_json AS BLOB))<=32768),outcome TEXT NOT NULL CHECK(outcome IN ('ACCEPTED','REPLACED')),generated_ms INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX plugin_results_target ON plugin_results(source,stable_id)");
            db.execSQL("CREATE INDEX plugin_results_plugin ON plugin_results(plugin_id,generated_ms)");
            db.execSQL("CREATE TABLE plugin_state (plugin_id TEXT NOT NULL,key TEXT NOT NULL,value TEXT NOT NULL CHECK(length(CAST(value AS BLOB))<=8192),updated_ms INTEGER NOT NULL,PRIMARY KEY(plugin_id,key))");
            db.execSQL("INSERT INTO campus_notices VALUES('fixture','id:1','插件版通知',10,'<p>插件版正文仍保留</p>','https://portal.example.org/notice/1','[]','[]',1,1,20,1,'插件版正文仍保留',24,30)");
            db.execSQL("INSERT INTO tags(id,name) VALUES(7,'插件版标签')");
            db.execSQL("INSERT INTO notice_tags VALUES('fixture','id:1',7)");
            db.execSQL("INSERT INTO plugin_state VALUES('synthetic.plugin','k','v',1)");
            if(withAttempts){
                db.execSQL("CREATE TABLE IF NOT EXISTS ai_attempts (source TEXT NOT NULL,stable_id TEXT NOT NULL,content_hash TEXT NOT NULL,state TEXT NOT NULL,owner TEXT NOT NULL,attempted_ms INTEGER NOT NULL,PRIMARY KEY(source,stable_id),FOREIGN KEY(source,stable_id) REFERENCES campus_notices(source,stable_id) ON DELETE CASCADE)");
                db.execSQL("INSERT INTO ai_attempts VALUES('fixture','id:1','hash','done','plugin-owner',40)");
            }
            if(withCore){
                db.execSQL("CREATE TABLE IF NOT EXISTS ai_core_summaries (source TEXT NOT NULL,stable_id TEXT NOT NULL,content_hash TEXT NOT NULL,config_hash TEXT NOT NULL,result_json TEXT NOT NULL CHECK(length(CAST(result_json AS BLOB))<=16384),generated_ms INTEGER NOT NULL,PRIMARY KEY(source,stable_id),FOREIGN KEY(source,stable_id) REFERENCES campus_notices(source,stable_id) ON DELETE CASCADE)");
                db.execSQL("CREATE TRIGGER IF NOT EXISTS invalidate_ai_core AFTER UPDATE OF title,body_html,body_text,body_cached ON campus_notices WHEN NEW.title<>OLD.title OR NEW.body_html<>OLD.body_html OR NEW.body_text<>OLD.body_text OR NEW.body_cached=0 BEGIN DELETE FROM ai_core_summaries WHERE source=NEW.source AND stable_id=NEW.stable_id; END");
                db.execSQL("INSERT INTO ai_core_summaries VALUES('fixture','id:1','hash','"+CONFIG+"','{\"plugin\":true}',50)");
            }
            db.setVersion(4);
        }
        return legacy;
    }
    private void assertPluginBuildNoticeKept(CampusNoticeStore upgraded,SQLiteDatabase db){
        CachedNotice article=upgraded.find(key);assertNotNull(article);
        assertEquals("插件版通知",article.content.title);assertTrue(article.read);assertTrue(article.later);assertTrue(article.bodyCached);
        assertEquals(1,article.tags.size());assertEquals("插件版标签",article.tags.get(0).name);
        assertEquals(1,DatabaseUtils.queryNumEntries(db,"plugin_state"));
    }
    /** The three AI schema objects must be exactly what a freshly created mainline database has. */
    private void assertAiSchemaMatchesMainline(SQLiteDatabase db){
        String freshProfile="fresh-schema-"+UUID.randomUUID();
        SQLiteDatabase fresh=CampusNoticeStore.forProfile(context,freshProfile).getReadableDatabase();
        try{
            for(String name:new String[]{"ai_attempts","ai_core_summaries","invalidate_ai_core"}){
                String expected=schemaSql(fresh,name);assertNotNull(name+" missing in fresh database",expected);
                assertEquals(name+" differs from mainline",expected,schemaSql(db,name));
            }
        }finally{CampusNoticeStore.closeFor(context,freshProfile);}
    }
    private static String schemaSql(SQLiteDatabase db,String name){
        try(Cursor c=db.rawQuery("SELECT type||':'||sql FROM sqlite_master WHERE name=?",new String[]{name})){return c.moveToFirst()?c.getString(0).replaceAll("\\s+"," ").replaceFirst("(?i) IF NOT EXISTS","").trim():null;}
    }
    private void assertV4AiSchemaAndTrigger(CampusNoticeStore targetStore,NoticeKey targetKey,String updatedTitle){
        SQLiteDatabase db=targetStore.getWritableDatabase();
        assertSchemaObject(db,"table","ai_attempts");
        assertSchemaObject(db,"table","ai_core_summaries");
        assertSchemaObject(db,"trigger","invalidate_ai_core");
        ContentValues attempt=new ContentValues();attempt.put("source",targetKey.source);attempt.put("stable_id",targetKey.stableId);attempt.put("content_hash","hash-attempt");attempt.put("state","done");attempt.put("owner","test-owner");attempt.put("attempted_ms",123L);
        assertTrue(db.insertWithOnConflict("ai_attempts",null,attempt,SQLiteDatabase.CONFLICT_REPLACE)>=0);
        try(Cursor c=db.query("ai_attempts",new String[]{"state","owner"},"source=? AND stable_id=?",new String[]{targetKey.source,targetKey.stableId},null,null,null)){
            assertTrue(c.moveToFirst());assertEquals("done",c.getString(0));assertEquals("test-owner",c.getString(1));
        }
        ContentValues core=new ContentValues();core.put("source",targetKey.source);core.put("stable_id",targetKey.stableId);core.put("content_hash","hash-core");core.put("config_hash",CONFIG);core.put("result_json","{\"core\":true}");core.put("generated_ms",456L);
        assertTrue(db.insertWithOnConflict("ai_core_summaries",null,core,SQLiteDatabase.CONFLICT_REPLACE)>=0);
        try(Cursor c=db.query("ai_core_summaries",new String[]{"result_json"},"source=? AND stable_id=?",new String[]{targetKey.source,targetKey.stableId},null,null,null)){
            assertTrue(c.moveToFirst());assertEquals("{\"core\":true}",c.getString(0));
        }
        targetStore.upsertMetadata(Collections.singletonList(new CampusNotice(targetKey,updatedTitle,10,"","https://portal.example.org/notice/1",Collections.emptyList(),Collections.emptyList())),700);
        assertEquals(0,DatabaseUtils.queryNumEntries(db,"ai_core_summaries","source=? AND stable_id=?",new String[]{targetKey.source,targetKey.stableId}));
    }
    private static void assertSchemaObject(SQLiteDatabase db,String type,String name){
        try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type=? AND name=?",new String[]{type,name})){assertTrue(type+" "+name+" missing",c.moveToFirst());}
    }
}
