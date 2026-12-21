plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// 要建的 ABI 清單來自 gradle.properties 的 nativeAbis（可用 -PnativeAbis=arm64-v8a 覆寫只建一個）
val nativeAbis: List<String> =
    (project.findProperty("nativeAbis") as String? ?: "arm64-v8a,armeabi-v7a,x86_64")
        .split(",").map { it.trim() }.filter { it.isNotEmpty() }

android {
    namespace = "com.dylan.remotepad.core.session"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")

        externalNativeBuild {
            cmake {
                // 只建我們的 JNI 目標；chiaki-ng 自帶的 android/app 目標（chiaki-jni）不建
                targets += "remotepad-jni"
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DANDROID_PLATFORM=android-${libs.versions.minSdk.get()}",
                )
            }
        }
        ndk {
            abiFilters += nativeAbis
        }
    }

    externalNativeBuild {
        cmake {
            // native/ 是整個原生層（chiaki-ng 子模組、第三方、JNI）的根；由本模組驅動建置
            path = file("../../native/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
    }

    buildFeatures {
        // Oboe prefab（find_package(oboe CONFIG)）
        prefab = true
    }

    packaging {
        jniLibs {
            // .so 不壓縮，AGP 才會做 16KB 頁對齊的 zipalign
            useLegacyPackaging = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
}

dependencies {
    // 04 §2.1：core-session 讀 core-data 的金鑰與 Pro 快取；corekit 在 M1 第 5 週接入
    implementation(project(":core:data"))
    // 04 §2.2 規則 4：Pro 狀態唯一來源是 corekit 的 ProManager，core-session 讀它做硬約束
    implementation(project(":corekit"))
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.google.oboe)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
}
