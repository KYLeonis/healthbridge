plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.parcelize") version "2.2.21"
}

android {
    namespace = "local.healthbridge"
    compileSdk = 36

    defaultConfig {
        applicationId = "local.healthbridge"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

val samsungSdk = layout.projectDirectory.file("libs/samsung-health-data-api-1.1.0.aar")
tasks.named("preBuild") {
    doFirst {
        check(samsungSdk.asFile.isFile) {
            "Place the official Samsung Health Data SDK v1.1.0 AAR at app/libs/samsung-health-data-api-1.1.0.aar. See README.md."
        }
    }
}

dependencies {
    implementation(files(samsungSdk))
    implementation("com.google.code.gson:gson:2.13.2")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("androidx.work:work-runtime-ktx:2.11.2")
}
