plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Versão: `appVersion` em gradle.properties. Build estável (tag vX.Y.Z no CI) leva só o número;
// os demais levam "-teste.N", em que N é o número do build (docs/build-e-ci.md).
val appVersion: String = providers.gradleProperty("appVersion").get()
val buildNumber: String? = System.getenv("GITHUB_RUN_NUMBER")
val stableBuild: Boolean = System.getenv("ROTA_OBD_STABLE") == "true"

android {
    namespace = "co.rotalabs.obd"
    compileSdk = 35

    defaultConfig {
        applicationId = "co.rotalabs.obd"
        minSdk = 26
        targetSdk = 34
        versionCode = (buildNumber?.toIntOrNull() ?: 1)
        versionName = if (stableBuild) appVersion else "$appVersion-teste.${buildNumber ?: "0"}"
    }

    signingConfigs {
        getByName("debug") {
            // No CI a chave vem de um segredo (docs/build-e-ci.md). Precisa ser explícita: o AGP não pegava
            // ~/.android/debug.keystore no runner, e cada build saía com uma chave nova.
            // KEYSTORE_* é uma chave própria, se um dia existir; sem ela, vale a chave de depuração fixa.
            val own = System.getenv("KEYSTORE_PATH")?.let { file(it) }?.takeIf { it.exists() }
            val fixed = System.getenv("DEBUG_KEYSTORE_PATH")?.let { file(it) }?.takeIf { it.exists() }
            if (own != null) {
                storeFile = own
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            } else if (fixed != null) {
                storeFile = fixed
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Mesma chave do build de teste: o Android só atualiza por cima com a mesma assinatura.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
}
