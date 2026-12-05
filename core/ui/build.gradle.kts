plugins {
  alias(libs.plugins.android.kmp.library)
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.compose.multiplatform)
}

compose.resources {
  publicResClass = true
}

kotlin {
  jvmToolchain(21)

  android {
    namespace = "dev.fanfly.wingslog.core.ui"
    compileSdk {
      version = release(37) {
        minorApiLevel = 1
      }
    }
    minSdk = 33

    androidResources {
      enable = true
    }

    withHostTest {
      isIncludeAndroidResources = true
    }
    withDeviceTest {
      instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
  }

  iosArm64()
  iosSimulatorArm64()

  js {
    browser()
  }

  sourceSets {
    commonMain.dependencies {
      api(project(":core:datetime"))
      api(project(":core:model"))
      implementation(project(":core:sharedassets"))
      implementation(project(":core:ui:theme"))
      api(libs.compose.ui)
      api(libs.material3)
      api(libs.material.icons.extended)
      api(libs.components.resources)
      api(libs.kotlinx.datetime)
      api(libs.compose.ui.tooling.preview)
      implementation(libs.kermit)

      // Avatar images (core/ui/avatar)
      implementation(libs.coil.compose)
      implementation(libs.coil.network.ktor3)
      implementation(libs.ktor.client.core)
    }
    androidMain.dependencies {
      implementation(libs.ktor.client.okhttp)
    }
  }
}

dependencies {
  "androidHostTestImplementation"(libs.junit)
  "androidHostTestImplementation"(libs.truth)
  "androidHostTestImplementation"(platform(libs.androidx.compose.bom))
  "androidHostTestImplementation"(libs.androidx.compose.ui.test.junit4)
  "androidHostTestImplementation"(libs.androidx.compose.ui.test.manifest)
  "androidHostTestImplementation"(libs.robolectric)
  "androidRuntimeClasspath"(libs.androidx.compose.ui.tooling)
  "androidRuntimeClasspath"(libs.androidx.compose.ui.test.manifest)
}
