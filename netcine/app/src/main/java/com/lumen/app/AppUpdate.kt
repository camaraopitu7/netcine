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
import java.util.concurrent.TimeUnit

data class AppUpdate(
    val version: String,
    val apkUrl: String,
    val htmlUrl: String,
    val assetName: String,
    val size: Long,
)

/** Estado em memória compartilhado entre a tela e o serviço de atualização em segundo plano. */
object UpdateRuntime {
    @Volatile var appResumed: Boolean = false
    @Volatile var dialogActive: Boolean = false
}

object AppUpdateChecker {
    private const val REPO_API = "https://api.github.com/repos/camaraopitu7/netcine/releases?per_page=10"
    private const val PREF = "app_update"

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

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

    suspend fun check(ctx: Context, respectIgnored: Boolean = true): AppUpdate? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(REPO_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Netcine/${BuildConfig.VERSION_NAME}")
                .build()
            val body = client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@withContext null
                r.body?.string().orEmpty()
            }
            val arr = JSONArray(body)
            val tv = BuildConfig.TV
            var best: AppUpdate? = null
            for (i in 0 until arr.length()) {
                val rel = arr.optJSONObject(i) ?: continue
                if (rel.optBoolean("draft", false)) continue
                val htmlUrl = rel.optString("html_url")
                val assets = rel.optJSONArray("assets") ?: continue
                for (j in 0 until assets.length()) {
                    val a = assets.optJSONObject(j) ?: continue
                    val name = a.optString("name")
                    val isTvAsset = name.contains("AndroidTV", ignoreCase = true)
                    val isPhoneAsset = name.startsWith("Netcine-Android-", true) && !isTvAsset
                    val match = if (tv) isTvAsset else isPhoneAsset
                    if (!match) continue
                    val version = versionFromName(name) ?: continue
                    if (!isNewer(version, BuildConfig.VERSION_NAME)) continue
                    val url = a.optString("browser_download_url")
                    if (url.isBlank()) continue
                    val candidate = AppUpdate(version, url, htmlUrl, name, a.optLong("size", 0L))
                    if (best == null || isNewer(candidate.version, best!!.version)) best = candidate
                }
            }
            val found = best ?: return@withContext null
            if (respectIgnored && found.version == ignoredVersion(ctx)) return@withContext null
            found
        }.getOrNull()
    }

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

    fun updatesDir(ctx: Context): File = File(ctx.cacheDir, "updates").apply { mkdirs() }

    fun apkFile(ctx: Context, version: String): File {
        val dir = updatesDir(ctx)
        val name = if (BuildConfig.TV) "Netcine-AndroidTV-$version.apk" else "Netcine-Android-$version.apk"
        return File(dir, name)
    }

    fun findDownloaded(ctx: Context, update: AppUpdate): File? {
        val f = apkFile(ctx, update.version)
        if (!f.exists() || f.length() <= 0L) return null
        if (update.size > 0 && f.length() != update.size) return null
        return f
    }

    fun deleteFile(file: File?) {
        if (file == null) return
        runCatching { if (file.exists()) file.delete() }
    }

    /** Remove APK/part de versões já instaladas (ou iguais à instalada) e downloads incompletos. */
    fun cleanupOldApks(ctx: Context) {
        val dir = File(ctx.cacheDir, "updates")
        val list = dir.listFiles() ?: return
        for (f in list) {
            val v = versionFromName(f.name)
            val incomplete = f.name.endsWith(".part") || f.name.endsWith(".tmp")
            if (incomplete || v == null || !isNewer(v, BuildConfig.VERSION_NAME)) {
                runCatching { f.delete() }
            }
        }
    }

    /** Apaga todos os APKs guardados no cache (usado ao finalizar/cancelar a instalação). */
    fun clearUpdates(ctx: Context) {
        val list = File(ctx.cacheDir, "updates").listFiles() ?: return
        for (f in list) runCatching { f.delete() }
    }

    fun hasInstallPermission(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

    fun unknownSourcesIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Abre a tela do instalador do Android. Devolve false (e manda para as permissões) se faltar permissão. */
    fun install(ctx: Context, file: File): Boolean {
        if (!file.exists()) return false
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
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}

/**
 * Instalação silenciosa em segundo plano em aparelhos com root: copia o APK para
 * um local legível pelo instalador do sistema e roda `pm install -r -d`. Quando
 * funciona, o Android troca o app e mata o processo antigo: na próxima abertura
 * a pessoa já está na versão nova, sem tocar em nada. Sem root, retorna false e
 * o fluxo normal (notificação/instalador ao abrir) assume.
 */
object SilentInstaller {
    fun installWithRoot(file: File): Boolean {
        if (!file.exists() || file.length() <= 0L) return false
        val escaped = file.absolutePath.replace("'", "'\\''")
        val script = "cp '$escaped' /data/local/tmp/netcine_update.apk && " +
            "chmod 644 /data/local/tmp/netcine_update.apk && " +
            "pm install -r -d /data/local/tmp/netcine_update.apk; " +
            "rc=\$?; rm -f /data/local/tmp/netcine_update.apk; exit \$rc"
        return runCatching {
            val p = ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
            val finished = p.waitFor(60, TimeUnit.SECONDS)
            if (!finished) {
                p.destroyForcibly()
                return@runCatching false
            }
            val out = p.inputStream.bufferedReader().use { it.readText() }
            p.exitValue() == 0 && out.contains("Success", ignoreCase = true)
        }.getOrDefault(false)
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
            runCatching { if (out.exists()) out.delete() }
            val req = Request.Builder()
                .url(update.apkUrl)
                .header("User-Agent", "Netcine/${BuildConfig.VERSION_NAME}")
                .build()
            val c = client.newCall(req)
            call = c
            c.execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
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
                if (!tmp.renameTo(out)) {
                    tmp.copyTo(out, overwrite = true)
                    runCatching { tmp.delete() }
                }
                withContext(Dispatchers.Main.immediate) { onProgress(done, if (total > 0L) total else done) }
                out
            }
        } catch (t: Throwable) {
            runCatching { if (tmp.exists()) tmp.delete() }
            runCatching { if (out.exists()) out.delete() }
            throw t
        } finally {
            call = null
        }
    }
}

/** Aviso (segundo plano) de que a nova versão já foi baixada e está pronta para instalar. */
object UpdateNotifier {
    private const val CHANNEL = "netcine_update"
    private const val NOTIF_ID = 9001

    fun notifyReady(ctx: Context, update: AppUpdate, file: File) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Atualizações do aplicativo", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Avisa quando uma nova versão do NetCine está pronta para instalar."
                },
            )
        }
        val launch = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("install_update", update.version)
        val pi = PendingIntent.getActivity(
            ctx, 77, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Atualização disponível")
            .setContentText("NetCine V${update.version} já baixada. Toque para instalar.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(NOTIF_ID, n) }
    }
}

/** Serviço agendado pelo JobScheduler: verifica o GitHub, baixa e tenta instalar em segundo plano. */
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
            try {
                val found = AppUpdateChecker.check(ctx) ?: return@launch
                if (!AppUpdateChecker.autoUpdateEnabled(ctx)) return@launch
                val file = AppUpdateChecker.findDownloaded(ctx, found)
                    ?: ApkDownloader(ctx).download(found) { _, _ -> }
                if (!AppUpdateChecker.autoUpdateEnabled(ctx)) return@launch
                if (UpdateRuntime.appResumed || UpdateRuntime.dialogActive) return@launch
                if (SilentInstaller.installWithRoot(file)) {
                    runCatching { if (file.exists()) file.delete() }
                } else {
                    UpdateNotifier.notifyReady(ctx, found, file)
                }
            } catch (_: Throwable) {
                // Sem internet, sem permissão ou cancelado: tenta de novo no próximo ciclo.
            } finally {
                runCatching { jobFinished(p, false) }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        work?.cancel()
        return false
    }
}

object AutoUpdate {
    private const val JOB_ID = 7411
    private const val JOB_SOON_ID = 7412
    private const val PERIOD_MS = 6 * 60 * 60 * 1000L

    fun schedule(ctx: Context) {
        runCatching {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (js.allPendingJobs.any { it.id == JOB_ID }) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(ctx, UpdateJobService::class.java))
                .setPeriodic(PERIOD_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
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
                .build()
            js.schedule(job)
        }
    }
}
