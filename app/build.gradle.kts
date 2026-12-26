// MQTT transport uses Eclipse Paho Java (no additional Android service).
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
val kioskVersion = java.util.Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }
android {
    namespace = "com.officepanel.kiosk"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.officepanel.kiosk"
        minSdk = 28
        targetSdk = 36
        versionCode = kioskVersion.getProperty("versionCode").toInt()
        versionName = kioskVersion.getProperty("versionName")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildTypes { release { isMinifyEnabled = false } }
}
dependencies { implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5") }
