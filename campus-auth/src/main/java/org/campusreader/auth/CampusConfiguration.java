package org.campusreader.auth;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import org.campusreader.config.CampusSite;

/** Private, device-local configuration. No passwords, export, logging, or SDK calls in load(). */
public final class CampusConfiguration {
    private static final String STORE = "campus-configuration";
    private static volatile boolean loaded, consent, changing, restartRequired;
    private CampusConfiguration() {}

    public static synchronized void load(Context context) {
        if (loaded) return; // A warm Activity restart must never apply a pending native SDK change.
        loaded = true;
        CampusSite.clear();
        SharedPreferences prefs = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        consent = prefs.getBoolean("connection_sdk_consent", false);
        try {
            CampusSite.Profile saved = CampusSite.create(prefs.getString("domain", ""),
                    prefs.getString("vpn_url", ""), prefs.getString("portal_list_url", ""),
                    prefs.getString("login_url", ""));
            if (org.campusreader.config.BuptPreset.matches(saved)) CampusSite.install(saved);
            else consent = false;
        } catch (IllegalArgumentException invalidStoredSettings) {
            consent = false;
        }
        if (!CampusSite.isConfigured()) CampusSite.install(org.campusreader.config.BuptPreset.profile());
    }

    public static boolean isConfigured() { return CampusSite.isConfigured() && !changing && !restartRequired; }
    public static boolean hasConsent() { return consent; }
    public static boolean requiresRestart() { return restartRequired; }
    public static void requireConnectionAllowed() {
        if (!isConfigured() || !consent) throw new IllegalStateException(restartRequired
                ? "校园配置已保存，请关闭应用后重新打开" : "请先同意 VPN 连接服务说明");
    }

    public static void acceptConnectionConsent(Context context) {
        requireMain();
        if (!isConfigured()) throw new IllegalStateException("服务尚未就绪");
        CampusSite.Profile p=CampusSite.requireConfigured();
        if (!context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().putString("domain",p.domain)
                .putString("vpn_url",p.vpnUrl).putString("portal_list_url",p.portalListUrl).putString("login_url",p.loginUrl)
                .putBoolean("connection_sdk_consent",true).commit())
            throw new IllegalStateException("无法保存服务选择");
        consent=true;
    }

    static SharedPreferences accountPreferences(Context context, String scope) {
        return context.getSharedPreferences("campus-account-" + scope, Context.MODE_PRIVATE);
    }
    static boolean ownsSdkTicket(Context context, String scope) {
        return scope.equals(context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getString("sdk_scope", ""));
    }
    static void recordSdkTicket(Context context, String scope) {
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().putString("sdk_scope", scope).apply();
    }
    private static void requireMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Call from main thread");
    }
}
