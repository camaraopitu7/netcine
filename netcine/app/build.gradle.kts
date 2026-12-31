plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Versões em gradle.properties: o workflow de publicação lê as mesmas propriedades.
val phoneVersionCode = providers.gradleProperty("netcine.phone.versionCode").get().toInt()
val phoneVersionName = providers.gradleProperty("netcine.phone.versionName").get()
val tvVersionCode = providers.gradleProperty("netcine.tv.versionCode").get().toInt()
val tvVersionName = providers.gradleProperty("netcine.tv.versionName").get()
val googleWebClientId = providers.gradleProperty("netcine.google.webClientId").orNull.orEmpty()

// libtorrent4j: o motor de torrent do app. As classes Java vêm do Maven Central;
// os binários nativos (.so) vêm nos jars android-arm/android-arm64, dentro de lib/,
// e precisam ser copiados para jniLibs para entrarem no APK.
val torrentNative = configurations.create("torrentNative") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val torrentJniRoot = layout.buildDirectory.dir("generated/torrentJniLibs")
// Só o job do emulador passa esta propriedade: o APK de debug de teste fica sem
// bibliotecas nativas arm (o emulador é x86_64) e o release não é afetado.
val emulatorTestAbi = (project.findProperty("netcine.testAbi") as String?) == "x86_64"

// Robolectric: o SDK Android instrumentado é resolvido pelo Gradle (com cache,
// retentativas e repositórios oficiais) e entregue ao teste em modo offline.
// Sem isso, o Robolectric baixa o JAR em tempo de execução direto do Maven
// Central e o job fica sujeito a HTTP 429 em runners compartilhados.
// Duas configurações separadas: são versões diferentes do MESMO módulo e o
// Gradle escolheria só a mais nova se estivessem juntas na mesma configuração.
val robolectricSdk34 = configurations.create("robolectricSdk34") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val robolectricSdk35 = configurations.create("robolectricSdk35") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val robolectricSdkDir = layout.buildDirectory.dir("robolectric-sdk")
val syncRobolectricSdk = tasks.register<Copy>("syncRobolectricSdk") {
    from(robolectricSdk34, robolectricSdk35)
    into(robolectricSdkDir)
}
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    dependsOn(syncRobolectricSdk)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricSdkDir.get().asFile.absolutePath)
}

// Credenciais de provedores de terceiros (MovieBox) vêm do ambiente/secrets no build.
// Nunca ficam no repositório; se ausentes, o provedor fica desabilitado com aviso.
fun envString(name: String): String {
    val raw = System.getenv(name).orEmpty()
    return "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

// Keystore de produção (fora do controle de versão): usado pelo release e validado
// no taskGraph, que falha se algum build release for pedido sem chave/segredos.
val chave = file(System.getenv("NETCINE_KEYSTORE") ?: "${rootProject.projectDir}/keystore/netcine.p12")
val extractTorrentNative = tasks.register<Copy>("extractTorrentNative") {
    if (!emulatorTestAbi) {
        // Provider resolvido só na execução, depois das dependências declaradas.
        from(torrentNative.elements.map { jars -> jars.map { zipTree(it.asFile) } })
        include("lib/arm64-v8a/**", "lib/armeabi-v7a/**")
    }
    includeEmptyDirs = false
    into(torrentJniRoot)
}
// Garante que os .so já estejam extraídos antes de o AGP empacotar as bibliotecas nativas.
tasks.configureEach {
    if (name == "preBuild" ||
        (name.startsWith("merge") && name.endsWith("JniLibFolders"))
    ) {
        dependsOn(extractTorrentNative)
    }
}

android {
    namespace = "com.lumen.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.lumen.app"
        minSdk = 26
        targetSdk = 36
        versionCode = phoneVersionCode
        versionName = phoneVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "MOVIEBOX_KEY_HEX", envString("NETCINE_MOVIEBOX_KEY_HEX"))
        buildConfigField("String", "MOVIEBOX_CERT", envString("NETCINE_MOVIEBOX_CERT"))
        buildConfigField("String", "MOVIEBOX_SALT", envString("NETCINE_MOVIEBOX_SALT"))
        // Supabase é opcional: sem URL/chave anon o app compila e funciona local/offline
        // (SupabaseBootstrap.cloud() devolve null e a conta na nuvem fica indisponível).
        // A chave service_role nunca entra no app; só os testes locais a recebem.
        buildConfigField("String", "SUPABASE_URL", envString("NETCINE_SUPABASE_URL"))
        buildConfigField("String", "SUPABASE_ANON_KEY", envString("NETCINE_SUPABASE_ANON_KEY"))
        // Client ID público (não é segredo): serverClientId do seletor nativo do Google.
        val googleClientId = System.getenv("NETCINE_GOOGLE_WEB_CLIENT_ID").orEmpty()
            .ifBlank { googleWebClientId }
        buildConfigField(
            "String",
            "GOOGLE_WEB_CLIENT_ID",
            "\"" + googleClientId.replace("\\", "\\\\").replace("\"", "\\\"") + "\"",
        )
        listOf(
            "NETCINE_SUPABASE_URL" to "netcine.supabase.url",
            "NETCINE_SUPABASE_ANON_KEY" to "netcine.supabase.anonKey",
            "NETCINE_SUPABASE_SERVICE_KEY" to "netcine.supabase.serviceKey",
        ).forEach { (envName, argName) ->
            System.getenv(envName)?.takeIf { it.isNotBlank() }?.let {
                testInstrumentationRunnerArguments[argName] = it
            }
        }

        ndk {
            abiFilters += if (emulatorTestAbi) listOf("x86_64")
            else listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // Duas edições do mesmo código: o app de celular e o app de TV.
    // A edição de TV tem pacote, número e telas próprios (BuildConfig.TV),
    // para poder conviver com a de celular e ser atualizada sozinha.
    flavorDimensions += "device"
    productFlavors {
        create("phone") {
            dimension = "device"
            versionCode = phoneVersionCode
            versionName = phoneVersionName
            buildConfigField("boolean", "TV", "false")
        }
        create("tv") {
            dimension = "device"
            applicationIdSuffix = ".tv"
            versionCode = tvVersionCode
            versionName = tvVersionName
            buildConfigField("boolean", "TV", "true")
        }
    }

    // Assinatura fixa: com a mesma chave em todas as versões, o Android instala
    // a atualização por cima da anterior e mantém listas, histórico e downloads.
    // No GitHub Actions a chave vem dos segredos do repositório; localmente, de
    // keystore/netcine.p12 (fora do controle de versão). O caminho vem de `chave`.
    if (chave.exists()) {
        signingConfigs {
            create("netcine") {
                storeFile = chave
                storeType = "PKCS12"
                storePassword = System.getenv("NETCINE_STORE_PASSWORD")
                keyAlias = System.getenv("NETCINE_KEY_ALIAS")
                keyPassword = System.getenv("NETCINE_KEY_PASSWORD")
            }
        }
    }

    // R8 (reduz e otimiza o código; costuma melhorar abertura e fluidez). Vem DESLIGADO:
    // para testar, compile com -Pnetcine.r8=true e confira o app inteiro (player, trailers,
    // Cast e núcleo Rust) antes de ligar de vez. As regras ficam em proguard-rules.pro.
    val useR8 = (project.findProperty("netcine.r8") as String?) == "true"

    buildTypes {
        release {
            // Release de verdade (não depurável): o Compose roda várias vezes mais rápido
            // que no Debug.
            isMinifyEnabled = useR8
            if (useR8) {
                proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            }
            isDebuggable = false
            // Produção NUNCA usa a chave de depuração: assinatura é obrigatória e a
            // ausência do keystore/segredos falha a tarefa de release (ver taskGraph).
            if (chave.exists()) signingConfig = signingConfigs.getByName("netcine")
        }
        debug {
            if (chave.exists()) signingConfig = signingConfigs.getByName("netcine")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        // Testes instrumentados de UI não dependem de animações do sistema.
        animationsDisabled = true
        // Robolectric: testes JVM com o ExoPlayer/Media3 reais e recursos Android.
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDir(torrentJniRoot.get().asFile.resolve("lib"))
        }
    }
}

// Garante que nenhuma variante release seja empacotada sem a chave e os segredos
// oficiais: sem fallback silencioso para debug nem APK não assinado.
gradle.taskGraph.whenReady {
    val pedeRelease = allTasks.any { t ->
        val n = t.name
        (n.startsWith("assemble") || n.startsWith("bundle") || n.startsWith("package")) && n.contains("Release")
    }
    if (pedeRelease) {
        if (!chave.exists()) {
            throw GradleException(
                "Build de produção exige o keystore de assinatura (netcine/keystore/netcine.p12 ou NETCINE_KEYSTORE).",
            )
        }
        val faltando = listOf("NETCINE_STORE_PASSWORD", "NETCINE_KEY_ALIAS", "NETCINE_KEY_PASSWORD")
            .filter { System.getenv(it).isNullOrBlank() }
        if (faltando.isNotEmpty()) {
            throw GradleException("Segredos de assinatura ausentes no ambiente: ${faltando.joinToString()}")
        }
    }
}

kotlin { compilerOptions { freeCompilerArgs.add("-opt-in=dev.chrisbanes.haze.ExperimentalHazeApi") } }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.foundation:foundation")

    implementation("androidx.activity:activity-compose:1.9.3")
    // Instala o perfil base (assets/dexopt/baseline.prof) já no primeiro uso em
    // aparelhos antigos; do Android 9 em diante o sistema também compila no install.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    // Desbloqueio por impressão digital: prompt nativo do sistema (adaptado ao sensor do
    // aparelho) com o PIN do perfil como alternativa. A biometria 1.4.0 dispensa FragmentActivity.
    implementation("androidx.biometric:biometric:1.4.0")
    implementation("androidx.biometric:biometric-compose:1.4.0")

    // Login Google nativo no celular (seletor de contas do sistema, sem abrir o navegador).
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.2.1")

    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.6.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.6.1")
    implementation("androidx.media3:media3-ui:1.6.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.6.1")
    implementation("androidx.media3:media3-transformer:1.6.1")
    // Decodificadores de áudio por software (AC3, E-AC3, DTS, TrueHD...): sem eles, vídeos
    // com esses áudios tocavam sem som em aparelhos que não têm o codec.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.6.1+2")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Conta e sincronização usam Supabase via REST (OkHttp + org.json).

    // Motor de torrent embutido (reprodução de fontes com audiodescrição).
    implementation("org.libtorrent4j:libtorrent4j:2.1.0-39")
    torrentNative("org.libtorrent4j:libtorrent4j-android-arm64:2.1.0-39")
    torrentNative("org.libtorrent4j:libtorrent4j-android-arm:2.1.0-39")

    // Google Cast: transmitir o vídeo para a TV (Chromecast e TVs com Google Cast).
    implementation("com.google.android.gms:play-services-cast-framework:21.5.0")

    // Vidro com desfoque real do fundo (Haze). Todos os módulos na mesma versão.
    implementation("dev.chrisbanes.haze:haze:2.2.0")
    implementation("dev.chrisbanes.haze:haze-blur:2.2.0")
    implementation("dev.chrisbanes.haze:haze-blur-materials:2.2.0")
    implementation("dev.chrisbanes.haze:haze-glass:2.2.0")

    // Testes: regras de trailer na JVM e fluxo completo no emulador Android.
    testImplementation("junit:junit:4.13.2")
    // Implementação real de org.json para os testes JVM (o android.jar só tem stubs).
    testImplementation("org.json:json:20240303")
    // Cliente Supabase Auth testado na JVM com servidor HTTP falso (sem rede real).
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // ExoPlayer/Media3 reais na JVM (sem emulador): seleção de faixas, overrides,
    // TrackGroups HLS/DASH e manifesto normalizado, com relógio/looper controlados.
    // SDK 34 (sandbox dos testes) e SDK 35 (carregamento do pacote do app pelo Robolectric).
    add("robolectricSdk34", "org.robolectric:android-all-instrumented:14-robolectric-10818077-i7")
    add("robolectricSdk35", "org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.media3:media3-test-utils:1.6.1")
    testImplementation("androidx.media3:media3-test-utils-robolectric:1.6.1")
    testImplementation("androidx.test:core:1.6.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.10.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
