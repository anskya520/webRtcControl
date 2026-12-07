# ProGuard rules for Hospital Device Agent (宿主 App)
# 核心功能混淆规则已移至 agentcore/consumer-rules.pro（自动合并）

# 保留Kotlin元数据
-keep class kotlin.Metadata { *; }
-keepattributes RuntimeVisibleAnnotations

# 保留宿主自身类
-keep class com.hospital.agent.MainActivity { *; }
-keep class com.hospital.agent.MonitorApplication { *; }

# 保留Activity和Application
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Application
