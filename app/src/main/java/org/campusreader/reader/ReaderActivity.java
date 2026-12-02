package org.campusreader.reader;

import org.campusreader.config.CampusSite;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.net.Uri;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import org.campusreader.auth.*;
import org.campusreader.notices.*;
import org.campusreader.portal.CampusPortalParser;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

/** Native reader presentation bound to the local campus repository. */
public class ReaderActivity extends Activity {
    private static final int AUTH=100, PORTAL=102, BLUE=ReaderUi.BLUE, INK=ReaderUi.INK, MUTED=ReaderUi.MUTED;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ExecutorService network=Executors.newSingleThreadExecutor();
    private final ExecutorService images=Executors.newFixedThreadPool(2);
    private final CampusPortalParser parser=new CampusPortalParser();
    private final List<CachedNotice> rows=new ArrayList<>();
    private final SubscriptionManager subscriptions=new SubscriptionManager(this,new SubscriptionManager.Host(){
        @Override public SharedPreferences preferences(){return preferences;}
        @Override public String profile(){return profile;}
        @Override public int generation(){return generation;}
        @Override public ExecutorService network(){return network;}
        @Override public void ui(int token,Runnable action){ReaderActivity.this.ui(token,action);}
        @Override public void selectSource(String key,String title,int selectedFilter){ReaderActivity.this.selectSource(key,title,selectedFilter);}
        @Override public void onSubscriptionAdded(String sourceKey,String title){
            source=sourceKey;
            sourceTitle=title;
            priorityOnly=false;
            filter=0;
            generation++;
            showList();
            message("本地订阅已添加；阅读状态保存在本机。");
        }
        @Override public void onSubscriptionRemoved(String sourceKey){
            if(source.equals(sourceKey)){
                source=CampusPortalParser.SOURCE;
                sourceTitle="校内通知";
                generation++;
                showList();
            }
        }
    });
    private final ReaderDrawer drawer=new ReaderDrawer(this,new ReaderDrawer.Host(){
        @Override public String profile(){return profile;}
        @Override public String source(){return source;}
        @Override public String sourceTitle(){return sourceTitle;}
        @Override public int filter(){return filter;}
        @Override public boolean priorityOnly(){return priorityOnly;}
        @Override public boolean isDetailVisible(){return detailVisible;}
        @Override public boolean isBusy(){return busy;}
        @Override public boolean isClearingSession(){return clearingSession;}
        @Override public boolean isPortalVerified(){return portalVerified;}
        @Override public String refreshingProfile(){return refreshingProfile;}
        @Override public String refreshingSource(){return refreshingSource;}
        @Override public int generation(){return generation;}
        @Override public KeywordRules keywordRules(){return keywordRules;}
        @Override public ReaderFilterState libraryFilter(){return libraryFilter;}
        @Override public SubscriptionManager subscriptions(){return subscriptions;}
        @Override public String statusText(){return ReaderActivity.this.statusText();}
        @Override public ExecutorService worker(){return worker;}
        @Override public void ui(int token,Runnable action){ReaderActivity.this.ui(token,action);}
        @Override public void hideKeyboard(){ReaderActivity.this.hideKeyboard();}
        @Override public void selectSource(String key,String title,int selectedFilter){ReaderActivity.this.selectSource(key,title,selectedFilter);}
        @Override public void selectTag(NoticeTag tag){
            libraryFilter=new ReaderFilterState();
            libraryFilter.tags.add(tag.id);
            libraryFilter.save(preferences,profile);
            source=CampusPortalParser.SOURCE;
            sourceTitle=tag.name;
            priorityOnly=false;
            filter=0;
            generation++;
            showList();
        }
        @Override public void showPriority(){ReaderActivity.this.showPriority();}
        @Override public void openKeywordRules(){ReaderActivity.this.openKeywordRules();}
        @Override public void showSubscriptionMenu(){subscriptions.showMenu();}
        @Override public void manageTags(){ReaderActivity.this.manageTags();}
        @Override public void portalLogin(){ReaderActivity.this.portalLogin();}
        @Override public void checkCampusPortal(){ReaderActivity.this.checkCampusPortal();}
        @Override public void connect(){ReaderActivity.this.connect();}
        @Override public void refreshNow(){refresh(false);}
        @Override public void openSettings(){ReaderActivity.this.openSettings();}
    });
    private SharedPreferences preferences;
    private ReaderFilterState libraryFilter;
    private KeywordRules keywordRules;
    private boolean priorityOnly;
    private boolean recommended=true;
    private String selectedTopic="";
    private final Map<NoticeKey,String> summarySnippets=new HashMap<>();
    private final Map<NoticeKey,String> recommendationReasons=new HashMap<>();
    private final Map<NoticeKey,String> topicLabels=new HashMap<>();
    private LinearLayout quickTags;
    private Dialog previewDialog;
    private boolean preferencesPrompted;
    private boolean summaryReceiverRegistered;
    private NoticeKey pendingOpenKey;
    private final BroadcastReceiver summaryUpdates=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent i){
            if(resumed&&!detailVisible)loadCache();
        }
    };
    private String profile,source=CampusPortalParser.SOURCE,sourceTitle="校内通知";
    private volatile int generation=0;
    private volatile long foregroundRequestGeneration;
    private int filter=0,visibleLimit=100;
    private boolean busy=false,detailVisible=false,clearingSession=false,attemptedAutoRefresh=false;
    private long refreshSequence;
    private String refreshingProfile="",refreshingSource="",refreshMessage="";
    private ProgressBar syncProgress;
    private boolean resumed=false,lastAccessReady=false,portalVerified=false,portalPrompted=false;
    private final DeferredPortalRefresh deferredPortalRefresh=new DeferredPortalRefresh();
    private final Handler mainHandler=new Handler(Looper.getMainLooper());
    private boolean portalLoginInFlight;
    private long pausedAt;
    private final Runnable readiness=new Runnable(){
        @Override public void run(){
            if(!resumed)return;
            boolean ready=PortalAccess.isReady(ReaderActivity.this);
            if(ready&&!lastAccessReady){
                applyAccount();
                if(!detailVisible)loadCache();
            }
            if(!ready&&lastAccessReady){
                portalVerified=false;
                message("当前网络暂时无法访问门户，缓存仍可阅读。");
            }
            lastAccessReady=ready;
            updateConnectionStatus();
            if(ready)drainPortalRefresh();
            mainHandler.postDelayed(this,1000);
        }
    };
    private CampusPortalParser.MoreRequest nextPage;
    private TextView heading;
    private Button refresh,more;
    private ListView list;
    private TextView emptyTitle,emptyHint;
    private Button emptyAction,emptyMore;
    private NoticeAdapter adapter;
    private WebView detailWeb;
    private Toolbar toolbar;
    private SwipeRefreshLayout swipeRefresh;
    private String viewMode;
    private long matchingCount;
    private EditText searchInput;
    private boolean cardStyle,changingSearch;
    private Runnable pendingSearch;
    private int savedListPosition,savedListTop;
    private String savedListScope="";
    private String listScope="";
    private boolean restoreListPending;
    private String lastMessage="已缓存的通知可离线阅读。";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if(PortalAccess.account(this).isEmpty()){
            startActivity(new Intent(this,LoginActivity.class));
            finish();
            return;
        }
        getWindow().setStatusBarColor(ReaderUi.SURFACE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        preferences=getSharedPreferences("reader-local",MODE_PRIVATE);
        viewMode=preferences.getString("reader-view-mode",preferences.getBoolean("reader-card-style",true)?"magazine":"list");
        cardStyle="card".equals(viewMode);
        profile=PortalAccess.currentProfile(this);
        if(profile.isEmpty())profile=preferences.getString(ReaderPreferences.lastProfileKey(),"local");
        recommended=preferences.getBoolean("recommended:"+profile,true);
        libraryFilter=ReaderFilterState.load(preferences,profile);
        keywordRules=KeywordRules.load(this,profile);
        ReaderNotifications.initialize(this);
        RefreshScheduler.schedule(this);
        subscriptions.load();
        acceptNotification(getIntent());
        showList();
        openPendingNotice();
    }
    @Override protected void onResume() {
        super.onResume();
        if(isFinishing()||preferences==null)return;
        if(CampusConfiguration.requiresRestart()){
            new AlertDialog.Builder(this).setTitle("配置已保存")
                .setMessage("请关闭并重新打开应用，使新的校园配置生效。")
                .setCancelable(false).setPositiveButton("关闭应用",(dialog,which)->closeForConfiguration()).show();
            return;
        }
        if(pausedAt>0&&android.os.SystemClock.elapsedRealtime()-pausedAt>=60_000L){
            attemptedAutoRefresh=false;
            portalPrompted=false;
        }
        resumed=true;
        mainHandler.removeCallbacks(readiness);
        mainHandler.post(readiness);
        if(!summaryReceiverRegistered){
            IntentFilter changes=new IntentFilter(AiAutoSummaries.ACTION_UPDATED);
            if(android.os.Build.VERSION.SDK_INT>=33)registerReceiver(summaryUpdates,changes,Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(summaryUpdates,changes);
            summaryReceiverRegistered=true;
        }
        AiAutoSummaries.kick(this);
        applyAccount();
        if(!preferencesPrompted&&profile.startsWith("campus:")&&!PreferenceProfile.isOnboardingDone(this,profile)){
            preferencesPrompted=true;
            startActivity(new Intent(this,InterestsActivity.class).putExtra(InterestsActivity.EXTRA_PROFILE,profile));
            return;
        }
        KeywordRules updated=KeywordRules.load(this,profile);
        boolean changed=!updated.fingerprint().equals(keywordRules.fingerprint());
        keywordRules=updated;
        if(changed){
            generation++;
            savedListPosition=0;
            savedListTop=0;
            if(!detailVisible){
                showList();
                return;
            }
        }
        if(!detailVisible)loadCache();
    }
    @Override protected void onPause(){
        foregroundRequestGeneration++;
        pausedAt=android.os.SystemClock.elapsedRealtime();
        resumed=false;
        mainHandler.removeCallbacks(readiness);
        if(summaryReceiverRegistered){
            unregisterReceiver(summaryUpdates);
            summaryReceiverRegistered=false;
        }
        closePreview();
        super.onPause();
    }
    private void applyAccount() {
        String account=PortalAccess.account(this);
        if(account!=null&&!account.trim().isEmpty()) {
            String current=PortalAccess.currentProfile(this);
            if(!current.equals(profile)) {
                closePreview();
                summarySnippets.clear();
                recommendationReasons.clear();
                selectedTopic="";
                preferencesPrompted=false;
                profile=current;
                keywordRules=KeywordRules.load(this,profile);
                priorityOnly=false;
                source=CampusPortalParser.SOURCE;
                sourceTitle="校内通知";
                filter=0;
                visibleLimit=100;
                preferences.edit().putString(ReaderPreferences.lastProfileKey(),profile).apply();
                libraryFilter=ReaderFilterState.load(preferences,profile);
                generation++;
                refreshSequence++;
                busy=false;
                refreshingProfile="";
                refreshingSource="";
                refreshMessage="";
                nextPage=null;
                rows.clear();
                detailVisible=false;
                attemptedAutoRefresh=false;
                portalVerified=false;
                portalPrompted=false;
                clearingSession=true;
                showList();
                // Account selection clears the previous session before login. Do not erase the newly verified cookies here.
                clearingSession=false;
                updateConnectionStatus();
            }
        }
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request==PORTAL){
            portalLoginInFlight=false;
            if(result==RESULT_OK&&data!=null)refreshAfterPortalLogin(data.getStringExtra(PortalLoginActivity.EXTRA_PROFILE));
            else message("门户恢复未完成，缓存可继续阅读；可从侧栏重新登录。");
            return;
        }
        if(request==AUTH&&result==RESULT_OK) {
            String account=PortalAccess.account(this);
            if(account!=null&&!account.trim().isEmpty()) {
                source=CampusPortalParser.SOURCE;
                sourceTitle="校内通知";
                priorityOnly=false;
                filter=0;
                applyAccount();
                showList();
                if(!clearingSession)refresh(false);
            }
        }
    }
    private void connect(){
        startActivity(new Intent(this,LoginActivity.class));
    }
    private void closeForConfiguration(){
        RefreshScheduler.cancel(this);
        ReaderNotifications.clearAll(this);
        finishAffinity();
        mainHandler.postDelayed(()->android.os.Process.killProcess(android.os.Process.myPid()),150);
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        setIntent(intent);
        acceptNotification(intent);
        showList();
        openPendingNotice();
    }
    private void acceptNotification(Intent intent){
        if(intent!=null&&profile.equals(intent.getStringExtra(ReaderNotifications.EXTRA_PROFILE))){
            if(intent.hasExtra(NoticeReminders.EXTRA_SOURCE)&&intent.hasExtra(NoticeReminders.EXTRA_ID))try{
                pendingOpenKey=
                        CampusNoticeStore
                        .summaryKey(intent.getStringExtra(NoticeReminders.EXTRA_SOURCE),intent.getStringExtra(NoticeReminders.EXTRA_ID));
            }catch(RuntimeException ignored){}
            if(intent.getBooleanExtra(ReaderNotifications.EXTRA_UNREAD,false)){
                source=CampusPortalParser.SOURCE;
                priorityOnly=intent.getBooleanExtra(ReaderNotifications.EXTRA_PRIORITY,false);
                sourceTitle=priorityOnly?"重点关注":"校内通知";
                filter=1;
                libraryFilter=new ReaderFilterState();
                libraryFilter.save(preferences,profile);
            }
        }
    }
    private void openPendingNotice(){
        if(pendingOpenKey!=null){
            NoticeKey key=pendingOpenKey;
            pendingOpenKey=null;
            openNotice(key);
        }
    }
    private void rememberListPosition(){
        if(list!=null&&!detailVisible){
            savedListScope=listScope;
            savedListPosition=list.getFirstVisiblePosition();
            View first=list.getChildAt(0);
            savedListTop=first==null?0:first.getTop();
        }
    }
    private String scope(){
        return profile+"|"+source+"|"+priorityOnly+"|"+recommended+"|"+selectedTopic+"|"+keywordRules.fingerprint()+"|"+filter+"|"
                +libraryFilter.search+"|"+libraryFilter.include+"|"+libraryFilter.exclude+"|"+libraryFilter.tags;
    }
    protected void showList() {
        rememberListPosition();
        detailVisible=false;
        if(detailWeb!=null){
            detailWeb.destroy();
            detailWeb=null;
        }
        if(pendingSearch!=null)mainHandler.removeCallbacks(pendingSearch);
        setContentView(R.layout.reader_activity_reader);
        toolbar=findViewById(R.id.reader_toolbar);
        toolbar.setTitle(CampusPortalParser.SOURCE.equals(source)?"北邮人信息":sourceTitle);
        toolbar.setTitleTextColor(INK);
        toolbar.setNavigationIcon(ReaderUi.icon(this,"menu",INK));
        toolbar.setNavigationContentDescription("打开导航");
        toolbar.setNavigationOnClickListener(v->drawer.toggle());
        toolbar.getMenu().clear();
        toolbar.getMenu().add(0,1,0,"阅读选项").setIcon(ReaderUi.icon(this,"eye",INK)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        toolbar.getMenu().add(0,2,1,"搜索通知").setIcon(ReaderUi.icon(this,"search",INK)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        toolbar.getMenu().add(0,3,2,"标为已读").setIcon(ReaderUi.icon(this,"check",INK)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        toolbar.setOnMenuItemClickListener(item->{
            if(item.getItemId()==1)showReadingMenu(toolbar);
            else if(item.getItemId()==2)toggleSearch();
            else markDisplayedRead();
            return true;
        });
        FrameLayout frame=findViewById(R.id.reader_main_content);
        LinearLayout root=column();
        root.setBackgroundColor(ReaderUi.SURFACE);
        frame.addView(root,new FrameLayout.LayoutParams(-1,-1));
        if(CampusPortalParser.SOURCE.equals(source)){
            String mode=filter==2?"稍后读":filter==1?"未读":recommended?"为你推荐":"最新";
            root.addView(ReaderDiscoveryBar.create(this,Arrays.asList("为你推荐","最新","未读","稍后读"),mode,choice->{
                recommended=choice.equals("为你推荐");
                filter=choice.equals("稍后读")?2:choice.equals("未读")?1:0;
                priorityOnly=false;
                preferences.edit().putBoolean("recommended:"+profile,recommended).apply();
                generation++;
                showList();
            }));
            quickTags=column();
            root.addView(quickTags);
            renderQuickTags(Collections.emptyList());
        }else quickTags=null;
        LinearLayout searchRow=row();
        searchRow.setPadding(dp(16),0,dp(8),0);
        searchRow.setBackgroundColor(ReaderUi.SURFACE);
        searchInput=new EditText(this);
        searchInput.setSingleLine(true);
        searchInput.setTextSize(16);
        searchInput.setHint("搜索标题及缓存正文");
        searchInput.setTextColor(INK);
        searchInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        searchInput.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(256)});
        searchInput.setText(libraryFilter.search);
        searchRow.addView(searchInput,new LinearLayout.LayoutParams(0,dp(48),1));
        searchRow.addView(icon("close","清空并收起搜索",v->{
            searchInput.setText("");
            searchRow.setVisibility(View.GONE);
            hideKeyboard();
        }),new LinearLayout.LayoutParams(dp(48),dp(48)));
        searchRow.setVisibility(libraryFilter.search.isEmpty()?View.GONE:View.VISIBLE);
        root.addView(searchRow);
        searchInput.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence t,int start,int count,int after){}
            public void onTextChanged(CharSequence t,int start,int before,int count){
                if(pendingSearch!=null)mainHandler.removeCallbacks(pendingSearch);
                final String value=t.toString().trim();
                pendingSearch=()->{
                    libraryFilter.search=value;
                    libraryFilter.save(preferences,profile);
                    generation++;
                    savedListPosition=0;
                    savedListTop=0;
                    loadCache();
                };
                mainHandler.postDelayed(pendingSearch,250);
            }
            public void afterTextChanged(android.text.Editable text){}
        });
        searchInput.setOnEditorActionListener((v,action,event)->{
            hideKeyboard();
            return true;
        });
        list=new ListView(this);
        list.setBackgroundColor(ReaderUi.SURFACE);
        list.setClipToPadding(false);
        list.setDivider(new android.graphics.drawable.ColorDrawable(ReaderUi.LINE));
        list.setDividerHeight(dp(1));
        list.setSelector(new android.graphics.drawable.ColorDrawable(0xffedf3fb));
        LinearLayout footer=column();
        footer.setPadding(dp(16),dp(12),dp(16),dp(12));
        heading=text("",12,MUTED);
        heading.setGravity(Gravity.CENTER);
        footer.addView(heading);
        more=button("加载更多",v->loadMoreNotices());
        footer.addView(more,new LinearLayout.LayoutParams(-1,dp(48)));
        list.addFooterView(footer,null,false);
        adapter=new NoticeAdapter();
        list.setAdapter(adapter);
        listScope=scope();
        LinearLayout empty=column();
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(28),dp(24),dp(28),dp(24));
        emptyTitle=text("",20,INK);
        emptyTitle.setGravity(Gravity.CENTER);
        empty.addView(emptyTitle);
        emptyHint=text("",14,MUTED);
        emptyHint.setGravity(Gravity.CENTER);
        emptyHint.setPadding(0,dp(12),0,dp(18));
        empty.addView(emptyHint);
        emptyAction=button("",null);
        empty.addView(emptyAction,new LinearLayout.LayoutParams(-2,dp(48)));
        emptyMore=button("加载更多",v->loadMoreNotices());
        empty.addView(emptyMore,new LinearLayout.LayoutParams(-2,dp(48)));
        FrameLayout content=new FrameLayout(this);
        content.addView(list,new FrameLayout.LayoutParams(-1,-1));
        content.addView(empty,new FrameLayout.LayoutParams(-1,-1));
        list.setEmptyView(empty);
        swipeRefresh=new SwipeRefreshLayout(this);
        swipeRefresh.setColorSchemeColors(BLUE);
        swipeRefresh.addView(content);
        swipeRefresh.setOnChildScrollUpCallback((parent,child)->list.canScrollVertically(-1));
        swipeRefresh.setOnRefreshListener(()->{
            if(!busy){
                refresh(false);
                updateBusy();
            }else swipeRefresh.setRefreshing(true);
        });
        root.addView(swipeRefresh,new LinearLayout.LayoutParams(-1,0,1));
        list.setOnItemClickListener((p,v,pos,id)->{
            if(pos<rows.size()){
                rememberListPosition();
                openNotice(rows.get(pos).content.key);
            }
        });
        list.setOnItemLongClickListener((p,v,pos,id)->{
            if(pos>=rows.size())return false;
            showPreview(rows.get(pos));
            return true;
        });
        drawer.attach(findViewById(R.id.reader_drawer_layout),findViewById(R.id.reader_drawer_content));
        refresh=null;
        syncProgress=null;
        restoreListPending=true;
        updateBusy();
        updateConnectionStatus();
        loadCache();
    }

    private ImageButton icon(String name,String description,View.OnClickListener listener){
        return ReaderUi.iconButton(this,name,description,listener);
    }
    private void hideKeyboard(){
        ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(),0);
    }
    private void toggleSearch(){
        if(searchInput==null)return;
        View parent=(View)searchInput.getParent();
        if(parent.getVisibility()==View.VISIBLE){
            parent.setVisibility(View.GONE);
            hideKeyboard();
        }else{
            parent.setVisibility(View.VISIBLE);
            searchInput.requestFocus();
            ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE))
                    .showSoftInput(searchInput,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        }
    }
    private void setCardStyle(boolean value){
        setViewMode(value?"card":"list");
    }
    private void setViewMode(String value){
        viewMode=value;
        cardStyle="card".equals(value);
        preferences.edit().putString("reader-view-mode",value).putBoolean("reader-card-style",cardStyle).apply();
        showList();
    }
    private void clearFilters(){
        selectedTopic="";
        libraryFilter=new ReaderFilterState();
        libraryFilter.save(preferences,profile);
        generation++;
        showList();
    }
    private void updateEmptyState(){
        if(emptyTitle==null)return;
        boolean filtered=libraryFilter.active()||filter!=0;
        if(keywordRules.loadFailed){
            emptyTitle.setText("关键词规则暂时无法读取");
            emptyHint.setText("列表已暂停显示，缓存和阅读状态仍保留。可在关键词规则中重试读取或恢复上一版。");
            emptyAction.setText("检查关键词规则");
            emptyAction.setEnabled(true);
            emptyAction.setAlpha(1f);
            emptyAction.setOnClickListener(v->openKeywordRules());
            emptyMore.setVisibility(View.GONE);
            return;
        }
        emptyMore.setVisibility(CampusPortalParser.SOURCE.equals(source)&&nextPage!=null?View.VISIBLE:View.GONE);
        emptyMore.setEnabled(!busy);
        emptyMore.setAlpha(busy?.4f:1f);
        emptyAction.setEnabled(filtered||priorityOnly||keywordRules.hasBlocked()||!busy);
        emptyAction.setAlpha(emptyAction.isEnabled()?1f:.4f);
        emptyTitle.setText(priorityOnly?"暂无重点通知":filtered||keywordRules.hasBlocked()?"没有匹配的文章":"暂无通知");
        emptyHint
                .setText(priorityOnly?(keywordRules.hasPriority()?"当前缓存中没有匹配内容，可刷新或继续加载。屏蔽规则仍然优先。":"设置优先提醒词后，可在这里查看匹配内容。屏蔽规则仍然优先。")
                :keywordRules.hasBlocked()?"屏蔽词已应用。可在侧栏调整关键词规则；内容和阅读状态仍保留。":filtered?"切换阅读选项，或清除搜索与标签筛选。":"下拉刷新获取通知；校园连接入口位于侧栏。");
        emptyAction.setText(priorityOnly||keywordRules.hasBlocked()?"关键词规则":filtered?"显示全部通知":"刷新通知");
        emptyAction.setOnClickListener(v->{
            if(priorityOnly||keywordRules.hasBlocked())openKeywordRules();
            else if(filtered){
                filter=0;
                clearFilters();
            }else refresh(false);
        });
    }
    private void openKeywordRules(){
        startActivity(new Intent(this,KeywordRulesActivity.class).putExtra("profile",profile));
    }
    private void showPriority(){
        selectedTopic="";
        recommended=false;
        priorityOnly=true;
        source=CampusPortalParser.SOURCE;
        sourceTitle="重点关注";
        filter=0;
        libraryFilter=new ReaderFilterState();
        libraryFilter.save(preferences,profile);
        visibleLimit=100;
        nextPage=null;
        generation++;
        showList();
    }
    private void showReadingMenu(View anchor){
        View options=getLayoutInflater().inflate(R.layout.reader_art_options,null);
        PopupWindow popup=new PopupWindow(options,Math.min(dp(308),getResources().getDisplayMetrics().widthPixels-dp(24)),-2,true);
        popup.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(ReaderUi.SURFACE));
        popup.setElevation(dp(8));
        popup.setOutsideTouchable(true);
        int[] filters={R.id.reader_all_txt,R.id.reader_unread_txt,R.id.reader_star_txt};
        for(int i=0;i<filters.length;i++){
            final int index=i;
            TextView choice=options.findViewById(filters[i]);
            choice.setTextColor(filter==i?BLUE:INK);
            choice.setBackgroundColor(filter==i?0xffeaf1ff:Color.TRANSPARENT);
            choice.setOnClickListener(v->{
                popup.dismiss();
                filter=index;
                generation++;
                showList();
            });
        }
        int[] modes={R.id.reader_list_button,R.id.reader_magazine_button,R.id.reader_card_button};
        String[] modeNames={"list","magazine","card"};
        for(int i=0;i<modes.length;i++){
            final String mode=modeNames[i];
            View choice=options.findViewById(modes[i]);
            choice.setSelected(viewMode.equals(mode));
            choice.setBackgroundColor(viewMode.equals(mode)?0xffeaf1ff:Color.TRANSPARENT);
            choice.setOnClickListener(v->{
                popup.dismiss();
                setViewMode(mode);
            });
        }
        options.findViewById(R.id.reader_item_settings).setOnClickListener(v->{
            popup.dismiss();
            showLocalReadingActions();
        });
        popup.showAtLocation(getWindow().getDecorView(),Gravity.TOP|Gravity.END,dp(8),dp(80));
    }
    private void showLocalReadingActions(){
        new AlertDialog.Builder(this).setTitle("阅读设置").setItems(new String[]{"刷新通知","搜索与标签筛选","清除当前筛选","阅读与缓存设置"},(d,i)->{
            if(i==0)refresh(false);
            else if(i==1)showFilterDialog();
            else if(i==2){
                filter=0;
                clearFilters();
            }else openSettings();
        }).setNegativeButton("返回",null).show();
    }
    private void markDisplayedRead(){
        List<NoticeKey> keys=new ArrayList<>();
        for(CachedNotice row:rows)if(!row.read)keys.add(row.content.key);
        if(keys.isEmpty()){
            Toast.makeText(this,"当前列表没有未读文章",Toast.LENGTH_SHORT).show();
            return;
        }
        final String p=profile;
        final int token=generation;
        new AlertDialog.Builder(this).setTitle("标为已读").setMessage("将当前已加载列表中的 "+keys.size()+" 篇未读文章标为已读？稍后读和标签保留。")
                .setPositiveButton("标为已读",(d,w)->worker.execute(()->{
            try(CampusNoticeStore store=new CampusNoticeStore(this,p)){
                for(NoticeKey key:keys)store.setRead(key,true);
                ui(token,()->{
                    loadCache();
                    drawer.populate();
                });
            }catch(Exception e){
                ui(token,()->message("部分阅读状态未能保存，请刷新列表确认。"));
            }
        })).setNegativeButton("取消",null).show();
    }

    private String statusText(){
        return busy&&profile.equals(refreshingProfile)&&source.equals(refreshingSource)?refreshMessage:lastMessage;
    }
    private void renderStatus(){
        drawer.renderStatus();
    }
    private void updateBusy(){
        if(swipeRefresh!=null&&!detailVisible)swipeRefresh.setRefreshing(busy&&source.equals(refreshingSource));
        if(more!=null){
            more.setEnabled(!busy);
            more.setAlpha(busy?.4f:1f);
            more.setText(busy?"正在更新…":"加载更多");
        }
        updateEmptyState();
        updateConnectionStatus();
        renderStatus();
    }
    private void updateConnectionStatus(){
        drawer.updateConnectionStatus();
    }

    private void renderQuickTags(List<NoticeTag> tags){
        if(quickTags==null)return;
        quickTags.removeAllViews();
        List<String> labels=new ArrayList<>();
        labels.add("全部标签");
        labels.addAll(RecommendationEngine.TOPICS);
        labels.add("更多标签");
        quickTags
                .addView(ReaderDiscoveryBar
                .create(this,labels,selectedTopic.isEmpty()?(libraryFilter.tags.isEmpty()?"全部标签":"更多标签"):selectedTopic,choice->{
            if(choice.equals("更多标签")){
                showFilterDialog();
                return;
            }
            selectedTopic=choice.equals("全部标签")?"":choice;
            libraryFilter.tags.clear();
            libraryFilter.save(preferences,profile);
            generation++;
            showList();
        }));
    }

    private void message(String value){
        lastMessage=value;
        renderStatus();
        if(resumed&&!detailVisible&&drawer.isAttached()&&!drawer.isOpen())
            Toast.makeText(this,value,Toast.LENGTH_SHORT).show();
    }
    private void refreshUi(long requestId,String requestProfile,Runnable action){
        runOnUiThread(()->{
            if(!isDestroyed()&&requestId==refreshSequence&&requestProfile.equals(profile))action.run();
        });
    }

    private void closeDrawer(){
        drawer.close();
    }
    void checkCampusPortal(){
        if(!CampusPortalParser.SOURCE.equals(source))selectSource(CampusPortalParser.SOURCE,"校内通知",0);
        refresh(false);
    }
    private void selectSource(String key,String title,int selectedFilter){
        selectedTopic="";
        recommended=false;
        priorityOnly=false;
        source=key;
        sourceTitle=title;
        filter=selectedFilter;
        visibleLimit=100;
        nextPage=null;
        libraryFilter=new ReaderFilterState();
        libraryFilter.save(preferences,profile);
        generation++;
        showList();
    }
    private void loadCache() {
        final String p=profile,s=source,queryScope=scope(),topic=selectedTopic;
        final int token=generation;
        final boolean rank=recommended&&!priorityOnly&&filter==0&&CampusPortalParser.SOURCE.equals(s);
        final KeywordRules rules=keywordRules;
        final boolean focused=priorityOnly;
        final NoticeQuery query=libraryFilter.query(s,filter,1000,rules,false);
        worker.execute(()->{
            try(CampusNoticeStore store=new CampusNoticeStore(this,p)) {
                store.enforceRetention();
                List<CachedNotice> candidates=store.query(query);
                if(focused)candidates.removeIf(item->RecommendationEngine.priorityReason(this,p,item,rules).isEmpty());
                if(!topic.isEmpty())candidates.removeIf(item->!RecommendationEngine.matchesTopic(item,topic));
                if(rank)candidates=RecommendationEngine.sort(this,p,candidates);
                final long total=topic.isEmpty()&&!focused?store.count(query):candidates.size();
                final List<CachedNotice> found=new ArrayList<>(candidates.subList(0,Math.min(visibleLimit,candidates.size())));
                final Map<NoticeKey,String> summaries=new HashMap<>(),reasons=new HashMap<>(),topics=new HashMap<>();
                List<NoticeKey> pendingAi=new ArrayList<>();
                for(CachedNotice item:found){
                    AiSummaryPresentation.Cached cached=AiSummaryPresentation.loadCached(this,p,item.content.key);
                    if(cached!=null&&!cached.snippet.isEmpty())summaries.put(item.content.key,cached.snippet);
                    topics.put(item.content.key,String.join(" · ",RecommendationEngine.topics(item)));
                    if(rank)reasons.put(item.content.key,RecommendationEngine.reason(this,p,item));
                    if(pendingAi.size()<10&&item.bodyCached)pendingAi.add(item.content.key);
                }
                final List<NoticeTag> availableTags=store.listTags();
                AiAutoSummaries.enqueueVisible(this,p,pendingAi);
                CampusNoticeStore.ConnectionState connection=store.connectionState(s);
                ui(token,()->{
                    if(detailVisible||!queryScope.equals(scope()))return;
                    rows.clear();
                    rows.addAll(found);
                    summarySnippets.clear();
                    summarySnippets.putAll(summaries);
                    recommendationReasons.clear();
                    recommendationReasons.putAll(reasons);
                    topicLabels.clear();
                    topicLabels.putAll(topics);
                    adapter.notifyDataSetChanged();
                    renderQuickTags(availableTags);
                    updateEmptyState();
                    if(connection==CampusNoticeStore.ConnectionState.REAUTH_REQUIRED&&!busy)
                        message(deferredPortalRefresh.hasRequest()?"门户登录已返回，等待校园通道恢复后验证；缓存仍可阅读。":"信息门户需要单独登录，请点击“登录信息门户”。已缓存内容和阅读状态仍保留。");
                    matchingCount=total;
                    heading.setText("已显示 "+found.size()+" / "+total+" 篇"+(rank?" · 按关注推荐":"")+(!topic.isEmpty()?" · "+topic:"")
                            +(libraryFilter.active()?" · 已筛选":"")+(keywordRules.hasBlocked()?" · 已应用屏蔽词":""));
                    more.setVisibility(total>found.size()||CampusPortalParser.SOURCE.equals(s)?View.VISIBLE:View.GONE);
                    if(restoreListPending){
                        restoreListPending=false;
                        if(queryScope.equals(savedListScope))list.setSelectionFromTop(savedListPosition,savedListTop);
                        else list.setSelection(0);
                    }else if(!queryScope.equals(listScope))list.setSelection(0);
                    listScope=queryScope;
                    if(resumed&&new ReaderPreferences(this).isRefreshOnOpen()&&CampusPortalParser.SOURCE.equals(s)&&!busy&&!clearingSession
                            &&!portalLoginInFlight&&!attemptedAutoRefresh){
                        attemptedAutoRefresh=true;
                        refresh(false);
                    }
                });
            }catch(Exception e){
                ui(token,()->message("读取本地缓存失败；未修改缓存。"));
            }
            try{
                ImageCacheMaintenance.prune(this,p);
            }catch(Exception ignored){}
        });
    }
    private void refreshAfterPortalLogin(String loginProfile) {
        if(loginProfile==null||!loginProfile.equals(profile)||campusState(loginProfile)==PortalBatchDownloader.State.ACCOUNT_CHANGED){
            message("校园账号已变化，请使用当前账号重新登录信息门户。");
            return;
        }
        if(!CampusPortalParser.SOURCE.equals(source)){
            source=CampusPortalParser.SOURCE;
            sourceTitle="校内通知";
            filter=0;
            generation++;
            showList();
        }
        deferredPortalRefresh.request(loginProfile);
        message(PortalAccess.isReady(this)?"门户登录已返回；正在等待当前请求结束后刷新通知…":"校园通道尚未恢复；恢复后将刷新通知，现有缓存仍可阅读。");
        drainPortalRefresh();
    }
    private boolean drainPortalRefresh() {
        if(isDestroyed()||!resumed||!deferredPortalRefresh.hasRequest()||SyncGate.isBusy())return false;
        if(deferredPortalRefresh.takeIfReady(profile,busy,clearingSession,campusState(profile)==PortalBatchDownloader.State.READY)){
            if(!CampusPortalParser.SOURCE.equals(source)){
                source=CampusPortalParser.SOURCE;
                sourceTitle="校内通知";
                filter=0;
                generation++;
                showList();
            }
            refresh(false);
            return true;
        }
        return false;
    }
    protected void refresh(boolean loadMore) {
        if(busy||clearingSession)return;
        final boolean campus=CampusPortalParser.SOURCE.equals(source);
        if(campus&&!CampusConfiguration.isConfigured()){
            message("北邮访问配置尚未就绪，请重新打开应用。");
            return;
        }
        if(campus){
            applyAccount();
            if(clearingSession)return;
        }

        if(campus)attemptedAutoRefresh=true;
        if(loadMore&&!campus){
            visibleLimit=Math.min(1000,visibleLimit+100);
            loadCache();
            return;
        }
        if(loadMore&&nextPage==null){
            message("请先刷新通知；当前分页结束时无需继续加载。");
            return;
        }
        final String p=profile,s=source;
        final long requestId=++refreshSequence;
        final CampusPortalParser.MoreRequest request=loadMore?nextPage:null;
        final SubscriptionManager.Subscription subscription=subscriptions.find(s);
        refreshingProfile=p;
        refreshingSource=s;
        refreshMessage=loadMore?"正在加载下一页…":campus?"正在检查门户…":"正在更新订阅…";
        busy=true;
        updateBusy();
        network.execute(()->{
            try {
                if(campus) {
                    PortalAccess.probe(this);
                    if(request!=null){
                        try(CampusNoticeStore store=new CampusNoticeStore(this,p)){
                            int offset=Integer.parseInt(request.parameters.get("start"));
                            if(offset>=store.getRetentionPolicy().maxCachedEntries){
                                refreshUi(requestId,p,()->message("已达到本轮加载上限，可在设置中调整正文条数。"));
                                return;
                            }
                        }
                    }
                    CampusSyncEngine.Result result=CampusSyncEngine.syncPage(this,p,request,false,()->isDestroyed(),
                            (completed,total)->refreshUi(requestId,p,()->{
                        portalVerified=true;
                        CampusApplication.auth().clearPortalAuthenticationRequired();
                        refreshMessage="更新通知 "+completed+" / "+total;
                        updateConnectionStatus();
                        renderStatus();
                    }));
                    refreshUi(requestId,p,()->{
                        if(campusState(p)==PortalBatchDownloader.State.ACCOUNT_CHANGED)return;
                        nextPage=result.nextPage;
                        if(s.equals(source))visibleLimit=Math.min(1000,visibleLimit+result.saved);
                        switch(result.status){
                            case SUCCESS:
                            case PARTIAL:
                                portalVerified=true;
                                CampusApplication.auth().clearPortalAuthenticationRequired();
                                message("已更新 "+result.saved+" 条，新增 "+result.newCount+" 条"+(result.failed>0?"；部分内容未完成，可重试当前页":"。"));
                                break;
                            case PORTAL_LOGIN_REQUIRED:
                                portalVerified=false;
                                CampusApplication.auth().markPortalAuthenticationRequired();
                                message("门户登录已过期，请登录信息门户；缓存及标签保留。");
                                if(s.equals(source)&&!detailVisible)promptPortalLogin();
                                break;
                            case BUSY:
                                if(loadMore)message("后台正在刷新，请稍后再点加载更多；当前页已保留。");
                                else{
                                    deferredPortalRefresh.request(p);
                                    message("后台正在刷新，完成后将检查门户并更新通知。");
                                }
                                break;
                            case TUNNEL_REQUIRED:
                                portalVerified=false;
                                message("当前网络暂不可达门户，正在检查登录与连接。");
                                if(!loadMore&&!detailVisible&&!portalLoginInFlight)connect();
                                break;
                            case CANCELLED:
                            case ACCOUNT_CHANGED:
                                message("本次更新已停止，已获取内容保留，可稍后重试。");
                                break;
                            case PARSE_ERROR:
                                message("暂时无法识别门户内容，已缓存内容仍可阅读。");
                                break;
                            default:
                                message("更新未完成，请检查网络后重试；已缓存内容仍可阅读。");
                        }
                    });
                } else {
                    RssParser.Feed feed=subscriptions.refresh(this,p,subscription);
                    refreshUi(requestId,p,()->message("订阅已更新 "+feed.items.size()+" 篇；阅读状态与标签保留。"));
                }
            }catch(Exception error){
                refreshUi(requestId,p,()->message("更新未完成，请检查网络或登录；已缓存内容仍可阅读。"));
            }
            finally{
                refreshUi(requestId,p,()->{
                    busy=false;
                    refreshMessage="";
                    updateBusy();
                    if(!detailVisible)loadCache();
                    drainPortalRefresh();
                });
            }
        });
    }
    private void loadMoreNotices(){
        if(busy)return;
        final String p=profile,s=source;
        final int token=generation;
        final NoticeQuery query=libraryFilter.query(s,filter,1000,keywordRules,priorityOnly);
        worker.execute(()->{
            try(CampusNoticeStore store=new CampusNoticeStore(this,p)){
                long count=store.count(query);
                ui(token,()->{
                    if(count>visibleLimit){
                        if(visibleLimit>=1000){
                            message("已显示1000条本地记录，请用关键词或标签缩小范围。");
                            return;
                        }
                        visibleLimit=Math.min(1000,visibleLimit+100);
                        loadCache();
                    }else if(CampusPortalParser.SOURCE.equals(s))refresh(true);
                    else message("已显示全部匹配的本地订阅文章，可刷新获取更新。");
                });
            }catch(Exception e){
                ui(token,()->message("本地记录读取失败"));
            }
        });
    }
    private PortalBatchDownloader.State campusState(String expectedProfile) {
        String account=PortalAccess.account(this);
        if(account!=null&&!account.trim().isEmpty()&&!expectedProfile.equals(MediaSafety.readerProfile(account)))
            return PortalBatchDownloader.State.ACCOUNT_CHANGED;
        return account!=null&&!account.trim().isEmpty()
                &&PortalAccess.isReady(this)?PortalBatchDownloader.State.READY:PortalBatchDownloader.State.TUNNEL_DISCONNECTED;
    }
    private void requireCampus(String expectedProfile) throws IOException {
        if(campusState(expectedProfile)!=PortalBatchDownloader.State.READY)throw new IOException("Campus authentication required");
    }
    private void openNotice(NoticeKey key) {
        final String p=profile;
        final int token=generation;
        worker.execute(()->{
            try(CampusNoticeStore store=new CampusNoticeStore(this,p)){
                CachedNotice cached=store.find(key);
                if(cached!=null)ui(token,()->showDetail(cached));
            }catch(Exception e){
                ui(token,()->message("无法打开缓存正文。"));
            }
        });
    }
    private void showDetail(CachedNotice cached) {
        showDetail(cached,cached.bodyCached?cached.content:null);
    }
    private void showDetail(CachedNotice cached,CampusNotice displayed) {
        rememberListPosition();
        closeDrawer();
        if(pendingSearch!=null)mainHandler.removeCallbacks(pendingSearch);
        detailVisible=true;
        final CampusNotice notice=displayed==null?cached.content:displayed;
        final String p=profile;
        final int token=generation;
        final boolean hasBody=displayed!=null&&!displayed.bodyHtml.trim().isEmpty();
        final boolean[] flags={cached.read,cached.later};
        final boolean[] opened={false};
        LinearLayout root=column();
        root.setBackgroundColor(ReaderUi.SURFACE);
        LinearLayout top=row();
        top.addView(icon("close","返回通知列表",v->showList()),new LinearLayout.LayoutParams(dp(48),dp(48)));
        TextView sourceName=text(CampusPortalParser.SOURCE.equals(notice.key.source)?"校内通知":sourceTitle,13,MUTED);
        sourceName.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(sourceName,new LinearLayout.LayoutParams(0,dp(48),1));
        root.addView(top);
        root.addView(new ReaderSummaryPanel(this,AiSummaryPresentation.view(this,p,notice.key)),new LinearLayout.LayoutParams(-1,-2));
        View bar=getLayoutInflater().inflate(R.layout.reader_reader_bottom_bar,root,false);
        Button unread=bar.findViewById(R.id.reader_btn_read),later=bar.findViewById(R.id.reader_btn_star);
        updateDetailButtons(unread,later,flags);
        unread.setOnClickListener(v->{
            opened[0]=true;
            flags[0]=!flags[0];
            updateDetailButtons(unread,later,flags);
            setFlag(notice.key,true,flags[0],null);
        });
        later.setOnClickListener(v->{
            flags[1]=!flags[1];
            updateDetailButtons(unread,later,flags);
            setFlag(notice.key,false,flags[1],null);
        });
        bar.findViewById(R.id.reader_btn_tag).setOnClickListener(v->editTags(notice.key));
        bar.findViewById(R.id.reader_btn_share).setOnClickListener(v->shareNotice(notice));
        bar.findViewById(R.id.reader_btn_more).setOnClickListener(v->showArticleMenu(cached,notice));
        Button summary=bar.findViewById(R.id.reader_btn_summary);
        summary.setCompoundDrawablesWithIntrinsicBounds(null,ReaderUi.icon(this,"summary",INK),null,null);
        summary.setOnClickListener(v->openSummary(notice.key));
        ((Button)bar.findViewById(R.id.reader_btn_tag)).setCompoundDrawablesWithIntrinsicBounds(null,ReaderUi.icon(this,"tag",INK),null,null);
        ((Button)bar.findViewById(R.id.reader_btn_more)).setCompoundDrawablesWithIntrinsicBounds(null,ReaderUi.icon(this,"more",INK),null,null);
        if(!hasBody)root.addView(button("正文已清理 · 联网重新获取",v->refetchBody(cached)),new LinearLayout.LayoutParams(-1,dp(48)));
        detailWeb=new WebView(this);
        detailWeb.setBackgroundColor(ReaderUi.SURFACE);
        WebSettings settings=detailWeb.getSettings();
        settings.setJavaScriptEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setDomStorageEnabled(false);
        settings.setTextZoom(preferences.getInt("reader-text-zoom",100));
        detailWeb.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,String url){
                openArticleLink(notice,p,url);
                return true;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){
                openArticleLink(notice,p,request.getUrl().toString());
                return true;
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request) {
                String url=request.getUrl().toString();
                if(!notice.imageUrls.contains(url))return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));
                try{
                    byte[] data=imageData(p,url);
                    return new WebResourceResponse("image/*",null,new ByteArrayInputStream(data));
                }catch(Exception e){
                    return new WebResourceResponse("image/png",null,new ByteArrayInputStream(new byte[0]));
                }
            }
            @Override public void onPageFinished(WebView view,String url){
                if(hasBody&&!opened[0]&&view==detailWeb&&token==generation&&p.equals(profile)){
                    opened[0]=true;
                    flags[0]=true;
                    updateDetailButtons(unread,later,flags);
                    setFlag(notice.key,true,true,null);
                }
            }
        });
        detailWeb.setOnLongClickListener(v->{
            WebView.HitTestResult hit=detailWeb.getHitTestResult();
            if(hit!=null&&(hit.getType()==WebView.HitTestResult.IMAGE_TYPE||hit.getType()==WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE)){
                int index=notice.imageUrls.indexOf(hit.getExtra());
                if(index>=0){
                    MediaActions.showImages(this,p,notice.imageUrls,index);
                    return true;
                }
            }
            return false;
        });

        root.addView(detailWeb,new LinearLayout.LayoutParams(-1,0,1));
        root.addView(bar);
        setContentView(root);
        String attachments="";
        if(!notice.attachments.isEmpty()){
            StringBuilder links=new StringBuilder("<section class='attachments'><h2>附件</h2>");
            for(CampusNotice.Attachment a:notice.attachments)
                links.append("<p><a href='").append(escape(a.url)).append("'>").append(escape(a.name)).append("</a></p>");
            attachments=links.append("</section>").toString();
        }
        String html="<!doctype html><html><head><meta name='viewport' content='width=device-width, initial-scale=1'><meta charset='UTF-8'><style>"
                + "body{font:17px/1.7 sans-serif;color:#222;margin:0;padding:16px;overflow-wrap:anywhere}"
                + "h1{font-size:24px;line-height:1.4;font-weight:600;margin:8px 0 12px}"
                + "h2{font-size:17px}a{color:#2670c3}img{max-width:100%;height:auto}"
                + "table{max-width:100%;display:block;overflow-x:auto}iframe{display:none}"
                + ".date{font-size:12px;color:#888}.attachments{margin-top:24px;border-top:1px solid #eee}"
                + "</style></head><body><h1>"+escape(notice.title)+"</h1><p class='date'>"+date(notice.publishedAtMillis)+" · "
                        +(CampusPortalParser.SOURCE.equals(notice.key.source)?"校内通知":escape(sourceTitle))+"</p>"
                        +(hasBody?notice.bodyHtml:"<p>正文已按缓存规则清理。阅读状态、标签和原文地址仍保留。</p>")+attachments+"</body></html>";
        detailWeb.loadDataWithBaseURL(notice.originalUrl,html,"text/html","UTF-8",null);
    }
    private void updateDetailButtons(Button read,Button later,boolean[] flags){
        read.setText(flags[0]?"未读":"已读");
        read.setContentDescription(flags[0]?"标为未读":"标为已读");
        read.setTextColor(INK);
        read.setCompoundDrawablesWithIntrinsicBounds(null,ReaderUi.icon(this,flags[0]?"article_read":"article_unread",INK),null,null);
        later.setText("稍后读");
        later.setContentDescription(flags[1]?"取消稍后读":"稍后读");
        later.setTextColor(flags[1]?BLUE:INK);
        later.setCompoundDrawablesWithIntrinsicBounds(null,ReaderUi.icon(this,flags[1]?"article_star_filled":"article_star",flags[1]?BLUE:INK),null,null);
    }
    private void shareNotice(CampusNotice notice){
        Intent share=new Intent(Intent.ACTION_SEND);
        share.setType("text/plain");
        share.putExtra(Intent.EXTRA_SUBJECT,notice.title);
        share.putExtra(Intent.EXTRA_TEXT,notice.title+"\n"+notice.originalUrl);
        startActivity(Intent.createChooser(share,"分享文章"));
    }
    private void openSummary(NoticeKey key){
        startActivity(new Intent(this,AiSummaryActivity.class)
                .putExtra(AiSummaryActivity.EXTRA_PROFILE,profile).putExtra(AiSummaryActivity.EXTRA_SOURCE,key.source)
                        .putExtra(AiSummaryActivity.EXTRA_STABLE_ID,key.stableId));
    }
    private void showArticleMenu(CachedNotice cached,CampusNotice notice){
        List<String> names=new ArrayList<>();
        List<Runnable> actions=new ArrayList<>();
        names.add("打开原文");
        actions.add(()->openExternal(notice.originalUrl));
        names.add("正文字号");
        actions.add(()->showTextSize());
        names.add("AI 摘要");
        actions.add(()->openSummary(notice.key));
        names.add("分享通知");
        actions.add(()->shareNotice(notice));
        if(!notice.imageUrls.isEmpty()){
            names.add("查看图片（"+notice.imageUrls.size()+"）");
            actions.add(()->MediaActions.showImages(this,profile,notice.imageUrls,0));
        }
        if(!notice.attachments.isEmpty()){
            names.add("附件（"+notice.attachments.size()+"）");
            actions.add(()->showAttachments(notice));
        }
        if(!cached.bodyCached){
            names.add("重新获取正文");
            actions.add(()->refetchBody(cached));
        }
        new AlertDialog.Builder(this).setItems(names.toArray(new String[0]),(d,index)->actions.get(index).run()).setNegativeButton("返回",null).show();
    }
    private void showAttachments(CampusNotice notice){
        String[] names=new String[notice.attachments.size()];
        for(int i=0;i<names.length;i++)names[i]=notice.attachments.get(i).name;
        new AlertDialog.Builder(this).setTitle("附件").setItems(names,(d,index)->openArticleLink(notice,profile,notice.attachments.get(index).url))
                .setNegativeButton("返回",null).show();
    }
    private void openArticleLink(CampusNotice notice,String owner,String url){
        for(CampusNotice.Attachment a:notice.attachments)if(a.url.equals(url)){
            if(ReaderHttp.isCampus(a.url))MediaActions.downloadAttachment(this,owner,a.url,a.name,notice.originalUrl);
            else openExternal(a.url);
            return;
        }
        openExternal(url);
    }
    private void showTextSize(){
        int[] sizes={90,100,110,125,140};
        String[] names={"较小 · 90%","标准 · 100%","较大 · 110%","大 · 125%","特大 · 140%"};
        int selected=1;
        int current=preferences.getInt("reader-text-zoom",100);
        for(int i=0;i<sizes.length;i++)if(current==sizes[i])selected=i;
        new AlertDialog.Builder(this).setTitle("正文字号").setSingleChoiceItems(names,selected,(dialog,index)->{
            preferences.edit().putInt("reader-text-zoom",sizes[index]).apply();
            if(detailWeb!=null)detailWeb.getSettings().setTextZoom(sizes[index]);
            dialog.dismiss();
        }).setNegativeButton("返回",null).show();
    }
    private void refetchBody(CachedNotice cached){
        final WebView requestedPage=detailWeb;
        final String p=profile;
        final int token=generation;
        final boolean campus=CampusPortalParser.SOURCE.equals(cached.content.key.source);
        final SubscriptionManager.Subscription feed=subscriptions.find(cached.content.key.source);
        if(campus&&!PortalAccess.isReady(this)){
            connect();
            return;
        }
        final ReaderPreferences requestPrefs=new ReaderPreferences(this);
        final long portalGeneration=requestPrefs.getPortalGeneration(),foregroundGeneration=foregroundRequestGeneration;
        final java.util.function.BooleanSupplier cancelled=()->token!=generation||foregroundGeneration!=foregroundRequestGeneration
                ||(campus&&portalGeneration!=requestPrefs.getPortalGeneration());
        Toast.makeText(this,"正在重新获取正文…",Toast.LENGTH_SHORT).show();
        network.execute(()->{
            SyncGate.Lease lease=campus?SyncGate.tryAcquire(p):null;
            if(campus&&lease==null){
                ui(token,()->Toast.makeText(this,"正在刷新或认证，请稍后重新获取正文。",Toast.LENGTH_SHORT).show());
                return;
            }
            try(SyncGate.Lease ignored=lease;CampusNoticeStore store=new CampusNoticeStore(this,p)){
                ReaderHttp.RequestGuard guard=new ReaderHttp.RequestGuard(p,campus,Thread.currentThread(),cancelled);
                guard.check();
                CampusNotice notice=null;
                if(campus){
                    ReaderHttp.Response response=ReaderHttp.get(cached.content.originalUrl,5*1024*1024,true,cancelled);
                    guard.check();
                    notice=parser.parseDetail(response.url,response.status,response.text()).notice;
                }
                else if(feed!=null){
                    notice=subscriptions.refetchNotice(feed,cached.content.key,cancelled);
                }
                if(notice==null||!notice.key.equals(cached.content.key))throw new IOException();
                guard.check();
                store.upsert(Collections.singletonList(notice),System.currentTimeMillis());
                CachedNotice state=store.find(notice.key);
                CampusNotice body=notice;
                ui(token,()->{
                    if(cancelled.getAsBoolean())return;
                    if(!detailVisible||detailWeb!=requestedPage){
                        if(!detailVisible)loadCache();
                        return;
                    }
                    if(detailWeb!=null)detailWeb.destroy();
                    showDetail(state,body);
                });
            }catch(Exception e){
                if(!cancelled.getAsBoolean())ui(token,()->Toast.makeText(this,"正文未能取回；请检查校园/门户登录，或打开原文。阅读状态未更改。",Toast.LENGTH_LONG).show());
            }
        });
    }
    private void setFlag(NoticeKey key,boolean read,boolean value,Runnable after) {
        final String p=profile;
        final int token=generation;
        worker.execute(()->{
            try(CampusNoticeStore store=new CampusNoticeStore(this,p)){
                if(read)store.setRead(key,value);
                else store.setLater(key,value);
                ui(token,()->{
                    if(after!=null)after.run();
                    else if(!detailVisible)loadCache();
                });
            }catch(Exception e){
                ui(token,()->Toast.makeText(this,"阅读状态保存失败，请重试",Toast.LENGTH_LONG).show());
            }
        });
    }
    private void rowActions(CachedNotice cached) {
        new AlertDialog.Builder(this).setTitle(cached.content.title)
                .setItems(new String[]{cached.read?"标为未读":"标为已读",cached.later?"取消稍后读":"稍后读","编辑标签"},(d,which)->{
            if(which==2)editTags(cached.content.key);
            else setFlag(cached.content.key,which==0,which==0?!cached.read:!cached.later,null);
        }).show();
    }
    private void closePreview(){
        if(previewDialog!=null){
            previewDialog.dismiss();
            previewDialog=null;
        }
    }
    private void showPreview(CachedNotice cached){
        closePreview();
        final String owner=profile;
        final int token=generation;
        LinearLayout page=column();
        page.setPadding(dp(20),dp(16),dp(20),dp(20));
        final java.util.function.BooleanSupplier owns=()->owner.equals(profile)&&owner.equals(PortalAccess.currentProfile(this))&&token==generation;
        TextView title=text(cached.content.title,20,INK);
        title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        page.addView(title);
        TextView meta=text(date(cached.content.publishedAtMillis)+(cached.read?" · 已读":" · 未读")+" · 预览不标为已读",12,MUTED);
        meta.setPadding(0,dp(8),0,dp(8));
        page.addView(meta);
        page.addView(AiSummaryPresentation.view(this,owner,cached.content.key));
        page.addView(button("查看正文",v->{
            closePreview();
            if(owns.getAsBoolean())openNotice(cached.content.key);
        }));
        LinearLayout actions=row();
        actions.addView(button(cached.later?"取消稍后读":"稍后读",v->{
            closePreview();
            if(owns.getAsBoolean())setFlag(cached.content.key,false,!cached.later,null);
        }),new LinearLayout.LayoutParams(0,dp(48),1));
        actions.addView(button(cached.read?"标为未读":"标为已读",v->{
            closePreview();
            if(owns.getAsBoolean())setFlag(cached.content.key,true,!cached.read,null);
        }),new LinearLayout.LayoutParams(0,dp(48),1));
        actions.addView(button("标签",v->{
            closePreview();
            if(owns.getAsBoolean())editTags(cached.content.key);
        }),new LinearLayout.LayoutParams(0,dp(48),1));
        page.addView(actions);
        LinearLayout feedback=row();
        feedback.addView(button("多推荐此类",v->{
            if(owns.getAsBoolean())preferenceFeedback(cached,true);
            else closePreview();
        }),new LinearLayout.LayoutParams(0,dp(48),1));
        feedback.addView(button("不感兴趣",v->{
            if(owns.getAsBoolean())preferenceFeedback(cached,false);
            else closePreview();
        }),new LinearLayout.LayoutParams(0,dp(48),1));
        page.addView(feedback);
        page.addView(button("设置时间提醒",v->{
            closePreview();
            if(owns.getAsBoolean())chooseReminder(cached);
        }));
        ScrollView scroll=new ScrollView(this);
        scroll.setFillViewport(false);
        scroll.addView(page);
        Dialog dialog=new Dialog(this);
        dialog.setContentView(scroll);
        previewDialog=dialog;
        dialog.show();
        Window window=dialog.getWindow();
        if(window!=null){
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(ReaderUi.SURFACE));
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(-1,Math.min(dp(600),getResources().getDisplayMetrics().heightPixels*4/5));
        }
    }
    private void preferenceFeedback(CachedNotice cached,boolean more){
        closePreview();
        final String p=profile;
        final int token=generation;
        worker.execute(()->{
            boolean saved=RecommendationEngine.feedback(this,p,cached,more);
            ui(token,()->{
                message(saved?(more?"已记录，会增加相关主题的推荐":"已记录，会减少相关主题的推荐；可在偏好中重置"):"未更新推荐，可在关注偏好中开启学习或直接选择关注主题");
                loadCache();
            });
        });
    }
    private void chooseReminder(CachedNotice cached){
        final String p=profile;
        Calendar chosen=Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"));
        chosen.add(Calendar.HOUR_OF_DAY,1);
        new DatePickerDialog(this,(date,y,m,d)->{
            chosen.set(Calendar.YEAR,y);
            chosen.set(Calendar.MONTH,m);
            chosen.set(Calendar.DAY_OF_MONTH,d);
            new TimePickerDialog(this,(time,h,minute)->{
                chosen.set(Calendar.HOUR_OF_DAY,h);
                chosen.set(Calendar.MINUTE,minute);
                chosen.set(Calendar.SECOND,0);
                chosen.set(Calendar.MILLISECOND,0);
                long when=chosen.getTimeInMillis();
                worker.execute(()->{
                    boolean saved=NoticeReminders.schedule(this,p,cached.content.key,when);
                    runOnUiThread(()->{
                        if(!isDestroyed()&&p.equals(profile))
                            Toast.makeText(this,saved?"已设置时间提醒，实际到达可能受系统省电影响":"提醒未保存，请选择未来一年内的时间（最多50条）",Toast.LENGTH_LONG).show();
                    });
                });
            },chosen.get(Calendar.HOUR_OF_DAY),chosen.get(Calendar.MINUTE),true).show();
        },chosen.get(Calendar.YEAR),chosen.get(Calendar.MONTH),chosen.get(Calendar.DAY_OF_MONTH)).show();
    }
    private void openSettings(){
        startActivity(new Intent(this,ReaderSettingsActivity.class).putExtra("profile",profile));
    }
    private EditText input(LinearLayout page,String label,String value){
        page.addView(text(label,15,INK));
        EditText edit=new EditText(this);
        edit.setText(value);
        edit.setSingleLine(false);
        edit.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(256)});
        page.addView(edit);
        return edit;
    }
    private void showFilterDialog(){
        final String p=profile;
        final int token=generation;
        worker.execute(()->{
            try(CampusNoticeStore store=new CampusNoticeStore(this,p)){
                List<NoticeTag> tags=store.listTags();
                ui(token,()->{
                    LinearLayout page=column();
                    page.setPadding(dp(16),dp(4),dp(16),dp(4));
                    ScrollView scroll=new ScrollView(this);
                    scroll.addView(page);
                    EditText search=input(page,"关键词搜索（标题及仍缓存的正文）",libraryFilter.search),include=input(page,"必须包含的词（逗号分隔，全部满足）",libraryFilter.include),
                            exclude=input(page,"排除的词（逗号分隔，任一命中隐藏）",libraryFilter.exclude);
                    CheckBox all=new CheckBox(this);
                    all.setText("同时具有所有选中标签");
                    all.setChecked(libraryFilter.allTags);
                    page.addView(all);
                    List<CheckBox> choices=new ArrayList<>();
                    for(NoticeTag tag:tags){
                        CheckBox c=new CheckBox(this);
                        c.setText(tag.name);
                        c.setChecked(libraryFilter.tags.contains(tag.id));
                        page.addView(c);
                        choices.add(c);
                    }
                    page.addView(text("筛选只隐藏列表项，不删除通知；清理过的正文只检索标题。",13,MUTED));
                    AlertDialog dialog=new AlertDialog.Builder(this).setTitle("搜索与筛选").setView(scroll).setPositiveButton("应用",null)
                            .setNeutralButton("清除筛选",(d,w)->{
                        libraryFilter=new ReaderFilterState();
                        libraryFilter.save(preferences,p);
                        generation++;
                        showList();
                    }).setNegativeButton("取消",null).create();
                    dialog.show();
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                        ReaderFilterState next=new ReaderFilterState();
                        next.search=search.getText().toString().trim();
                        next.include=include.getText().toString().trim();
                        next.exclude=exclude.getText().toString().trim();
                        next.allTags=all.isChecked();
                        for(int i=0;i<tags.size();i++)if(choices.get(i).isChecked())next.tags.add(tags.get(i).id);
                        try{
                            next.query(source,filter,100);
                        }catch(IllegalArgumentException e){
                            search.setError("每个词不超过256字，包含/排除词各最多50个");
                            return;
                        }
                        libraryFilter=next;
                        libraryFilter.save(preferences,p);
                        generation++;
                        dialog.dismiss();
                        showList();
                    });
                });
            }catch(Exception e){
                ui(token,()->message("无法读取筛选条件"));
            }
        });
    }
    private void editTags(NoticeKey key){
        final String p=profile;
        final int token=generation;
        worker.execute(()->{
            try(CampusNoticeStore store=new CampusNoticeStore(this,p)){
                List<NoticeTag> tags=store.listTags();
                List<NoticeTag> current=store.tags(key);
                Set<Long> selected=new LinkedHashSet<>();
                for(NoticeTag t:current)selected.add(t.id);
                String[] names=new String[tags.size()];
                boolean[] checked=new boolean[tags.size()];
                for(int i=0;i<tags.size();i++){
                    names[i]=tags.get(i).name;
                    checked[i]=selected.contains(tags.get(i).id);
                }
                ui(token,()->new AlertDialog.Builder(this).setTitle("文章标签").setMultiChoiceItems(names,checked,(d,index,value)->{
                    if(value)selected.add(tags.get(index).id);
                    else selected.remove(tags.get(index).id);
                }).setPositiveButton("保存",(d,w)->worker.execute(()->{
                    try(CampusNoticeStore db=new CampusNoticeStore(this,p)){
                        db.setTags(key,selected);
                        ui(token,()->{
                            Toast.makeText(this,"标签已保存",Toast.LENGTH_SHORT).show();
                            if(!detailVisible)loadCache();
                        });
                    }catch(Exception e){
                        ui(token,()->Toast.makeText(this,"标签保存失败",Toast.LENGTH_SHORT).show());
                    }
                })).setNeutralButton("新建标签",(d,w)->newTag(key)).setNegativeButton("取消",null).show());
            }catch(Exception e){
                ui(token,()->message("无法读取标签"));
            }
        });
    }
    private void newTag(NoticeKey attach){
        EditText name=new EditText(this);
        name.setHint("标签名称");
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(64)});
        final String p=profile;
        final int token=generation;
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("新建本地标签").setView(name).setPositiveButton("保存",null).setNegativeButton("取消",null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String value=name.getText().toString().trim();
            if(value.isEmpty()){
                name.setError("请输入名称");
                return;
            }
            worker.execute(()->{
                try(CampusNoticeStore store=new CampusNoticeStore(this,p)){
                    NoticeTag tag=store.createTag(value);
                    if(attach!=null)store.addTag(attach,tag.id);
                    ui(token,()->{
                        dialog.dismiss();
                        Toast.makeText(this,"标签已保存",Toast.LENGTH_SHORT).show();
                        if(attach!=null)editTags(attach);
                        else manageTags();
                    });
                }catch(Exception e){
                    ui(token,()->name.setError("名称不合法或保存失败"));
                }
            });
        });
    }
    private void manageTags(){
        final String p=profile;
        final int token=generation;
        worker.execute(()->{
            try(CampusNoticeStore store=new CampusNoticeStore(this,p)){
                List<NoticeTag> tags=store.listTags();
                String[] names=new String[tags.size()];
                for(int i=0;i<names.length;i++)names[i]=tags.get(i).name;
                ui(token,()->new AlertDialog.Builder(this).setTitle("管理本地标签").setItems(names,(d,index)->tagActions(tags.get(index)))
                        .setPositiveButton("新建标签",(d,w)->newTag(null)).setNegativeButton("返回",null).show());
            }catch(Exception e){
                ui(token,()->message("标签读取失败"));
            }
        });
    }
    private void tagActions(NoticeTag tag){
        new AlertDialog.Builder(this).setTitle(tag.name).setItems(new String[]{"按此标签筛选","重命名","删除标签（保留文章）"},(d,index)->{
            if(index==0){
                libraryFilter.tags.clear();
                libraryFilter.tags.add(tag.id);
                libraryFilter.save(preferences,profile);
                generation++;
                showList();
                return;
            }
            final String p=profile;
            final int token=generation;
            if(index==2){
                worker.execute(()->{
                    try(CampusNoticeStore store=new CampusNoticeStore(this,p)){
                        store.deleteTag(tag.id);
                        ui(token,()->{
                            libraryFilter.tags.remove(tag.id);
                            libraryFilter.save(preferences,p);
                            loadCache();
                            manageTags();
                        });
                    }catch(Exception e){
                        ui(token,()->message("标签删除失败"));
                    }
                });
                return;
            }
            EditText name=new EditText(this);
            name.setText(tag.name);
            new AlertDialog.Builder(this).setTitle("重命名标签").setView(name).setPositiveButton("保存",(dialog,w)->{
                String value=name.getText().toString().trim();
                worker.execute(()->{
                    try(CampusNoticeStore store=new CampusNoticeStore(this,p)){
                        store.renameTag(tag.id,value);
                        ui(token,()->{
                            loadCache();
                            manageTags();
                        });
                    }catch(Exception e){
                        ui(token,()->Toast.makeText(this,"名称重复、不合法或保存失败",Toast.LENGTH_LONG).show());
                    }
                });
            }).setNegativeButton("取消",null).show();
        }).show();
    }
    private void openExternal(String url) {
        try {
            java.net.URI uri=new java.net.URI(url);
            if(uri.getHost()==null||uri.getUserInfo()!=null||!("http".equalsIgnoreCase(uri.getScheme())||"https".equalsIgnoreCase(uri.getScheme())))
                throw new IOException();
            startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));
        }
        catch(Exception e){
            Toast.makeText(this,"无法打开链接；校园原文及附件需要有效校园连接。",Toast.LENGTH_LONG).show();
        }
    }
    private void promptPortalLogin(){
        if(!portalPrompted&&!deferredPortalRefresh.hasRequest()&&resumed&&!detailVisible
                &&PortalAccess.isReady(this)&&new ReaderPreferences(this).isPortalAutoRestoreEnabled()){
            portalPrompted=true;
            portalLogin(true);
        }
    }
    private void portalLogin(){
        portalLogin(false);
    }
    private void portalLogin(boolean automatic){
        if(portalLoginInFlight)return;
        if(automatic&&!PortalSessionCoordinator.shouldAttempt(this,profile))return;
        if(!PortalAccess.isReady(this)){
            if(!automatic)connect();
            return;
        }
        if(clearingSession){
            message("正在切换校园账号，请稍后重新登录门户。");
            return;
        }
        portalLoginInFlight=true;
        startActivityForResult(new Intent(this,PortalLoginActivity.class)
                .putExtra(PortalLoginActivity.EXTRA_PROFILE,profile)
                .putExtra(PortalLoginActivity.EXTRA_MANAGE,!automatic)
                .putExtra(PortalLoginActivity.EXTRA_AUTOMATIC,automatic),PORTAL);
    }
    private byte[] imageData(String p,String url) throws IOException {
        byte[] cached=ImageCacheMaintenance.read(this,p,url);
        if(cached!=null)return cached;
        final boolean campus=ReaderHttp.isCampus(url);
        final ReaderPreferences requestPrefs=new ReaderPreferences(this);
        final long portalGeneration=requestPrefs.getPortalGeneration(),foregroundGeneration=foregroundRequestGeneration;
        final java.util.function.BooleanSupplier cancelled=()->foregroundGeneration!=foregroundRequestGeneration
                ||(campus&&portalGeneration!=requestPrefs.getPortalGeneration());
        ReaderHttp.RequestGuard guard=new ReaderHttp.RequestGuard(p,campus,Thread.currentThread(),cancelled);
        guard.check();
        ReaderHttp.Response response=ReaderHttp.get(url,5*1024*1024,campus,cancelled);
        if(response.status!=200||!response.mime.toLowerCase(Locale.ROOT).startsWith("image/"))throw new IOException("Not an image");
        guard.check();
        ImageCacheMaintenance.put(this,p,url,response.bytes);
        return response.bytes;
    }

    private final android.util.LruCache<String,Bitmap> thumbnails=new android.util.LruCache<String,Bitmap>(4*1024*1024){
        @Override protected int sizeOf(String key,Bitmap value){
            return value.getByteCount();
        }
    };
    private final class NoticeAdapter extends BaseAdapter {
        @Override public int getCount(){
            return rows.size();
        }
        @Override public Object getItem(int position){
            return rows.get(position);
        }
        @Override public long getItemId(int position){
            return position;
        }
        @Override public View getView(int position,View reused,android.view.ViewGroup parent) {
            final CachedNotice cached=rows.get(position);
            final String mode=viewMode;
            final String p=profile;
            final int token=generation;
            FrameLayout holder=new FrameLayout(ReaderActivity.this);
            holder.setBackgroundColor(ReaderUi.SURFACE);
            // A text row is always usable while its optional thumbnail is unavailable.
            holder.addView(noticeRow(cached,"list",null),new FrameLayout.LayoutParams(-1,-2));
            if(!"list".equals(mode)&&cached.bodyCached&&cached.content.hasImage()) {
                final String url=cached.content.imageUrls.get(0),imageKey=p+"|"+mode+"|"+url;
                Bitmap known=thumbnails.get(imageKey);
                if(known!=null){
                    holder.removeAllViews();
                    holder.addView(noticeRow(cached,mode,known));
                }
                else images.execute(()->{
                    try{
                        if(token!=generation||isDestroyed())return;
                        byte[] bytes=imageData(p,url);
                        BitmapFactory.Options bounds=new BitmapFactory.Options();
                        bounds.inJustDecodeBounds=true;
                        BitmapFactory.decodeByteArray(bytes,0,bytes.length,bounds);
                        BitmapFactory.Options opts=new BitmapFactory.Options();
                        int max="card".equals(mode)?1000:300;
                        opts.inSampleSize=1;
                        while(Math.max(bounds.outWidth,bounds.outHeight)/opts.inSampleSize>max*2)opts.inSampleSize*=2;
                        Bitmap bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
                        if(bitmap!=null){
                            thumbnails.put(imageKey,bitmap);
                            runOnUiThread(()->{
                                if(!isDestroyed()&&token==generation&&!detailVisible){
                                    holder.removeAllViews();
                                    holder.addView(noticeRow(cached,mode,bitmap));
                                }
                            });
                        }
                    }catch(Exception ignored){}
                });
            }
            return holder;
        }
    }
    private View noticeRow(CachedNotice cached,String mode,Bitmap bitmap){
        boolean card="card".equals(mode);
        int layout=card?R.layout.reader_item_article_card:"magazine".equals(mode)?R.layout.reader_item_article_magazine:R.layout.reader_item_article_list;
        View row=getLayoutInflater().inflate(layout,list,false);
        TextView title=row.findViewById(R.id.reader_content_txt);
        title.setText(cached.content.title);
        title.setTextColor(cached.read?MUTED:INK);
        title.setTypeface(Typeface.create("sans-serif",cached.read?Typeface.NORMAL:Typeface.BOLD));
        TextView summary=row.findViewById(R.id.reader_summary_txt);
        String snippet=summarySnippets.get(cached.content.key);
        if(summary!=null){
            summary.setVisibility(snippet==null||snippet.isEmpty()?View.GONE:View.VISIBLE);
            summary.setText(snippet==null?"":"AI · "+snippet);
        }
        TextView reason=row.findViewById(R.id.reader_reason_txt);
        String why=recommendationReasons.get(cached.content.key);
        String topics=topicLabels.get(cached.content.key);
        String personal=tagText(cached.tags);
        String explanation=(why==null?(topics==null?"":topics):why)+personal;
        if(reason!=null){
            reason.setVisibility(explanation.isEmpty()?View.GONE:View.VISIBLE);
            reason.setText(explanation);
        }
        TextView origin=row.findViewById(R.id.reader_title_txt),published=row.findViewById(R.id.reader_date);
        if(origin!=null){
            origin.setText(CampusPortalParser.SOURCE.equals(cached.content.key.source)?"校内通知":"订阅");
            origin.setTextColor(MUTED);
        }
        if(published!=null){
            published.setText(date(cached.content.publishedAtMillis));
            published.setTextColor(MUTED);
        }
        ImageView star=row.findViewById(R.id.reader_image_star_lg);
        if(star!=null){
            star.setVisibility(cached.later?View.VISIBLE:View.GONE);
            star.setColorFilter(BLUE);
            star.setContentDescription("稍后读");
        }
        View offline=row.findViewById(R.id.reader_image_offline);
        if(offline!=null)offline.setVisibility(View.GONE);
        ImageView readIcon=row.findViewById(R.id.reader_image_read_lg);
        if(readIcon!=null){
            readIcon.setVisibility(cached.read?View.GONE:View.VISIBLE);
            readIcon.setColorFilter(ReaderUi.SURFACE);
        }
        ImageView image=row.findViewById(R.id.reader_photo_preview);
        if(image!=null&&bitmap!=null)image.setImageBitmap(bitmap);
        if(card){
            View gradient=row.findViewById(R.id.reader_card_gradient);
            if(gradient!=null)gradient.setVisibility(View.GONE);
        }
        row.setContentDescription(cached.content.title+"，"+date(cached.content.publishedAtMillis)+(cached.read?"，已读":"，未读")+(cached.later?"，稍后读":"")
                +tagText(cached.tags));
        // Long press opens a read-only preview with the same reading-state actions.
        return row;
    }
    private static String tagText(List<NoticeTag> tags){
        StringBuilder b=new StringBuilder();
        for(NoticeTag tag:tags)b.append("   #").append(tag.name);
        return b.toString();
    }
    private void ui(int token,Runnable action){
        runOnUiThread(()->{
            if(!isDestroyed()&&token==generation)action.run();
        });
    }
    private LinearLayout column(){
        LinearLayout v=new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }
    private LinearLayout row(){
        LinearLayout v=new LinearLayout(this);
        v.setOrientation(LinearLayout.HORIZONTAL);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }
    private TextView text(String value,int size,int color){
        TextView v=new TextView(this);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        return v;
    }
    private Button button(String value,View.OnClickListener click){
        Button b=new Button(this);
        b.setText(value);
        b.setTextSize(14);
        b.setTextColor(BLUE);
        b.setAllCaps(false);
        b.setMinWidth(dp(48));
        b.setMinimumWidth(dp(48));
        b.setMinHeight(dp(48));
        b.setMinimumHeight(dp(48));
        b.setPadding(dp(8),0,dp(8),0);
        ReaderUi.selectable(b);
        if(click!=null)b.setOnClickListener(click);
        return b;
    }
    private int dp(int value){
        return Math.round(value*getResources().getDisplayMetrics().density);
    }
    private static String date(long time){
        if(time==0)return "未提供日期";
        SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd",Locale.CHINA);
        f.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        return f.format(new Date(time));
    }
    static String escape(String text){
        return text.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");
    }
    @Override public void onBackPressed(){
        if(drawer.isOpen())drawer.close();
        else if(detailVisible)showList();
        else if(searchInput!=null&&((View)searchInput.getParent()).getVisibility()==View.VISIBLE){
            ((View)searchInput.getParent()).setVisibility(View.GONE);
            hideKeyboard();
        }else super.onBackPressed();
    }
    @Override protected void onDestroy(){
        foregroundRequestGeneration++;
        closePreview();
        if(summaryReceiverRegistered){
            unregisterReceiver(summaryUpdates);
            summaryReceiverRegistered=false;
        }
        mainHandler.removeCallbacks(readiness);
        if(pendingSearch!=null)mainHandler.removeCallbacks(pendingSearch);
        if(detailWeb!=null)detailWeb.destroy();
        worker.shutdown();
        network.shutdownNow();
        images.shutdownNow();
        thumbnails.evictAll();
        super.onDestroy();
    }
}
