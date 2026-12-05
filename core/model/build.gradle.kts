plugins {
  alias(libs.plugins.android.kmp.library)
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.wire)
}

kotlin {
  jvmToolchain(21)

  android {
    namespace = "dev.fanfly.wingslog.core.model"
    compileSdk {
      version = release(37) {
        minorApiLevel = 1
      }
    }
    minSdk = 33

    withHostTest {
    }
  }

  iosArm64()
  iosSimulatorArm64()

  js {
    browser()
  }

  sourceSets {
    commonMain {
      dependencies {
        api(libs.wire.runtime)
        implementation(libs.kotlinx.datetime)
      }
      kotlin.srcDir(layout.buildDirectory.dir("generated/source/wire/kmp"))
    }
    sourceSets.getByName("androidHostTest")
      .dependencies {
        implementation(libs.junit)
        implementation(libs.truth)
      }
  }
}

wire {
  sourcePath {
    srcDir("src/commonMain/proto")
  }
  kotlin {
    out = "build/generated/source/wire/kmp"
    android = false
  }
}

// Fix the "Implicit dependency" error by ensuring compile tasks depend on generateProtos
tasks.configureEach {
  if (name.startsWith("compile") && name.contains("Kotlin")) {
    dependsOn("generateProtos")
  }
}
