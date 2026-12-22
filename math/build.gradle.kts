plugins { id("com.android.library"); kotlin("android") }
val abi = providers.gradleProperty("sgAbi").get()
val triple = when (abi) {
    "x86_64" -> "x86_64-linux-android"
    "arm64-v8a" -> "aarch64-linux-android"
    else -> error("Use -PsgAbi=x86_64 or arm64-v8a")
}
val generated = layout.buildDirectory.dir("generated/rustJni")
android {
    namespace = "sgline.math"
    compileSdk = 36
    ndkVersion = "27.0.12077973"
    defaultConfig {
        minSdk = 28
        ndk { abiFilters += abi }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets.getByName("main").jniLibs.srcDir(generated)
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
val buildMath by tasks.registering(Exec::class) {
    inputs.files(fileTree("native") { exclude("**/target/**") })
    inputs.property("abi", abi)
    outputs.file(generated.map { it.file("$abi/libsg_math.so") })
    val host = when {
        System.getProperty("os.name").startsWith("Windows") -> "windows-x86_64"
        System.getProperty("os.name").startsWith("Mac") -> "darwin-x86_64"
        else -> "linux-x86_64"
    }
    val sdk = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT") ?: error("Set ANDROID_HOME")
    val bin = file("$sdk/ndk/${android.ndkVersion}/toolchains/llvm/prebuilt/$host/bin")
    val target = System.getenv("CARGO_TARGET_DIR")?.let { file(it) } ?: rootProject.file("build/cargo")
    val key = "CARGO_TARGET_${triple.uppercase().replace('-', '_')}"
    environment("CARGO_TARGET_DIR", target)
    environment("${key}_LINKER", bin.resolve(if (host.startsWith("windows")) "clang.exe" else "clang"))
    environment("${key}_RUSTFLAGS", "-C link-arg=--target=${triple}28 -C link-arg=-Wl,-z,max-page-size=16384")
    commandLine("cargo", "build", "--manifest-path", "native/Cargo.toml", "--locked", "--release", "--target", triple, "-j", "2")
    doLast {
        val so = target.resolve("$triple/release/libsg_math.so")
        check(so.isFile)
        so.copyTo(generated.get().file("$abi/libsg_math.so").asFile, overwrite = true)
    }
}
tasks.named("preBuild") { dependsOn(buildMath) }
dependencies {
    implementation(project(":scene"))
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
