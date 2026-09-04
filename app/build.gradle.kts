plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.android.watermarkdemo"
    compileSdk {
        version = release(36)
    }

    // RMBG JNI 用该 NDK 编译
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.android.watermarkdemo"
        minSdk = 35
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // RMBG 抠图模型只编译 arm64-v8a（与源工程一致，模型也只量过这一个 ABI）
        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                // rmbg_engine_jni.cpp 用了 ONNX Runtime C++ API，需要 c++_shared STL
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    packaging {
        jniLibs {
            // ONNX Runtime AAR 自带 libonnxruntime.so，使用 legacy packaging 以便与 CMake 编译产物正确合并
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
}

dependencies {
    // Compose BOM
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)

    // Compose
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // Activity Compose
    implementation(libs.androidx.activity.compose)

    // Lifecycle
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    // 协程（RmbgSegmenter.segment 是 suspend）
    implementation(libs.kotlinx.coroutines.android)

    // ExifInterface（DSL 引擎写入拍摄参数到 JPEG EXIF）
    implementation(libs.androidx.exifinterface)

    // ONNX Runtime（提供 libonnxruntime.so 给 rmbg_engine JNI 链接；
    // C++ 头文件需单独下载放到 app/src/main/cpp/onnxruntime/include/）
    implementation(libs.onnxruntime.android)

    // Core
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)

    // Test
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
