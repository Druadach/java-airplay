plugins {
    id("airplay.spring-boot")
    id("airplay.integration-test")
}

dependencies {
    implementation(projects.app.common)
    implementation(libs.javacv)
    implementation(libs.ffmpeg.platform)
    // Windows: NtSuspendProcess (pause/seek hold) + optional session-volume helper.
    implementation(libs.bundles.jna.full)

    testImplementation(libs.archunit.junit6)
    "integrationTestImplementation"(testFixtures(projects.app.common))
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveBaseName.set("java-airplay-ffmpeg")
}

// Build the Windows distribution with its own classpath so Boot indexes only shipped jars.
tasks.register<org.springframework.boot.gradle.tasks.bundling.BootJar>("windowsBootJar") {
    archiveBaseName.set("java-airplay-ffmpeg")
    archiveClassifier.set("windows")
    mainClass.set(springBoot.mainClass)
    targetJavaVersion.set(JavaVersion.VERSION_21)
    classpath(sourceSets.main.get().runtimeClasspath.filter { file ->
        val name = file.name
        !((name.startsWith("javacpp-") || name.startsWith("ffmpeg-") ||
                name.startsWith("netty-codec-native-quic-")) &&
                listOf("-android-", "-ios-", "-linux-", "-macosx-", "-osx-", "-windows-arm64")
                    .any { name.contains(it) })
    })
}

springBoot {
    mainClass.set("com.github.serezhka.airplay.app.ffmpeg.app.FfmpegPlayerApp")
}

tasks.named("bootRun") {
    description = "Run the FFmpeg AirPlay receiver."
}

extra["integrationTestTags"] = mapOf(
    "ffmpeg" to "Runs the FFmpeg playback smoke test.",
    "bench" to "Runs the FFmpeg playback benchmark."
)

tasks.register<JavaExec>("ffmpegCastToHost") {
    group = "verification"
    description = "LAN cast lavfi testsrc via FFmpeg CaptureSource → receiver (manual)"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.github.serezhka.airplay.app.ffmpeg.FfmpegCastToHostSmokeMain")
}
