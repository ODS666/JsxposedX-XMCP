import java.util.Properties


plugins {
    id("com.android.application")
    id("kotlin-android")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

repositories {
    google()
    mavenCentral()
    maven("https://api.xposed.info/")
    maven("https://jitpack.io")
}
val keystoreProperties = Properties()
val keystorePropertiesFile = rootProject.file("key.properties")
val hasKeystoreProperties = keystorePropertiesFile.exists()

if (hasKeystoreProperties) {
    keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }
}
android {
    namespace = "com.jsxposed.x"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = JavaVersion.VERSION_17.toString()
    }

    flavorDimensions += "xposedApi"

    productFlavors {
        create("api100") {
            dimension = "xposedApi"
        }
        create("api101") {
            dimension = "xposedApi"
        }
    }

    sourceSets {
        getByName("main") {
            java.srcDirs("src/main/java", "src/main/kotlin")
        }
        maybeCreate("api100").java.srcDirs("src/api100/java", "src/api100/kotlin")
        maybeCreate("api101").java.srcDirs("src/api101/java", "src/api101/kotlin")
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    defaultConfig {
        // TODO: Specify your own unique Application ID (https://developer.android.com/studio/build/application-id.html).
        applicationId = "com.jsxposed.xmcp"
        // You can update the following values to match your application needs.
        // For more information, see: https://flutter.dev/to/review-gradle-config.
        minSdk = flutter.minSdkVersion
        targetSdk = flutter.targetSdkVersion
        versionCode = flutter.versionCode
        versionName = flutter.versionName

        // 原生依赖走环境变量注入，避免把绝对路径写死进仓库：
        //   CAPSTONE_LIB_DIR  预编译 capstone（优先，省 6~7 分钟）
        //   CAPSTONE_SOURCE_DIR  源码目录（次选）
        // 都没有时 CMakeLists 回退到 FetchContent。
        val capstoneLib = providers.environmentVariable("CAPSTONE_LIB_DIR").orNull
        val capstoneSrc = providers.environmentVariable("CAPSTONE_SOURCE_DIR").orNull
        externalNativeBuild {
            cmake {
                if (!capstoneLib.isNullOrBlank() && file(capstoneLib).exists()) {
                    arguments += "-DCAPSTONE_LIB_DIR=$capstoneLib"
                } else if (!capstoneSrc.isNullOrBlank() && file(capstoneSrc).exists()) {
                    arguments += "-DCAPSTONE_SOURCE_DIR=$capstoneSrc"
                }
            }
        }

        ndk {
            // 只出真机 ABI；x86/x86_64 仅模拟器用，白占一倍编译时间与包体
            abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a"))
        }
    }

    signingConfigs {
        if (hasKeystoreProperties) {
            create("release") {
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keystoreProperties["keyPassword"] as String
                storeFile = rootProject.file(keystoreProperties["storeFile"] as String)
                storePassword = keystoreProperties["storePassword"] as String
            }
        }
    }

    buildTypes {
        release {
            if (hasKeystoreProperties) {
                signingConfig = signingConfigs.getByName("release")
            }

            // proguard-rules 里已经 -keep class com.jsxposed.x.** { *; }，
            // 也就是说混淆只作用于三方库，收益极低；而 R8 全量优化在 CI 上要 2~4 分钟。
            // 这里只保留资源收缩（去掉无用资源），不做代码混淆。
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // CI 上不需要 lint（产物不参与发布审核），单独跑更慢
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    // 构建产物里不需要 debug 符号表以外的额外元数据
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    packagingOptions {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += listOf(
                "baksmali.properties",
                "baksmali.properties/**",
                "META-INF/*.version",
            )
        }
    }
}

afterEvaluate {
    if (tasks.findByName("assembleDebug") == null) {
        tasks.register("assembleDebug") {
            group = "build"
            description = "Assembles the default debug variant (api100Debug)."
            dependsOn("assembleApi100Debug")
        }
    }

    if (tasks.findByName("installDebug") == null) {
        tasks.register("installDebug") {
            group = "install"
            description = "Installs the default debug variant (api100Debug)."
            dependsOn("installApi100Debug")
        }
    }
}

dependencies {
    compileOnly(files("src/lib/XposedBridgeAPI-89.jar"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.google.code.gson:gson:2.13.2")
    implementation("com.github.suzhelan:XpHelper:2.7") {
        exclude(group = "com.alibaba.fastjson2", module = "fastjson2")
    }

    // WebSocket server for desktop bridge
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.nanohttpd:nanohttpd-websocket:2.3.1")

    // Pure QuickJS Wrapper for Android
    implementation("wang.harlon.quickjs:wrapper-android:3.2.0")

    // DEX decompilation
    implementation("io.github.skylot:jadx-core:1.5.1") { isTransitive = true }
    implementation("io.github.skylot:jadx-dex-input:1.5.1") { isTransitive = true }
    implementation("org.smali:baksmali:2.5.2")
    implementation("org.smali:dexlib2:2.5.2")
    add("api100CompileOnly", project(":libxposed:api"))
    add("api101CompileOnly", "io.github.libxposed:api:101.0.1")
    implementation(project(":libxposed:service"))
}

flutter {
    source = "../.."
}
