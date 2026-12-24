plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "krazy.books.crengine"
  compileSdk { version = release(36) { minorApiLevel = 1 } }
  ndkVersion = "29.0.14206865"

  defaultConfig {
    minSdk = 24
    consumerProguardFiles("consumer-rules.pro")
    ndk {
      abiFilters += listOf("arm64-v8a")
    }
    externalNativeBuild {
      cmake {
        arguments += listOf("-DKRAZY_NDK_ROOT=/opt/ndk/android-ndk-r29")
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = false
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  externalNativeBuild {
    cmake {
      path = file("src/main/cpp/CMakeLists.txt")
      version = "3.22.1"
    }
  }
}
