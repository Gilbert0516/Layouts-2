# R8 規則（04 §5.7，依 android-r8-obfuscation skill）。
#
# 已由別處覆蓋、這裡不重複：
# - JNI 契約類別與回呼（core/session/consumer-rules.pro：native 以 FindClass / GetMethodID 反射）
# - Manifest 元件、enum values()、native 方法（AGP 內建規則）
# - Room、Hilt、Compose、Firebase、Play Billing、kotlinx.serialization（各自 aar 的 consumer rules）
#
# 不寫 SourceFile/LineNumberTable：R8 8.x 會自己輸出壓縮行號並以 r8-map-id 對應 mapping.txt。

# 註解（androidx @Keep、Hilt、Room）、內部類關係、泛型簽名（kotlinx.serialization 的 KSerializer 泛型）、異常表
-keepattributes *Annotation*,InnerClasses,EnclosingMethod,Signature,Exceptions

# corekit 以 DocumentBuilderFactory 解析 assets/remote_config_defaults.xml，走 JDK 內建 XML，不需 keep。
