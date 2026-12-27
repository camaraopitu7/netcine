package com.lumen.app.cloud

import android.content.Context
import android.os.Looper
import androidx.test.platform.app.InstrumentationRegistry
import com.lumen.app.AppPrefs
import com.lumen.app.ProfilePrefs
import com.lumen.app.SavedTitle
import com.lumen.app.UserData
import com.lumen.app.UserStore
import com.lumen.app.WatchEntry
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Infraestrutura dos testes instrumentados contra o Supabase local (CLI/Docker, API em
 * `http://<host>:54321`; no emulador Android o host da máquina é `10.0.2.2`).
 *
 * Argumentos de instrumentação (injetados pelo Gradle a partir do ambiente):
 *   -e netcine.supabase.url http://10.0.2.2:54321
 *   -e netcine.supabase.anonKey <anon>
 *   -e netcine.supabase.serviceKey <service_role>
 * Também aceita `netcine.supabase.host`/`netcine.supabase.port` como alternativa à URL.
 *
 * A chave anon vai no app; a service_role é usada exclusivamente por estes testes
 * (confirmar contas e inspecionar o estado remoto). Nunca usa credenciais reais.
 */
internal object CloudEmu {
    private val args get() = InstrumentationRegistry.getArguments()

    val host: String
        get() = args.getString("netcine.supabase.host")?.takeIf { it.isNotBlank() } ?: "10.0.2.2"
    val port: Int
        get() = args.getString("netcine.supabase.port")?.toIntOrNull() ?: 54321
    val baseUrl: String
        get() = args.getString("netcine.supabase.url")?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() }
            ?: "http://$host:$port"
    val anonKey: String
        get() = args.getString("netcine.supabase.anonKey")?.trim().orEmpty()
    val serviceKey: String
        get() = args.getString("netcine.supabase.serviceKey")?.trim().orEmpty()

    val config: SupabaseConfig
        get() {
            check(anonKey.isNotBlank()) {
                "Teste Supabase sem netcine.supabase.anonKey (defina NETCINE_SUPABASE_ANON_KEY)."
            }
            return SupabaseConfig(baseUrl, anonKey)
        }

    private const val PASSWORD = "Senha123!"
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    private val testSessions = CopyOnWriteArrayList<String>()
    private val sessionNames: MutableMap<CloudBackend, String> =
        Collections.synchronizedMap(IdentityHashMap())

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

    /** Executa e devolve a [CloudException] esperada (falha o teste se não houver erro). */
    fun expectCloudError(block: suspend () -> Unit): CloudException {
        try {
            runBlocking { block() }
        } catch (e: CloudException) {
            return e
        }
        throw AssertionError("Esperava CloudException, mas a operação concluiu sem erro.")
    }

    // ---------------------------------------------------------------- backends de teste

    /**
     * Cria um backend Supabase isolado (sessão em SharedPreferences própria), simulando
     * outro aparelho/conta no mesmo teste.
     */
    fun newCloud(tag: String): CloudBackend {
        val clean = tag.lowercase().filter { it.isLetterOrDigit() }.ifBlank { "test" }
        val sessionName = "netcine_supabase_test_${clean}_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val cloud = SupabaseBootstrap.cloudFor(context(), config, sessionName)
        testSessions += sessionName
        sessionNames[cloud] = sessionName
        return cloud
    }

    /** Encerra a sessão local do backend de teste (best-effort) e limpa suas preferências. */
    fun closeCloud(cloud: CloudBackend) {
        runCatching { runBlocking { cloud.auth.signOut() } }
        val name = sessionNames.remove(cloud)
        if (name != null) {
            AppPrefs.open(context(), name).edit().clear().commit()
            testSessions.remove(name)
        }
    }

    // ---------------------------------------------------------------- estado local Android

    /**
     * Limpa todo o armazenamento local do app (perfis, preferências de perfil, metadados
     * da nuvem e sessões de teste) e devolve um [UserStore] novo ligado ao [ProfilePrefs].
     */
    fun resetLocalState(): UserStore {
        val ctx = context()
        val names = listOf(
            UserStore.USERS_PREFS,
            UserStore.PROFILE_PREFS,
            AndroidCloudStorage.PREFS,
            SupabaseAuthRepository.PREFS_NAME,
        ) + testSessions.toList()
        names.forEach { name ->
            AppPrefs.open(ctx, name).edit().clear().commit()
        }
        testSessions.clear()
        sessionNames.clear()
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

    // ---------------------------------------------------------------- administração/Auth REST

    private fun requireService() {
        check(serviceKey.isNotBlank()) {
            "Teste Supabase sem netcine.supabase.serviceKey (defina NETCINE_SUPABASE_SERVICE_KEY)."
        }
    }

    private fun ownerRequest(builder: Request.Builder): Pair<Int, String> {
        requireService()
        val req = builder
            .header("apikey", serviceKey)
            .header("Authorization", "Bearer $serviceKey")
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            return resp.code to resp.body?.string().orEmpty()
        }
    }

    /**
     * Marca a conta como verificada via Admin API do GoTrue (service_role). O Supabase
     * local já autoconfirma no cadastro; isto garante o estado também em outros cenários.
     */
    fun verifyAccount(uid: String) {
        val url = "$baseUrl/auth/v1/admin/users/$uid"
        val body = JSONObject().put("email_confirm", true).toString()
        val (code, text) = ownerRequest(
            Request.Builder().url(url).put(body.toRequestBody(jsonMedia)),
        )
        assertTrue("não foi possível verificar a conta de teste (HTTP $code): $text", code in 200..299)
    }

    /** Obtém um access token via password grant (para chamadas REST diretas nos testes). */
    fun userToken(email: String, password: String = PASSWORD): String {
        val url = "$baseUrl/auth/v1/token?grant_type=password"
        val body = JSONObject().put("email", email).put("password", password).toString()
        val req = Request.Builder()
            .url(url)
            .header("apikey", anonKey)
            .header("Authorization", "Bearer $anonKey")
            .header("Content-Type", "application/json")
            .post(body.toRequestBody(jsonMedia))
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            assertTrue("login REST falhou (HTTP ${resp.code}): $text", resp.isSuccessful)
            return JSONObject(text).getString("access_token")
        }
    }

    /** GET/POST/PATCH/DELETE autenticado como usuário (chave anon + JWT). */
    fun restWithToken(
        token: String,
        method: String,
        pathAndQuery: String,
        body: String? = null,
    ): Pair<Int, String> {
        val url = "$baseUrl/${pathAndQuery.trimStart('/')}"
        val builder = Request.Builder()
            .url(url)
            .header("apikey", anonKey)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("Prefer", "return=representation")
        val media = jsonMedia
        when (method.uppercase()) {
            "GET" -> builder.get()
            "POST" -> builder.post((body ?: "{}").toRequestBody(media))
            "PATCH" -> builder.patch((body ?: "{}").toRequestBody(media))
            "DELETE" -> builder.delete()
            "PUT" -> builder.put((body ?: "{}").toRequestBody(media))
            else -> error("método não suportado: $method")
        }
        http.newCall(builder.build()).execute().use { resp ->
            return resp.code to resp.body?.string().orEmpty()
        }
    }

    /** Chama uma RPC como o usuário autenticado (validação real do servidor). */
    fun rpcAsUser(email: String, name: String, body: JSONObject): Pair<Int, String> =
        restWithToken(userToken(email), "POST", "rest/v1/rpc/$name", body.toString())

    fun isServiceError(res: Pair<Int, String>, expectedMessage: String? = null): Boolean {
        if (res.first !in 400..599) return false
        if (expectedMessage == null) return true
        return res.second.contains(expectedMessage, ignoreCase = true)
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

    // ---------------------------------------------------------------- inspeção remota (service_role)

    private fun ownerSelect(table: String, filters: List<Pair<String, String>>): Pair<Int, String> {
        val base = "$baseUrl/rest/v1/$table".toHttpUrlOrNull()
            ?: return 500 to "URL inválida: $baseUrl"
        val builder = base.newBuilder()
        for ((k, v) in filters) builder.addQueryParameter(k, v)
        builder.addQueryParameter(
            "order",
            if (table == "cloud_items") "kind.asc,doc_id.asc" else "device_id.asc",
        )
        builder.addQueryParameter("limit", "1000")
        val req = Request.Builder()
            .url(builder.build())
            .header("apikey", serviceKey)
            .header("Authorization", "Bearer $serviceKey")
            .header("Accept", "application/json")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            return resp.code to resp.body?.string().orEmpty()
        }
    }

    /**
     * Mantém a mesma forma de consulta dos testes antigos, agora sobre o PostgREST com
     * service_role: `users/{uid}/profiles/{pid}`, `.../profiles/{pid}/{history|saved|
     * ratings|trailers|preferences/{key}}`, `.../devices/{id}` e as coleções sem id.
     * Documento específico inexistente devolve 404; coleção devolve array JSON.
     */
    fun ownerGet(pathAndQuery: String): Pair<Int, String> {
        requireService()
        val path = pathAndQuery.substringBefore('?')
        val parts = path.split('/').filter { it.isNotBlank() }
        if (parts.size < 2 || parts[0] != "users") return 404 to ""
        val uid = parts[1]
        val rest = parts.drop(2)
        val filters = ArrayList<Pair<String, String>>()
        filters += "user_id" to "eq.$uid"
        val table: String
        var specific = false
        when (rest.firstOrNull()) {
            "profiles" -> {
                table = "cloud_items"
                val pid = rest.getOrNull(1)
                if (pid != null) filters += "profile_id" to "eq.$pid"
                when (val sub = rest.getOrNull(2)) {
                    null -> {
                        filters += "kind" to "eq.PROFILE"
                        specific = pid != null
                    }
                    "history", "saved", "ratings", "trailers", "preferences" -> {
                        val kind = when (sub) {
                            "history" -> "HISTORY"
                            "saved" -> "SAVED"
                            "ratings" -> "RATING"
                            "trailers" -> "TRAILER"
                            else -> "PREFERENCE"
                        }
                        filters += "kind" to "eq.$kind"
                        if (sub == "preferences") {
                            val key = rest.getOrNull(3)
                            if (key != null) {
                                filters += "key" to "eq.$key"
                                specific = true
                            }
                            if (rest.size > 4) return 404 to ""
                        } else if (rest.size > 3) {
                            return 404 to ""
                        }
                    }
                    else -> return 404 to ""
                }
            }
            "devices" -> {
                table = "cloud_devices"
                val id = rest.getOrNull(1)
                if (id != null) {
                    filters += "device_id" to "eq.$id"
                    specific = true
                }
                if (rest.size > 2) return 404 to ""
            }
            else -> return 404 to ""
        }
        val (code, body) = ownerSelect(table, filters)
        if (code != 200) return code to body
        val arr = runCatching { JSONArray(body) }.getOrNull() ?: return 500 to body
        if (arr.length() == 0) return 404 to "[]"
        return 200 to if (specific) arr.getJSONObject(0).toString() else arr.toString()
    }

    fun ownerDocExists(uid: String, relativePath: String): Boolean =
        ownerGet("users/$uid/$relativePath").first == 200

    fun ownerProfileDeleted(uid: String, profileId: String): Boolean {
        val (code, body) = ownerGet("users/$uid/profiles/$profileId")
        if (code != 200) return false
        return runCatching { JSONObject(body).optBoolean("deleted", false) }.getOrDefault(false)
    }

    fun ownerDocumentCount(uid: String, collectionRelativePath: String): Int {
        val (code, body) = ownerGet("users/$uid/$collectionRelativePath")
        if (code != 200) return 0
        val arr = runCatching { JSONArray(body) }.getOrNull()
        if (arr != null) return arr.length()
        return if (body.trim().startsWith("{")) 1 else 0
    }

    fun ownerDocuments(uid: String, collectionRelativePath: String): JSONArray {
        val (code, body) = ownerGet("users/$uid/$collectionRelativePath")
        if (code != 200) return JSONArray()
        return runCatching { JSONArray(body) }.getOrNull() ?: JSONArray()
    }

    fun ownerDeviceRevoked(uid: String, deviceId: String): Boolean {
        val (code, body) = ownerGet("users/$uid/devices/$deviceId")
        if (code != 200) return false
        return runCatching { JSONObject(body).optBoolean("revoked", false) }.getOrDefault(false)
    }

    /** Concatena o JSON do perfil, dos itens e dos dispositivos da conta (visão service_role). */
    fun ownerProfileDump(uid: String, profileId: String): String {
        val sb = StringBuilder()
        val (itemCode, items) = ownerSelect(
            "cloud_items",
            listOf("user_id" to "eq.$uid", "profile_id" to "eq.$profileId"),
        )
        if (itemCode == 200) sb.append(items).append('\n')
        val (devCode, devices) = ownerSelect("cloud_devices", listOf("user_id" to "eq.$uid"))
        if (devCode == 200) sb.append(devices).append('\n')
        return sb.toString()
    }

    /** Nomes de campos presentes no JSON remoto (inclusive mapas aninhados). */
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
