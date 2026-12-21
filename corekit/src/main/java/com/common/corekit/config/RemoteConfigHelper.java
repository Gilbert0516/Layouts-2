package com.common.corekit.config;

import com.common.corekit.report.FirebaseManager;
import com.google.firebase.remoteconfig.FirebaseRemoteConfig;
import com.google.firebase.remoteconfig.FirebaseRemoteConfigValue;

import androidx.annotation.NonNull;

/**
 * Remote Config 取值薄包装：未初始化/取值异常时返回调用方给定的默认值。
 * <p>
 * 注意 SDK 对未配置的 key 不抛异常而是返回 STATIC 源的零值（false/0/""），
 * 所以必须按 {@link FirebaseRemoteConfigValue#getSource()} 判断：仅当线上或
 * 默认 XML（宿主 assets/remote_config_defaults.xml）配置过该 key 才取 SDK 值，
 * 否则回退调用方默认值。
 */
public class RemoteConfigHelper {

    public static long getLong(@NonNull String key, long defaultValue) {
        if (!com.common.corekit.CoreKit.isFirebaseAvailable()) return defaultValue;
        try {
            FirebaseRemoteConfigValue value = FirebaseManager.RemoteConfigBuilder.getValue(key);
            if (value.getSource() == FirebaseRemoteConfig.VALUE_SOURCE_STATIC) return defaultValue;
            return value.asLong();
        } catch (Exception e) {
            e.printStackTrace();
        }
        return defaultValue;
    }

    public static String getString(@NonNull String key, String defaultValue) {
        if (!com.common.corekit.CoreKit.isFirebaseAvailable()) return defaultValue;
        try {
            String value = FirebaseManager.RemoteConfigBuilder.getValue(key).asString();
            if (value != null && !value.isEmpty()) return value;
        } catch (Exception e) {
            e.printStackTrace();
        }
        return defaultValue;
    }

    public static boolean getBoolean(@NonNull String key, boolean defaultValue) {
        if (!com.common.corekit.CoreKit.isFirebaseAvailable()) return defaultValue;
        try {
            FirebaseRemoteConfigValue value = FirebaseManager.RemoteConfigBuilder.getValue(key);
            if (value.getSource() == FirebaseRemoteConfig.VALUE_SOURCE_STATIC) return defaultValue;
            return value.asBoolean();
        } catch (Exception e) {
            e.printStackTrace();
        }
        return defaultValue;
    }
}
