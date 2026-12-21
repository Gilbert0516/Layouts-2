package com.common.corekit;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.common.corekit.billing.BillingManager;
import com.common.corekit.billing.ProManager;
import com.common.corekit.report.FirebaseManager;
import com.common.corekit.report.ReportManager;
import com.google.firebase.FirebaseApp;

import androidx.annotation.NonNull;

/**
 * 变现与数据基建统一入口：数据统计（Firebase Analytics）、Remote Config、Pro 内购买断。
 * 在 Application.onCreate 中调用 {@link #init(Application, CoreKitConfig)} 完成全部初始化。
 */
public class CoreKit {

    private static final String TAG = "CoreKit";
    private static final String PREFS_NAME = "corekit";

    private static Context appContext;
    private static CoreKitConfig config;
    // 沒有 google-services.json（例如從公開原始碼自行建置）時為 false，統計與 Remote Config 走 no-op
    private static boolean firebaseAvailable;
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static void init(@NonNull Application application, @NonNull CoreKitConfig coreKitConfig) {
        if (appContext != null) return;
        appContext = application.getApplicationContext();
        config = coreKitConfig;
        firebaseAvailable = FirebaseApp.initializeApp(application) != null;
        if (firebaseAvailable) {
            ReportManager.init(application);
            FirebaseManager.RemoteConfigBuilder.createRemoteConfig(application);
            FirebaseManager.AnalyticsBuilder.createAnalytics(application);
            FirebaseManager.RemoteConfigBuilder.fetch(activateFetched ->
                    Log.i(TAG, "remote config activateFetched: " + activateFetched));
        } else {
            Log.w(TAG, "Firebase not configured; analytics and remote config are disabled");
        }
        if (config.isBillingEnabled()) {
            BillingManager.getInstance().init(application);
        }
        // 以当前 Pro 状态回调一次，宿主据此设置去广告等初始状态
        ProManager.notifyProState(appContext);
    }

    /** Firebase 是否可用；false 時 ReportManager 與 RemoteConfigHelper 一律回預設或不送。 */
    public static boolean isFirebaseAvailable() {
        return firebaseAvailable;
    }

    @NonNull
    public static CoreKitConfig getConfig() {
        if (config == null) {
            throw new IllegalStateException("CoreKit.init must be called first");
        }
        return config;
    }

    public static Context getAppContext() {
        return appContext;
    }

    @NonNull
    public static Handler getMainHandler() {
        return mainHandler;
    }

    @NonNull
    public static SharedPreferences getPrefs(@NonNull Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
