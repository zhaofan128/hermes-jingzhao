import java.io.BufferedInputStream
import java.net.URL

plugins {
    id("com.android.application")
}

val sherpaVersion = "1.12.34"
val sherpaAarUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/sherpa-onnx-$sherpaVersion.aar"
val sherpaAarFile = layout.buildDirectory.file("libs/sherpa-onnx-$sherpaVersion.aar").get().asFile

// 在依赖解析前自动获取 sherpa-onnx AAR（46MB，不入库，保证仓库可复现构建）
if (!sherpaAarFile.exists() || sherpaAarFile.length() < 10L * 1024 * 1024) {
    sherpaAarFile.parentFile.mkdirs()
    URL(sherpaAarUrl).openStream().use { inp ->
        BufferedInputStream(inp).use { bin ->
            sherpaAarFile.outputStream().use { out -> bin.copyTo(out) }
        }
    }
}

android {
    namespace = "com.zhaofan.hermes"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.zhaofan.hermes"
        minSdk = 26
        targetSdk = 34
        versionCode = 29
        versionName = "2.9.0"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("AndroidManifest.xml")
            java.srcDirs("src")
            res.srcDirs("res")
            assets.srcDirs("assets")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    // 语音模型资产不二次压缩：减小 APK 体积并加快首次解压到内部存储
    androidResources {
        noCompress += listOf("onnx", "bbpe", "fst")
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(files(sherpaAarFile))
    // OfflineTts.java 使用 kotlin.jvm.functions.Function1 回调接口
    implementation("org.jetbrains.kotlin:kotlin-stdlib:1.9.24")
}
