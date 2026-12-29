Annotations
1 error and 2 warnings
build
failed 1 minute ago in 58s
Search logs
3s
1s
0s
10s
19s
18s
Run ./gradlew assembleDebug
  ./gradlew assembleDebug
  shell: /usr/bin/bash -e {0}
  env:
    JAVA_HOME: /opt/hostedtoolcache/Java_Temurin-Hotspot_jdk/17.0.21-2/x64
    JAVA_HOME_17_X64: /opt/hostedtoolcache/Java_Temurin-Hotspot_jdk/17.0.21-2/x64
    GRADLE_ACTION_ID: gradle/actions/setup-gradle
    GRADLE_USER_HOME: /home/runner/.gradle
    GRADLE_BUILD_ACTION_SETUP_COMPLETED: true
    GRADLE_BUILD_ACTION_CACHE_RESTORED: true
    DEVELOCITY_INJECTION_INIT_SCRIPT_NAME: gradle-actions.inject-develocity.init.gradle
    DEVELOCITY_INJECTION_CUSTOM_VALUE: gradle-actions
    GITHUB_DEPENDENCY_GRAPH_ENABLED: false
Starting a Gradle Daemon (subsequent builds will be faster)
> Task :app:preBuild UP-TO-DATE
> Task :app:preDebugBuild UP-TO-DATE
> Task :app:mergeDebugNativeDebugMetadata NO-SOURCE
> Task :app:checkKotlinGradlePluginConfigurationErrors SKIPPED
> Task :app:generateDebugResValues
> Task :app:checkDebugAarMetadata
> Task :app:mapDebugSourceSetPaths
> Task :app:generateDebugResources
> Task :app:packageDebugResources
> Task :app:mergeDebugResources
> Task :app:createDebugCompatibleScreenManifests
> Task :app:extractDeepLinksDebug
> Task :app:parseDebugLocalResources
> Task :app:processDebugMainManifest
> Task :app:processDebugManifest
> Task :app:javaPreCompileDebug
> Task :app:mergeDebugShaders
> Task :app:processDebugManifestForPackage
> Task :app:compileDebugShaders NO-SOURCE
> Task :app:generateDebugAssets UP-TO-DATE
> Task :app:mergeDebugAssets
> Task :app:compressDebugAssets
> Task :app:desugarDebugFileDependencies
> Task :app:mergeDebugJniLibFolders
> Task :app:checkDebugDuplicateClasses
> Task :app:mergeDebugNativeLibs
> Task :app:processDebugResources
> Task :app:mergeLibDexDebug

> Task :app:stripDebugDebugSymbols
Unable to strip the following libraries, packaging them as they are: libandroidx.graphics.path.so.

> Task :app:validateSigningDebug
> Task :app:writeDebugAppMetadata
> Task :app:writeDebugSigningConfigVersions
> Task :app:mergeExtDexDebug
e: file:///home/runner/work/.githup-workflows-build-apk.yml/.githup-workflows-build-apk.yml/app/src/main/java/th/ledstudio/MainActivity.kt:297:13 'val' cannot be reassigned.

> Task :app:compileDebugKotlin FAILED
e: file:///home/runner/work/.githup-workflows-build-apk.yml/.githup-workflows-build-apk.yml/app/src/main/java/th/ledstudio/MainActivity.kt:297:26 Assignment type mismatch: actual type is 'kotlin.Byte', but 'kotlin.ByteArray' was expected.
e: file:///home/runner/work/.githup-workflows-build-apk.yml/.githup-workflows-build-apk.yml/app/src/main/java/th/ledstudio/MainActivity.kt:300:13 'val' cannot be reassigned.
e: file:///home/runner/work/.githup-workflows-build-apk.yml/.githup-workflows-build-apk.yml/app/src/main/java/th/ledstudio/MainActivity.kt:300:26 Assignment type mismatch: actual type is 'kotlin.Byte', but 'kotlin.ByteArray' was expected.
e: file:///home/runner/work/.githup-workflows-build-apk.yml/.githup-workflows-build-apk.yml/app/src/main/java/th/ledstudio/MainActivity.kt:301:13 'val' cannot be reassigned.
e: file:///home/runner/work/.githup-workflows-build-apk.yml/.githup-workflows-build-apk.yml/app/src/main/java/th/ledstudio/MainActivity.kt:301:26 Assignment type mismatch: actual type is 'kotlin.Byte', but 'kotlin.ByteArray' was expected.
e: file:///home/runner/work/.githup-workflows-build-apk.yml/.githup-workflows-build-apk.yml/app/src/main/java/th/ledstudio/MainActivity.kt:304:13 'val' cannot be reassigned.
e: file:///home/runner/work/.githup-workflows-build-apk.yml/.githup-workflows-build-apk.yml/app/src/main/java/th/ledstudio/MainActivity.kt:304:26 Assignment type mismatch: actual type is 'kotlin.Byte', but 'kotlin.ByteArray' was expected.
e: file:///home/runner/work/.githup-workflows-build-apk.yml/.githup-workflows-build-apk.yml/app/src/main/java/th/ledstudio/MainActivity.kt:305:13 'val' cannot be reassigned.
e: file:///home/runner/work/.githup-workflows-build-apk.yml/.githup-workflows-build-apk.yml/app/src/main/java/th/ledstudio/MainActivity.kt:305:26 Assignment type mismatch: actual type is 'kotlin.Byte', but 'kotlin.ByteArray' was expected.
e: file:///home/runner/work/.githup-workflows-build-apk.yml/.githup-workflows-build-apk.yml/app/src/main/java/th/ledstudio/MainActivity.kt:306:13 'val' cannot be reassigned.
e: file:///home/runner/work/.githup-workflows-build-apk.yml/.githup-workflows-build-apk.yml/app/src/main/java/th/ledstudio/MainActivity.kt:306:26 Assignment type mismatch: actual type is 'kotlin.Byte', but 'kotlin.ByteArray' was expected.
e: file:///home/runner/work/.githup-workflows-build-apk.yml/.githup-workflows-build-apk.yml/app/src/main/java/th/ledstudio/MainActivity.kt:307:13 'val' cannot be reassigned.
e: file:///home/runner/work/.githup-workflows-build-apk.yml/.githup-workflows-build-apk.yml/app/src/main/java/th/ledstudio/MainActivity.kt:307:26 Assignment type mismatch: actual type is 'kotlin.Byte', but 'kotlin.ByteArray' was expected.
gradle/actions: Writing build results to /home/runner/work/_temp/.gradle-actions/build-results/__run_2-1798512896960.json

28 actionable tasks: 28 executed
FAILURE: Build failed with an exception.

* What went wrong:
Execution failed for task ':app:compileDebugKotlin'.
> A failure occurred while executing org.jetbrains.kotlin.compilerRunner.GradleCompilerRunnerWithWorkers$GradleKotlinCompilerWorkAction
   > Compilation error. See log for more details

* Try:
> Run with --stacktrace option to get the stack trace.
> Run with --info or --debug option to get more log output.
> Run with --scan to get full insights.
> Get more help at https://help.gradle.org.

BUILD FAILED in 18s
Error: Process completed with exit code 1.

