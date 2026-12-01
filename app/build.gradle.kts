plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val scopeTemplate = layout.projectDirectory.file("xposed-scope.list")
val generatedScope = layout.buildDirectory.dir("generated/liquidtabScope")
val generatedLegacyScope = layout.buildDirectory.dir("generated/liquidtabLegacyScope")
val generateLiquidTabScope by tasks.registering {
    inputs.file(scopeTemplate)
    outputs.dirs(generatedScope, generatedLegacyScope)
    doLast {
        val entries = scopeTemplate.asFile.readLines()
        val output = generatedScope.get().file("META-INF/xposed/scope.list").asFile
        output.parentFile.mkdirs()
        val scopeText = entries.joinToString(separator = "\n", postfix = "\n")
        output.writeText(scopeText)
        val legacy = generatedLegacyScope.get().file("xposed_scope").asFile
        legacy.parentFile.mkdirs()
        legacy.writeText(scopeText)
    }
}

android {
    sourceSets.getByName("main").resources.srcDir(generatedScope.get().asFile)
    sourceSets.getByName("main").assets.srcDir(generatedLegacyScope.get().asFile)
    namespace = "io.github.offlineglass"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.sheopeard.liquidtab"
        minSdk = 35
        targetSdk = 37
        versionCode = 229
        versionName = "2.2.02"
        buildConfigField("Boolean", "BETA_BUILD", "false")

        vectorDrawables.useSupportLibrary = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    kotlin {
        jvmToolchain(21)
    }

    packaging {
        jniLibs.useLegacyPackaging = false
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/versions/**"
        )
    }

    lint {
        // Xposed target-process reflection uses HiddenApiBypass at runtime.
        disable += "BlockedPrivateApi"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ""
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
}

tasks.named("preBuild").configure { dependsOn(generateLiquidTabScope) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.material3:material3:1.5.0-alpha24")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    // Canonical smoothed-corner geometry shared by View/Canvas and Compose.
    implementation("androidx.graphics:graphics-shapes:1.1.0")

    // Navigation 3 owns the secondary-page back stack and predictive-back transition.
    implementation("androidx.navigation3:navigation3-runtime:1.1.4")
    implementation("androidx.navigationevent:navigationevent-compose:1.1.2")

    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-icons-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-blur-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-squircle-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-navigation3-ui-android:0.9.3")

    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
}
