plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// main のコミット数を versionCode にする。push のたびに必ず上がるので、上書き更新が確実に「新しい版」になる。
// コミットしていない変更では上がらない。履歴を省いた clone(--depth)では小さくなるので使わない。
// CI は APK を配らないので fixedVersionCode で固定する。毎回変わると、R8 などの重い処理でビルドキャッシュが効かない。
extra["gitVersionCode"] = providers.gradleProperty("fixedVersionCode").orElse(
    providers.exec {
        commandLine("git", "rev-list", "--count", "HEAD")
        workingDir = rootDir
    }.standardOutput.asText,
).get().trim().toInt()
