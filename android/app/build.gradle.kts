import com.raiz.build.ReleaseVersion
import java.util.Properties
import org.cyclonedx.model.Component
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.logging.TestExceptionFormat

buildscript {
    // Bloqueo de dependencias también del classpath de este script: android/build.gradle.kts explica
    // el bloqueo y cómo se regeneran los lockfiles.
    configurations.classpath {
        resolutionStrategy.activateDependencyLocking()
    }
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    // SBOM del APK (D-36): ver cyclonedxDirectBom, al final.
    alias(libs.plugins.cyclonedx)
}

// Bloqueo de dependencias (D-36) de todas las configuraciones de :app, en modo estricto. El estado está
// en app/gradle.lockfile; qué comprueba y cómo se regenera: android/build.gradle.kts.
dependencyLocking {
    lockAllConfigurations()
    lockMode.set(LockMode.STRICT)
}

// Configuración que no va en el repo: primero la variable de entorno (así entra en CI, en
// android-release.yml) y, si no está, `local.properties` (no versionado, en el equipo de cada uno).
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun localProp(key: String, default: String = ""): String =
    localProps.getProperty(key, default)
fun envOrLocalProp(env: String, key: String, default: String = ""): String =
    providers.environmentVariable(env).orNull?.takeIf { it.isNotEmpty() } ?: localProp(key, default)

// versionName y versionCode salen del tag (plan del SOW 2, 9.2), en RAIZ_VERSION_TAG, que pone
// android-release.yml. Sin la variable, la versión de desarrollo (0.6.0-dev); un tag con otra forma hace
// fallar la configuración. Las reglas: buildSrc/src/main/java/com/raiz/build/ReleaseVersion.java.
val appVersion: ReleaseVersion = ReleaseVersion.resolve(providers.environmentVariable("RAIZ_VERSION_TAG").orNull)

// Firma de release (D-30 y D-31): solo con la llave que dan estas cuatro variables de entorno. Sin
// ellas no hay firma de release y checkReleaseSigning (al final) hace fallar cualquier tarea que firme
// un release: nunca se firma con la clave debug. El build debug y los tests no las necesitan.
val releaseSigningVars = listOf("RAIZ_KEYSTORE_FILE", "RAIZ_KEYSTORE_PASSWORD", "RAIZ_KEY_ALIAS", "RAIZ_KEY_PASSWORD")
val releaseSigning: Map<String, String> = releaseSigningVars.mapNotNull { name ->
    providers.environmentVariable(name).orNull?.takeIf { it.isNotEmpty() }?.let { name to it }
}.toMap()

// El Android en el que corren los tests de Robolectric (com.raiz.app.a11y): el jar de la API 35. Por defecto
// Robolectric lo baja él mismo de Maven Central al correr el primer test, fuera de Gradle: ni lockfile ni caché,
// y en el CI, a merced de sus 429. Aquí lo resuelve Gradle, y Robolectric lo lee sin red de la carpeta donde quedó
// (robolectric.offline y robolectric.dependency.dir, https://robolectric.org/configuring/). No va al classpath de
// los tests: los que no son de Robolectric siguen con el android.jar de AGP.
val robolectricAndroid: Configuration by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}

/** Las propiedades de Robolectric sin red. La carpeta se pide al correr los tests, no al configurar el build. */
class RobolectricOffline(
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    val androidJar: FileCollection,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf(
        "-Drobolectric.offline=true",
        "-Drobolectric.dependency.dir=${androidJar.singleFile.parent}",
    )
}

android {
    namespace = "com.raiz.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.raiz.app"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersion.code
        versionName = appVersion.name

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }

        // Mapbox public token (pk.*) — runtime de la app para descargar tiles. RAIZ_MAPBOX_TOKEN o
        // mapbox.access.token de local.properties; nunca en el repo.
        buildConfigField("String", "MAPBOX_TOKEN", "\"${envOrLocalProp("RAIZ_MAPBOX_TOKEN", "mapbox.access.token")}\"")

        // Passkey / smart account (WebAuthn secp256r1).
        // rpId DEBE coincidir con el dominio del servidor de assetlinks.json en
        // producción. En desarrollo puede dejarse vacío — el botón "Crear wallet
        // con passkey" se oculta cuando está vacío (ver WelcomeScreen.kt).
        // Ejemplo de local.properties (en CI, el rpId llega en RAIZ_PASSKEY_RP_ID):
        //   passkey.rp.id=raiz.app
        //   passkey.rp.name=RAIZ
        buildConfigField("String", "PASSKEY_RP_ID",   "\"${envOrLocalProp("RAIZ_PASSKEY_RP_ID", "passkey.rp.id")}\"")
        buildConfigField("String", "PASSKEY_RP_NAME", "\"${localProp("passkey.rp.name", "RAIZ")}\"")

        // Relayer admin (D1 SOW): la app ya no lleva la clave privada del admin del
        // protocolo (antes un buildConfigField más aquí); llama por HTTP a
        // raiz-relayer (ver data/relayer/RelayerClient.kt). El relayer es un
        // servicio público de testnet con cupos del lado del servidor: la app no
        // lleva ninguna credencial propia para hablar con él, solo la URL (con
        // default; `raiz.relayer.url` permite apuntar a otro despliegue).
        // El de v2 es una app de Fly aparte: `raiz-relayer.fly.dev` sigue con v1.
        buildConfigField("String", "RELAYER_URL", "\"${localProp("raiz.relayer.url", "https://raiz-relayer-v2.fly.dev")}\"")
    }

    signingConfigs {
        // La llave de release solo existe si el entorno trae las cuatro variables (ver arriba).
        if (releaseSigning.size == releaseSigningVars.size) {
            create("release") {
                storeFile = file(releaseSigning.getValue("RAIZ_KEYSTORE_FILE"))
                storePassword = releaseSigning.getValue("RAIZ_KEYSTORE_PASSWORD")
                keyAlias = releaseSigning.getValue("RAIZ_KEY_ALIAS")
                keyPassword = releaseSigning.getValue("RAIZ_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // D1 del SOW: el APK no lleva ninguna clave privada `S…`. Desde la 0.5.0 no hay wallets demo
            // en ningún build (plan, 9.2).
            // La 0.4.0 se firmaba con la clave debug; desde la 0.5.0, solo con la llave del entorno, y
            // sin ella checkReleaseSigning para el build. Con otra llave, la 0.5.0 no actualiza encima de
            // la 0.4.0: hay que desinstalarla (D-30).
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            isMinifyEnabled = false
            // Otro nombre de app (`-Praiz.debug.suffix=.prueba`), para probar en un teléfono que ya tiene la publicada:
            // esa va firmada con otra llave, y ponerle encima un build debug obligaría a desinstalarla.
            providers.gradleProperty("raiz.debug.suffix").orNull?.let { applicationIdSuffix = it }
        }
    }

    // Un ensayo con contratos desechables: los archivos de la carpeta `raiz.debug.assets` (local.properties) tapan a
    // los assets del mismo nombre. Solo en el build debug: un release lleva siempre los publicados.
    localProp("raiz.debug.assets").takeIf { it.isNotEmpty() }?.let { folder ->
        sourceSets.getByName("debug").assets.srcDir(folder)
    }

    // El test JVM de la versión que sale del tag (ReleaseVersionTest) compila la clase de buildSrc
    // desde su carpeta: prueba la misma que usa este script.
    sourceSets.getByName("test").java.srcDir("../buildSrc/src/main/java")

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

    // Primer test JVM del módulo (RelayerClientTest): sin esto, cualquier
    // android.util.Log.* que el código de producción llame durante el test
    // (p. ej. RelayerClient logueando errores del relayer) lanza
    // "Method ... not mocked" — el stub de android.jar para unit tests no
    // implementa Log por defecto. Fix estándar de AGP (enlazado desde el
    // propio mensaje de error), no un mock framework nuevo.
    testOptions {
        unitTests {
            isReturnDefaultValues = true
            // Los tests de Robolectric leen el manifiesto y los recursos de la app ya fusionados.
            isIncludeAndroidResources = true
            all { test ->
                // StringResourcesTest y compañía leen res/values*/strings_*.xml del disco: sin
                // declararlos como entrada, Gradle daría el test por al día (o lo sacaría de la
                // caché) cuando solo cambia un texto.
                test.inputs.dir("src/main/res")
                    .withPropertyName("textResources")
                    .withPathSensitivity(PathSensitivity.RELATIVE)
                // Lo mismo con lo que leen los tests del registro de comercio y de privacidad: el
                // consentimiento publicado (docs/consent/, fuera de android/) y su copia en los
                // assets, y el código fuente de la app, que barren en busca de registros y de
                // identificadores del aparato.
                test.inputs.dir("src/main/assets")
                    .withPropertyName("appAssets")
                    .withPathSensitivity(PathSensitivity.RELATIVE)
                test.inputs.dir("../../docs/consent")
                    .withPropertyName("consentTexts")
                    .withPathSensitivity(PathSensitivity.RELATIVE)
                test.inputs.dir("src/main/java")
                    .withPropertyName("appSources")
                    .withPathSensitivity(PathSensitivity.RELATIVE)
                // Los despliegues publicados (raíz del repo): DeploymentsV2Test y PocketDeploymentTest
                // comprueban que los de los assets son su copia exacta.
                test.inputs.files("../../deployments.json", "../../deployments.pocket.json")
                    .withPropertyName("publishedDeployments")
                    .withPathSensitivity(PathSensitivity.RELATIVE)
                // Los vectores del pago diferido, que los tests leen de su sitio, sin copia.
                test.inputs.dir("../../contracts/vectors/pocket")
                    .withPropertyName("pocketVectors")
                    .withPathSensitivity(PathSensitivity.RELATIVE)
                // Vale para todos los tests JVM, aunque solo los de Robolectric usan el jar: así lo baja
                // cualquier job del CI que corra tests, también el que escribe la caché de Gradle.
                test.jvmArgumentProviders.add(RobolectricOffline(robolectricAndroid))
                // El mensaje de un test que falla dice qué archivo y qué clave: que se vea entero.
                test.testLogging.exceptionFormat = TestExceptionFormat.FULL
            }
        }
    }

    // Textos ES/EN (D-32). Una traducción que falta (MissingTranslation) o que sobra
    // (ExtraTranslation) rompe lint; ExtraTranslation ya es fatal por defecto, que además rompe
    // el lintVital del build release, y se deja así. Con -Praiz.lint.i18n=true (job `i18n` del
    // CI) lint solo mira esas dos y NewApi, que es llamar a algo que no existe en el Android más viejo
    // que admite la app: el resto de avisos que ya tiene no lo rompen, y no hace falta un baseline que
    // mantener. Sin la propiedad, lint corre como siempre.
    lint {
        error += "MissingTranslation"
        fatal += "ExtraTranslation"
        if (providers.gradleProperty("raiz.lint.i18n").orNull == "true") {
            checkOnly += setOf("MissingTranslation", "ExtraTranslation", "NewApi")
            // El detalle, en el log del CI: con textReport y sin textOutput, la tarea de lint
            // imprime el informe entero (documentación del DSL Lint de AGP).
            textReport = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // Stellar SDK arrastra BouncyCastle, kotlinx, jspecify... varios JARs
            // duplican entradas inocuas bajo META-INF/. Las descartamos.
            excludes += listOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
            )
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    // Compose vía BOM
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)

    // Navigation Compose + Hilt integration
    implementation(libs.androidx.navigation.compose)
    implementation(libs.hilt.navigation.compose)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    // Stellar SDK (Soneso KMP) — Horizon + Soroban RPC + SEP-*
    implementation(libs.stellar.sdk)
    constraints {
        // Sin esto, en Android 8.0 y 8.1 la app no abre: libs.versions.toml dice por qué, y AddressCodecTest lo comprueba.
        implementation(libs.commons.codec)
    }
    // BigInteger usado por Scv.fromInt128 — trayéndolo a la API pública.
    implementation(libs.ionspin.bignum)
    // Conscrypt — provider TLS de Google. Se instala en RaizApplication.onCreate
    // para que Ktor/JSSE use el trust store de Android al conectar a testnet.
    implementation(libs.conscrypt.android)
    // Ktor core — necesario para referenciar HttpClient en HorizonStream.
    implementation(libs.ktor.client.core)
    // Ktor — cliente HTTP hacia el relayer admin (D1 SOW). CIO = mismo engine que
    // usa el Stellar SDK (mantiene consistencia con Conscrypt instalado en
    // RaizApplication); content-negotiation + serialization-json para el envelope
    // JSON del relayer (ver data/relayer/RelayerModels.kt).
    implementation(libs.ktor.client.cio)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    // ZXing para QR: core (generación) + embedded (Activity de escaneo).
    implementation(libs.zxing.core)
    implementation(libs.zxing.android.embedded)
    // EncryptedSharedPreferences para guardar la seed phrase de la wallet
    // cifrada con clave del Android Keystore.
    implementation(libs.androidx.security.crypto)
    // Biometric — bloqueo de la app (huella/rostro + PIN del dispositivo).
    implementation(libs.androidx.biometric)
    // Credential Manager para passkey WebAuthn. Requerido por AndroidWebAuthnProvider
    // del Stellar SDK. credentials-play-services-auth amplía soporte FIDO2 a Android 8-9
    // a través de Google Play Services.
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    // Mapbox Maps + extensión Compose.
    implementation(libs.mapbox.maps.android)
    implementation(libs.mapbox.maps.compose)
    // Custom Tabs — abre la URL interactiva SEP-24 del anchor de prueba (D3).
    implementation(libs.androidx.browser)

    // Coroutines + serialization
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    // Debug
    debugImplementation(libs.compose.ui.tooling)

    // Test JVM puro (src/test) — RelayerClientTest y sucesores.
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)

    // Etiquetas de accesibilidad de las pantallas del SOW (com.raiz.app.a11y): Robolectric monta cada
    // pantalla en la JVM y ui-test-junit4 da su árbol semántico.
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.ui.test.junit4)
    robolectricAndroid(libs.robolectric.android)

    // Lo que solo se puede probar en un teléfono (src/androidTest): el Keystore de verdad.
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}

// Sin la llave del entorno, cualquier tarea que firme un release (el APK, el AAB y el APK universal que
// sale del AAB) falla aquí, con este mensaje, en vez de dejar un APK sin firmar o firmarlo con la debug.
val releaseSigningTasks = setOf("packageRelease", "signReleaseBundle", "packageReleaseUniversalApk")
val checkReleaseSigning = tasks.register("checkReleaseSigning") {
    group = "verification"
    description = "Falla si el entorno no trae la llave de firma de release (RAIZ_KEYSTORE_FILE y compañía)."
    val missing = releaseSigningVars.filterNot { it in releaseSigning }
    val keystore = releaseSigning["RAIZ_KEYSTORE_FILE"]?.let { file(it) }
    doLast {
        if (missing.isNotEmpty()) {
            throw GradleException(
                "Firma de release: falta ${missing.joinToString(", ")} en el entorno. Un release solo se firma " +
                    "con la llave que dan RAIZ_KEYSTORE_FILE (ruta del keystore), RAIZ_KEYSTORE_PASSWORD, " +
                    "RAIZ_KEY_ALIAS y RAIZ_KEY_PASSWORD, nunca con la clave debug. La llave y el entorno " +
                    "`release`: README.md, \"Release de la app\".",
            )
        }
        if (keystore != null && !keystore.isFile) {
            throw GradleException("Firma de release: RAIZ_KEYSTORE_FILE es $keystore, y ahí no hay ningún archivo.")
        }
    }
}
tasks.configureEach {
    if (name in releaseSigningTasks) dependsOn(checkReleaseSigning)
}

// SBOM CycloneDX (D-36) del classpath de release, que es lo que entra en el APK. Lo genera
// android-release.yml con `:app:cyclonedxDirectBom` y va adjunto al Release; sale en
// app/build/reports/cyclonedx-direct/bom.json (y bom.xml).
tasks.cyclonedxDirectBom {
    includeConfigs = listOf("releaseRuntimeClasspath")
    projectType = Component.Type.APPLICATION
    componentName = "com.raiz.app"
    componentVersion = appVersion.name
}
