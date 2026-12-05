plugins {
  alias(libs.plugins.android.kmp.library)
  alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
  jvmToolchain(21)

  android {
    namespace = "dev.fanfly.wingslog.feature.fleet.picker.data"
    compileSdk {
      version = release(37) {
        minorApiLevel = 1
      }
    }
    minSdk = 33
  }

  iosArm64()
  iosSimulatorArm64()
  js {
    browser()
  }

  sourceSets {
    commonMain.dependencies {
      api(project(":core:model"))
      api(libs.koin.core)
    }
  }
}

dependencies {
  "androidMainImplementation"(libs.koin.android)
}
