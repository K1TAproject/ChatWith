import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    androidLibrary {
        namespace = "com.k1taproject.chatwith.shared"
        compileSdk = 35
        minSdk = 26
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    jvm { compilerOptions.jvmTarget.set(JvmTarget.JVM_17) }
    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        for (target in listOf(androidMain.get(), jvmMain.get())) {
            target.kotlin.srcDir("src/jvmAndroidMain/kotlin")
            target.dependencies {
                api("com.squareup.okhttp3:okhttp:4.12.0")
                implementation("com.google.code.gson:gson:2.13.2")
            }
        }
        androidMain.dependencies { implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0@aar") }
        jvmMain.dependencies {
            api("org.json:json:20240303")
            // Later ORT DLLs require newer MSVC libraries than the packaged Windows JDK includes.
            implementation("com.microsoft.onnxruntime:onnxruntime:1.20.0")
        }
        jvmTest.dependencies {
            implementation("junit:junit:4.13.2")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
        }
    }
}
