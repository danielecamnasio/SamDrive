plugins { id("com.android.application") }
android { namespace = "it.drive.app"; compileSdk = 37
 defaultConfig { applicationId = "it.drive.app"; minSdk = 31; targetSdk = 35; versionCode = 1; versionName = "0.1.0" }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
