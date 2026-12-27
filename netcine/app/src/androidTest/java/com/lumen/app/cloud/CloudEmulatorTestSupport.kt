package com.lumen.app.cloud

import android.content.Context
import android.os.Looper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.lumen.app.AppPrefs
import com.lumen.app.ProfilePrefs
import com.lumen.app.SavedTitle
import com.lumen.app.UserData
import com.lumen.app.UserStore
import com.lumen.app.WatchEntry
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Infraestrutura dos testes instrumentados da Fase 4 contra o Firebase Emulator Suite
 * (Auth 9099 e Firestore 8080 no host da máquina; no emulador Android o host é
 * `10.0.2.2`). Pode ser sobrescrito por argumentos de instrumentação:
 *   -e netcine.firebase.host 127.0.0.1   (ex.: com `adb reverse tcp:9099`/`tcp:8080`)
 *
 * Nunca usa credenciais reais: projeto `demo-netcine` e e-mails aleatórios em
 * `example.com`. O token `Bearer owner` só existe no Firestore Emulator (bypass de
 * regras) e é usado exclusivamente para inspecionar o estado remoto nos asserts.
 */
internal object CloudEmu {
    private val args get() = InstrumentationRegistry.getArguments()

    val host: String
        get() = args.getString("netcine.firebase.host")?.takeIf { it.isNotBlank() } ?: "10.0.2.2"
    val authPort: Int
        get() = args.getString("netcine.firebase.authPort")?.toIntOrNull() ?: 9099
    val firestorePort: Int
        get() = args.getString("netcine.firebase.firestorePort")?.toIntOrNull() ?: 8080

    const val PROJECT_ID = "demo-netcine"
    private const val DEMO_API_KEY = "demo-api-key"
    private const val DEMO_APP_ID_BASE = "1:1234567890:android:netcine"
    private const val PASSWORD = "Senha123!"

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    fun context(): Context =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext

    // ---------------------------------------------------------------- apoio JUnit/corrotinas

    /** Lê/executa algo na thread principal (onde o estado Compose do CloudManager é alterado). */
    fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val inst = InstrumentationRegistry.getInstrumentation()
        val holder = java.util.concurrent.atomic.AtomicReference<Result<T>?>(null)
        inst.runOnMainSync {
            holder.set(runCatching(block))
        }
        return holder.get()!!.getOrThrow()
    }

    fun awaitUntil(message: String, timeoutMs: Long = 30_000L, stepMs: Long = 50L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (runCatching(condition).getOrDefault(false)) return
            Thread.sleep(stepMs)
        }
        assertTrue("Tempo esgotado: $message", runCatching(condition).getOrDefault(false))
    }

    suspend fun <T> awaitTask(task: Task<T>): T = try {
        Tasks.await(task, 25, TimeUnit.SECONDS)
    } catch (e: java.util.concurrent.ExecutionException) {
        // Tasks.await embrulha a falha da Task; devolvemos a causa real (ex.:
        // FirebaseFirestoreException com o código das regras) para o teste inspecionar.
        throw e.cause ?: e
    }

    /** Executa e devolve a [CloudException] esperada (falha o teste se não houver erro). */
    fun expectCloudError(block: suspend () -> Unit): CloudException {
        try {
            runBlocking { block() }
        } catch (e: CloudException) {
            return e
        }
        throw AssertionError("Esperava CloudException, mas a operação concluiu sem erro.")
    }

    // ---------------------------------------------------------------- Firebase/App de teste

    /**
     * Cria um FirebaseApp isolado (nome único) apontando Auth e Firestore para os emuladores.
     *
     * A apiKey também é única por app: o SDK do Firebase Auth mantém em cache estático a
     * configuração de emulador por apiKey e, ao reutilizar a mesma chave, tentaria resetar
     * a configuração de um FirebaseApp já deletado no teste anterior ("FirebaseApp was
     * deleted"). O Auth Emulator não usa a apiKey para separar contas (o projeto demo é
     * único), então dois apps do mesmo teste continuam vendo a mesma conta.
     */
    fun newApp(tag: String): FirebaseApp {
        val cleanTag = tag.lowercase().filter { it.isLetterOrDigit() }.ifBlank { "test" }
        val suffix = UUID.randomUUID().toString()
        val name = "netcine-cloud-$cleanTag-$suffix"
        val options = FirebaseOptions.Builder()
            .setProjectId(PROJECT_ID)
            .setApplicationId("$DEMO_APP_ID_BASE:$cleanTag")
            .setApiKey("$DEMO_API_KEY-$suffix")
            .build()
        val app = requireNotNull(FirebaseApp.initializeApp(context(), options, name)) {
            "Não foi possível inicializar o FirebaseApp de teste."
        }
        FirebaseAuth.getInstance(app).useEmulator(host, authPort)
        FirebaseFirestore.getInstance(app).useEmulator(host, firestorePort)
        return app
    }

    fun cloudFor(app: FirebaseApp): FirebaseCloud =
        FirebaseBootstrap.cloudFor(app, FirebaseFirestore.getInstance(app))

    fun firestoreFor(app: FirebaseApp): FirebaseFirestore = FirebaseFirestore.getInstance(app)

    fun closeApp(app: FirebaseApp) {
        runCatching { FirebaseAuth.getInstance(app).signOut() }
        runCatching { app.delete() }
    }

    // ---------------------------------------------------------------- estado local Android

    /**
     * Limpa todo o armazenamento local do app (perfis, preferências de perfil e metadados
     * da nuvem) e devolve um [UserStore] novo com o diretório ligado ao [ProfilePrefs].
     * Não toca no FirebaseAuth persistido de cada FirebaseApp (cada teste usa nome novo).
     */
    fun resetLocalState(): UserStore {
        val ctx = context()
        listOf(UserStore.USERS_PREFS, UserStore.PROFILE_PREFS, AndroidCloudStorage.PREFS).forEach { name ->
            AppPrefs.open(ctx, name).edit().clear().commit()
        }
        ProfilePrefs.setSyncableChangedListener(null)
        ProfilePrefs.init(ctx)
        val users = UserStore(ctx)
        users.prepare()
        ProfilePrefs.bindDirectory(users.directory)
        return users
    }

    fun uniqueEmail(prefix: String = "netcine"): String {
        val rand = UUID.randomUUID().toString().replace("-", "").take(10)
        return "$prefix-${System.currentTimeMillis()}-$rand@example.com".lowercase()
    }

    fun defaultPassword(): String = PASSWORD

    /**
     * Marca a conta como verificada no Auth Emulator (endpoint administrativo com
     * `Bearer owner`, exclusivo do emulador). As regras do Firestore e o app exigem
     * `email_verified == true`; sem isso o sync é bloqueado como deve ser.
     */
    fun verifyAccount(uid: String) {
        val url = "http://$host:$authPort/identitytoolkit.googleapis.com/v1/projects/$PROJECT_ID/accounts:update?key=$DEMO_API_KEY"
        val body = JSONObject().put("localId", uid).put("emailVerified", true).toString()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer owner")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { resp ->
            assertTrue("não foi possível verificar a conta de teste no emulador (HTTP ${resp.code})", resp.isSuccessful)
        }
    }

    // ---------------------------------------------------------------- fixtures de perfil

    fun savedTitle(
        id: String,
        name: String,
        type: String = "movie",
        genres: List<String> = listOf("Drama"),
    ): SavedTitle = SavedTitle(
        id = id,
        type = type,
        name = name,
        poster = "https://img.example/poster.jpg",
        background = "https://img.example/backdrop.jpg",
        genres = genres,
        releaseInfo = "2020",
        ageRating = "14",
    )

    fun watchEntry(
        key: String,
        id: String,
        name: String,
        pos: Long,
        dur: Long,
        t: Long,
        done: Boolean = false,
        updatedAt: Long = t,
        type: String = "movie",
        season: Int = 0,
        episode: Int = 0,
        epTitle: String = "",
        videoId: String = "vid-$id",
        genres: List<String> = listOf("Drama"),
    ): WatchEntry = WatchEntry(
        key = key,
        id = id,
        type = type,
        name = name,
        poster = "https://img.example/poster.jpg",
        background = "https://img.example/backdrop.jpg",
        genres = genres,
        season = season,
        episode = episode,
        epTitle = epTitle,
        pos = pos,
        dur = dur,
        t = t,
        done = done,
        releaseInfo = "2020",
        ageRating = "14",
        videoId = videoId,
        updatedAt = updatedAt,
        completedAt = if (done) updatedAt else null,
    )

    // ---------------------------------------------------------------- inspeção remota (owner)

    /**
     * GET autenticado como `Bearer owner` no Firestore Emulator (bypass de regras).
     * Devolve (código HTTP, corpo). Caminho relativo a `.../databases/(default)/documents/`.
     */
    fun ownerGet(pathAndQuery: String): Pair<Int, String> {
        val url = "http://$host:$firestorePort/v1/projects/$PROJECT_ID/databases/(default)/documents/$pathAndQuery"
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer owner")
            .get()
            .build()
        http.newCall(request).execute().use { resp ->
            return resp.code to (resp.body?.string().orEmpty())
        }
    }

    fun ownerDocExists(uid: String, relativePath: String): Boolean =
        ownerGet("users/$uid/$relativePath").first == 200

    fun ownerProfileDeleted(uid: String, profileId: String): Boolean {
        val (code, body) = ownerGet("users/$uid/profiles/$profileId")
        if (code != 200) return false
        return runCatching {
            JSONObject(body).getJSONObject("fields").getJSONObject("deleted").getBoolean("booleanValue")
        }.getOrDefault(false)
    }

    fun ownerDocumentCount(uid: String, collectionRelativePath: String): Int {
        val (code, body) = ownerGet("users/$uid/$collectionRelativePath?pageSize=300")
        if (code != 200) return 0
        val arr = runCatching { JSONObject(body).optJSONArray("documents") }.getOrNull() ?: return 0
        return arr.length()
    }

    fun ownerDocuments(uid: String, collectionRelativePath: String): JSONArray {
        val (code, body) = ownerGet("users/$uid/$collectionRelativePath?pageSize=300")
        if (code != 200) return JSONArray()
        return runCatching { JSONObject(body).optJSONArray("documents") }.getOrNull() ?: JSONArray()
    }

    /** Concatena o JSON bruto do perfil, das subcoleções de itens e dos dispositivos. */
    fun ownerProfileDump(uid: String, profileId: String): String {
        val paths = listOf(
            "users/$uid/profiles/$profileId",
            "users/$uid/profiles/$profileId/history",
            "users/$uid/profiles/$profileId/saved",
            "users/$uid/profiles/$profileId/ratings",
            "users/$uid/profiles/$profileId/trailers",
            "users/$uid/profiles/$profileId/preferences",
            "users/$uid/devices",
        )
        val sb = StringBuilder()
        for (path in paths) {
            val (code, body) = ownerGet("$path?pageSize=300")
            if (code == 200) sb.append(body).append('\n')
        }
        return sb.toString()
    }

    /** Nomes de campos presentes no dump REST do Firestore (inclusive mapas aninhados). */
    fun collectFieldNames(dump: String): Set<String> {
        val out = LinkedHashSet<String>()
        val re = Regex("\"([A-Za-z0-9_]+)\"\\s*:")
        for (m in re.findAll(dump)) out += m.groupValues[1]
        return out
    }
}

/** Storage em memória para simular o segundo aparelho no mesmo processo de teste. */
internal class InMemoryCloudStores :
    CloudSyncMetaStore,
    CloudConflictArchive,
    CloudMigrationBackup {
    private val metas = LinkedHashMap<String, ProfileSyncMeta>()
    private val backups = LinkedHashMap<String, LocalProfileSnapshot>()
    val archived = ArrayList<CloudConflictInfo>()

    private fun metaKey(uid: String, profileId: String) = "$uid|$profileId"

    override fun load(uid: String, profileId: String): ProfileSyncMeta? = metas[metaKey(uid, profileId)]

    override fun save(uid: String, profileId: String, meta: ProfileSyncMeta): Boolean {
        metas[metaKey(uid, profileId)] = meta
        return true
    }

    override fun remove(uid: String, profileId: String) {
        metas.remove(metaKey(uid, profileId))
    }

    override fun archive(info: CloudConflictInfo, at: Long, uid: String) {
        archived += info
    }

    override fun backupOnce(profileId: String, snapshot: LocalProfileSnapshot) {
        if (profileId !in backups) backups[profileId] = snapshot
    }

    override fun hasBackup(profileId: String): Boolean = profileId in backups

    fun conflictsFor(kind: CloudItemKind, key: String): List<CloudConflictInfo> =
        archived.filter { it.ref.kind == kind && it.ref.key == key }
}

/** Snapshot local em memória do "segundo aparelho". */
internal data class DeviceB(
    val gateway: CloudGateway,
    var snapshot: LocalProfileSnapshot,
    val stores: InMemoryCloudStores = InMemoryCloudStores(),
) {
    suspend fun sync(uid: String, source: String = "device-2"): CloudSyncOutcome {
        val engine = CloudSyncEngine(gateway, stores, stores, stores)
        val out = engine.syncProfile(uid, snapshot, source)
        if (!out.detached && out.local != null) snapshot = out.local
        return out
    }

    suspend fun deleteRemoteProfile(uid: String): Boolean {
        val engine = CloudSyncEngine(gateway, stores, stores, stores)
        return engine.deleteRemoteProfile(uid, snapshot.profileId, "device-2")
    }
}
