import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 版本号规范：主.次.补丁；versionCode = 主*10000 + 次*100 + 补丁（1.0.0 → 10000），只增不减。
val verMajor = 2
val verMinor = 3
val verPatch = 1

// 正式签名：从环境变量（CI）或根目录 keystore.properties（本地，已 .gitignore）读取。
// 两处都没有时 release 产出未签名 APK（CI 的 PR 构建、没有密钥的贡献者）；密钥永远不进仓库。
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(env: String, key: String): String? =
    System.getenv(env)?.takeIf { it.isNotBlank() } ?: keystoreProps.getProperty(key)?.takeIf { it.isNotBlank() }
val releaseStoreFile = signingValue("PDD_KEYSTORE_FILE", "storeFile")?.let { rootProject.file(it).takeIf { f -> f.exists() } ?: file(it) }
val hasReleaseKey = releaseStoreFile?.exists() == true &&
    signingValue("PDD_KEYSTORE_PASSWORD", "storePassword") != null &&
    signingValue("PDD_KEY_ALIAS", "keyAlias") != null

android {
    namespace = "com.pddhelper.autoswipe"
    compileSdk = 37 // 最新依赖库要求 >= 37；targetSdk 仍固定为 35

    defaultConfig {
        applicationId = "com.pddhelper.autoswipe"
        minSdk = 26
        targetSdk = 35
        versionCode = verMajor * 10000 + verMinor * 100 + verPatch
        versionName = "$verMajor.$verMinor.$verPatch"

        // 第 12 轮：OCR 原生库每个 ABI 约 7～12 MB。只打包真机用的 ARM 两种（x86/x86_64 只有模拟器用）；
        // 其他 ABI 的设备上 OCR 初始化失败 → 视觉能力显示"不可用"，其余功能不受影响
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = signingValue("PDD_KEYSTORE_PASSWORD", "storePassword")
                keyAlias = signingValue("PDD_KEY_ALIAS", "keyAlias")
                keyPassword = signingValue("PDD_KEY_PASSWORD", "keyPassword") ?: signingValue("PDD_KEYSTORE_PASSWORD", "storePassword")
                // v2 + v3：Android 7+ 的完整性校验与密钥轮换；minSdk 26，不需要 v1
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            // R8 混淆与资源压缩；有密钥时自动签名（见上）
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
        }
    }

    // 不在 APK 里嵌入依赖元数据签名块：产物可复现，也少一个安装器不认识的块
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // DataStore：第 1 轮暂不使用，第 2/5 轮保存参数时再接入
    implementation("androidx.datastore:datastore-preferences:1.2.1")
    // 第 7 轮：规则文件解析。只用 JsonElement 树（手工遍历、带字段路径的校验），不用序列化编译器插件与反射，R8 无需额外规则
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    // 第 12 轮：离线中文 OCR（ML Kit 内置模型版本：模型随 APK 打包，不下载、不依赖 Google Play 服务）。
    // 它的传递依赖（datatransport 遥测）会声明 INTERNET / ACCESS_NETWORK_STATE，已在清单里用 tools:node="remove" 去掉
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}
