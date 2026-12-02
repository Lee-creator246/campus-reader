package org.campusreader.reader;

import android.app.AlertDialog;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import org.campusreader.config.CampusSite;
import org.campusreader.notices.CampusNotice;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.notices.NoticeTag;
import org.campusreader.portal.CampusPortalParser;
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
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Synthetic regression tests for extracted ReaderDetailView and TagDialogs behavior. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=AiUiTest.ShortPathApplication.class,qualifiers="w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class ReaderDetailAndTagsTest {
    private AiUiTest.ShortPathApplication app;
    private String profile;
    private NoticeKey key;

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
        key=CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE,"detail-notice-1");
        try(CampusNoticeStore store=CampusNoticeStore.forProfile(app,profile)){
            store.upsert(Collections.singletonList(new CampusNotice(
                    key,
                    "关于期末考试安排的通知",
                    System.currentTimeMillis(),
                    "<p>请查看附件和图片说明。</p>",
                    "http://portal.example.org/info/detail-1",
                    Collections.singletonList("http://portal.example.org/images/map.png"),
                    Collections.singletonList(new CampusNotice.Attachment("考场安排表.pdf","http://portal.example.org/files/schedule.pdf","application/pdf"))
            )),System.currentTimeMillis());
        }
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

    private static WebView findWebView(View view){
        if(view instanceof WebView)return (WebView)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                WebView found=findWebView(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        return null;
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

    @Test public void detailViewRendersWebViewBottomBarMenusAndTogglesFlags()throws Exception{
        ActivityController<ReaderActivity> controller=Robolectric.buildActivity(ReaderActivity.class).setup();
        ReaderActivity activity=controller.get();
        drain(activity);

        Field listField=ReaderActivity.class.getDeclaredField("list");
        listField.setAccessible(true);
        ListView list=(ListView)listField.get(activity);
        list.getOnItemClickListener().onItemClick(list,list.getChildAt(0),0,0);
        drain(activity);

        Field detailVisibleField=ReaderActivity.class.getDeclaredField("detailVisible");
        detailVisibleField.setAccessible(true);
        assertTrue(detailVisibleField.getBoolean(activity));

        View root=activity.findViewById(android.R.id.content);
        WebView web=findWebView(root);
        assertNotNull(web);
        assertFalse(web.getSettings().getJavaScriptEnabled());
        assertFalse(web.getSettings().getAllowFileAccess());
        assertFalse(web.getSettings().getAllowContentAccess());
        assertFalse(web.getSettings().getDomStorageEnabled());

        Button laterButton=root.findViewById(R.id.reader_btn_star);
        Button readButton=root.findViewById(R.id.reader_btn_read);
        assertNotNull(laterButton);
        assertNotNull(readButton);
        laterButton.performClick();
        readButton.performClick();
        drain(activity);

        try(CampusNoticeStore store=CampusNoticeStore.forProfile(app,profile)){
            assertTrue(store.find(key).later);
            assertTrue(store.find(key).read);
        }
        assertEquals("取消稍后读",laterButton.getContentDescription());
        assertEquals("未读",readButton.getText().toString());

        // Open article menu and verify images, attachments, and force-refetch entries are present even when cached.
        root.findViewById(R.id.reader_btn_more).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        AlertDialog moreDialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(moreDialog);
        ListView menuList=moreDialog.getListView();
        assertEquals(7,menuList.getCount());
        assertEquals("查看图片（1）",menuList.getItemAtPosition(4));
        assertEquals("附件（1）",menuList.getItemAtPosition(5));
        assertEquals("重新获取正文",menuList.getItemAtPosition(6));
        menuList.performItemClick(menuList.getChildAt(5),5,5);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        AlertDialog attachDialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(attachDialog);
        assertEquals("考场安排表.pdf",attachDialog.getListView().getItemAtPosition(0));
        attachDialog.dismiss();

        // Return to list via top-left close button.
        View close=findByDescription(root,"返回通知列表");
        assertNotNull(close);
        close.performClick();
        drain(activity);
        assertFalse(detailVisibleField.getBoolean(activity));

        controller.pause().stop().destroy();
    }

    @Test public void tagDialogsCreateAttachRenameAndDeleteTagWhileKeepingNotice()throws Exception{
        ActivityController<ReaderActivity> controller=Robolectric.buildActivity(ReaderActivity.class).setup();
        ReaderActivity activity=controller.get();
        drain(activity);

        Field listField=ReaderActivity.class.getDeclaredField("list");
        listField.setAccessible(true);
        ListView list=(ListView)listField.get(activity);
        list.getOnItemClickListener().onItemClick(list,list.getChildAt(0),0,0);
        drain(activity);

        // Click bottom bar tag button -> "文章标签" -> neutral "新建标签".
        activity.findViewById(R.id.reader_btn_tag).performClick();
        drain(activity);
        AlertDialog editDialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(editDialog);
        editDialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        AlertDialog createDialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(createDialog);
        EditText input=findEditText(createDialog.findViewById(android.R.id.content));
        assertNotNull(input);
        // Reject empty tag name.
        input.setText("   ");
        createDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals("请输入名称",input.getError().toString());

        // Create and attach "考试通知".
        input.setText("考试通知");
        createDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        drain(activity);
        try(CampusNoticeStore store=CampusNoticeStore.forProfile(app,profile)){
            List<NoticeTag> attached=store.tags(key);
            assertEquals(1,attached.size());
            assertEquals("考试通知",attached.get(0).name);
        }
        ShadowAlertDialog.getLatestAlertDialog().dismiss();

        // Manage tags -> rename -> delete (notice remains intact).
        Field tagsField=ReaderActivity.class.getDeclaredField("tagDialogs");
        tagsField.setAccessible(true);
        TagDialogs tagDialogs=(TagDialogs)tagsField.get(activity);
        tagDialogs.manageTags();
        drain(activity);

        AlertDialog manageDialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(manageDialog);
        manageDialog.getListView().performItemClick(manageDialog.getListView().getChildAt(0),0,0);
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        AlertDialog actionsDialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(actionsDialog);
        actionsDialog.getListView().performItemClick(actionsDialog.getListView().getChildAt(1),1,1);
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        AlertDialog renameDialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(renameDialog);
        EditText renameInput=findEditText(renameDialog.findViewById(android.R.id.content));
        assertNotNull(renameInput);
        renameInput.setText("期末通知");
        renameDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        drain(activity);

        try(CampusNoticeStore store=CampusNoticeStore.forProfile(app,profile)){
            List<NoticeTag> tags=store.listTags();
            assertEquals(1,tags.size());
            assertEquals("期末通知",tags.get(0).name);
        }

        // Delete the renamed tag from the reopened manage dialog.
        AlertDialog reopenedManage=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(reopenedManage);
        reopenedManage.getListView().performItemClick(reopenedManage.getListView().getChildAt(0),0,0);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        AlertDialog deleteActions=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(deleteActions);
        deleteActions.getListView().performItemClick(deleteActions.getListView().getChildAt(2),2,2);
        drain(activity);

        try(CampusNoticeStore store=CampusNoticeStore.forProfile(app,profile)){
            assertTrue(store.listTags().isEmpty());
            assertNotNull(store.find(key));
        }

        controller.pause().stop().destroy();
    }
}
