import com.android.build.api.artifact.SingleArtifact

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.sudame.horakore"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.sudame.horakore"
        minSdk = 29
        // 37 に上げると、TV と通信するのに ACCESS_LOCAL_NETWORK の許可を求める処理が要る。
        targetSdk = 36
        versionCode = rootProject.extra["gitVersionCode"] as Int
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            // TV アプリに同梱して Wi-Fi で配るので小さくする。
            optimization {
                enable = true
            }
            // 家族に配るだけなので debug 鍵で署名する。鍵が変わると上書き更新できないので、いつも同じ Mac でビルドする。
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
    }

    lint {
        disable += "OldTargetApi"
    }
}

// TV アプリ(:app)に渡す APK。debug ビルドは写真一覧のスクロールが重いので、TV 側の種類によらず release を配る。
val phoneApk = configurations.create("phoneApk") {
    isCanBeResolved = false
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        phoneApk.outgoing.artifact(variant.artifacts.get(SingleArtifact.APK))
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.photopicker.embedded.compose)
    implementation(libs.nanohttpd)

    constraints {
        // Media3 が使う版には脆弱性がある。Media3 が直った版を使うようになったら消してよい
        implementation(libs.patched.guava.android)
    }

    testImplementation(libs.junit)
}
