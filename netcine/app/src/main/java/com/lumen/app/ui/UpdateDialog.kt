package com.lumen.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lumen.app.ApkDownloader
import com.lumen.app.AppUpdate
import com.lumen.app.AppUpdateChecker
import com.lumen.app.BuildConfig
import com.lumen.app.SilentInstaller
import com.lumen.app.UpdateRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private val NeonRed = Color(0xFFE50914)
private val CardBlack = Color(0xFF0B0B0E)
private val CardSoft = Color(0xFF15151A)
private val CardLine = Color(0xFF4A4A52)
private val CardSub = Color(0xFFB9B9C2)
private val NeonShape = RoundedCornerShape(22.dp)

/**
 * Pop-up de atualização do app: verifica o GitHub ao abrir, de tempos em tempos
 * enquanto o app está aberto e ao voltar para a tela (sem precisar fechar/abrir).
 * Com a atualização automática ligada (padrão), baixa e tenta instalar sozinho
 * via root; se o aparelho não permitir, mostra o pop-up manual com o APK pronto.
 */
@Composable
fun UpdateHost() {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var update by remember { mutableStateOf<AppUpdate?>(null) }
    var autoStart by remember { mutableStateOf(false) }
    var dismissed by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }

    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(Unit) {
        AppUpdateChecker.cleanupOldApks(ctx)
        while (isActive) {
            delay(60_000L)
            tick++
        }
    }
    val requested = UpdateRuntime.installRequested
    LaunchedEffect(tick, requested) {
        if (update != null || UpdateRuntime.dialogActive) {
            if (requested != null) UpdateRuntime.installRequested = null
            return@LaunchedEffect
        }
        val req = requested
        if (req != null) {
            val file = AppUpdateChecker.apkFile(ctx, req)
            if (file.exists() && file.length() > 0L) {
                // Toque no aviso de atualização: o APK já está no cache, então abre o
                // instalador direto (sem esperar verificação na internet).
                val assetName = if (BuildConfig.TV) "Netcine-TV-$req.apk" else "Netcine-Android-$req.apk"
                dismissed = null
                autoStart = true
                update = AppUpdate(
                    version = req,
                    apkUrl = "",
                    htmlUrl = "https://github.com/camaraopitu7/netcine/releases/latest",
                    assetName = assetName,
                    size = 0L,
                )
                UpdateRuntime.installRequested = null
                return@LaunchedEffect
            }
            // O APK saiu do cache: busca a versão atual e abre o fluxo normal.
            val found = AppUpdateChecker.check(ctx, respectIgnored = false, force = true)
            UpdateRuntime.installRequested = null
            if (found != null) {
                dismissed = null
                autoStart = true
                update = found
            }
            return@LaunchedEffect
        }
        val found = AppUpdateChecker.check(ctx) ?: return@LaunchedEffect
        if (found.version == dismissed || found.version == UpdateRuntime.skipVersion) return@LaunchedEffect
        // Com o APK já baixado, abre o instalador na hora mesmo se o download
        // automático tiver sido desligado depois.
        autoStart = AppUpdateChecker.autoUpdateEnabled(ctx) ||
            AppUpdateChecker.findDownloaded(ctx, found) != null
        update = found
    }
    val u = update
    if (u != null) {
        UpdateFlowDialog(update = u, autoStart = autoStart, onClose = {
            dismissed = u.version
            update = null
        })
    }
}

/**
 * Fluxo completo de atualização (pop-up -> download -> instalação), usado pelo
 * app ao abrir e pela seção "Atualizações" das Configurações.
 */
@Composable
fun UpdateFlowDialog(update: AppUpdate, autoStart: Boolean, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current

    // prompt | downloading | installing | ready | error
    var phase by remember(update.version) { mutableStateOf(if (autoStart) "downloading" else "prompt") }
    var progress by remember(update.version) { mutableFloatStateOf(0f) }
    var doneBytes by remember(update.version) { mutableLongStateOf(0L) }
    var totalBytes by remember(update.version) { mutableLongStateOf(if (update.size > 0L) update.size else 0L) }
    var apk by remember(update.version) { mutableStateOf<File?>(null) }
    var error by remember(update.version) { mutableStateOf<String?>(null) }
    var needPerm by remember(update.version) { mutableStateOf(false) }
    var installerLaunched by remember(update.version) { mutableStateOf(false) }
    val downloader = remember(update.version) { ApkDownloader(ctx) }
    var job by remember(update.version) { mutableStateOf<Job?>(null) }

    fun launchInstall() {
        val f = apk ?: return
        if (!AppUpdateChecker.hasInstallPermission(ctx)) {
            needPerm = true
            runCatching { ctx.startActivity(AppUpdateChecker.unknownSourcesIntent(ctx)) }
            return
        }
        needPerm = false
        installerLaunched = true
        val ok = AppUpdateChecker.install(ctx, f)
        if (!ok) {
            installerLaunched = false
            error = "Não consegui abrir o instalador. Verifique a permissão e tente novamente."
            phase = "error"
        }
    }

    /** Com root, instala sozinho e sem clique; sem root, cai no pop-up manual com o APK pronto. */
    fun installSmart() {
        val f = apk ?: run {
            phase = "prompt"
            return
        }
        if (!f.exists()) {
            apk = null
            phase = "prompt"
            return
        }
        installerLaunched = false
        needPerm = false
        error = null
        phase = "installing"
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { SilentInstaller.installWithRoot(f) }.getOrDefault(false)
            }
            if (ok) {
                AppUpdateChecker.deleteFile(apk)
                AppUpdateChecker.clearUpdates(ctx)
                apk = null
                onClose()
            } else {
                // Sem root: o Android sempre pede confirmação, então abre o instalador
                // do sistema na hora (pedindo antes a permissão de fontes desconhecidas).
                phase = "ready"
                launchInstall()
            }
        }
    }

    fun startDownload() {
        error = null
        needPerm = false
        val existing = AppUpdateChecker.findDownloaded(ctx, update)
        if (existing != null) {
            apk = existing
            doneBytes = existing.length()
            totalBytes = if (update.size > 0L) update.size else existing.length()
            progress = 1f
            if (autoStart) {
                installSmart()
            } else {
                phase = "ready"
                launchInstall()
            }
            return
        }
        phase = "downloading"
        progress = 0f
        doneBytes = 0L
        totalBytes = if (update.size > 0L) update.size else 0L
        job = scope.launch {
            try {
                val f = downloader.download(update) { done, total ->
                    doneBytes = done
                    totalBytes = total
                    progress = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                }
                apk = f
                progress = 1f
                doneBytes = f.length()
                if (update.size > 0L) totalBytes = update.size
                if (autoStart) {
                    installSmart()
                } else {
                    phase = "ready"
                    launchInstall()
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                apk = null
                phase = "error"
                error = "Não foi possível baixar a atualização agora. Verifique a conexão e tente novamente."
            }
        }
    }

    fun cancelAll() {
        downloader.cancel()
        job?.cancel()
        job = null
        AppUpdateChecker.deleteFile(apk)
        val f = AppUpdateChecker.apkFile(ctx, update.version)
        AppUpdateChecker.deleteFile(File(f.parentFile, f.name + ".part"))
        AppUpdateChecker.deleteFile(f)
        apk = null
        onClose()
    }

    LaunchedEffect(update.version) {
        if (autoStart) startDownload()
    }

    // Ao voltar da tela de permissão: se liberou, instala sozinho; ao voltar do
    // instalador, o APK já cumpriu o papel e é removido do cache.
    DisposableEffect(owner, update.version) {
        UpdateRuntime.dialogActive = true
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (installerLaunched) {
                    // O APK já cumpriu o papel (ou o instalador foi fechado); não reabre
                    // o pop-up nem baixa tudo de novo sozinho nesta sessão.
                    UpdateRuntime.skipVersion = update.version
                    AppUpdateChecker.deleteFile(apk)
                    AppUpdateChecker.clearUpdates(ctx)
                    installerLaunched = false
                    apk = null
                    onClose()
                } else if (apk?.exists() == true) {
                    if (AppUpdateChecker.hasInstallPermission(ctx)) {
                        if (needPerm && (phase == "ready" || phase == "prompt")) launchInstall()
                    } else if (phase == "ready" && !needPerm) {
                        needPerm = true
                    }
                }
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose {
            owner.lifecycle.removeObserver(obs)
            UpdateRuntime.dialogActive = false
        }
    }

    val firstFocus = remember { FocusRequester() }
    if (BuildConfig.TV) {
        // O botão principal de cada fase recebe o foco; enquanto baixa ou instala, sobra o Cancelar.
        LaunchedEffect(phase) {
            if (phase != "installing") {
                delay(180)
                runCatching { firstFocus.requestFocus() }
            }
        }
    }

    Dialog(
        onDismissRequest = {
            when (phase) {
                "downloading", "installing" -> Unit
                "ready", "error" -> cancelAll()
                else -> onClose()
            }
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
            dismissOnBackPress = phase != "downloading" && phase != "installing",
        ),
    ) {
        Box(
            Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 430.dp)
                    .shadow(16.dp, NeonShape, ambientColor = NeonRed, spotColor = NeonRed)
                    .clip(NeonShape)
                    .background(CardBlack)
                    .border(1.6.dp, NeonRed, NeonShape)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                UpdateHeader()

                when (phase) {
                    "prompt" -> {
                        val hasFile = apk?.exists() == true
                        Spacer(Modifier.height(16.dp))
                        Text(
                            "Atualização Disponível!",
                            color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Black,
                            textAlign = TextAlign.Center, lineHeight = 28.sp,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (hasFile) "O download já foi concluído. Toque em Instalar Atualização para instalar agora."
                            else "Uma nova versão do NetCine está disponível, com melhorias e correções de bugs.",
                            color = CardSub, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(18.dp))
                        UpdateVersionBar(update)
                        Spacer(Modifier.height(18.dp))
                        if (needPerm && hasFile) {
                            Text(
                                "Permita a instalação de apps desconhecidos nas configurações para concluir a atualização.",
                                color = CardSub, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(12.dp))
                        }
                        NeonPrimaryButton(
                            if (needPerm && hasFile) "Permitir Instalação" else "Instalar Atualização",
                            "download",
                            focus = if (BuildConfig.TV) firstFocus else null,
                        ) {
                            AppUpdateChecker.clearIgnore(ctx)
                            if (hasFile) launchInstall() else startDownload()
                        }
                        Spacer(Modifier.height(10.dp))
                        NeonOutlineButton("Ver Atualização no GitHub", "github") {
                            runCatching {
                                ctx.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(update.htmlUrl))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        NeonOutlineButton("Ignorar por Enquanto", "close") {
                            AppUpdateChecker.ignore(ctx, update.version)
                            if (hasFile) cancelAll() else onClose()
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            "Você pode verificar novamente mais tarde nas configurações.",
                            color = Color(0xFF8D8D97), fontSize = 11.5.sp, lineHeight = 16.sp, textAlign = TextAlign.Center,
                        )
                    }

                    "error" -> {
                        Spacer(Modifier.height(16.dp))
                        Text(
                            "Não foi possível atualizar",
                            color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Black,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            error ?: "Tente novamente em instantes.",
                            color = CardSub, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(18.dp))
                        NeonPrimaryButton("Tentar Novamente", "download", focus = if (BuildConfig.TV) firstFocus else null) { startDownload() }
                        Spacer(Modifier.height(10.dp))
                        NeonOutlineButton("Cancelar", "close") { cancelAll() }
                    }

                    else -> {
                        Spacer(Modifier.height(14.dp))
                        Text(
                            when (phase) {
                                "ready" -> "Download concluído"
                                "installing" -> "Instalando atualização..."
                                else -> "Baixando atualização..."
                            },
                            color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(18.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.weight(1f).height(10.dp).clip(RoundedCornerShape(50))
                                    .background(Color(0xFF26262E)),
                            ) {
                                if (progress > 0f) {
                                    Box(
                                        Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight()
                                            .background(NeonRed),
                                    )
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "${(progress * 100f).roundToInt().coerceIn(0, 100)}%",
                                color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.End, modifier = Modifier.width(42.dp),
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LIcon("download", NeonRed, 24.dp, stroke = 2f)
                            Spacer(Modifier.width(9.dp))
                            Text(
                                "${mb(doneBytes)} MB / ${mb(totalBytes)} MB",
                                color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Spacer(Modifier.height(20.dp))
                        if (phase == "ready") {
                            if (needPerm) {
                                Text(
                                    "Permita a instalação de apps desconhecidos nas configurações para concluir a atualização.",
                                    color = CardSub, fontSize = 13.sp, lineHeight = 18.sp,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(14.dp))
                                NeonPrimaryButton("Permitir Instalação", "download", focus = if (BuildConfig.TV) firstFocus else null) { launchInstall() }
                                Spacer(Modifier.height(10.dp))
                                NeonOutlineButton("Cancelar", "close") { cancelAll() }
                            } else {
                                Text(
                                    "O download terminou. Toque para abrir o instalador do Android.",
                                    color = CardSub, fontSize = 13.sp, lineHeight = 18.sp,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(14.dp))
                                NeonPrimaryButton("Instalar Atualização", "download", focus = if (BuildConfig.TV) firstFocus else null) { launchInstall() }
                                Spacer(Modifier.height(10.dp))
                                NeonOutlineButton("Cancelar", "close") { cancelAll() }
                            }
                        } else if (phase == "installing") {
                            Text(
                                "Aplicando a atualização sem precisar de mais nada. O NetCine vai reiniciar sozinho.",
                                color = CardSub, fontSize = 13.sp, lineHeight = 18.sp,
                                textAlign = TextAlign.Center,
                            )
                        } else {
                            NeonOutlineButton("Cancelar", "close", focus = if (BuildConfig.TV) firstFocus else null) { cancelAll() }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateHeader() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        NetcineMark(height = 32.dp)
        Spacer(Modifier.width(10.dp))
        Text("NetCine", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.width(10.dp))
        LIcon("rocket", NeonRed, 30.dp, stroke = 1.8f)
    }
}

@Composable
private fun UpdateVersionBar(update: AppUpdate) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardSoft)
            .border(1.dp, Color(0xFF2E2E36), RoundedCornerShape(12.dp)).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Versão Atual:", color = NeonRed, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "V${BuildConfig.VERSION_NAME}", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        Box(Modifier.width(1.dp).height(34.dp).background(Color(0xFF3A3A44)))
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Nova Versão:", color = NeonRed, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "V${update.version}", color = NeonRed, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
    }
}

@Composable
private fun NeonPrimaryButton(text: String, icon: String, focus: FocusRequester? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .height(52.dp).clip(RoundedCornerShape(12.dp)).background(NeonRed)
            .clickable(onClick = onClick).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        LIcon(icon, Color.White, 22.dp, stroke = 2f)
        Spacer(Modifier.width(9.dp))
        Text(text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun NeonOutlineButton(text: String, icon: String, focus: FocusRequester? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .height(48.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF141418))
            .border(1.dp, CardLine, RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        LIcon(icon, Color.White, 20.dp, stroke = 1.9f)
        Spacer(Modifier.width(9.dp))
        Text(text, color = Color.White, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

private fun mb(bytes: Long): String =
    String.format(Locale("pt", "BR"), "%.1f", bytes / 1_048_576.0)
