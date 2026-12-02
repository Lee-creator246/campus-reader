package org.campusreader.reader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.EditText;
import android.widget.Toast;
import org.campusreader.notices.CampusNotice;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.function.BooleanSupplier;

/** Local RSS/Atom subscription storage, management dialogs, and feed fetching. */
final class SubscriptionManager {
    static final class Subscription {
        final String url;
        final String title;

        Subscription(String url, String title) {
            this.url = url;
            this.title = title;
        }
    }

    interface Host {
        SharedPreferences preferences();
        String profile();
        int generation();
        ExecutorService network();
        void ui(int token, Runnable action);
        void selectSource(String key, String title, int selectedFilter);
        void onSubscriptionAdded(String sourceKey, String title);
        void onSubscriptionRemoved(String sourceKey);
    }

    private final Activity activity;
    private final Host host;
    private final List<Subscription> subscriptions = new ArrayList<>();

    SubscriptionManager(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    List<Subscription> list() {
        return Collections.unmodifiableList(subscriptions);
    }

    Subscription find(String key) {
        for (Subscription s : subscriptions) {
            if (RssParser.source(s.url).equals(key)) return s;
        }
        return null;
    }

    void load() {
        subscriptions.clear();
        try {
            JSONArray a = new JSONArray(host.preferences().getString("subscriptions", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                subscriptions.add(new Subscription(o.getString("url"), o.getString("title")));
            }
        } catch (JSONException ignored) {}
    }

    void save() {
        JSONArray a = new JSONArray();
        try {
            for (Subscription s : subscriptions) {
                JSONObject o = new JSONObject();
                o.put("url", s.url);
                o.put("title", s.title);
                a.put(o);
            }
            host.preferences().edit().putString("subscriptions", a.toString()).apply();
        } catch (JSONException e) {
            Toast.makeText(activity, "订阅保存失败", Toast.LENGTH_LONG).show();
        }
    }

    void showMenu() {
        List<String> names = new ArrayList<>();
        for (Subscription s : subscriptions) names.add(s.title);
        names.add("添加 RSS / Atom 订阅");
        names.add("管理本地订阅");
        new AlertDialog.Builder(activity)
                .setTitle("其他订阅")
                .setItems(names.toArray(new String[0]), (d, index) -> {
                    if (index < subscriptions.size()) {
                        Subscription s = subscriptions.get(index);
                        host.selectSource(RssParser.source(s.url), s.title, 0);
                    } else if (index == subscriptions.size()) {
                        addSubscription();
                    } else {
                        manageSubscriptions();
                    }
                })
                .setNegativeButton("返回", null)
                .show();
    }

    void addSubscription() {
        EditText input = new EditText(activity);
        input.setHint("https://example.org/feed.xml");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("添加本地 RSS / Atom 订阅")
                .setView(input)
                .setPositiveButton("验证并添加", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String url = input.getText().toString().trim();
            try {
                if (!url.startsWith("https://")) throw new IOException();
                ReaderHttp.checked(url, false);
            } catch (Exception e) {
                input.setError("请输入完整 HTTPS 订阅地址");
                return;
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            final String p = host.profile();
            final int token = host.generation();
            host.network().execute(() -> {
                try {
                    ReaderHttp.Response response = ReaderHttp.get(url, 5 * 1024 * 1024, false);
                    if (response.status != 200) throw new IOException();
                    RssParser.Feed feed = RssParser.parse(url, response.url, response.text());
                    try (CampusNoticeStore store = new CampusNoticeStore(activity, p)) {
                        store.upsert(feed.items, System.currentTimeMillis());
                    }
                    host.ui(token, () -> {
                        Subscription found = find(RssParser.source(url));
                        if (found == null) subscriptions.add(new Subscription(url, feed.title));
                        save();
                        dialog.dismiss();
                        host.onSubscriptionAdded(RssParser.source(url), feed.title);
                    });
                } catch (Exception e) {
                    host.ui(token, () -> {
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                        input.setError("无法读取有效 RSS / Atom，请检查地址与网络");
                    });
                }
            });
        });
    }

    void manageSubscriptions() {
        if (subscriptions.isEmpty()) {
            Toast.makeText(activity, "尚无本地 RSS / Atom 订阅", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] names = new String[subscriptions.size()];
        for (int i = 0; i < names.length; i++) names[i] = subscriptions.get(i).title;
        new AlertDialog.Builder(activity)
                .setTitle("移除本地订阅（保留缓存）")
                .setItems(names, (d, index) -> {
                    Subscription removed = subscriptions.remove(index);
                    save();
                    host.onSubscriptionRemoved(RssParser.source(removed.url));
                })
                .show();
    }

    RssParser.Feed refresh(Context context, String profile, Subscription subscription) throws Exception {
        if (subscription == null) throw new IOException("Subscription no longer exists");
        ReaderHttp.Response response = ReaderHttp.get(subscription.url, 5 * 1024 * 1024, false);
        if (response.status != 200) throw new IOException("Feed HTTP " + response.status);
        RssParser.Feed feed = RssParser.parse(subscription.url, response.url, response.text());
        try (CampusNoticeStore store = new CampusNoticeStore(context, profile)) {
            store.upsert(feed.items, System.currentTimeMillis());
        }
        ImageCacheMaintenance.prune(context, profile);
        return feed;
    }

    CampusNotice refetchNotice(Subscription feed, NoticeKey targetKey, BooleanSupplier cancelled) throws Exception {
        ReaderHttp.Response response = ReaderHttp.get(feed.url, 5 * 1024 * 1024, false, cancelled);
        if (response.status != 200) throw new IOException();
        for (CampusNotice item : RssParser.parse(feed.url, response.url, response.text()).items) {
            if (item.key.equals(targetKey)) return item;
        }
        return null;
    }
}
