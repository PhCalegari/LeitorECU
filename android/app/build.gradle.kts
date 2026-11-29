plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "br.leitorecu"
    compileSdk = 34

    defaultConfig {
        applicationId = "br.leitorecu"
        minSdk = 23
        targetSdk = 34
        versionCode = 26   // 1.19 de novo (volta de antes do Logan); acima do 25 para instalar por cima
        versionName = "1.19"
    }
    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
