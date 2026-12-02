plugins {
    id("com.android.application")
    id("com.chaquo.python")
}

android {
    namespace = "com.grrminator.spoonersystems"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.grrminator.spoonersystems"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-spike"
        ndk {
            // 64-bit phones/tablets, and the x86_64 emulator
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // His .glb models and .pyc must be stored as-is.
    androidResources {
        noCompress += listOf("glb", "pyc", "bin", "json")
    }
}

chaquopy {
    defaultConfig {
        // MUST match the Python that built server/dash_server.pyc (his runtime/python is 3.13).
        version = "3.13"
        pip {
            // grpcio has no Android builds: the app ships a small pure-Python `grpc` (src/main/python/grpc) on h2.
            install("h2==4.2.0")
            install("protobuf==6.31.1")   // pure-Python wheel
        }
    }
}

// Copy CitizenSpooner's files from the repo root into the APK's assets at build time.
// They are never edited and never committed twice (see .gitignore).
val repoRoot = rootProject.projectDir.parentFile
val includeModels = (findProperty("spooner.includeModels") as String?).toBoolean()
val copySpooner = tasks.register<Sync>("copySpoonerFiles") {
    into(layout.projectDirectory.dir("src/main/assets/spooner"))
    from(repoRoot) {
        include("app/**", "server/**", "keybinds/**", "data/window.json", "VERSION", "LICENSE", "README.md", "THIRD-PARTY.txt")
        if (includeModels) include("models/**")
    }
    // Without the models in the APK: ship a list of their names. The app downloads each ship the first
    // time the dash shows it (from the repo on GitHub) and keeps it on the device.
    doLast {
        val names = File(repoRoot, "models/holo").listFiles { f -> f.name.endsWith(".glb") }
            ?.map { it.name.removeSuffix(".glb") }?.sorted() ?: emptyList()
        File(layout.projectDirectory.asFile, "src/main/assets/spooner/models-index.txt").writeText(names.joinToString("\n"))
    }
}
tasks.named("preBuild") { dependsOn(copySpooner) }
