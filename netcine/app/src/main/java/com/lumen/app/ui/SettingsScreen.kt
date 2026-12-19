package com.lumen.app.ui

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.media.MediaCodecList
import android.media.MediaDrm
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppUpdate
import com.lumen.app.AppUpdateChecker
import com.lumen.app.AppViewModel
import com.lumen.app.AutoUpdate
import com.lumen.app.BuildConfig
import com.lumen.app.Http
import com.lumen.app.UpdateCheck
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val RowBg = Color(0xFF212121)
private val SwitchBlue = Color(0xFF4A5DF0)
private val SubGray = Color(0xFFB3B3B3)

/** "Configurações do aplicativo", no desenho da inspiração. Só entra o que funciona de verdade. */
@Composable
fun SettingsScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<Pair<String, String>?>(null) }
    var dataPick by remember { mutableStateOf(false) }
    var autoUpdate by remember { mutableStateOf(AppUpdateChecker.autoUpdateEnabled(ctx)) }
    var updateState by remember { mutableStateOf<UpdateCheck?>(null) }
    var updateRecheck by remember { mutableIntStateOf(0) }
    var showUpdate by remember { mutableStateOf<AppUpdate?>(null) }

    LaunchedEffect(updateRecheck) {
        updateState = null
        // Verificação manual: ignora o cache curto e consulta a versão mais recente agora.
        updateState = AppUpdateChecker.checkDetailed(ctx, respectIgnored = false, force = true)
    }

    val backFocus = remember { FocusRequester() }
    val blocked = vm.detail != null || vm.playing != null || vm.showProfileSheet
    if (BuildConfig.TV) {
        LaunchedEffect(Unit, blocked) {
            if (!blocked) {
                delay(80)
                runCatching { backFocus.requestFocus() }
            }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clip(CircleShape)
                    .then(if (BuildConfig.TV) Modifier.focusRequester(backFocus) else Modifier)
                    .clickable { vm.backPage() },
                contentAlignment = Alignment.Center,
            ) {
                LIcon("back", Color.White, 26.dp, stroke = 2f)
            }
            Text("Configurações do aplicativo", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 15.dp).padding(bottom = 130.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DeveloperCard { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/camaraopitu7")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            Section("Reprodução de vídeo")
            SRow("cloud", "Uso de dados da rede celular", if (vm.wifiOnlyPlay) "Somente Wi-Fi" else "Automático") { dataPick = true }
            SRow("lang", "Legendas", "Desligadas por padrão. Se o áudio não estiver em português, a legenda em português liga sozinha, quando houver.")

            Section("Acessibilidade")
            SRow(
                "access", "Acessibilidade",
                "Audiodescrição e outros recursos de acessibilidade.",
                chevron = true,
            ) { vm.openPage("acessibilidade") }

            Section("Notificações")
            SRow("bell", "Permitir notificações", "Avisa quando um download termina.", trailing = {
                SwitchBlue(vm.notificationsOn) { vm.changeNotifications(it) }
            })

            Section("Downloads")
            SRow("cloud", "Somente Wi-Fi", "Baixa só quando estiver no Wi-Fi.", trailing = {
                SwitchBlue(vm.wifiOnlyDownload) { vm.changeWifiOnlyDownload(it) }
            })
            SRow("download", "Economizar espaço", "Baixa a versão mais leve disponível da fonte.", trailing = {
                SwitchBlue(vm.dlSaver) { vm.changeDlSaver(it) }
            })
            SRow("download", "Meus downloads", "${vm.downloadsList().size} título(s)", chevron = true) { vm.openPage("downloads") }
            SRow("list", "Localização dos downloads", "Armazenamento interno")
            StorageBar(ctx)

            Section("Meu conteúdo")
            SRow("puzzle", "Add-ons", "${(vm.addons.size - 1).coerceAtLeast(0)} instalado(s), além do acervo livre", chevron = true) { vm.openPage("addons") }

            Section("Apoie o projeto")
            SRow(
                "heart", "Apoie o Netcine",
                "Ajude no desenvolvimento do Netcine com uma doação via Pix.",
                chevron = true,
            ) { vm.openPage("doacao") }

            Section("Atualizações")
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(RowBg).padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(36.dp)) { LIcon("rocket", Color.White, 26.dp, stroke = 1.6f) }
                    Column(Modifier.weight(1f)) {
                        Text("Versão instalada", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "V${BuildConfig.VERSION_NAME} · " + if (BuildConfig.TV) "Android TV" else "celular",
                            color = SubGray, fontSize = 14.sp, modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                val state = updateState
                when {
                    state == null -> Text("Verificando atualizações…", color = SubGray, fontSize = 14.sp)
                    state is UpdateCheck.Found -> {
                        val up = state.update
                        Text("Nova versão disponível: V${up.version}", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Uma nova versão do NetCine está disponível, com melhorias e ajustes gerais.",
                            color = SubGray, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 3.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFFE50914)).clickable {
                                    AppUpdateChecker.clearIgnore(ctx)
                                    showUpdate = up
                                },
                            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LIcon("download", Color.White, 20.dp, stroke = 2f)
                            Spacer(Modifier.width(8.dp))
                            Text("Atualizar agora", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    state is UpdateCheck.Failed -> {
                        Text("Não foi possível verificar agora", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Confira sua conexão e tente novamente em instantes.",
                            color = SubGray, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                    else -> Text("Você está na versão mais recente.", color = SubGray, fontSize = 14.sp)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Verificar novamente",
                    color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { updateRecheck++ }.padding(vertical = 6.dp),
                )
            }
            SRow(
                "download", "Atualização automática",
                if (autoUpdate) "Verifica, baixa e instala novas versões em segundo plano, sem precisar abrir o app." else "Desligada: só atualiza quando você pedir.",
                trailing = {
                    SwitchBlue(autoUpdate) {
                        autoUpdate = it
                        AppUpdateChecker.setAutoUpdate(ctx, it)
                        if (it) AutoUpdate.schedule(ctx)
                    }
                },
            )

            Section("Sobre")
            val info = remember { deviceInfo(ctx) }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(RowBg).padding(14.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.width(36.dp).padding(top = 2.dp)) { LIcon("cog", Color.White, 26.dp, stroke = 1.6f) }
                Column {
                    Text("Aparelho", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text(info, color = SubGray, fontSize = 15.sp, lineHeight = 22.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
            SRow("user", "Conta", null, external = true) { vm.openPage("conta") }

            Section("Diagnóstico")
            SRow("cloud", "Verifique a rede", null) {
                dialog = "Verifique a rede" to "Testando a conexão…"
                scope.launch { dialog = "Verifique a rede" to networkReport(ctx) }
            }
            SRow("info", "Especificação de reprodução", null, chevron = true) {
                dialog = "Especificação de reprodução" to playbackSpec(ctx)
            }
            SRow("speed", "Teste de velocidade da internet", null, external = true) {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://fast.com")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }

            Section("Jurídico")
            SRow("list", "Licenças de código aberto", null) { dialog = "Licenças de código aberto" to LICENSES }
            SRow("lock", "Privacidade", null) { dialog = "Privacidade" to PRIVACY }
            SRow("list", "Termos de Uso", null) { dialog = "Termos de Uso" to TERMS }
        }
    }

    if (dataPick) {
        val firstPick = remember { FocusRequester() }
        if (BuildConfig.TV) {
            LaunchedEffect(Unit) {
                delay(150)
                runCatching { firstPick.requestFocus() }
            }
        }
        AlertDialog(
            onDismissRequest = { dataPick = false },
            containerColor = Color(0xFF262626),
            confirmButton = {
                TextButton(modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)), onClick = { dataPick = false }) { Text("Fechar") }
            },
            title = { Text("Uso de dados da rede celular") },
            text = {
                Column {
                    listOf(false to "Automático", true to "Somente Wi-Fi").forEachIndexed { i, (v, label) ->
                        Row(
                            Modifier.fillMaxWidth()
                                .then(if (BuildConfig.TV && i == 0) Modifier.focusRequester(firstPick) else Modifier)
                                .clickable { vm.changeWifiOnlyPlay(v); dataPick = false }.padding(vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(label, fontSize = 17.sp, modifier = Modifier.weight(1f))
                            if (vm.wifiOnlyPlay == v) LIcon("check", Color.White, 22.dp, stroke = 2.4f)
                        }
                    }
                    Text("Com “Somente Wi-Fi”, o app não reproduz enquanto estiver nos dados móveis (downloads já feitos continuam tocando).", color = SubGray, fontSize = 13.sp)
                }
            },
        )
    }
    dialog?.let { (title, body) ->
        val closeFocus = remember { FocusRequester() }
        if (BuildConfig.TV) {
            LaunchedEffect(Unit) {
                delay(150)
                runCatching { closeFocus.requestFocus() }
            }
        }
        AlertDialog(
            onDismissRequest = { dialog = null },
            containerColor = Color(0xFF262626),
            confirmButton = {
                TextButton(
                    modifier = Modifier
                        .then(if (BuildConfig.TV) Modifier.focusRequester(closeFocus) else Modifier)
                        .tvFocusRing(RoundedCornerShape(8.dp)),
                    onClick = { dialog = null },
                ) { Text("Fechar") }
            },
            title = { Text(title) },
            text = { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { Text(body, fontSize = 14.sp, lineHeight = 21.sp) } },
        )
    }
    showUpdate?.let { up ->
        UpdateFlowDialog(
            update = up,
            autoStart = true,
            onClose = {
                showUpdate = null
                updateState = null
                updateRecheck++
            },
        )
    }
}

/** Crédito curto do desenvolvedor no topo das Configurações, compacto e com link do GitHub. */
@Composable
private fun DeveloperCard(onGithub: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF2A1B0C), RowBg)))
            .border(1.dp, Color(0xFFE5B54A).copy(alpha = 0.28f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(38.dp).clip(RoundedCornerShape(10.dp))
                .background(Brush.linearGradient(listOf(Color(0x55E5B54A), Color(0xFF2A1014))))
                .border(1.dp, Color(0xFFE5B54A).copy(alpha = 0.5f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "RNϟ",
                color = Color.White,
                fontFamily = FontFamily.Serif,
                fontStyle = FontStyle.Italic,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                maxLines = 1,
            )
        }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(
                "Desenvolvedor do Netcine",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "@camaraopitu7",
                color = Color(0xFFE5B54A),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
        Row(
            Modifier.clip(RoundedCornerShape(9.dp))
                .background(Color.White.copy(alpha = 0.08f))
                .tvFocusRing(RoundedCornerShape(9.dp))
                .clickable(onClick = onGithub)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LIcon("github", Color.White, 16.dp)
            Text(
                "GitHub", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 5.dp),
            )
        }
    }
}

@Composable
private fun Section(text: String) {
    Text(text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp))
}

@Composable
private fun SRow(
    icon: String,
    title: String,
    subtitle: String?,
    chevron: Boolean = false,
    external: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(RowBg)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 68.dp).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(36.dp)) { LIcon(icon, Color.White, 26.dp, stroke = 1.6f) }
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            if (subtitle != null) Text(subtitle, color = SubGray, fontSize = 15.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 2.dp))
        }
        trailing?.invoke()
        if (chevron) LIcon("chev", Color.White, 20.dp, stroke = 1.6f, rotate = -90f)
        if (external) LIcon("external", Color.White, 22.dp, stroke = 1.6f)
    }
}

@Composable
private fun SwitchBlue(checked: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        modifier = Modifier.tvFocusRing(RoundedCornerShape(50)),
        thumbContent = if (checked) ({ LIcon("check", SwitchBlue, 14.dp, stroke = 3f) }) else null,
        colors = SwitchDefaults.colors(
            checkedTrackColor = SwitchBlue, checkedThumbColor = Color.White, checkedBorderColor = SwitchBlue,
            uncheckedTrackColor = Color(0xFF3A3A3A), uncheckedThumbColor = Color(0xFFB0B0B0), uncheckedBorderColor = Color(0xFF3A3A3A),
        ),
    )
}

/** Barra de armazenamento: usado por outros apps, usado pelo Netcine e livre. */
@Composable
private fun StorageBar(ctx: Context) {
    val st = remember {
        val s = StatFs(Environment.getDataDirectory().path)
        val total = s.blockCountLong * s.blockSizeLong
        val free = s.availableBytes
        val mine = dirSize(ctx.getExternalFilesDir(null)) + dirSize(ctx.filesDir) + dirSize(ctx.cacheDir)
        Triple(total, free, mine)
    }
    val (total, free, mine) = st
    val others = (total - free - mine).coerceAtLeast(0L)
    fun w(v: Long) = (v.toFloat() / total.coerceAtLeast(1L)).coerceAtLeast(0.001f)
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(2.dp))) {
            Box(Modifier.weight(w(others)).fillMaxHeight().background(Color(0xFF5E5E5E)))
            Box(Modifier.weight(w(mine)).fillMaxHeight().background(SwitchBlue))
            Box(Modifier.weight(w(free)).fillMaxHeight().background(Color(0xFFD0D0D0)))
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Legend(Color(0xFF5E5E5E), "Usados ${fmt(others)}", Modifier.weight(1f))
            Legend(SwitchBlue, "Netcine ${fmt(mine)}", Modifier.weight(1f))
            Legend(Color(0xFFD0D0D0), "Livres ${fmt(free)}", Modifier.weight(1f))
        }
    }
}

@Composable
private fun Legend(c: Color, text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(c))
        Text(
            text, color = SubGray, fontSize = 11.5.sp, maxLines = 1, softWrap = false,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 5.dp),
        )
    }
}

private fun dirSize(f: File?): Long {
    if (f == null || !f.exists()) return 0L
    return if (f.isFile) f.length() else (f.listFiles()?.sumOf { dirSize(it) } ?: 0L)
}

private fun fmt(b: Long): String {
    val mb = b / 1_048_576.0
    return when {
        mb >= 1024 -> String.format(Locale("pt", "BR"), "%.1f GB", mb / 1024.0)
        mb >= 1 -> String.format(Locale("pt", "BR"), "%.0f MB", mb)
        else -> "${b / 1024} KB"
    }
}

private fun deviceInfo(ctx: Context): String {
    val pi = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
    val code = if (pi != null) (if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()) else 0L
    val brand = Build.MANUFACTURER.trim().replaceFirstChar { it.uppercase() }
    val model = Build.MODEL.trim()
    val maker = if (model.startsWith(brand, ignoreCase = true) || brand.isBlank()) model else "$brand $model"
    val dm = ctx.resources.displayMetrics
    val w = (dm.widthPixels / dm.density).roundToInt()
    val h = (dm.heightPixels / dm.density).roundToInt()
    val ramGb = runCatching {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        String.format(Locale("pt", "BR"), "%.1f GB", mi.totalMem / 1_073_741_824.0)
    }.getOrNull()
    return buildString {
        append("Aplicativo: ${pi?.versionName ?: "?"} (código $code)\n")
        append("Aparelho: $maker (${Build.DEVICE})\n")
        append("Sistema: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
        append("Tela: $w × $h dp · ${dm.densityDpi} dpi\n")
        append("Arquitetura: ${Build.SUPPORTED_ABIS.firstOrNull() ?: "?"}")
        if (ramGb != null) append("\nMemória: $ramGb")
    }
}

private suspend fun networkReport(ctx: Context): String = withContext(Dispatchers.IO) {
    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
    val kind = when {
        caps == null -> "Sem conexão"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Dados móveis"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Cabo"
        else -> "Outra"
    }
    if (caps == null) return@withContext "Conexão: $kind.\nLigue o Wi-Fi ou os dados móveis e tente de novo."
    val sb = StringBuilder("Conexão: $kind\n")
    listOf("Catálogo (Cinemeta)" to "https://v3-cinemeta.strem.io/manifest.json", "Diretório de add-ons" to "https://api.strem.io/addonscollection.json").forEach { (name, url) ->
        val t0 = System.currentTimeMillis()
        val res = runCatching {
            Http.client.newCall(okhttp3.Request.Builder().url(url).head().build()).execute().use { it.code }
        }
        val ms = System.currentTimeMillis() - t0
        sb.append(res.fold({ "$name: respondeu (código $it) em $ms ms\n" }, { "$name: falhou (${it.javaClass.simpleName})\n" }))
    }
    sb.toString().trim()
}

@Suppress("DEPRECATION")
private fun legacyHdr(d: android.view.Display?): List<Int> = d?.hdrCapabilities?.supportedHdrTypes?.toList() ?: emptyList()

private fun playbackSpec(ctx: Context): String {
    val infos = runCatching { MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { !it.isEncoder } }.getOrDefault(emptyList())
    fun codec(label: String, mime: String): String {
        val c = infos.filter { i -> i.supportedTypes.any { it.equals(mime, true) } }
        if (c.isEmpty()) return "$label: não suportado"
        val hw = if (Build.VERSION.SDK_INT >= 29) c.any { it.isHardwareAccelerated } else true
        return "$label: ${if (hw) "suportado (aceleração por hardware)" else "suportado (por software)"}"
    }
    val hdr = runCatching {
        val d = if (Build.VERSION.SDK_INT >= 30) ctx.display else null
        val types = if (Build.VERSION.SDK_INT >= 34) d?.mode?.supportedHdrTypes?.toList() ?: emptyList() else legacyHdr(d)
        types.map { when (it) { 1 -> "Dolby Vision"; 2 -> "HDR10"; 3 -> "HLG"; 4 -> "HDR10+"; else -> "tipo $it" } }
    }.getOrDefault(emptyList())
    val wv = runCatching {
        val drm = MediaDrm(UUID(-0x121074568629b532L, -0x5c37d8232ae2de13L))
        val level = drm.getPropertyString("securityLevel")
        if (Build.VERSION.SDK_INT >= 28) drm.close() else @Suppress("DEPRECATION") drm.release()
        "Widevine: nível $level"
    }.getOrDefault("Widevine: indisponível")
    return listOf(
        codec("H.264 (AVC)", "video/avc"),
        codec("H.265 (HEVC)", "video/hevc"),
        codec("VP9", "video/x-vnd.on2.vp9"),
        codec("AV1", "video/av01"),
        codec("Dolby Vision", "video/dolby-vision"),
        "HDR na tela: " + (if (hdr.isEmpty()) "não informado" else hdr.joinToString(", ")),
        wv,
    ).joinToString("\n")
}

private const val LICENSES = """Este app usa software livre:

• Kotlin, Jetpack Compose, AndroidX (Apache 2.0)
• Media3 / ExoPlayer, do Google (Apache 2.0)
• Coil, carregamento de imagens (Apache 2.0)
• OkHttp e Okio, da Square (Apache 2.0)
• Haze, efeito de vidro (Apache 2.0)
• org.json (domínio público / JSON License)

Cada licença completa está disponível nos repositórios desses projetos."""

private const val PRIVACY = """Seus dados ficam no seu aparelho: perfis, Minha lista, histórico, avaliações e trailers assistidos não são enviados para nenhum servidor do Netcine.

Para funcionar, o app se conecta a serviços de terceiros: os add-ons que você instalar (catálogos, legendas, vídeos), os provedores públicos de trailers e clipes (Dailymotion e Internet Archive), o serviço de tradução automática dos textos e o diretório público de add-ons do Stremio. Cada um deles tem a sua própria política de privacidade.

Você pode apagar tudo removendo o perfil ou limpando os dados do app nas configurações do Android."""

private const val TERMS = """O Netcine é um aplicativo para organizar e assistir conteúdo oferecido por add-ons compatíveis com o protocolo do Stremio. O app não hospeda nem distribui vídeos.

Você escolhe quais add-ons instalar e é responsável por usar apenas conteúdo que tenha direito de assistir, respeitando as leis e os termos de cada serviço.

O app é fornecido como está, sem garantia de funcionamento de add-ons de terceiros."""
