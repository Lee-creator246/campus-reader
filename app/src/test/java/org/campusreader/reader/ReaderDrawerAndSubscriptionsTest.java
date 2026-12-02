package org.campusreader.reader;

import android.app.AlertDialog;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import org.campusreader.config.CampusSite;
import org.campusreader.notices.CachedNotice;
import org.campusreader.notices.CampusNotice;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.notices.NoticeQuery;
import org.campusreader.notices.NoticeTag;
import org.campusreader.portal.CampusPortalParser;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowToast;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Synthetic regression tests for extracted ReaderDrawer and SubscriptionManager behavior. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=AiUiTest.ShortPathApplication.class,qualifiers="w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class ReaderDrawerAndSubscriptionsTest {
    private AiUiTest.ShortPathApplication app;
    private String profile;

    @Before public void setup()throws Exception{
        app=(AiUiTest.ShortPathApplication)RuntimeEnvironment.getApplication();
        app.getSharedPreferences("portal-account",0).edit().clear().commit();
        app.getSharedPreferences("reader-local",0).edit().clear().commit();
        new ReaderPreferences(app).setBackgroundEnabled(false);
        new ReaderPreferences(app).setRefreshOnOpen(false);
        CampusSite.install(CampusSite.create("example.org","https://vpn.example.org","http://portal.example.org/list","https://login.example.org/login"));
        app.getSharedPreferences("portal-account",0).edit().putString("account:"+CampusSite.scopeId(),"synthetic-student").commit();
        profile=PortalAccess.currentProfile(app);
        PreferenceProfile.skip(app,profile);
    }

    @After public void teardown(){
        PortalAccess.invalidate();
        CampusSite.clear();
        app.dispose();
    }

    private static void drain(ReaderActivity activity)throws Exception{
        Field worker=ReaderActivity.class.getDeclaredField("worker");
        worker.setAccessible(true);
        for(int i=0;i<4;i++){
            ((ExecutorService)worker.get(activity)).submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    private static void collectTexts(View view,List<String> out){
        if(view instanceof TextView)out.add(((TextView)view).getText().toString());
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)collectTexts(group.getChildAt(i),out);
        }
    }

    private static View findByDescription(View view,String description){
        if(description.equals(view.getContentDescription()))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=findByDescription(group.getChildAt(i),description);
                if(found!=null)return found;
            }
        }
        return null;
    }

    @Test public void drawerRendersEntriesCountsTagsAndSwitchesSources()throws Exception{
        NoticeKey key=CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE,"drawer-notice-1");
        try(CampusNoticeStore store=CampusNoticeStore.forProfile(app,profile)){
            store.upsert(Collections.singletonList(new CampusNotice(key,"关于奖学金评选的通知",System.currentTimeMillis(),"<p>正文</p>","http://portal.example.org/info/1",Collections.emptyList(),Collections.emptyList())),System.currentTimeMillis());
            store.setLater(key,true);
            NoticeTag tag=store.createTag("重要事项");
            store.addTag(key,tag.id);
        }
        String feedUrl="https://feed.example.org/rss.xml";
        JSONArray saved=new JSONArray().put(new JSONObject().put("url",feedUrl).put("title","示例订阅"));
        app.getSharedPreferences("reader-local",0).edit().putString("subscriptions",saved.toString()).commit();

        ActivityController<ReaderActivity> controller=Robolectric.buildActivity(ReaderActivity.class).setup();
        ReaderActivity activity=controller.get();
        drain(activity);

        View drawerContent=activity.findViewById(R.id.reader_drawer_content);
        List<String> texts=new ArrayList<>();
        collectTexts(drawerContent,texts);
        for(String expected:new String[]{
                "北邮人信息","与你有关的校园信息","全部校内通知","稍后读","重点关注","关键词规则",
                "刷新与提醒记录","AI 摘要服务","政策资料库","订阅","校内通知","示例订阅","添加 / 管理订阅",
                "标签","重要事项","管理标签","校园访问","关注偏好","体验反馈","账号与校园连接","刷新通知","下载文件","设置"
        }){
            assertTrue("Missing drawer text: "+expected,texts.contains(expected));
        }

        View feedRow=findByDescription(drawerContent,"示例订阅");
        assertNotNull(feedRow);
        feedRow.performClick();
        drain(activity);

        Field sourceField=ReaderActivity.class.getDeclaredField("source");
        sourceField.setAccessible(true);
        Field titleField=ReaderActivity.class.getDeclaredField("sourceTitle");
        titleField.setAccessible(true);
        assertEquals(RssParser.source(feedUrl),sourceField.get(activity));
        assertEquals("示例订阅",titleField.get(activity));

        View laterRow=findByDescription(activity.findViewById(R.id.reader_drawer_content),"稍后读");
        assertNotNull(laterRow);
        laterRow.performClick();
        drain(activity);
        Field filterField=ReaderActivity.class.getDeclaredField("filter");
        filterField.setAccessible(true);
        assertEquals(2,filterField.getInt(activity));
        assertEquals(CampusPortalParser.SOURCE,sourceField.get(activity));

        controller.pause().stop().destroy();
    }

    @Test public void subscriptionManagerValidatesHttpsAndRemovesActiveSubscription()throws Exception{
        String feedUrl="https://feed.example.org/atom.xml";
        JSONArray saved=new JSONArray().put(new JSONObject().put("url",feedUrl).put("title","测试订阅"));
        app.getSharedPreferences("reader-local",0).edit().putString("subscriptions",saved.toString()).commit();

        ActivityController<ReaderActivity> controller=Robolectric.buildActivity(ReaderActivity.class).setup();
        ReaderActivity activity=controller.get();
        drain(activity);

        Field subsField=ReaderActivity.class.getDeclaredField("subscriptions");
        subsField.setAccessible(true);
        SubscriptionManager manager=(SubscriptionManager)subsField.get(activity);
        assertEquals(1,manager.list().size());
        assertNotNull(manager.find(RssParser.source(feedUrl)));

        // Non-HTTPS URL is rejected without network access.
        manager.addSubscription();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        AlertDialog addDialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(addDialog);
        EditText input=findEditText(addDialog.findViewById(android.R.id.content));
        assertNotNull(input);
        input.setText("http://feed.example.org/insecure.xml");
        addDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals("请输入完整 HTTPS 订阅地址",input.getError().toString());
        addDialog.dismiss();

        // Select the RSS subscription as active source, then remove it and confirm fallback to campus notices.
        View feedRow=findByDescription(activity.findViewById(R.id.reader_drawer_content),"测试订阅");
        assertNotNull(feedRow);
        feedRow.performClick();
        drain(activity);

        manager.manageSubscriptions();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        AlertDialog manageDialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(manageDialog);
        manageDialog.getListView().performItemClick(manageDialog.getListView().getChildAt(0),0,0);
        drain(activity);

        assertTrue(manager.list().isEmpty());
        assertNull(manager.find(RssParser.source(feedUrl)));
        assertEquals("[]",app.getSharedPreferences("reader-local",0).getString("subscriptions",""));
        Field sourceField=ReaderActivity.class.getDeclaredField("source");
        sourceField.setAccessible(true);
        assertEquals(CampusPortalParser.SOURCE,sourceField.get(activity));

        // Removing again when empty shows the expected toast.
        manager.manageSubscriptions();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals("尚无本地 RSS / Atom 订阅",ShadowToast.getTextOfLatestToast());

        controller.pause().stop().destroy();
    }

    @Test public void drawerFocusedCountMatchesPriorityKeywordsAndThemeAlertsAndRespectsBlocks()throws Exception{
        long now=System.currentTimeMillis();
        NoticeKey titleMatch=CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE,"focus-title");
        NoticeKey bodyMatch=CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE,"focus-body");
        NoticeKey themeMatch=CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE,"focus-theme");
        NoticeKey blockedPriority=CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE,"focus-blocked");
        NoticeKey readPriority=CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE,"focus-read");
        NoticeKey plain=CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE,"focus-plain");
        try(CampusNoticeStore store=CampusNoticeStore.forProfile(app,profile)){
            store.upsert(java.util.Arrays.asList(
                    new CampusNotice(titleMatch,"关于选课时间安排",now,"<p>常规通知</p>","http://portal.example.org/info/f1",Collections.emptyList(),Collections.emptyList()),
                    new CampusNotice(bodyMatch,"学院通用说明",now,"<p>请前往重点实验室报到</p>","http://portal.example.org/info/f2",Collections.emptyList(),Collections.emptyList()),
                    new CampusNotice(themeMatch,"关于奖学金评选的通知",now,"<p>请按时申报</p>","http://portal.example.org/info/f3",Collections.emptyList(),Collections.emptyList()),
                    new CampusNotice(blockedPriority,"选课培训广告推送",now,"<p>推广信息</p>","http://portal.example.org/info/f4",Collections.emptyList(),Collections.emptyList()),
                    new CampusNotice(readPriority,"选课补退选通知",now,"<p>已读内容</p>","http://portal.example.org/info/f5",Collections.emptyList(),Collections.emptyList()),
                    new CampusNotice(plain,"校园风光摄影展",now,"<p>欢迎参观</p>","http://portal.example.org/info/f6",Collections.emptyList(),Collections.emptyList())
            ),now);
            store.setRead(readPriority,true);
        }

        KeywordRules rules=new KeywordRules(
                true,Collections.singletonList("广告"),
                true,java.util.Arrays.asList("选课","实验室"));
        assertTrue(rules.save(app,profile));
        assertTrue(PreferenceProfile.create(Collections.singletonList("奖助评优"),"本科生",false,true).save(app,profile));

        // Verify SQL count matches per-notice priorityReason evaluation exactly.
        try(CampusNoticeStore store=CampusNoticeStore.forProfile(app,profile)){
            long expected=0;
            for(CachedNotice item:store.query(rules.apply(NoticeQuery.builder(CampusPortalParser.SOURCE).unreadOnly(true).page(1000,0),false).build())){
                if(!RecommendationEngine.priorityReason(app,profile,item,rules).isEmpty())expected++;
            }
            List<String> terms=RecommendationEngine.priorityTerms(app,profile,rules);
            long sqlCount=store.countUnreadMatchingAny(CampusPortalParser.SOURCE,rules.blockedWords,terms);
            assertEquals(3,expected);
            assertEquals(expected,sqlCount);
        }

        ActivityController<ReaderActivity> controller=Robolectric.buildActivity(ReaderActivity.class).setup();
        ReaderActivity activity=controller.get();
        drain(activity);

        View drawerRoot=activity.findViewById(R.id.reader_drawer_content);
        View priorityRow=findByDescription(drawerRoot,"重点关注");
        assertNotNull(priorityRow);
        assertEquals("3",((TextView)priorityRow.findViewById(R.id.reader_textCount)).getText().toString());

        // Without priority keywords or theme alerts, priorityTerms is empty and drawer badge clears.
        assertTrue(KeywordRules.empty().save(app,profile));
        assertTrue(PreferenceProfile.create(Collections.emptySet(),"未选择",false,false).save(app,profile));
        assertTrue(RecommendationEngine.priorityTerms(app,profile,KeywordRules.empty()).isEmpty());
        activity.keywordRules=KeywordRules.load(app,profile);
        activity.drawer.populate();
        drain(activity);
        View clearedRow=findByDescription(activity.findViewById(R.id.reader_drawer_content),"重点关注");
        assertNotNull(clearedRow);
        assertEquals("",((TextView)clearedRow.findViewById(R.id.reader_textCount)).getText().toString());

        controller.pause().stop().destroy();
    }

    private static EditText findEditText(View view){
        if(view instanceof EditText)return (EditText)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                EditText found=findEditText(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        return null;
    }
}
