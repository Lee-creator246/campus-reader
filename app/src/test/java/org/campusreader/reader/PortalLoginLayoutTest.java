package org.campusreader.reader;

import android.app.Application;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;

/** Measures the real native form without starting SDK, WebView navigation or a login. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=Application.class,manifest=Config.NONE,qualifiers="w320dp-h640dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class PortalLoginLayoutTest {
    private Object field(PortalLoginActivity a,String name)throws Exception{
        java.lang.reflect.Field f=PortalLoginActivity.class.getDeclaredField(name);f.setAccessible(true);return f.get(a);
    }
    private void setField(PortalLoginActivity a,String name,Object value)throws Exception{
        java.lang.reflect.Field f=PortalLoginActivity.class.getDeclaredField(name);f.setAccessible(true);f.set(a,value);
    }
    @Test public void keyboardSizedWindowKeepsFormScrollableAndFooterReachable()throws Exception{
        PortalLoginActivity a=Robolectric.buildActivity(PortalLoginActivity.class).get();
        try{
            java.lang.reflect.Field account=PortalLoginActivity.class.getDeclaredField("account");account.setAccessible(true);account.set(a,"student-test");
            java.lang.reflect.Method build=PortalLoginActivity.class.getDeclaredMethod("build");build.setAccessible(true);build.invoke(a);
            LinearLayout form=(LinearLayout)field(a,"nativeForm");ScrollView scroll=(ScrollView)field(a,"formScroll");
            form.setVisibility(View.VISIBLE);scroll.setVisibility(View.VISIBLE);
            ViewGroup container=a.findViewById(android.R.id.content);
            container.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY));container.layout(0,0,320,360);
            LinearLayout root=(LinearLayout)container.getChildAt(0);View actions=root.getChildAt(3);
            assertTrue(scroll.getHeight()>0);assertTrue(scroll.getHeight()<form.getHeight());
            assertTrue("footer="+actions.getBottom()+", root="+root.getHeight(),actions.getBottom()<=root.getHeight());
            // Robolectric does not render a live Chromium surface; this check covers native form/footer bounds.
            assertTrue(((CheckBox)field(a,"remember")).isChecked());
            assertEquals("保存并登录",((Button)field(a,"submit")).getText().toString());
            ((CheckBox)field(a,"remember")).setChecked(false);
            assertEquals("仅本次登录",((Button)field(a,"submit")).getText().toString());
        }finally{a.onDestroy();}
    }
    @Test public void onPauseCancelsPendingCredentialsWithoutFinishingAndResumesCleanly()throws Exception{
        org.campusreader.config.CampusSite.install(org.campusreader.config.BuptPreset.profile());
        PortalLoginActivity a=Robolectric.buildActivity(PortalLoginActivity.class).get();
        try{
            setField(a,"account","student-test");
            setField(a,"site",org.campusreader.config.CampusSite.scopeId());
            setField(a,"profile",MediaSafety.readerProfile("student-test"));
            ReaderPreferences prefs=new ReaderPreferences(a);
            setField(a,"prefs",prefs);
            setField(a,"generation",prefs.getPortalGeneration());
            java.lang.reflect.Method build=PortalLoginActivity.class.getDeclaredMethod("build");build.setAccessible(true);build.invoke(a);
            setField(a,"resumed",true);setField(a,"pageLoaded",true);setField(a,"automatic",true);
            setField(a,"attempt",1L);
            setField(a,"pending",new PortalCredentialStore.Credentials("student-test","synthetic-secret","binding"));
            setField(a,"launchCredentials",new PortalCredentialStore.Credentials("student-test","synthetic-launch",""));
            setField(a,"launchRemember",true);
            setField(a,"form",new org.json.JSONObject().put("page","https://auth.bupt.edu.cn/authserver/login").put("action","https://auth.bupt.edu.cn/authserver/login").put("id","fm1").put("method","post").put("users",1).put("passwords",1).put("execution",true).put("event",true));
            ((EditText)field(a,"password")).setText("synthetic-typed");

            a.onPause();
            assertFalse(a.isFinishing());
            assertNull(field(a,"pending"));
            assertNull(field(a,"launchCredentials"));
            assertFalse((Boolean)field(a,"launchRemember"));
            assertFalse((Boolean)field(a,"resumed"));
            assertFalse((Boolean)field(a,"automatic"));
            assertTrue(((java.util.concurrent.atomic.AtomicBoolean)field(a,"cancelled")).get());
            assertEquals(2L,((Long)field(a,"attempt")).longValue());

            java.lang.reflect.Method submit=PortalLoginActivity.class.getDeclaredMethod("submit",boolean.class);submit.setAccessible(true);
            submit.invoke(a,false);
            assertNull(field(a,"pending"));
            assertFalse((Boolean)field(a,"submitted"));
            assertFalse((Boolean)field(a,"submitting"));
            assertEquals(2L,((Long)field(a,"attempt")).longValue());

            a.onResume();
            assertFalse(a.isFinishing());
            assertTrue((Boolean)field(a,"resumed"));
            assertFalse(((java.util.concurrent.atomic.AtomicBoolean)field(a,"cancelled")).get());
        }finally{a.onDestroy();org.campusreader.config.CampusSite.clear();PortalAccess.invalidate();}
    }
    @Test public void onPauseTimeoutFinishesActivityAndReleasesSyncGateAndCoordinator()throws Exception{
        org.campusreader.config.CampusSite.install(org.campusreader.config.BuptPreset.profile());
        PortalLoginActivity a=Robolectric.buildActivity(PortalLoginActivity.class).get();
        String profile=MediaSafety.readerProfile("student-test");
        try{
            setField(a,"account","student-test");
            setField(a,"site",org.campusreader.config.CampusSite.scopeId());
            setField(a,"profile",profile);
            ReaderPreferences prefs=new ReaderPreferences(a);
            setField(a,"prefs",prefs);
            setField(a,"generation",prefs.getPortalGeneration());
            assertTrue(PortalSessionCoordinator.acquire(a,profile,false));
            setField(a,"owned",true);
            SyncGate.Lease lease=SyncGate.tryAcquire(profile);
            assertNotNull(lease);
            setField(a,"lease",lease);
            java.lang.reflect.Method build=PortalLoginActivity.class.getDeclaredMethod("build");build.setAccessible(true);build.invoke(a);
            setField(a,"resumed",true);setField(a,"pageLoaded",true);

            assertTrue(SyncGate.isBusy());
            assertFalse(PortalSessionCoordinator.acquire(a,profile,false));

            // Returning before the background timeout cancels the timer and keeps the session open.
            a.onPause();
            assertFalse(a.isFinishing());
            assertTrue(SyncGate.isBusy());
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(60_000L,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertFalse(a.isFinishing());
            a.onResume();
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(PortalLoginActivity.BACKGROUND_TIMEOUT_MS,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertFalse(a.isFinishing());
            assertTrue(SyncGate.isBusy());

            // Staying paused past the background timeout closes the page and releases both locks immediately.
            a.onPause();
            assertFalse(a.isFinishing());
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(PortalLoginActivity.BACKGROUND_TIMEOUT_MS,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertTrue(a.isFinishing());
            assertFalse(SyncGate.isBusy());
            SyncGate.Lease reacquired=SyncGate.tryAcquire(profile);
            assertNotNull(reacquired);
            reacquired.close();
            assertTrue(PortalSessionCoordinator.acquire(a,profile,false));
        }finally{a.onDestroy();PortalSessionCoordinator.finished(profile);org.campusreader.config.CampusSite.clear();PortalAccess.invalidate();}
    }
    @Test public void deadlineDuringPauseDoesNotCloseEarlyBeforeBackgroundTimeout()throws Exception{
        org.campusreader.config.CampusSite.install(org.campusreader.config.BuptPreset.profile());
        PortalLoginActivity a=Robolectric.buildActivity(PortalLoginActivity.class).get();
        String profile=MediaSafety.readerProfile("student-test");
        try{
            setField(a,"account","student-test");
            setField(a,"site",org.campusreader.config.CampusSite.scopeId());
            setField(a,"profile",profile);
            ReaderPreferences prefs=new ReaderPreferences(a);
            setField(a,"prefs",prefs);
            setField(a,"generation",prefs.getPortalGeneration());
            assertTrue(PortalSessionCoordinator.acquire(a,profile,false));
            setField(a,"owned",true);
            SyncGate.Lease lease=SyncGate.tryAcquire(profile);
            assertNotNull(lease);
            setField(a,"lease",lease);
            java.lang.reflect.Method build=PortalLoginActivity.class.getDeclaredMethod("build");build.setAccessible(true);build.invoke(a);
            setField(a,"resumed",true);setField(a,"pageLoaded",true);setField(a,"automatic",false);
            android.os.Handler handler=(android.os.Handler)field(a,"handler");
            Runnable deadline=(Runnable)field(a,"deadline");
            handler.postDelayed(deadline,180_000L);

            // Pause 10 seconds before the initial 180s deadline.
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(170_000L,java.util.concurrent.TimeUnit.MILLISECONDS);
            a.onPause();
            // When deadline fires 10s later, the page must stay open.
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(10_000L,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertFalse(a.isFinishing());
            assertTrue(SyncGate.isBusy());
            // Still open 1 second before BACKGROUND_TIMEOUT_MS from onPause.
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(PortalLoginActivity.BACKGROUND_TIMEOUT_MS-11_000L,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertFalse(a.isFinishing());
            assertTrue(SyncGate.isBusy());
            // Closes and releases locks once full BACKGROUND_TIMEOUT_MS has elapsed since onPause.
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(1_000L,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertTrue(a.isFinishing());
            assertFalse(SyncGate.isBusy());
            assertTrue(PortalSessionCoordinator.acquire(a,profile,false));
        }finally{a.onDestroy();PortalSessionCoordinator.finished(profile);org.campusreader.config.CampusSite.clear();PortalAccess.invalidate();}
    }
}
