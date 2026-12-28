package com.lumen.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Uma única instância do [AppViewModel] para o processo inteiro. A tela e os serviços em
 * segundo plano (Smart Downloads, downloads aguardando Wi-Fi) usam o mesmo estado, então
 * nada é baixado duas vezes nem fica fora de sincronia.
 */
object AppVm {
    private val store = ViewModelStore()

    fun get(app: android.app.Application): AppViewModel =
        ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory.getInstance(app))[AppViewModel::class.java]
}

/**
 * Smart Downloads em segundo plano: o sistema acorda o app só quando há Wi-Fi (rede sem
 * franquia), bateria e espaço em condições normais. Também retoma os downloads que ficaram
 * "Aguardando Wi-Fi", mesmo com o Netcine fechado.
 */
class SmartJobService : JobService() {
    private var scope: CoroutineScope? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = s
        s.launch {
            try {
                AppVm.get(application).smartBackgroundRun()
            } catch (_: Exception) {
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        scope?.cancel()
        return true
    }
}

object SmartBackground {
    private const val PERIODIC_ID = 7421
    private const val SOON_ID = 7422

    private fun scheduler(ctx: Context): JobScheduler? =
        ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler

    /** Verificação a cada ~30 min, só em rede sem franquia (Wi-Fi) e com bateria/espaço ok. */
    fun schedulePeriodic(ctx: Context) {
        runCatching {
            val js = scheduler(ctx) ?: return
            if (js.getPendingJob(PERIODIC_ID) != null) return
            val job = JobInfo.Builder(PERIODIC_ID, ComponentName(ctx, SmartJobService::class.java))
                .setPeriodic(30 * 60 * 1000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .setPersisted(true)
                .build()
            js.schedule(job)
        }
    }

    fun cancelPeriodic(ctx: Context) {
        runCatching { scheduler(ctx)?.cancel(PERIODIC_ID) }
    }

    /** Uma execução assim que o Wi-Fi estiver disponível (para o que está "Aguardando"). */
    fun scheduleSoon(ctx: Context) {
        runCatching {
            val js = scheduler(ctx) ?: return
            val job = JobInfo.Builder(SOON_ID, ComponentName(ctx, SmartJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setPersisted(true)
                .build()
            js.schedule(job)
        }
    }
}

/**
 * Serviço em primeiro plano enquanto há download em andamento: com o app fechado ou em
 * segundo plano o sistema não encerra o processo no meio do arquivo. Mostra o progresso e
 * se desliga sozinho quando termina.
 */
class DownloadService : Service() {
    private var scope: CoroutineScope? = null
    private var loop: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val first = build("Baixando…", -1)
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, first)
            }
        }.onFailure { stopSelf(); return START_NOT_STICKY }
        if (loop?.isActive != true) {
            val s = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.Main).also { scope = it }
            loop = s.launch {
                var idle = 0
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                while (true) {
                    val vm = AppVm.get(application)
                    // Todos os perfis: trocar/sair de perfil não pode derrubar o serviço em primeiro plano.
                    val active = vm.activeDownloads()
                    if (active.isEmpty()) {
                        if (++idle >= 3) break
                    } else {
                        idle = 0
                        val known = active.filter { it.progress >= 0 }
                        val pct = if (known.isEmpty()) -1 else known.sumOf { it.progress } / known.size
                        val text = vm.downloadNotificationText(active)
                        runCatching { nm.notify(NOTIF_ID, build(text, pct)) }
                    }
                    delay(1500)
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope?.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Baixando", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Mostra o andamento dos downloads."
            },
        )
    }

    private fun build(text: String, pct: Int): Notification {
        val launch = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("open_downloads", true)
        InternalLaunch.putExtra(launch, this)
        val pi = android.app.PendingIntent.getActivity(
            this, 0, launch, android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Netcine")
            .setContentText(text)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .apply { if (pct >= 0) setProgress(100, pct, false) else setProgress(0, 0, true) }
            .build()
    }

    companion object {
        private const val CHANNEL = "netcine_dl_progress"
        private const val NOTIF_ID = 8790
    }
}
