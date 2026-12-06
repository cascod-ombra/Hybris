import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

val local = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    // Cataloghi delle lingue, gli stessi del PC (cartella i18n in cima al progetto).
    sourceSets["main"].assets.srcDir("../../i18n")
    namespace = "com.hybris.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.hybris.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 44
        versionName = "1.32.1(beta)"
        // config.json remoto con i parametri InnerTube (vuoto = solo parametri integrati).
        val configUrl = (project.findProperty("hybris.configUrl") as String?).orEmpty()
        buildConfigField("String", "INNERTUBE_CONFIG_URL", "\"$configUrl\"")
        // Chiave pubblica (EC P-256, X.509 base64) che deve aver firmato config.json.
        val configKey = (project.findProperty("hybris.configPublicKey") as String?).orEmpty()
        buildConfigField("String", "INNERTUBE_CONFIG_KEY", "\"$configKey\"")
        // Backup OneDrive (solo build ufficiale): identificativi dell'app Microsoft e del prodotto
        // Lemon Squeezy. Non sono segreti, ma restano fuori dal codice: -P, variabili d'ambiente o
        // local.properties. Vuoti = funzione "non configurata". Vedi docs/onedrive-backup.md.
        fun cloudId(prop: String, env: String): String =
            ((project.findProperty(prop) as String?) ?: System.getenv(env) ?: local.getProperty(prop)).orEmpty()
                .filter { it.isLetterOrDigit() || it in "-:/._?=&" }
        buildConfigField("String", "CLOUD_MS_CLIENT_ID", "\"${cloudId("hybris.msClientId", "HYBRIS_MS_CLIENT_ID")}\"")
        buildConfigField("String", "CLOUD_LS_STORE_ID", "\"${cloudId("hybris.lsStoreId", "HYBRIS_LS_STORE_ID")}\"")
        buildConfigField("String", "CLOUD_LS_PRODUCT_ID", "\"${cloudId("hybris.lsProductId", "HYBRIS_LS_PRODUCT_ID")}\"")
        buildConfigField("String", "CLOUD_LS_VARIANT_ID", "\"${cloudId("hybris.lsVariantId", "HYBRIS_LS_VARIANT_ID")}\"")
        buildConfigField("String", "CLOUD_BUY_URL", "\"${cloudId("hybris.lsBuyUrl", "HYBRIS_LS_BUY_URL")}\"")
        // Versione personale (quella mandata su Telegram): -Phybris.ownerPro=true, mai in
        // local.properties, così l'APK pubblico non lo diventa per sbaglio. Segna il telefono
        // come Pro una volta per sempre: resta Pro anche aggiornando dall'app con l'APK pubblico.
        val ownerPro = (project.findProperty("hybris.ownerPro") as String?) == "true"
        buildConfigField("boolean", "OWNER_PRO", "$ownerPro")
    }

    signingConfigs {
        create("fixedLocal") {
            storeFile = file("keystore/hybris.jks")
            // Password fuori dal codice: variabili d'ambiente o local.properties (non va su git).
            storePassword = System.getenv("HYBRIS_STORE_PASS") ?: local.getProperty("hybris.storePass")
            keyAlias = "hybris_key"
            keyPassword = System.getenv("HYBRIS_KEY_PASS") ?: local.getProperty("hybris.keyPass")
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("fixedLocal")
            isMinifyEnabled = false
        }
        getByName("release") {
            signingConfig = signingConfigs.getByName("fixedLocal")
            isMinifyEnabled = true
            isShrinkResources = true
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

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "/META-INF/DEPENDENCIES"
            )
        }
    }
}

dependencies {
    val ktor = "3.0.3"
    // AndroidX / Compose
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Media3: tutte e quattro allineate alla stessa versione
    val media3 = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-database:$media3")

    // Estrazione YouTube (solo audio)
    // Client InnerTube: Ktor (motore OkHttp, condiviso con Media3) + kotlinx.serialization.
    // Nessun motore JavaScript: si usano solo client che restituiscono URL audio diretti.
    implementation("io.ktor:ktor-client-core:$ktor")
    implementation("io.ktor:ktor-client-okhttp:$ktor")
    implementation("io.ktor:ktor-client-content-negotiation:$ktor")
    implementation("io.ktor:ktor-serialization-kotlinx-json:$ktor")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Ultima riserva per l'audio quando nessun client InnerTube funziona (usa Rhino per il JS).
    implementation("com.github.teamnewpipe:NewPipeExtractor:v0.27.1")

    // Persistenza
    val room = "2.6.1"
    implementation("androidx.room:room-runtime:$room")
    implementation("androidx.room:room-ktx:$room")
    ksp("androidx.room:room-compiler:$room")
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Widget della schermata home (Compose per i RemoteViews)
    implementation("androidx.glance:glance-appwidget:1.1.1")

    // Copertine
    implementation("io.coil-kt:coil-compose:2.7.0")
    // Sfocatura reale dietro la barra in basso (vetro come Apple Music), da Android 12 in su.
    implementation("dev.chrisbanes.haze:haze:1.1.1")

    // Coroutines (await() su ListenableFuture di MediaController)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("io.ktor:ktor-client-mock:$ktor")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
