package com.lumen.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class AppUpdate(
    val version: String,
    val apkUrl: String,
    val htmlUrl: String,
    val assetName: String,
    val size: Long,
    /** SHA-256 publicado pelo release (SHA256SUMS.txt); nulo em releases antigos. */
    val sha256: String? = null,
)

/** Estado em memória compartilhado entre a tela e o serviço de atualização em segundo plano. */
object UpdateRuntime {
    @Volatile var appResumed: Boolean = false
    @Volatile var dialogActive: Boolean = false
    /** Versão que o aviso de atualização pronta pediu para instalar ao ser tocado. */
    var installRequested by mutableStateOf<String?>(null)
    /**
     * Versão que já abriu o instalador do sistema nesta sessão. Voltar do instalador
     * (mesmo sem concluir) não reabre o pop-up nem baixa o APK de novo em looping;
     * uma nova abertura do app ou a verificação manual nas Configurações mostram de novo.
     */
    @Volatile var skipVersion: String? = null
}

sealed class UpdateCheck {
    data class Found(val update: AppUpdate) : UpdateCheck()
    object UpToDate : UpdateCheck()
    object Failed : UpdateCheck()
}

object AppUpdateChecker {
    private const val REPO = "https://github.com/camaraopitu7/netcine"
    private const val REPO_API = "https://api.github.com/repos/camaraopitu7/netcine/releases?per_page=30"
    private const val RELEASES_ATOM = "$REPO/releases.atom"
    private const val PREF = "app_update"
    private const val CACHE_MS = 60_000L

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private data class RemoteRelease(
        val phoneVersion: String,
        val tvVersion: String,
        val tag: String,
        val htmlUrl: String,
    )

    @Volatile private var cacheAt = 0L
    @Volatile private var cacheRelease: RemoteRelease? = null
    @Volatile private var cacheHasValue = false

    private val entryRe = Regex("""<entry\b[^>]*>(.*?)</entry>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val titleRe = Regex("""<title\b[^>]*>(.*?)</title>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val linkRe = Regex("""<link\b[^>]*href="([^"]+)"[^>]*>""", RegexOption.IGNORE_CASE)
    private val phoneTitleRe = Regex("""Android\s+V?(\d+(?:\.\d+){1,3})""", RegexOption.IGNORE_CASE)
    private val tvTitleRe = Regex("""TV\s+V?(\d+(?:\.\d+){1,3})""", RegexOption.IGNORE_CASE)
    private val tagRe = Regex("""v(\d+(?:\.\d+){1,3})-tv(\d+(?:\.\d+){1,3})""", RegexOption.IGNORE_CASE)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun ignoredVersion(ctx: Context): String = prefs(ctx).getString("ignored", "") ?: ""

    fun ignore(ctx: Context, version: String) {
        prefs(ctx).edit().putString("ignored", version).apply()
    }

    fun clearIgnore(ctx: Context) {
        prefs(ctx).edit().remove("ignored").apply()
    }

    /** Atualização automática: ligada por padrão, o usuário pode desligar nas Configurações. */
    fun autoUpdateEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("auto", true)

    fun setAutoUpdate(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean("auto", enabled).apply()
    }

    private fun bestRemote(list: List<RemoteRelease>): RemoteRelease? {
        var best: RemoteRelease? = null
        for (rel in list) {
            val cur = best
            if (cur == null) {
                best = rel
                continue
            }
            val v = if (BuildConfig.TV) rel.tvVersion else rel.phoneVersion
            val bv = if (BuildConfig.TV) cur.tvVersion else cur.phoneVersion
            if (isNewer(v, bv)) best = rel
        }
        return best
    }

    /** Lê o feed Atom público do GitHub (não consome o limite de 60 chamadas/hora da API). */
    private fun parseAtom(xml: String): RemoteRelease? {
        val releases = ArrayList<RemoteRelease>()
        for (m in entryRe.findAll(xml)) {
            val block = m.groupValues[1]
            val title = (titleRe.find(block)?.groupValues?.get(1) ?: "")
                .trim()
                .replace("&amp;", "&")
                .replace("&#39;", "'")
                .replace("&quot;", "\"")
            val link = (linkRe.find(block)?.groupValues?.get(1) ?: "")
                .trim()
                .replace("&amp;", "&")
            val tag = link.substringAfter("/releases/tag/", "").trim('/')
            if (tag.isBlank()) continue
            val tm = tagRe.find(tag)
            val phone = phoneTitleRe.find(title)?.groupValues?.get(1) ?: tm?.groupValues?.get(1) ?: continue
            val tv = tvTitleRe.find(title)?.groupValues?.get(1) ?: tm?.groupValues?.get(2) ?: continue
            val html = link.ifBlank { "$REPO/releases/tag/$tag" }
            releases.add(RemoteRelease(phone, tv, tag, html))
        }
        return bestRemote(releases)
    }

    /** Alternativa pela API do GitHub, usada só se o feed Atom falhar. */
    private fun parseApi(json: String): RemoteRelease? {
        val arr = JSONArray(json)
        val releases = ArrayList<RemoteRelease>()
        for (i in 0 until arr.length()) {
            val rel = arr.optJSONObject(i) ?: continue
            if (rel.optBoolean("draft", false)) continue
            val tag = rel.optString("tag_name")
            val title = rel.optString("name")
            val tm = tagRe.find(tag)
            val phone = phoneTitleRe.find(title)?.groupValues?.get(1) ?: tm?.groupValues?.get(1) ?: continue
            val tv = tvTitleRe.find(title)?.groupValues?.get(1) ?: tm?.groupValues?.get(2) ?: continue
            val html = rel.optString("html_url").ifBlank { "$REPO/releases/tag/$tag" }
            releases.add(RemoteRelease(phone, tv, tag, html))
        }
        return bestRemote(releases)
    }

    private fun fetchAtom(): RemoteRelease? {
        val req = Request.Builder()
            .url(RELEASES_ATOM)
            .header("Accept", "application/atom+xml, application/xml;q=0.9, */*;q=0.8")
            .header("Cache-Control", "no-cache")
            .header("User-Agent", "Netcine/${BuildConfig.VERSION_NAME}")
            .build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            return parseAtom(r.body?.boundedText().orEmpty())
        }
    }

    private fun fetchApi(): RemoteRelease? {
        val req = Request.Builder()
            .url(REPO_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Netcine/${BuildConfig.VERSION_NAME}")
            .build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            return parseApi(r.body?.boundedText().orEmpty())
        }
    }

    suspend fun checkDetailed(ctx: Context, respectIgnored: Boolean = true, force: Boolean = false): UpdateCheck = withContext(Dispatchers.IO) {
        try {
            val now = System.currentTimeMillis()
            var remote: RemoteRelease? = null
            if (!force && cacheHasValue && now - cacheAt < CACHE_MS) {
                remote = cacheRelease
            } else {
                remote = runCatching { fetchAtom() }.getOrNull()
                if (remote == null) remote = fetchApi()
                cacheRelease = remote
                cacheAt = now
                cacheHasValue = remote != null
            }
            val rel = remote ?: return@withContext UpdateCheck.Failed
            val version = if (BuildConfig.TV) rel.tvVersion else rel.phoneVersion
            if (!isNewer(version, BuildConfig.VERSION_NAME)) {
                UpdateCheck.UpToDate
            } else if (respectIgnored && version == ignoredVersion(ctx)) {
                UpdateCheck.UpToDate
            } else {
                val assetName = if (BuildConfig.TV) "Netcine-TV-$version.apk" else "Netcine-Android-$version.apk"
                val base = "$REPO/releases/download/${rel.tag}"
                val apkUrl = "$base/$assetName"
                val sha256 = fetchChecksum("$base/SHA256SUMS.txt", assetName)
                UpdateCheck.Found(AppUpdate(version, apkUrl, rel.htmlUrl, assetName, 0L, sha256))
            }
        } catch (_: Throwable) {
            UpdateCheck.Failed
        }
    }

    /** Lê o SHA-256 do APK em SHA256SUMS.txt (formato do `sha256sum`). Nulo se ausente/inválido. */
    private fun fetchChecksum(url: String, assetName: String): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Netcine/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return null
                val text = r.body?.boundedText(64L * 1024L).orEmpty()
                val lineRe = Regex("""^([0-9a-fA-F]{64})\s+\*?(.+?)\s*$""")
                text.lineSequence().mapNotNull { lineRe.find(it.trim()) }.firstOrNull { m ->
                    m.groupValues[2].trim() == assetName
                }?.groupValues?.get(1)?.lowercase()
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** SHA-256 em streaming (não carrega o APK inteiro na memória). */
    fun sha256Of(file: File): String? = try {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Throwable) {
        null
    }

    suspend fun check(ctx: Context, respectIgnored: Boolean = true, force: Boolean = false): AppUpdate? =
        (checkDetailed(ctx, respectIgnored, force) as? UpdateCheck.Found)?.update

    fun versionFromName(name: String): String? {
        val re = Regex("""(\d+\.\d+\.\d+)""")
        return re.find(name)?.groupValues?.get(1)
    }

    fun isNewer(a: String, b: String): Boolean {
        val pa = a.split(".").map { it.toIntOrNull() ?: 0 }
        val pb = b.split(".").map { it.toIntOrNull() ?: 0 }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va > vb
        }
        return false
    }

    /** APKs de atualização ficam em filesDir (não em cacheDir), para não sumirem ao limpar o cache. */
    fun updatesDir(ctx: Context): File = File(ctx.filesDir, "updates").apply { mkdirs() }

    fun apkFile(ctx: Context, version: String): File {
        val dir = updatesDir(ctx)
        val name = if (BuildConfig.TV) "Netcine-TV-$version.apk" else "Netcine-Android-$version.apk"
        return File(dir, name)
    }

    fun findDownloaded(ctx: Context, update: AppUpdate): File? {
        val f = apkFile(ctx, update.version)
        if (!f.exists() || f.length() <= 0L) return null
        if (update.size > 0 && f.length() != update.size) return null
        val expected = update.sha256
        if (!expected.isNullOrBlank() && !expected.equals(sha256Of(f), ignoreCase = true)) {
            // Arquivo trocado ou corrompido: apaga e baixa de novo.
            deleteFile(f)
            return null
        }
        if (!isTrustedApk(ctx, f, update.version)) {
            // Arquivo corrompido ou trocado: apaga e baixa de novo.
            deleteFile(f)
            return null
        }
        return f
    }

    @Suppress("DEPRECATION")
    private fun signingFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun signersOf(info: android.content.pm.PackageInfo): List<ByteArray> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val si = info.signingInfo ?: return emptyList()
            return si.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
        }
        return info.signatures?.map { it.toByteArray() }.orEmpty()
    }

    /**
     * Confere se o APK é mesmo uma atualização deste aplicativo (mesmo pacote,
     * versão pedida e assinado pelas mesmas chaves da versão instalada). O
     * Android também recusa assinatura diferente na instalação, mas verificar
     * antes evita guardar/executar um arquivo adulterado e cobre o instalador
     * silencioso com root.
     */
    fun isTrustedApk(ctx: Context, file: File, version: String? = null): Boolean {
        if (!file.exists() || file.length() <= 0L) return false
        return try {
            val pm = ctx.packageManager
            val archive = pm.getPackageArchiveInfo(file.absolutePath, signingFlags()) ?: return false
            if (archive.packageName != ctx.packageName) return false
            if (version != null && archive.versionName != version) return false
            val own = pm.getPackageInfo(ctx.packageName, signingFlags())
            val ownSigners = signersOf(own)
            val apkSigners = signersOf(archive)
            if (ownSigners.isEmpty() || apkSigners.isEmpty()) return false
            ownSigners.all { o -> apkSigners.any { a -> MessageDigest.isEqual(o, a) } } &&
                apkSigners.all { a -> ownSigners.any { o -> MessageDigest.isEqual(o, a) } }
        } catch (_: Throwable) {
            false
        }
    }

    fun deleteFile(file: File?) {
        if (file == null) return
        runCatching { if (file.exists()) file.delete() }
    }

    /** Remove APK/part de versões já instaladas (ou iguais à instalada) e downloads incompletos. */
    fun cleanupOldApks(ctx: Context) {
        for (dir in listOf(File(ctx.filesDir, "updates"), File(ctx.cacheDir, "updates"))) {
            val list = dir.listFiles() ?: continue
            for (f in list) {
                val v = versionFromName(f.name)
                val incomplete = f.name.endsWith(".part") || f.name.endsWith(".tmp")
                if (incomplete || v == null || !isNewer(v, BuildConfig.VERSION_NAME)) {
                    runCatching { f.delete() }
                }
            }
        }
    }

    /** Apaga todos os APKs guardados para atualização (usado ao finalizar/cancelar a instalação). */
    fun clearUpdates(ctx: Context) {
        for (dir in listOf(File(ctx.filesDir, "updates"), File(ctx.cacheDir, "updates"))) {
            val list = dir.listFiles() ?: continue
            for (f in list) runCatching { f.delete() }
        }
    }

    fun hasInstallPermission(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

    fun unknownSourcesIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Abre a tela do instalador do Android. Devolve false (e manda para as permissões) se faltar permissão. */
    fun install(ctx: Context, file: File): Boolean {
        if (!file.exists()) return false
        if (!isTrustedApk(ctx, file)) return false
        if (!hasInstallPermission(ctx)) {
            runCatching { ctx.startActivity(unknownSourcesIntent(ctx)) }
            return false
        }
        return runCatching {
            ctx.startActivity(installIntent(ctx, file))
            true
        }.getOrDefault(false)
    }

    fun installIntent(ctx: Context, file: File): Intent {
        val uri: Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            // O ClipData garante a permissão de leitura também em instaladores/OEMs que
            // olham só o clip em vez do data.
            clipData = android.content.ClipData.newUri(ctx.contentResolver, "apk", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}

/**
 * Baixa o APK da atualização em streaming, reportando bytes reais (baixado/total).
 * [cancel] cancela a chamada e apaga o arquivo parcial; falhas também apagam tudo.
 */
class ApkDownloader(private val ctx: Context) {
    @Volatile private var call: Call? = null
    @Volatile private var cancelled = false

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun cancel() {
        cancelled = true
        runCatching { call?.cancel() }
    }

    suspend fun download(update: AppUpdate, onProgress: suspend (Long, Long) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = AppUpdateChecker.updatesDir(ctx)
        val out = AppUpdateChecker.apkFile(ctx, update.version)
        val tmp = File(dir, out.name + ".part")
        try {
            runCatching { if (tmp.exists()) tmp.delete() }
            // O APK completo de um download anterior só é trocado no final: se este
            // tentativa falhar ou for cancelada, ele continua disponível.
            val req = Request.Builder()
                .url(update.apkUrl)
                .header("User-Agent", "Netcine/${BuildConfig.VERSION_NAME}")
                .build()
            val c = client.newCall(req)
            call = c
            c.execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                if (!resp.request.url.isHttps) throw IOException("Conexão insegura")
                val body = resp.body ?: throw IOException("Sem resposta")
                val headerTotal = body.contentLength().takeIf { it > 0L } ?: 0L
                val total = if (headerTotal > 0L) headerTotal else update.size
                var done = 0L
                var lastPost = 0L
                body.byteStream().use { input ->
                    tmp.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (cancelled || !isActive) throw IOException("Cancelado")
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - lastPost >= 90L) {
                                lastPost = now
                                val t = if (total > 0L) total else done
                                withContext(Dispatchers.Main.immediate) { onProgress(done, t) }
                            }
                        }
                        output.flush()
                    }
                }
                if (cancelled || !isActive) throw IOException("Cancelado")
                // Um download cortado no meio não pode virar um APK "pronto": confere o
                // tamanho anunciado e a assinatura ZIP (todo APK é um ZIP: começa com "PK").
                if (headerTotal > 0L && done != headerTotal) throw IOException("Download incompleto")
                if (done <= 0L) throw IOException("Arquivo vazio")
                val head = ByteArray(2)
                java.io.FileInputStream(tmp).use { input -> input.read(head) }
                if (head[0] != 'P'.code.toByte() || head[1] != 'K'.code.toByte()) {
                    throw IOException("O arquivo baixado não parece um APK válido")
                }
                if (!tmp.renameTo(out)) {
                    tmp.copyTo(out, overwrite = true)
                    runCatching { tmp.delete() }
                }
                // Confere integridade (SHA-256 do release, quando publicado),
                // pacote, versão e assinatura antes de dar o download por pronto.
                val expected = update.sha256
                if (!expected.isNullOrBlank()) {
                    val actual = AppUpdateChecker.sha256Of(out)
                    if (!expected.equals(actual, ignoreCase = true)) {
                        runCatching { out.delete() }
                        throw IOException("O checksum do APK não confere")
                    }
                }
                if (!AppUpdateChecker.isTrustedApk(ctx, out, update.version)) {
                    runCatching { out.delete() }
                    throw IOException("O APK baixado não é uma atualização assinada do Netcine")
                }
                withContext(Dispatchers.Main.immediate) { onProgress(done, if (total > 0L) total else done) }
                out
            }
        } catch (t: Throwable) {
            runCatching { if (tmp.exists()) tmp.delete() }
            throw t
        } finally {
            call = null
        }
    }
}

/** Avisos do atualizador: nova versão disponível (para baixar no app) ou já baixada. */
object UpdateNotifier {
    private const val CHANNEL = "netcine_update"
    private const val NOTIF_READY_ID = 9001
    private const val NOTIF_AVAILABLE_ID = 9002

    private fun channel(ctx: Context): NotificationManager? {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return null
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Atualizações do aplicativo", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Avisa quando há uma nova versão do Netcine para baixar ou instalar."
                },
            )
        }
        return nm
    }

    private fun launchIntent(ctx: Context, version: String?, openInstaller: Boolean): PendingIntent {
        val launch = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (openInstaller) launch.putExtra("install_update", version)
        InternalLaunch.putExtra(launch, ctx)
        return PendingIntent.getActivity(
            ctx, if (openInstaller) 77 else 78, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Avisa que há atualização; o download e a instalação acontecem com o app aberto. */
    fun notifyAvailable(ctx: Context, update: AppUpdate) {
        val nm = channel(ctx) ?: return
        val pi = launchIntent(ctx, null, openInstaller = false)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Atualização disponível")
            .setContentText("NetCine V${update.version} está disponível. Toque para baixar e instalar.")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(NOTIF_AVAILABLE_ID, n) }
    }

    fun notifyReady(ctx: Context, update: AppUpdate, file: File) {
        val nm = channel(ctx) ?: return
        val pi = launchIntent(ctx, update.version, openInstaller = true)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Atualização disponível")
            .setContentText("NetCine V${update.version} já baixada. Toque para instalar.")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(NOTIF_READY_ID, n) }
    }
}

/**
 * Serviço agendado pelo JobScheduler: verifica o GitHub em segundo plano e avisa
 * quando há atualização. O download do APK NÃO acontece aqui (JobService pode ser
 * interrompido no meio e instalar com root não é aceitável); ele roda com o app
 * aberto, onde há tempo e o usuário confirma a instalação pelo instalador do Android.
 */
class UpdateJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        val p = params ?: return false
        val ctx = applicationContext
        if (!AppUpdateChecker.autoUpdateEnabled(ctx)) return false
        // Com o app aberto, quem cuida é a própria tela; ao sair, o onStop agenda de novo.
        if (UpdateRuntime.appResumed || UpdateRuntime.dialogActive) return false
        work = scope.launch {
            var ok = true
            try {
                when (val res = AppUpdateChecker.checkDetailed(ctx, respectIgnored = true, force = true)) {
                    is UpdateCheck.Found -> {
                        val found = res.update
                        if (AppUpdateChecker.autoUpdateEnabled(ctx) &&
                            !UpdateRuntime.appResumed && !UpdateRuntime.dialogActive
                        ) {
                            val ready = AppUpdateChecker.findDownloaded(ctx, found)
                            if (ready != null) UpdateNotifier.notifyReady(ctx, found, ready)
                            else UpdateNotifier.notifyAvailable(ctx, found)
                        }
                    }
                    UpdateCheck.Failed -> ok = false
                    UpdateCheck.UpToDate -> {}
                }
            } catch (_: Throwable) {
                ok = false
            } finally {
                runCatching { jobFinished(p, !ok) }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        work?.cancel()
        return true
    }
}

object AutoUpdate {
    private const val JOB_ID = 7411
    private const val JOB_SOON_ID = 7412
    private const val PERIOD_MS = 4 * 60 * 60 * 1000L

    fun schedule(ctx: Context) {
        runCatching {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (js.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(ctx, UpdateJobService::class.java))
                .setPeriodic(PERIOD_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .setBackoffCriteria(15_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build()
            js.schedule(job)
        }
    }

    /** Verificação/instalação rápida única (usada quando o app vai para segundo plano). */
    fun scheduleSoon(ctx: Context, delayMs: Long = 1500L) {
        runCatching {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            val job = JobInfo.Builder(JOB_SOON_ID, ComponentName(ctx, UpdateJobService::class.java))
                .setMinimumLatency(delayMs.coerceAtLeast(0L))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .setBackoffCriteria(15_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build()
            js.schedule(job)
        }
    }
}
