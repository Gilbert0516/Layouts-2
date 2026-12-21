# JNI 契約：native 以 FindClass / GetMethodID 反射呼叫這些類別與方法，R8 不得改名或移除。
-keep class com.dylan.remotepad.core.session.jni.** { *; }
