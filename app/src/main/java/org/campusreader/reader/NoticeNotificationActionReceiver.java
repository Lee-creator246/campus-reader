package org.campusreader.reader;

import android.app.NotificationManager;
import android.content.*;
import org.campusreader.notices.*;

/** Explicit local actions from this app's immutable PendingIntents. Never authenticates. */
public final class NoticeNotificationActionReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context,Intent intent){
        if(context==null||intent==null)return;
        String profile=intent.getStringExtra("profile"),source=intent.getStringExtra("source"),id=intent.getStringExtra("id"),action=intent.getStringExtra("operation");
        if(!NotificationHistory.validProfile(profile)||source==null||id==null||source.length()>512||id.length()>8192)return;
        if(!"read".equals(action)&&!"later".equals(action))return;
        int notificationId=intent.getIntExtra("notificationId",0);
        PendingResult pending=goAsync();
        Context app=context.getApplicationContext();
        Context target=app!=null?app:context;
        try{
            new Thread(()->{
                try{apply(target,profile,source,id,action,notificationId);}
                finally{if(pending!=null)pending.finish();}
            },"notice-action").start();
        }catch(RuntimeException|Error failure){
            if(pending!=null)pending.finish();
            throw failure;
        }
    }
    static void apply(Context context,String profile,String source,String id,String action,int notificationId){
        synchronized(PortalAccess.ACCOUNT_LOCK){synchronized(KeywordRules.LOCK){
            if(!profile.equals(CampusSyncEngine.currentProfile()))return;
            try{CampusNoticeStore store=CampusNoticeStore.forProfile(context,profile);
                NoticeKey key=CampusNoticeStore.summaryKey(source,id);CachedNotice row=store.find(key);KeywordRules rules=KeywordRules.loadStrict(context,profile);
                if(row==null||RecommendationEngine.blocked(row,rules)||!profile.equals(CampusSyncEngine.currentProfile()))return;
                if("read".equals(action))store.setRead(key,true);else store.setLater(key,true);
                NotificationManager manager=(NotificationManager)context.getSystemService(Context.NOTIFICATION_SERVICE);
                if(profile.equals(CampusSyncEngine.currentProfile())&&manager!=null&&(notificationId==47062||notificationId==47065))manager.cancel(notificationId);
            }catch(RuntimeException ignored){android.util.Log.w("CampusNotify","Notification action unavailable");}
        }}
    }
}
