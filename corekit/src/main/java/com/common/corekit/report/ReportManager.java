package com.common.corekit.report;

import android.content.Context;
import android.os.Bundle;

import com.google.firebase.analytics.FirebaseAnalytics;

import java.util.HashMap;
import java.util.Map;

/**
 * author:davidinchina on 2018/8/21 10:24
 * email:davicdinchina@gmail.com
 * version:1.0.0
 * des:
 */
public class ReportManager {
    private final static String TAG = "ReportManager";
    public final static String EXTRA_ENTRY_POINT = "entry_point";
    private static FirebaseAnalytics mFirebaseAnalytics;
    private static Context mContext;

    public static void init(Context appContext) {
        mContext = appContext;
        mFirebaseAnalytics = FirebaseAnalytics.getInstance(appContext.getApplicationContext());
    }

    // 使用者在設定頁關閉統計後為 false（04 §5.4）；init 前或 Firebase 不可用時也不送
    private static volatile boolean enabled = true;

    public static void setEnabled(boolean value) {
        enabled = value;
        if (mFirebaseAnalytics != null) {
            mFirebaseAnalytics.setAnalyticsCollectionEnabled(value);
        }
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static void reportEvent(String event) {
        if (mFirebaseAnalytics == null || !enabled) return;
        mFirebaseAnalytics.logEvent(event, null);
    }

    public static void reportEvent(String event, String value) {
        if (mFirebaseAnalytics == null || !enabled) return;
        Bundle params = new Bundle();
        params.putString(EXTRA_ENTRY_POINT, value);
        mFirebaseAnalytics.logEvent(event, params);
    }
}