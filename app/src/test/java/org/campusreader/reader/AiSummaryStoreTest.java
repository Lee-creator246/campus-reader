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
    @Test public void freshV4CreateIncludesAiTablesAndTrigger(){
        assertEquals(4,store.getReadableDatabase().getVersion());
        assertV4AiSchemaAndTrigger(store,key,"活动报名（新建库更新）");
        CampusNoticeStore.closeFor(context,profile);
        assertTrue(context.getDatabasePath("campus-notices-"+SummaryInput.hash(profile)+".db").delete());
        store=CampusNoticeStore.forProfile(context,profile);
        store.upsert(Collections.singletonList(notice("重建设通知","<p>11月5日截止报名。</p>")),150);
        assertEquals(4,store.getReadableDatabase().getVersion());
        assertV4AiSchemaAndTrigger(store,key,"重建设通知（更新）");
    }
    @Test public void v2MigrationRetainsExistingArticleAndFlags(){
        store.setRead(key,true);store.setLater(key,true);SQLiteDatabase db=store.getWritableDatabase();
        db.execSQL("DROP TRIGGER invalidate_ai_core");db.execSQL("DROP TABLE ai_core_summaries");db.execSQL("DROP TABLE ai_attempts");
        db.execSQL("DROP TRIGGER invalidate_notice_summary");db.execSQL("DROP TABLE notice_summaries");db.execSQL("DROP TABLE summary_control");
        db.setVersion(2);CampusNoticeStore.closeFor(context,profile);
        store=CampusNoticeStore.forProfile(context,profile);assertEquals(4,store.getReadableDatabase().getVersion());assertTrue(store.find(key).read);assertTrue(store.find(key).later);assertTrue(save(store.summaryInput(key)));
        assertV4AiSchemaAndTrigger(store,key,"活动报名（v2迁移更新）");
    }
    @Test public void v1MigrationBuildsBothMetadataAndSummaryTables(){
        String legacy="legacy-summary-"+UUID.randomUUID();String name="campus-notices-"+SummaryInput.hash(legacy)+".db";
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name),null)){
            db.execSQL("CREATE TABLE campus_notices(source TEXT NOT NULL,stable_id TEXT NOT NULL,title TEXT NOT NULL,published_ms INTEGER NOT NULL,body_html TEXT NOT NULL,original_url TEXT NOT NULL,images_json TEXT NOT NULL,attachments_json TEXT NOT NULL,is_read INTEGER NOT NULL DEFAULT 0,is_later INTEGER NOT NULL DEFAULT 0,refreshed_ms INTEGER NOT NULL,PRIMARY KEY(source,stable_id))");
            db.execSQL("CREATE TABLE campus_connections(source TEXT PRIMARY KEY NOT NULL,state TEXT NOT NULL)");
            db.execSQL("INSERT INTO campus_notices VALUES('fixture','id:1','旧通知',10,'<p>仍保留正文</p>','https://portal.example.org/notice/1','[]','[]',1,1,20)");db.setVersion(1);
        }
        CampusNoticeStore upgraded=CampusNoticeStore.forProfile(context,legacy);assertEquals(4,upgraded.getReadableDatabase().getVersion());CachedNotice article=upgraded.find(key);assertTrue(article.read);assertTrue(article.later);assertTrue(article.bodyCached);SummaryInput input=upgraded.summaryInput(key);assertTrue(upgraded.saveSummaryIfCurrent(key,input.contentHash,input.cacheGeneration,CONFIG,"{}",300));assertV4AiSchemaAndTrigger(upgraded,key,"旧通知（v1迁移更新）");
    }
    @Test public void v3MigrationWithoutAiTablesCreatesThemAndPreservesSummaries(){
        store.setRead(key,true);store.setLater(key,true);SummaryInput input=store.summaryInput(key);assertTrue(save(input));
        SQLiteDatabase db=store.getWritableDatabase();
        db.execSQL("DROP TRIGGER invalidate_ai_core");db.execSQL("DROP TABLE ai_core_summaries");db.execSQL("DROP TABLE ai_attempts");
        db.setVersion(3);CampusNoticeStore.closeFor(context,profile);
        store=CampusNoticeStore.forProfile(context,profile);
        assertEquals(4,store.getReadableDatabase().getVersion());
        assertTrue(store.find(key).read);assertTrue(store.find(key).later);
        assertEquals(1,store.summaryCount());assertNotNull(store.findSummary(key,input.contentHash,CONFIG));
        assertV4AiSchemaAndTrigger(store,key,"活动报名（v3无表迁移）");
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
        assertEquals(4,upgradedDb.getVersion());
        assertTrue(store.find(key).read);assertTrue(store.find(key).later);
        assertEquals(1,store.summaryCount());assertNotNull(store.findSummary(key,input.contentHash,CONFIG));
        assertSchemaObject(upgradedDb,"table","ai_attempts");
        assertSchemaObject(upgradedDb,"table","ai_core_summaries");
        assertSchemaObject(upgradedDb,"trigger","invalidate_ai_core");
        try(Cursor c=upgradedDb.query("ai_attempts",new String[]{"content_hash","state","owner","attempted_ms"},"source=? AND stable_id=?",new String[]{key.source,key.stableId},null,null,null)){
            assertTrue(c.moveToFirst());assertEquals(input.contentHash,c.getString(0));assertEquals("done",c.getString(1));assertEquals("legacy-owner",c.getString(2));assertEquals(123L,c.getLong(3));
        }
        try(Cursor c=upgradedDb.query("ai_core_summaries",new String[]{"content_hash","config_hash","result_json","generated_ms"},"source=? AND stable_id=?",new String[]{key.source,key.stableId},null,null,null)){
            assertTrue(c.moveToFirst());assertEquals(input.contentHash,c.getString(0));assertEquals(CONFIG,c.getString(1));assertEquals("{\"core\":true}",c.getString(2));assertEquals(456L,c.getLong(3));
        }
        store.upsertMetadata(Collections.singletonList(notice("活动报名（v3有表迁移触发失效）","")),600);
        assertEquals(0,DatabaseUtils.queryNumEntries(store.getReadableDatabase(),"ai_core_summaries","source=? AND stable_id=?",new String[]{key.source,key.stableId}));
    }
    @Test public void unsupportedMigrationVersionsThrow(){
        SQLiteDatabase db=store.getWritableDatabase();
        for(int[] pair:new int[][]{{0,4},{4,4},{3,5}}){
            try{store.onUpgrade(db,pair[0],pair[1]);fail();}catch(IllegalStateException expected){}
        }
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
