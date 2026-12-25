plugins {
    id("com.android.library")
}

android {
    namespace = "com.aether.tun2socks"
    compileSdk = 35
    ndkVersion = "27.0.12077973"

    defaultConfig {
        minSdk = 26
        externalNativeBuild {
            ndkBuild {
                arguments += listOf("APP_PLATFORM=android-26")
                cFlags += listOf(
                    "-DANDROID",
                    "-DPKGNAME=com/aether/controlcenter/network",
                    "-DCLSNAME=HevJniBridge",
                )
            }
        }
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
        }
    }
    externalNativeBuild {
        ndkBuild {
            path = file("src/main/cpp/Android.mk")
        }
    }
}
