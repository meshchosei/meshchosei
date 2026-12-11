import org.jetbrains.compose.desktop.application.dsl.TargetFormat

/*
 * meshchōsei v2.0 – Linux-Desktop (Compose for Desktop), Gradle-Modul ":desktop" im Ordner linux/.
 *
 * Gemeinsamer Code: Die Android-App (:app, v1.27) bleibt unverändert. Ihre Android-freien Quelldateien (Protokoll,
 * Parser, Hardware-Erkennung, Backup, Bauhaus-Theme) werden hier NICHT kopiert gepflegt, sondern bei jedem Build
 * direkt aus app/src/main/java eingebunden (Liste [sharedSources]). Eine Änderung dort wirkt sofort in beiden Apps.
 * Desktop-eigene Gegenstücke für Android-gebundene Teile (i18n, Transport) liegen in linux/src/main/kotlin.
 */
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
}

val appVersion = "2.0.3"

/**
 * Zielarchitektur des Desktop-Builds: Standard = Architektur der Build-JVM (os.arch), überschreibbar mit
 * `-Pmeshchosei.arch=arm64|amd64`. aarch64 (Raspberry Pi 4/5, 64-Bit Raspberry Pi OS) → Skiko/Compose linux-arm64
 * und Paket meshchosei_2.0_arm64.deb; jpackage baut das .deb (und die gebündelte JRE) immer mit der Build-JVM,
 * ein ARM64-Paket entsteht also auf einem ARM64-Rechner bzw. -Runner (.github/workflows/linux-arm64.yml).
 */
val debArch: String = (findProperty("meshchosei.arch") as String?
    ?: System.getProperty("os.arch")).lowercase().let { if (it == "aarch64" || it == "arm64") "arm64" else "amd64" }
val appSrc = rootProject.file("app/src/main/java")

/** Android-freie Dateien aus :app, die 1:1 mitkompiliert werden (Pfade relativ zu app/src/main/java). */
val sharedSources = listOf(
    "com/meshcore/repeater/model/**/*.kt",
    "com/meshcore/repeater/service/CompanionProtocol.kt",
    "com/meshcore/repeater/service/RepeaterProtocol.kt",
    "com/meshcore/repeater/service/CliReplyTag.kt",
    "com/meshcore/repeater/service/QuerySpec.kt",
    "com/meshcore/repeater/service/InputValidator.kt",
    "com/meshcore/repeater/service/FilterLists.kt",
    "com/meshcore/repeater/service/ManualCliRetry.kt",
    "com/meshcore/repeater/service/MeshCoreBackup.kt",
    // Update-Prüfung (GitHub „latest release“, SemVer-Vergleich) – gleiche Logik wie Android
    "com/meshcore/repeater/service/UpdateCheck.kt",
    // CLI-Referenz (firmware-geprüfte Befehlshilfe) und daraus abgeleitete Parameter-Typen/Bereiche für „Wert setzen“
    "com/meshcore/repeater/ui/screens/CliHelpData.kt",
    "com/meshcore/repeater/service/CliParamReference.kt",
    // Debug-Bericht: Geheimnis-Filter der Android-App (rein, unit-getestet)
    "com/meshcore/repeater/service/DebugReportBuilder.kt",
    "com/meshcore/repeater/ui/theme/Color.kt",
    "com/meshcore/repeater/ui/theme/Type.kt",
    "com/meshcore/repeater/ui/theme/BauhausTheme.kt",
    "com/meshcore/repeater/ui/components/BauhausControls.kt",
    "com/meshcore/repeater/ui/components/BusyButton.kt",
    "com/meshcore/repeater/ui/components/MeshchoseiLogo.kt",
    // Haftungsausschluss (identisch zur Android-App, Texte über i18n.json)
    "com/meshcore/repeater/ui/components/DisclaimerDialog.kt",
)

val syncSharedSources by tasks.registering(Sync::class) {
    description = "Bindet die Android-freien Quellen der Android-App (:app) in den Desktop-Build ein."
    from(appSrc) { include(sharedSources) }
    into(layout.buildDirectory.dir("generated/shared/kotlin"))
}

val syncSharedResources by tasks.registering(Sync::class) {
    description = "Übernimmt i18n.json (DE/EN/NL/FR) aus den Android-Assets."
    from(rootProject.file("app/src/main/assets")) { include("i18n.json") }
    into(layout.buildDirectory.dir("generated/shared/resources"))
}

/** Versionsnummer als Kotlin-Konstante (kein BuildConfig auf dem Desktop). */
val generateVersion by tasks.registering {
    val out = layout.buildDirectory.dir("generated/version/kotlin")
    inputs.property("version", appVersion)
    outputs.dir(out)
    doLast {
        val f = out.get().file("com/meshcore/desktop/AppVersion.kt").asFile
        f.parentFile.mkdirs()
        f.writeText("package com.meshcore.desktop\n\nobject AppVersion {\n    const val NAME = \"$appVersion\"\n}\n")
    }
}

sourceSets {
    main {
        kotlin.srcDir(syncSharedSources)
        kotlin.srcDir(generateVersion)
        resources.srcDir(syncSharedResources)
    }
}

// Läuft mit dem Gradle-JDK (21, gradle.properties); Bytecode-Ziel 17 wie die Android-App
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    kotlinOptions.jvmTarget = "17"
}

dependencies {
    // Linux arm64 (aarch64) ausdrücklich, sonst die Plattform des Build-Rechners (x86_64 Linux, Windows …)
    val osName = System.getProperty("os.name").lowercase()
    implementation(if (osName.contains("linux") && debArch == "arm64") compose.desktop.linux_arm64 else compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.org.json)
    implementation(libs.jserialcomm)
    implementation(libs.bluez.dbus)
    implementation(libs.dbus.java.transport.native)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
    testImplementation(compose.desktop.uiTestJUnit4)
}

tasks.test {
    useJUnit()
}

compose.desktop {
    application {
        mainClass = "com.meshcore.desktop.MainKt"
        jvmArgs += listOf("-Dfile.encoding=UTF-8", "-Dsun.java2d.uiScale.enabled=true")

        nativeDistributions {
            targetFormats(TargetFormat.Deb)
            packageName = "meshchosei"
            // jpackage verlangt MAJOR.MINOR[.PATCH]; der .deb-Dateiname wird unten auf meshchosei_2.0_amd64.deb gesetzt
            packageVersion = appVersion
            description = "meshchōsei – MeshCore/ZephCore Repeater-Konfigurator mit lokaler KI-Brücke (MCP)"
            vendor = "meshchōsei"
            copyright = "GPL-3.0"
            licenseFile.set(rootProject.file("LICENSE"))
            // jlink bündelt nur diese JDK-Module (plus java.base/java.desktop). Fehlt eins, scheitert es erst im Paket:
            //  jdk.security.auth – com.sun.security.auth.module.UnixSystem: dbus-java liest damit die UID (BlueZ/BLE, Portal)
            //  jdk.unsupported   – sun.misc.Unsafe für dbus-java
            //  jdk.httpserver    – KI-Brücke;  java.net.http – stdio-Adapter;  java.prefs – Einstellungen
            //  java.sql, java.naming, java.management, java.instrument – von Bibliotheken (slf4j/dbus-java/Compose) genutzt
            // Prüfung am fertigen Bundle: linux/build/compose/binaries/main/app/meshchosei/bin/meshchosei --selftest
            modules(
                "jdk.security.auth", "jdk.unsupported", "jdk.httpserver", "java.net.http", "java.prefs", "jdk.crypto.ec",
                "java.sql", "java.naming", "java.management", "java.instrument"
            )

            linux {
                packageName = "meshchosei"
                debPackageVersion = appVersion
                debMaintainer = "meshchosei@localhost"
                // Freedesktop-Kategorien (Hauptmenü) und Debian-Sektion
                menuGroup = "Network;HamRadio;Utility;"
                appCategory = "hamradio"
                shortcut = true
                iconFile.set(project.file("packaging/meshchosei.png"))
            }

            // Windows-Debug-Testversion (GitHub Actions, .github/workflows/windows-debug.yml): nur das portable
            // App-Verzeichnis mit gebündelter Runtime (createDistributable → ZIP), kein Installer.
            windows {
                packageVersion = if (appVersion.count { it == '.' } >= 2) appVersion else "$appVersion.0"
                iconFile.set(project.file("packaging/meshchosei.ico"))
                menuGroup = "meshchosei"
                // Konsole mit anzeigen: Debug-Ausgaben und `--selftest` sichtbar
                console = true
            }
        }
    }
}

/** Benennt das von jpackage erzeugte .deb (meshchosei_2.0-1_amd64.deb / _arm64.deb) in meshchosei_2.0_<arch>.deb um. */
val renameDeb by tasks.registering {
    val debDir = layout.buildDirectory.dir("compose/binaries/main/deb")
    doLast {
        val dir = debDir.get().asFile
        val target = "meshchosei_${appVersion}_$debArch.deb"
        val src = dir.listFiles { f -> f.name.endsWith(".deb") && f.name != target }?.maxByOrNull { it.lastModified() }
            ?: return@doLast
        val dst = File(dir, target)
        dst.delete()
        src.renameTo(dst)
        println("Debian-Paket: ${dst.absolutePath}")
    }
}
afterEvaluate {
    tasks.findByName("packageDeb")?.finalizedBy(renameDeb)
}
