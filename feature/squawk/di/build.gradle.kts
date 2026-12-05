plugins {
  alias(libs.plugins.android.kmp.library)
  alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
  jvmToolchain(21)

  android {
    namespace = "dev.fanfly.wingslog.feature.squawk.di"
    compileSdk {
      version = release(37) {
        minorApiLevel = 1
      }
    }
    minSdk = 33
  }

  js {
    browser()
  }

  iosArm64()
  iosSimulatorArm64()

  // The feature's uber Koin module: bundles every submodule's own Koin module into the one entry
  // commonAppModules lists. Depends on each submodule that contributes a Koin module; no business
  // logic of its own.
  sourceSets {
    commonMain.dependencies {
      implementation(project(":feature:squawk:dashboard"))
      implementation(project(":feature:squawk:datamanager"))
      implementation(project(":feature:squawk:update"))
      implementation(libs.koin.core)
    }
  }
}

dependencies {
  // Pins the Firebase Android artifacts the bundled submodules pull in transitively.
  "androidMainImplementation"(platform(libs.firebase.bom))
}
