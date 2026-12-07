plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.hospital.agent.core"
    compileSdk = 34

    defaultConfig {
        minSdk = 23
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }
}

dependencies {
    // androidx.core 1.8.0+ 要求宿主 compileSdk >= 32，1.12.0 要求 >= 34。
    // 1.7.0 兼容 compileSdk 31（主项目版本），本模块用到的 API 全部存在于该版本。
    implementation("androidx.core:core-ktx:1.7.0")

    // NanoHTTPD - 轻量级HTTP服务器 + WebSocket服务端
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("org.nanohttpd:nanohttpd-websocket:2.3.1")

    // WebSocket客户端（连接中央服务器）
    implementation("org.java-websocket:Java-WebSocket:1.5.6")

    // Gson - JSON解析
    implementation("com.google.code.gson:gson:2.10.1")

    // Kotlin协程
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // 说明：不引入 androidx.lifecycle 2.7.0 —— 它要求宿主 compileSdk >= 34，
    // 且本模块源码零使用（Service 用的系统原生 Service，协程 scope 自建）。
    // 主项目 compileSdk 31 时，引入它会直接触发 AAR metadata 校验错误。
}
