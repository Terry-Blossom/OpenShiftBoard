import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvmToolchain(17)
}

sourceSets {
    main {
        resources.srcDir(rootProject.file("docs"))
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    testImplementation(compose.desktop.uiTestJUnit4)
}

compose.desktop {
    application {
        mainClass = "com.terryblossom.openshiftboard.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            modules("java.net.http", "jdk.httpserver")
            packageName = "OpenShiftBoard"
            packageVersion = "0.2.3"
            description = "OpenShiftBoard desktop shift manager (with MCP server and Google Calendar sync)"
            vendor = "Terry Blossom"
            windows {
                menuGroup = "OpenShiftBoard"
                shortcut = true
                dirChooser = true
                perUserInstall = true
            }
        }
    }
}
