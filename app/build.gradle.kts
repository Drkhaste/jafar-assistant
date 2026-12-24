plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "ir.sitophil.jafar"
    compileSdk = 35
    defaultConfig { applicationId = "ir.sitophil.jafar"; minSdk = 26; targetSdk = 35; versionCode = 3; versionName = "0.3" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
