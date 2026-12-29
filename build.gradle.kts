// Android Gradle Plugin が使う間接の依存を、脆弱性の直った版まで上げる。
// Android Gradle Plugin 自身が直った版を使うようになったら消してよい。
buildscript {
    dependencies {
        constraints {
            libs.bundles.patched.build.tools.get().forEach { classpath(it) }
        }
    }
}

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

// Android Lint は上とは別に依存を解決するので、こちらも上げる。
subprojects {
    configurations.matching { it.name == "androidLintTool" }.configureEach {
        rootProject.libs.bundles.patched.build.tools.get().forEach {
            dependencyConstraints.add(project.dependencies.constraints.create(it))
        }
    }
}
