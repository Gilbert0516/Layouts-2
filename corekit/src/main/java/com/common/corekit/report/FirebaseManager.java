package com.common.corekit.report;


import android.app.Activity;
import android.content.Context;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Looper;
import android.util.Log;

import com.google.firebase.analytics.FirebaseAnalytics;
import com.google.firebase.remoteconfig.FirebaseRemoteConfig;
import com.google.firebase.remoteconfig.FirebaseRemoteConfigFetchThrottledException;
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings;
import com.google.firebase.remoteconfig.FirebaseRemoteConfigValue;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;



/**
 * author:davidinchina on 2018/8/21 09:38
 * email:davicdinchina@gmail.com
 * version:1.0.0
 * des:
 */
public class FirebaseManager {

    private static final String TAG = FirebaseManager.class.getSimpleName();


    /**
     * You can enable verbose logging with a series of adb commands:
     *
     * adb shell setprop log.tag.FA VERBOSE
     * adb shell setprop log.tag.FA-SVC VERBOSE
     * adb logcat -v time -s FA FA-SVC
     */
    public static class AnalyticsBuilder {
        private static FirebaseAnalytics mFirebaseAnalytics;
        private static boolean isInited;
        private static final boolean DEBUG = true;

        public static void createAnalytics(Context context) {
            if (mFirebaseAnalytics == null) {
                // [START shared_app_measurement]
                // Obtain the FirebaseAnalytics instance.
                mFirebaseAnalytics = FirebaseAnalytics.getInstance(context);
                // [END shared_app_measurement]
                Log.i(TAG, "Obtain the Analytics instance: " + mFirebaseAnalytics);

                isInited = true;
            }
        }

        public static void setUserProperty(@NonNull String key, @NonNull String value) {
            if (DEBUG) {
                Log.d(TAG, "call setUserProperty(): key=" + key + ", value=" + value);
            }
            if (!isInited) {
                throw new IllegalStateException("You must call createAnalytics method first!");
            }
            mFirebaseAnalytics.setUserProperty(key, value);
        }

        public static void logEvent(@NonNull String key, @NonNull Bundle value) {
            if (DEBUG) {
                Log.d(TAG, "call logEvent(): key=" + key + ", value=" + value);
            }
            if (!isInited) {
                throw new IllegalStateException("You must call createAnalytics method first!");
            }
            mFirebaseAnalytics.logEvent(key, value);
        }

        public static void setCurrentScreen(Activity activity, String screenName) {
            if (DEBUG) {
                Log.d(TAG, "call setCurrentScreen(): screenName=" + screenName);
            }
            if (!isInited) {
                throw new IllegalStateException("You must call createAnalytics method first!");
            }
            mFirebaseAnalytics.setCurrentScreen(activity, screenName, null /* class override */);
        }

        public static void setAnalyticsCollectionEnabled(boolean enabled) {
            if (DEBUG) {
                Log.d(TAG, "call setAnalyticsCollectionEnabled(): enabled=" + enabled);
            }
            if (!isInited) {
                throw new IllegalStateException("You must call createAnalytics method first!");
            }
            mFirebaseAnalytics.setAnalyticsCollectionEnabled(enabled);
        }
    }

    public static class RemoteConfigBuilder {
        private static FirebaseRemoteConfig mFirebaseRemoteConfig;
        private static boolean isInited;
        private static final boolean DEBUG = true;
        private static final long CACHE_EXP = 3600;

        public static void createRemoteConfig(Context mContext) {
            if (mFirebaseRemoteConfig == null) {
                // Get Remote Config instance.
                // [START get_remote_config_instance]
                mFirebaseRemoteConfig = FirebaseRemoteConfig.getInstance();
                // [END get_remote_config_instance]

                // Create a Remote Config Setting to enable developer mode, which you can use to increase
                // the number of fetches available per hour during development. See Best Practices in the
                // README for more information.
                // [START enable_dev_mode]
                FirebaseRemoteConfigSettings configSettings = new FirebaseRemoteConfigSettings.Builder()
                        .setMinimumFetchIntervalInSeconds(CACHE_EXP)
                        .build();
                mFirebaseRemoteConfig.setConfigSettingsAsync(configSettings);
                // [END enable_dev_mode]

                // Set default Remote Config parameter values. An app uses the in-app default values, and
                // when you need to adjust those defaults, you set an updated value for only the values you
                // want to change in the Firebase console. See Best Practices in the README for more
                // information.
                // [START set_default_values]
                mFirebaseRemoteConfig.setDefaultsAsync(logXmlData(mContext, "remote_config_defaults.xml"));
                // [END set_default_values]
                Log.i(TAG, "Obtain the Remote Config instance: " + mFirebaseRemoteConfig);

                isInited = true;
            }
        }
        static Map<String, Object> logXmlData(Context mContext, String xmlData) {
            Map<String, Object> result = new HashMap<>();
            try {
                InputStream stream = mContext.getAssets().open(xmlData);
                DocumentBuilderFactory builderFactory = DocumentBuilderFactory.newInstance();
                DocumentBuilder builder = builderFactory.newDocumentBuilder();
                Document document = builder.parse(stream);
                Element element = document.getDocumentElement();
                NodeList list = element.getElementsByTagName("entry");
                for (int i = 0; i < list.getLength(); i++) {
                    Element language = (Element) list.item(i);
                    String key = language.getElementsByTagName("key").item(0).getTextContent();
                    String value = language.getElementsByTagName("value").item(0).getTextContent();
                    if (null != key && !"".equals(key) && null != value && !"".equals(value)) {
                        result.put(key, value);
                    }
                }
            } catch (java.io.FileNotFoundException e) {
                // 沒有預設值檔：後台沒配的 key 會讀到零值（false/0/""），不是呼叫方傳的 default。
                // 這裡要吵一聲，否則「開關預設開卻沒開」這種問題只會在真機上默默發生
                Log.w(TAG, "remote config defaults missing: assets/" + xmlData
                        + " — keys not configured online will read as zero values");
            } catch (Exception e) {
                Log.w(TAG, "remote config defaults parse failed: " + xmlData, e);
            }
            Log.i(TAG, "remote config defaults loaded: " + result.size() + " keys");
            return result;
        }

        public static void fetch(@NonNull final OnFetchListener listener) {
            if (!isInited) {
                throw new IllegalStateException("You must call createRemoteConfig method first!");
            }

            mFirebaseRemoteConfig.fetchAndActivate()
                    .addOnCompleteListener(task -> {
                        boolean activateFetched = false;
                        if (task.isSuccessful()) {
                            // After config data is successfully fetched, it must be activated before newly fetched
                            // values are returned.
                            activateFetched = task.getResult();
                            if (DEBUG) {
                                Log.d(TAG, "[FirebaseRemoteConfig] call onComplete(): activateFetched=" + activateFetched);
                            }
                        } else {
                            Exception e = task.getException();
                            Log.e(TAG, "task error message: ", e);
                            if (e instanceof FirebaseRemoteConfigFetchThrottledException) {
                                long currentTimeMillis = System.currentTimeMillis();
                                long throttleEndTimeMillis = ((FirebaseRemoteConfigFetchThrottledException) task.getException()).getThrottleEndTimeMillis();
                                long throttledInterval = (throttleEndTimeMillis - currentTimeMillis) / 1000;
                                Log.w(TAG, "WTF!!! You must fetch data after " + throttledInterval + "s.");
                            }
                        }
                        listener.onFetchComplete(activateFetched);
                    });
        }

        public static FirebaseRemoteConfigValue getValue(@NonNull String key) {
            if (!isInited) {
                throw new IllegalStateException("You must call init method first!");
            }
            return mFirebaseRemoteConfig.getValue(key);
        }

        /**
         * 同步拉取数据，需要在子线程调用
         *
         * @param key
         * @return {@link FirebaseRemoteConfigValue}
         */
        private synchronized static FirebaseRemoteConfigValue fetchParamsSync(@NonNull final String key) throws Exception {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                throw new RuntimeException("Can not run on main thread.");
            }

            final CountDownLatch latch = new CountDownLatch(1);

            mFirebaseRemoteConfig.fetchAndActivate()
                    .addOnCompleteListener(task -> {
                        boolean activateFetched = false;

                        if (task.isSuccessful()) {
                            // After config data is successfully fetched, it must be activated before newly fetched
                            // values are returned.
                            activateFetched = task.getResult();
                        }
                        if (DEBUG) {
                            Log.d(TAG, "[FirebaseRemoteConfig] call onComplete(): activateFetched=" + activateFetched);
                        }
                        latch.countDown();
                    });

            latch.await(15, TimeUnit.SECONDS);

            return mFirebaseRemoteConfig.getValue(key);
        }

        /**
         * 异步拉取数据
         *
         * @param key
         */
        public synchronized static void fetchParams(@NonNull final String key, @NonNull final OnFetchCompleteListener listener) {
            if (!isInited) {
                throw new IllegalStateException("You must call createRemoteConfig method first!");
            }

            new AsyncTask<String, Void, FirebaseRemoteConfigValue>() {
                @Override
                protected void onPreExecute() {
                    if (DEBUG) {
                        Log.d(TAG, "call onPrepareFetch()");
                    }
                    listener.onPrepareFetch();
                }

                @Override
                protected FirebaseRemoteConfigValue doInBackground(@NonNull String... params) {
                    try {
                        return fetchParamsSync(params[0]);
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                    return null;
                }

                @Override
                protected void onPostExecute(FirebaseRemoteConfigValue param) {
                    if (DEBUG) {
                        Log.d(TAG, "call onComplete(): " + param);
                    }
                    listener.onComplete(param);
                }
            }.execute(key);
        }
    }

    public interface OnFetchListener {
        @MainThread
        void onFetchComplete(boolean activateFetched);
    }

    public abstract static class OnFetchCompleteListener {
        @MainThread
        protected void onPrepareFetch() {
        }

        @MainThread
        protected abstract void onComplete(FirebaseRemoteConfigValue value);
    }

    public static class FirebaseAnalyticsParam extends FirebaseAnalytics.Param {
    }

    public static class FirebaseAnalyticsEvent extends FirebaseAnalytics.Event {
    }
}

