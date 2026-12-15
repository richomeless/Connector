plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val connectorBase = (project.findProperty("connectorBase") as String?) ?: "1.7"
val buildNumber = (project.findProperty("buildNumber") as String?)?.toIntOrNull() ?: 1

android {
    namespace = "com.richomeless.connector"
    compileSdk = 35

    buildFeatures { aidl = true }

    defaultConfig {
        applicationId = "com.richomeless.connector"
        minSdk = 31
        targetSdk = 35
        versionCode = 1000 + buildNumber
        versionName = "$connectorBase.$buildNumber"
    }

    signingConfigs {
        create("fixed") {
            storeFile = file("../signing/connector.jks")
            storePassword = "connector123"
            keyAlias = "connector"
            keyPassword = "connector123"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
