import org.gradle.api.DefaultTask
import org.gradle.api.attributes.Attribute
import org.gradle.api.file.ArchiveOperations
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.util.Properties
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.medyastudyosu.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.medyastudyosu.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val signingProps = Properties().apply {
        val propsFile = file("${rootDir}/keystore/signing.properties")
        if (propsFile.isFile) {
            propsFile.inputStream().use { load(it) }
        }
    }
    val releaseStorePath = System.getenv("MEDYA_STORE_FILE") ?: signingProps.getProperty("storeFile") ?: "keystore/medya_release.jks"
    val releaseStoreFile = file("${rootDir}/$releaseStorePath")
    val releaseStorePassword = System.getenv("MEDYA_STORE_PASSWORD") ?: signingProps.getProperty("storePassword")
    val releaseKeyAlias = System.getenv("MEDYA_KEY_ALIAS") ?: signingProps.getProperty("keyAlias") ?: "medya_release"
    val releaseKeyPassword = System.getenv("MEDYA_KEY_PASSWORD") ?: signingProps.getProperty("keyPassword")
    val hasReleaseSigning = releaseStoreFile.isFile && !releaseStorePassword.isNullOrBlank() && !releaseKeyPassword.isNullOrBlank()

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/INDEX.LIST"
            )
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = false
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.exifinterface)

    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.muxer)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)

    implementation(libs.pdfbox.android)
    implementation(libs.jump3r)
    implementation(libs.jlatexmath.android)
    implementation(libs.jxl) {
        exclude(group = "log4j", module = "log4j")
    }

    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

// Make pdfbox-android's AAR assets (e.g. Identity-H CMap, glyphlist) visible on the host JVM test classpath
abstract class ExtractPdfBoxAssetsTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val aarFiles: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val archiveOps: ArchiveOperations

    @get:Inject
    abstract val fsOps: FileSystemOperations

    @TaskAction
    fun extract() {
        val dest = outputDir.get().asFile
        dest.deleteRecursively()
        dest.mkdirs()
        val targetAars = aarFiles.files.filter { it.name.contains("pdfbox-android") }
        fsOps.copy {
            targetAars.forEach { aar ->
                from(archiveOps.zipTree(aar)) {
                    include("assets/**")
                    eachFile { path = path.removePrefix("assets/") }
                    includeEmptyDirs = false
                }
            }
            into(dest)
        }
    }
}

androidComponents {
    onVariants { variant ->
        variant.hostTests.values.forEach { hostTest ->
            val taskName = "extractPdfBoxAssetsFor${variant.name.replaceFirstChar { it.uppercase() }}${hostTest.name.replaceFirstChar { it.uppercase() }}"
            val extractTask = tasks.register<ExtractPdfBoxAssetsTask>(taskName) {
                aarFiles.from(
                    configurations.named("${variant.name}UnitTestRuntimeClasspath").map { cfg ->
                        cfg.incoming.artifactView {
                            attributes {
                                attribute(Attribute.of("artifactType", String::class.java), "aar")
                            }
                        }.files
                    }
                )
            }
            hostTest.sources.resources?.addGeneratedSourceDirectory(
                extractTask,
                ExtractPdfBoxAssetsTask::outputDir
            )
        }
    }
}
