plugins { id("com.android.application") }
android { namespace = "it.drive.app"; compileSdk = 37
 defaultConfig { applicationId = "it.drive.app"; minSdk = 31; targetSdk = 35; versionCode = System.getenv("SAMDRIVE_VERSION_CODE")?.toIntOrNull() ?: 1; versionName = "1.0.0" }
 signingConfigs {
    if (System.getenv("KEYSTORE_PASSWORD") != null) {
        create("permanent") {
            storeFile = rootProject.file("samdrive.jks")
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
            storeType = "JKS"
        }
    }
 }
 buildTypes {
    getByName("debug") {
        signingConfigs.findByName("permanent")?.let { signingConfig = it }
    }
    getByName("release") {
        signingConfigs.findByName("permanent")?.let { signingConfig = it }
        isDebuggable = false
        // Keep SESL reflection and resources intact for the first personal release.
        isMinifyEnabled = false
        isShrinkResources = false
    }
 }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")
    implementation("sesl.androidx.core:core:1.19.0+1.0.29-sesl9+rev6")
    implementation("sesl.androidx.appcompat:appcompat:1.8.0+1.0.38-sesl9+rev8")
    implementation("sesl.androidx.fragment:fragment:1.9.0+1.0.6-sesl9+rev2")
    implementation("sesl.androidx.recyclerview:recyclerview:1.4.0+1.0.25-sesl9+rev7")
    implementation("sesl.com.google.android.material:material:1.14.0+1.0.47-sesl9+rev14")
}
configurations.implementation {
    listOf("core", "customview", "coordinatorlayout", "drawerlayout", "viewpager2", "viewpager", "appcompat", "fragment", "preference", "recyclerview", "slidingpanelayout", "swiperefreshlayout").forEach {
        exclude(group = "androidx.$it", module = it)
    }
    exclude(group = "androidx.core", module = "core-ktx")
    exclude(group = "androidx.fragment", module = "fragment-ktx")
    exclude(group = "com.google.android.material", module = "material")
}


// Resolve exact versions, including transitives, for the security inventory.
tasks.register("securityDependencyInventory") {
    doLast {
        val configuration = configurations.getByName("releaseRuntimeClasspath")
        val components = configuration.incoming.resolutionResult.allComponents
        components.mapNotNull { it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier }
            .map { it.group + ":" + it.module + ":" + it.version }
            .distinct().sorted().forEach { println("SAMDRIVE_DEP=" + it) }
        val unresolved = configuration.incoming.resolutionResult.allDependencies
            .filterIsInstance<org.gradle.api.artifacts.result.UnresolvedDependencyResult>()
        check(unresolved.isEmpty()) { "Unresolved dependencies: security inventory incomplete" }
    }
}
