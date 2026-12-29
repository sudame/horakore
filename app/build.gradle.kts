plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.sudame.horakore.tv"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.sudame.horakore.tv"
        minSdk = 28
        targetSdk = 37
        versionCode = rootProject.extra["gitVersionCode"] as Int
        versionName = "0.1.0"
    }

    buildFeatures {
        compose = true
    }

    // 圧縮すると openFd で大きさを取れず、スマホ側でダウンロードの進み具合が出ない。
    androidResources {
        noCompress += "apk"
    }
}

// スマホ用アプリの APK を assets/phone.apk として同梱する。
val phoneApp = configurations.create("phoneApp") {
    isCanBeConsumed = false
}

abstract class BundlePhoneApk : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val apkDirectory: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun bundle() {
        val apk = apkDirectory.asFileTree.files.single { it.extension == "apk" }
        apk.copyTo(output.file("phone.apk").get().asFile, overwrite = true)
    }
}

val bundlePhoneApk = tasks.register<BundlePhoneApk>("bundlePhoneApk") {
    apkDirectory.from(phoneApp)
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(bundlePhoneApk, BundlePhoneApk::output)
    }
}

dependencies {
    phoneApp(project(path = ":phone", configuration = "phoneApk"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui.compose)
    implementation(libs.androidx.tv.material)
    implementation(libs.nanohttpd)
    implementation(libs.zxing.core)

    constraints {
        // Media3 が使う版には脆弱性がある。Media3 が直った版を使うようになったら消してよい
        implementation(libs.patched.guava.android)
    }

    testImplementation(libs.junit)
}
