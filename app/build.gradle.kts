import java.util.Properties
plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
  alias(libs.plugins.kotlin.kapt)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.moshix)
}

// Optional public-facing About details are supplied locally or by CI; never commit personal contacts.
val tanweerAboutProperties = Properties().apply {
    val localConfig = rootProject.file("local.properties")
    if (localConfig.isFile) localConfig.inputStream().use { input -> this.load(input) }
}
fun tanweerAboutValue(environmentKey: String, propertyKey: String): String =
    System.getenv(environmentKey)?.trim()?.takeIf { it.isNotEmpty() }
        ?: tanweerAboutProperties.getProperty(propertyKey)?.trim().orEmpty()
fun tanweerBuildConfigString(value: String): String =
    "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""

moshi {
  applyMoshiDependency.set(false)
}

kotlin {
  compilerOptions {
    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
  }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KaptGenerateStubs>().configureEach {
  compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
}

android {
  namespace = "com.magd.tanweer"
  compileSdk = 36

  defaultConfig {
    applicationId = "com.magd.tanweer"
    minSdk = 23
    targetSdk = 36
    versionCode = 120
    versionName = "1.2.0"
    buildConfigField("String", "ABOUT_DEVELOPER_NAME", tanweerBuildConfigString(tanweerAboutValue("TANWEER_ABOUT_DEVELOPER_NAME", "tanweer.about.developerName")))
    buildConfigField("String", "ABOUT_SUPPORT_EMAIL", tanweerBuildConfigString(tanweerAboutValue("TANWEER_ABOUT_SUPPORT_EMAIL", "tanweer.about.supportEmail")))
    buildConfigField("String", "ABOUT_SUPPORT_PHONE", tanweerBuildConfigString(tanweerAboutValue("TANWEER_ABOUT_SUPPORT_PHONE", "tanweer.about.supportPhone")))

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  flavorDimensions += "environment"

  productFlavors {
    create("production") {
      dimension = "environment"
      buildConfigField("String", "API_BASE_URL", "\"https://tanweer.magd.workers.dev/\"")
      buildConfigField("String", "SIMULATIONS_BASE_URL", "\"https://tanweer-simulations.magd.workers.dev/\"")
    }

    create("staging") {
      dimension = "environment"
      applicationIdSuffix = ".staging"
      versionNameSuffix = "-staging"
      buildConfigField("String", "API_BASE_URL", "\"https://tanweer-staging.magd.workers.dev/\"")
      buildConfigField("String", "SIMULATIONS_BASE_URL", "\"https://tanweer-simulations.magd.workers.dev/\"")
    }
  }

  signingConfigs {
    create("release") {
        val keystorePath = System.getenv("KEYSTORE_PATH")

        if (!keystorePath.isNullOrBlank()) {
            storeFile = file(keystorePath)
        } else {
            storeFile = file("${rootDir}/my-upload-key.jks")
        }

        storePassword = System.getenv("KEYSTORE_PASSWORD")
        keyAlias = System.getenv("KEY_ALIAS") ?: "upload"
        keyPassword = System.getenv("KEY_PASSWORD")
    }

  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("release")
    }
    // Use the Android Gradle Plugin's generated default debug keystore.
    // Do not depend on a private/untracked keystore file in the repository.
    debug {}
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all {
        // Robolectric downloads android-all directly via HttpURLConnection,
        // so point it at Maven Central's canonical endpoint instead of repo1.
        it.systemProperty("robolectric.dependency.repo.id", "mavenCentral")
        it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
      }
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// Clean lightweight dependencies for Tanweer (Compose, Room, Retrofit, OkHttp, Coroutines, Coil)
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  implementation("com.tom-roush:pdfbox-android:2.0.27.0")
  kapt(libs.androidx.room.compiler)
}
