package org.campusreader.reader;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import org.campusreader.auth.CampusApplication;
import org.campusreader.config.CampusSite;
import org.campusreader.notices.CampusNotice;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBroadcastPendingResult;
import org.robolectric.util.ReflectionHelpers;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

/** Synthetic notification quick-action receiver checks; no network, SDK, or device is used. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=CampusApplication.class,manifest=Config.NONE)
public class NoticeNotificationActionReceiverTest {
    private DatabaseTestContext context;
    private CampusNoticeStore store;
    private NotificationManager manager;
    private NoticeKey key;
    private String profile;
    private CampusSite.Profile previousSite;

    @Before public void setup()throws Exception{
        context=new DatabaseTestContext(RuntimeEnvironment.getApplication());
        previousSite=CampusSite.isConfigured()?CampusSite.requireConfigured():null;
        CampusSite.install(CampusSite.create("campus.example.edu","https://vpn.campus.example.edu","https://portal.campus.example.edu/notices","https://auth.campus.example.edu/authserver/login"));
        context.getSharedPreferences("portal-account",0).edit().putString("account:"+CampusSite.scopeId(),"synthetic-student").commit();
        profile=PortalAccess.currentProfile(context);
        assertTrue(profile.startsWith("campus:"));
        assertEquals(profile,CampusSyncEngine.currentProfile());
        context.getSharedPreferences("keyword-rules",0).edit().clear().commit();
        store=CampusNoticeStore.forProfile(context,profile);
        key=CampusNoticeStore.summaryKey("fixture","notice-action-one");
        store.upsert(Collections.singletonList(new CampusNotice(key,"志愿服务通知",System.currentTimeMillis(),"<p>请报名志愿活动。</p>","https://portal.campus.example.edu/news/1",Collections.emptyList(),Collections.emptyList())),System.currentTimeMillis());
        manager=(NotificationManager)context.getSystemService(Context.NOTIFICATION_SERVICE);
        manager.cancelAll();
        manager.createNotificationChannel(new NotificationChannel("fixture_actions","测试操作",NotificationManager.IMPORTANCE_DEFAULT));
    }

    @After public void cleanup(){
        if(manager!=null)manager.cancelAll();
        if(store!=null)store.close();
        if(context!=null)context.dispose();
        if(previousSite!=null)CampusSite.install(previousSite);else CampusSite.clear();
    }

    private static BroadcastReceiver.PendingResult newPendingResult(){
        return ReflectionHelpers.callStaticMethod(ShadowBroadcastPendingResult.class,"create",
                ReflectionHelpers.ClassParameter.from(int.class,0),
                ReflectionHelpers.ClassParameter.from(String.class,null),
                ReflectionHelpers.ClassParameter.from(Bundle.class,null),
                ReflectionHelpers.ClassParameter.from(boolean.class,false));
    }

    private static void setPending(BroadcastReceiver receiver,BroadcastReceiver.PendingResult pending){
        ReflectionHelpers.callInstanceMethod(BroadcastReceiver.class,receiver,"setPendingResult",
                ReflectionHelpers.ClassParameter.from(BroadcastReceiver.PendingResult.class,pending));
    }

    private static BroadcastReceiver.PendingResult getPending(BroadcastReceiver receiver){
        return ReflectionHelpers.callInstanceMethod(BroadcastReceiver.class,receiver,"getPendingResult");
    }

    private void postNotification(int id){
        Notification notification=new Notification.Builder(context,"fixture_actions")
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("测试通知")
                .setContentText("志愿服务通知").build();
        manager.notify(id,notification);
    }

    private Intent actionIntent(String targetProfile,String source,String id,String operation,int notificationId){
        return new Intent(context,NoticeNotificationActionReceiver.class)
                .setAction("org.campusreader.NOTICE_"+operation)
                .putExtra("profile",targetProfile)
                .putExtra("source",source)
                .putExtra("id",id)
                .putExtra("operation",operation)
                .putExtra("notificationId",notificationId);
    }

    @Test public void markReadRunsOnWorkerWithoutBlockingOnAccountLockAndKeepsLockOrder()throws Exception{
        postNotification(47062);
        CountDownLatch accountLocked=new CountDownLatch(1),allowRulesAcquire=new CountDownLatch(1),rulesAcquired=new CountDownLatch(1),releaseAccount=new CountDownLatch(1);
        AtomicBoolean holderFailed=new AtomicBoolean(false);
        Thread holder=new Thread(()->{
            synchronized(PortalAccess.ACCOUNT_LOCK){
                accountLocked.countDown();
                try{
                    if(!allowRulesAcquire.await(5,TimeUnit.SECONDS)){holderFailed.set(true);return;}
                    // Must not deadlock against the receiver worker: both acquire ACCOUNT_LOCK before KeywordRules.LOCK.
                    synchronized(KeywordRules.LOCK){rulesAcquired.countDown();}
                    if(!releaseAccount.await(5,TimeUnit.SECONDS))holderFailed.set(true);
                }catch(InterruptedException interrupted){holderFailed.set(true);Thread.currentThread().interrupt();}
            }
        },"test-lock-holder");
        holder.start();
        try{
            assertTrue(accountLocked.await(5,TimeUnit.SECONDS));

            NoticeNotificationActionReceiver receiver=new NoticeNotificationActionReceiver();
            BroadcastReceiver.PendingResult pending=newPendingResult();
            setPending(receiver,pending);
            receiver.onReceive(context,actionIntent(profile,key.source,key.stableId,"read",47062));

            // onReceive returned without waiting for ACCOUNT_LOCK and handed off via goAsync().
            assertNull(getPending(receiver));
            assertFalse(Shadows.shadowOf(pending).getFuture().isDone());
            assertFalse(store.find(key).read);
            assertEquals(1,manager.getActiveNotifications().length);

            allowRulesAcquire.countDown();
            assertTrue(rulesAcquired.await(5,TimeUnit.SECONDS));
            releaseAccount.countDown();
            holder.join(5000);
            assertFalse(holderFailed.get());

            Shadows.shadowOf(pending).getFuture().get(5,TimeUnit.SECONDS);
            assertTrue(store.find(key).read);
            assertFalse(store.find(key).later);
            assertEquals(0,manager.getActiveNotifications().length);
        }finally{allowRulesAcquire.countDown();releaseAccount.countDown();holder.join(5000);}
    }

    @Test public void markLaterWaitsOffMainThreadForKeywordLockAndCancelsPriorityNotification()throws Exception{
        postNotification(47065);
        CountDownLatch rulesLocked=new CountDownLatch(1),releaseRules=new CountDownLatch(1);
        Thread holder=new Thread(()->{
            synchronized(KeywordRules.LOCK){
                rulesLocked.countDown();
                try{releaseRules.await(5,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
            }
        },"test-rules-holder");
        holder.start();
        try{
            assertTrue(rulesLocked.await(5,TimeUnit.SECONDS));

            NoticeNotificationActionReceiver receiver=new NoticeNotificationActionReceiver();
            BroadcastReceiver.PendingResult pending=newPendingResult();
            setPending(receiver,pending);
            receiver.onReceive(context,actionIntent(profile,key.source,key.stableId,"later",47065));

            assertNull(getPending(receiver));
            assertFalse(Shadows.shadowOf(pending).getFuture().isDone());
            assertFalse(store.find(key).later);
            assertEquals(1,manager.getActiveNotifications().length);

            releaseRules.countDown();
            holder.join(5000);

            Shadows.shadowOf(pending).getFuture().get(5,TimeUnit.SECONDS);
            assertTrue(store.find(key).later);
            assertFalse(store.find(key).read);
            assertEquals(0,manager.getActiveNotifications().length);
        }finally{releaseRules.countDown();holder.join(5000);}
    }

    @Test public void accountSwitchBeforeWorkerAcquiresLockSkipsUpdateAndFinishesPendingResult()throws Exception{
        postNotification(47062);
        CountDownLatch accountLocked=new CountDownLatch(1),releaseAccount=new CountDownLatch(1);
        Thread holder=new Thread(()->{
            synchronized(PortalAccess.ACCOUNT_LOCK){
                accountLocked.countDown();
                try{releaseAccount.await(5,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
                context.getSharedPreferences("portal-account",0).edit().putString("account:"+CampusSite.scopeId(),"different-student").commit();
            }
        },"test-account-switch");
        holder.start();
        try{
            assertTrue(accountLocked.await(5,TimeUnit.SECONDS));

            NoticeNotificationActionReceiver receiver=new NoticeNotificationActionReceiver();
            BroadcastReceiver.PendingResult pending=newPendingResult();
            setPending(receiver,pending);
            receiver.onReceive(context,actionIntent(profile,key.source,key.stableId,"read",47062));

            releaseAccount.countDown();
            holder.join(5000);

            Shadows.shadowOf(pending).getFuture().get(5,TimeUnit.SECONDS);
            assertFalse(store.find(key).read);
            assertEquals(1,manager.getActiveNotifications().length);
        }finally{releaseAccount.countDown();holder.join(5000);}
    }

    @Test public void blockedNoticeAndCorruptRulesSkipMutationAndStillFinishPendingResult()throws Exception{
        new KeywordRules(true,Collections.singletonList("志愿"),false,Collections.emptyList()).save(context,profile);
        postNotification(47062);

        NoticeNotificationActionReceiver blockedReceiver=new NoticeNotificationActionReceiver();
        BroadcastReceiver.PendingResult blockedPending=newPendingResult();
        setPending(blockedReceiver,blockedPending);
        blockedReceiver.onReceive(context,actionIntent(profile,key.source,key.stableId,"read",47062));
        Shadows.shadowOf(blockedPending).getFuture().get(5,TimeUnit.SECONDS);
        assertFalse(store.find(key).read);
        assertEquals(1,manager.getActiveNotifications().length);

        context.getSharedPreferences("keyword-rules",0).edit().putString("rules:"+profile,"{corrupt").commit();
        NoticeNotificationActionReceiver corruptReceiver=new NoticeNotificationActionReceiver();
        BroadcastReceiver.PendingResult corruptPending=newPendingResult();
        setPending(corruptReceiver,corruptPending);
        corruptReceiver.onReceive(context,actionIntent(profile,key.source,key.stableId,"later",47062));
        Shadows.shadowOf(corruptPending).getFuture().get(5,TimeUnit.SECONDS);
        assertFalse(store.find(key).later);
        assertEquals(1,manager.getActiveNotifications().length);
    }

    @Test public void unrelatedNotificationIdStillUpdatesNoticeWithoutCancellingOtherNotification()throws Exception{
        postNotification(47063);
        NoticeNotificationActionReceiver receiver=new NoticeNotificationActionReceiver();
        BroadcastReceiver.PendingResult pending=newPendingResult();
        setPending(receiver,pending);
        receiver.onReceive(context,actionIntent(profile,key.source,key.stableId,"read",47063));
        Shadows.shadowOf(pending).getFuture().get(5,TimeUnit.SECONDS);
        assertTrue(store.find(key).read);
        assertEquals(1,manager.getActiveNotifications().length);
    }

    @Test public void invalidIntentsReturnSynchronouslyWithoutCallingGoAsync(){
        StringBuilder oversizedSource=new StringBuilder();
        for(int i=0;i<513;i++)oversizedSource.append('a');
        Intent[] invalid={
                null,
                actionIntent("invalid-profile",key.source,key.stableId,"read",47062),
                actionIntent(profile,key.source,key.stableId,"delete",47062),
                actionIntent(profile,null,key.stableId,"read",47062),
                actionIntent(profile,key.source,null,"later",47062),
                actionIntent(profile,oversizedSource.toString(),key.stableId,"read",47062)
        };
        for(Intent intent:invalid){
            NoticeNotificationActionReceiver receiver=new NoticeNotificationActionReceiver();
            BroadcastReceiver.PendingResult pending=newPendingResult();
            setPending(receiver,pending);
            receiver.onReceive(context,intent);
            assertSame(pending,getPending(receiver));
            assertFalse(Shadows.shadowOf(pending).getFuture().isDone());
        }
        assertFalse(store.find(key).read);
        assertFalse(store.find(key).later);
    }
}
