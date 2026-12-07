# agentcore consumer rules — 合并到宿主 App 的混淆规则

# 保留Kotlin元数据
-keep class kotlin.Metadata { *; }
-keepattributes RuntimeVisibleAnnotations
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes Exceptions

# 保留网络相关类
-keep class fi.iki.elonen.** { *; }
-keep class org.java_websocket.** { *; }
-dontwarn fi.iki.elonen.**
-dontwarn org.java_websocket.**

# 保留Gson序列化相关
-keep class com.google.gson.** { *; }
-keep class com.hospital.agent.api.** { *; }
-keep class com.hospital.agent.utils.** { *; }

# 保留服务类（避免AccessibilityService等被混淆后系统找不到）
-keep class com.hospital.agent.service.RemoteControlService { *; }
-keep class com.hospital.agent.service.MonitorAgentService { *; }
-keep class com.hospital.agent.AgentManager { *; }

# 保留系统服务基类
-keep public class * extends android.app.Service
-keep public class * extends android.accessibilityservice.AccessibilityService
