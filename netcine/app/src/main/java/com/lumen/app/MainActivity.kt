package com.lumen.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import com.lumen.app.ui.Motion
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import com.lumen.app.ui.NetcineMark
import com.lumen.app.ui.TvHomeScreen
import com.lumen.app.ui.TvSearchScreen
import com.lumen.app.ui.TvTopBar
import com.lumen.app.ui.TvDetailScreen
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import com.lumen.app.ui.SplashScreen
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.lumen.app.ui.bounceClick
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.ui.ClipsScreen
import com.lumen.app.ui.LIcon
import com.lumen.app.ui.ProfileScreen
import com.lumen.app.ui.Snow
import com.lumen.app.ui.DetailScreen
import com.lumen.app.ui.DownloadsScreen
import com.lumen.app.ui.NotificationsScreen
import com.lumen.app.ui.WifiPromptDialog
import com.lumen.app.ui.Gold
import com.lumen.app.ui.UpdateHost
import com.lumen.app.ui.HomeScreen
import com.lumen.app.ui.NetcineTheme
import com.lumen.app.ui.Muted
import com.lumen.app.ui.PlayerOverlay
import android.view.KeyEvent
import com.lumen.app.ui.ProfileGate
import com.lumen.app.ui.ProfilePicker
import com.lumen.app.ui.ProfileSheet
import com.lumen.app.ui.ProfileAvatar
import com.lumen.app.ui.ProfileTab
import com.lumen.app.ui.SearchScreen
import com.lumen.app.ui.tvFocusGate

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by lazy { AppVm.get(application) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // TV: fica deitado o tempo todo, inclusive ao voltar do player.
        // Celular: fora do player a interface fica sempre em pé; só o player deita.
        requestedOrientation = if (BuildConfig.TV) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            NetcineTheme {
                // O tamanho das letras não cresce com a fonte grande do sistema, para a interface ficar como no design.
                val d = androidx.compose.ui.platform.LocalDensity.current
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, minOf(d.fontScale, 1f)),
                ) { NetcineRoot(vm) }
            }
        }
        // Deixa o Google Cast pronto desde o início, para a lista de TVs já aparecer.
        // (Na edição de televisão não há transmissão: o vídeo já está na tela.)
        if (!BuildConfig.TV) com.lumen.app.cast.Cast.init(this)
        if (savedInstanceState == null) handleIntent(intent)
        // Android 13+: sem esta permissão o Android esconde o aviso de "atualização
        // pronta para instalar" que o serviço em segundo plano manda.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9101)
        }
    }

    override fun onResume() {
        super.onResume()
        UpdateRuntime.appResumed = true
    }

    override fun onStop() {
        super.onStop()
        // O som do trailer vale só enquanto o app está em uso; ao sair e abrir de
        // novo, os trailers voltam no mudo até a pessoa ligar manualmente.
        TrailerSound.reset()
        UpdateRuntime.appResumed = false
        vm.flushPush()
        // Ao sair do app, tenta instalar em segundo plano a atualização já baixada.
        if (AppUpdateChecker.autoUpdateEnabled(this) && !UpdateRuntime.dialogActive) {
            AutoUpdate.scheduleSoon(this, 1500L)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /**
     * Aumentar ou diminuir o volume do aparelho também tira o trailer/clipe do mudo:
     * o app avisa a tela para ligar o som junto com o ajuste do sistema.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE)
        ) {
            TrailerSound.wake()
        }
        return super.dispatchKeyEvent(event)
    }

    /** Link stremio://... (ex.: botão "Instalar" de uma página de add-on) instala o add-on aqui. */
    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        // Toque no aviso de atualização em segundo plano: abre direto o instalador
        // com o APK já baixado, sem precisar passar pela verificação de novo.
        val installVersion = intent.getStringExtra("install_update")
        if (!installVersion.isNullOrBlank()) {
            intent.removeExtra("install_update")
            UpdateRuntime.installRequested = installVersion
        }
        // Toque no aviso de download concluído: abre direto a página de Downloads.
        if (intent.getBooleanExtra("open_downloads", false)) {
            intent.removeExtra("open_downloads")
            vm.openDownloads()
        }
        val data = intent.data ?: return
        if (data.scheme.equals("stremio", ignoreCase = true)) {
            vm.selectTab(3)
            vm.openPage("addons")
            vm.installAddon(data.toString())
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NetcineRoot(vm: AppViewModel) {
    Surface(color = Color.Black, contentColor = Snow, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            var splash by rememberSaveable { mutableStateOf(true) }
            // A escolha de perfil começa a aparecer já quando a abertura entrega a cena (cruzamento suave).
            var handoff by rememberSaveable { mutableStateOf(false) }
            // Toda vez que o app abre (ou depois de Sair), aparece a escolha de perfil.
            var picker by rememberSaveable { mutableStateOf(true) }
            LaunchedEffect(vm.user == null) { if (vm.user == null) picker = true }

            // O conteúdo já fica montado atrás no celular; a escolha de perfil entra por cima.
            // Na TV, enquanto a escolha está aberta, nada do fundo é montado: o controle remoto
            // não consegue escapar para botões escondidos atrás dela.
            if (!BuildConfig.TV || !picker) {
                if (vm.user != null) MainContent(vm) else ProfileGate(vm)
            } else {
                Box(Modifier.fillMaxSize().background(Color.Black))
            }

            ToastHost(vm)
            // Na TV, a escolha de perfil é modal: o aviso de atualização só entra depois dela.
            if (!BuildConfig.TV || !picker) UpdateHost()

            if (picker) ProfilePicker(vm, start = !splash || handoff) { picker = false }

            AnimatedVisibility(visible = splash, exit = fadeOut(tween(360))) {
                SplashScreen(onHandoff = { handoff = true }) { splash = false }
            }

            // Fica por último para ter prioridade sobre todos os outros "voltar":
            // com o teclado aberto, o primeiro gesto ou botão de voltar só fecha o
            // teclado; o próximo é que navega (na Buscar, limpa a pesquisa etc.).
            val focus = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            val imeVisible = WindowInsets.isImeVisible
            // Rede de segurança: também fecha o teclado se algum "voltar" mais
            // interno não passar pelo ImeBackHandler.
            BackHandler(enabled = imeVisible) {
                keyboard?.hide()
                focus.clearFocus(force = true)
            }
        }
    }
}

@Composable
private fun MainContent(vm: AppViewModel) {
    val detail = vm.detail
    val playing = vm.playing

    // Orientação presa à tela, sem esperar a animação de saída do player:
    // no celular o player deita e, ao voltar para os detalhes, a tela já volta
    // a ficar em pé na hora; na TV a tela nunca sai do modo deitado.
    val activity = LocalContext.current as? Activity
    LaunchedEffect(playing, activity) {
        if (activity != null) {
            val target = if (BuildConfig.TV || playing != null) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            if (activity.requestedOrientation != target) activity.requestedOrientation = target
        }
    }

    // O próximo "abrir perfil" volta a animar normalmente.
    LaunchedEffect(vm.showProfileSheet) {
        if (!vm.showProfileSheet) vm.profileSheetInstant = false
    }

    ImeBackHandler(enabled = playing != null) { vm.stopPlaying() }
    // Enquanto o player prepara, o primeiro voltar só cancela o carregamento e
    // permanece nos detalhes; o segundo é que sai da tela.
    ImeBackHandler(enabled = playing == null && vm.preparing) { vm.cancelPreparing() }
    ImeBackHandler(enabled = playing == null && !vm.preparing && detail != null) { vm.closeDetail() }
    ImeBackHandler(enabled = playing == null && !vm.preparing && detail == null && vm.downloadsOpen) { vm.downloadsOpen = false }
    ImeBackHandler(enabled = playing == null && !vm.preparing && detail == null && vm.downloadsOpen && vm.dlSub != null) { vm.dlSub = null }
    ImeBackHandler(enabled = playing == null && !vm.preparing && detail == null && vm.notifOpen) { vm.notifOpen = false }
    ImeBackHandler(enabled = playing == null && !vm.preparing && detail == null && !vm.downloadsOpen && vm.tab == 3 && vm.page != null) { vm.backPage() }
    ImeBackHandler(enabled = playing == null && !vm.preparing && detail == null && !vm.downloadsOpen && vm.tab == 0 && vm.homeFilter != null) { vm.homeFilter = null }
    // Na aba Buscar, o primeiro voltar (botão ou gesto) limpa a pesquisa e volta
    // para a tela inicial de sugestões; só o próximo voltar sai da aba.
    val searchHasText = vm.tab == 2 && vm.query.isNotBlank()
    ImeBackHandler(enabled = playing == null && !vm.preparing && detail == null && !vm.downloadsOpen && searchHasText) {
        vm.onQuery("")
    }
    ImeBackHandler(enabled = playing == null && !vm.preparing && detail == null && !vm.downloadsOpen && vm.tab != 0 && vm.page == null && !searchHasText) { vm.goBackTab() }


    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // Ao abrir um título ou os Downloads, a tela de trás recua um pouco para a
        // esquerda (profundidade) e volta suave ao fechar.
        val depth by animateFloatAsState(
            if (detail != null || vm.downloadsOpen) 1f else 0f,
            tween(
                if (detail != null || vm.downloadsOpen) Motion.EnterMs else Motion.ExitMs,
                easing = if (detail != null || vm.downloadsOpen) Motion.Push else Motion.Pop,
            ),
            label = "depth",
        )
        // Na TV, o que está por trás de uma tela aberta não pode receber o foco das setas.
        val behind = detail != null || vm.downloadsOpen || playing != null || vm.showProfileSheet
        Box(
            Modifier.fillMaxSize()
                .then(if (BuildConfig.TV) Modifier.tvFocusGate(behind) else Modifier)
                .graphicsLayer {
                    translationX = -size.width * 0.2f * depth
                    alpha = 1f - 0.5f * depth
                    // Mesmo visual, sem a camada extra fora da tela que a transparência parcial
                    // cria: em TV box fraca ela é a parte mais cara do deslize dos detalhes.
                    if (BuildConfig.TV) compositingStrategy = CompositingStrategy.ModulateAlpha
                },
        ) {
            AnimatedContent(
                targetState = vm.tab,
                // Troca de abas: o conteúdo novo entra com fade suave e o antigo some rápido.
                transitionSpec = {
                    (fadeIn(tween(Motion.FadeInMs, easing = Motion.Decel)) +
                        scaleIn(tween(Motion.FadeInMs + 60, easing = Motion.Decel), initialScale = 0.985f))
                        .togetherWith(fadeOut(tween(90)))
                        .using(SizeTransform(clip = false))
                },
                label = "tabs",
            ) { tab ->
                if (BuildConfig.TV) {
                    // A tela que está saindo no fade não aceita mais o controle remoto: o foco
                    // só existe na aba ativa, então as setas nunca "escapam" para a antiga.
                    Box(Modifier.fillMaxSize().tvFocusGate(tab != vm.tab)) { TabScreen(vm, tab) }
                } else {
                    TabScreen(vm, tab)
                }
            }
        }

        // Downloads: abre por cima da aba atual deslizando pela lateral; a barra de baixo continua visível.
        AnimatedVisibility(
            visible = vm.downloadsOpen && detail == null && playing == null,
            enter = slideInHorizontally(tween(Motion.EnterMs, easing = Motion.Push)) { it },
            exit = slideOutHorizontally(tween(Motion.ExitMs, easing = Motion.Pop)) { it },
        ) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                DownloadsScreen(vm) { vm.downloadsOpen = false }
            }
        }

        // Notificações: abre por cima, igual à tela de Downloads.
        AnimatedVisibility(
            visible = vm.notifOpen && detail == null && playing == null,
            enter = slideInHorizontally(tween(Motion.EnterMs, easing = Motion.Push)) { it },
            exit = slideOutHorizontally(tween(Motion.ExitMs, easing = Motion.Pop)) { it },
        ) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                NotificationsScreen(vm) { vm.notifOpen = false }
            }
        }

        // "Aguardando WiFi": escolha entre baixar agora no 4G ou esperar o Wi-Fi.
        WifiPromptDialog(vm)

        // Barra inferior escura, igual à da inspiração. Some nas telas internas de
        // Minha Netcine (Configurações, Conta, Ajuda...) e volta ao retornar.
        // Na televisão vira a faixa lateral fixa, feita para o controle remoto.
        AnimatedVisibility(
            visible = !(vm.tab == 3 && vm.page != null),
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(120)),
            modifier = Modifier.align(if (BuildConfig.TV) Alignment.TopCenter else Alignment.BottomCenter),
        ) {
            if (BuildConfig.TV) TvTopBar(vm, Modifier.tvFocusGate(behind)) else NetcineNavBar(vm, Modifier)
        }

        // Perfil: abre por cima da barra, como na Netflix. Ao voltar das telas
        // internas ele já aparece pronto, para não piscar a Minha Netcine atrás.
        AnimatedVisibility(
            visible = vm.showProfileSheet,
            enter = if (vm.profileSheetInstant) EnterTransition.None
            else fadeIn(tween(180)) + slideInVertically(tween(Motion.EnterMs, easing = Motion.Push)) { it },
            exit = fadeOut(tween(180)) + slideOutVertically(tween(Motion.ExitMs, easing = Motion.Pop)) { it },
        ) {
            ProfileSheet(vm) {
                vm.showProfileSheet = false
                vm.profileSheetInstant = false
            }
        }

        // Detalhes entram deslizando pela direita e voltam pelo mesmo caminho.
        var shownDetail by remember { mutableStateOf<DetailState?>(null) }
        LaunchedEffect(detail) { if (detail != null) shownDetail = detail }
        AnimatedVisibility(
            visible = detail != null,
            enter = slideInHorizontally(tween(Motion.EnterMs, easing = Motion.Push)) { it },
            exit = slideOutHorizontally(tween(Motion.ExitMs, easing = Motion.Pop)) { it },
        ) {
            shownDetail?.let { d ->
                Box(
                    Modifier.fillMaxSize().then(
                        if (BuildConfig.TV) Modifier.tvFocusGate(playing != null || vm.showProfileSheet) else Modifier,
                    ),
                ) {
                    key(d) { if (BuildConfig.TV) TvDetailScreen(vm, d) else DetailScreen(vm, d) }
                }
            }
        }

        var shownPlaying by remember { mutableStateOf<PlayRequest?>(null) }
        LaunchedEffect(playing) { if (playing != null) shownPlaying = playing }
        AnimatedVisibility(
            visible = playing != null,
            enter = fadeIn(tween(Motion.EnterMs, easing = Motion.Decel)),
            exit = fadeOut(tween(Motion.ExitMs)),
        ) {
            shownPlaying?.let { req ->
                // Sem key(req): trocar de fonte recria o ExoPlayer por dentro (remember(req)),
                // mas mantém o overlay montado e evita a tela ficar virando ao tentar outra fonte.
                PlayerOverlay(
                    req = req,
                    onClose = { vm.stopPlaying() },
                    onProgress = { key, pos, dur -> vm.saveProgress(key, pos, dur) },
                    onNext = if (req.hasNext) ({ vm.playNext() }) else null,
                    onPrefetchNext = { vm.prefetchNext() },
                    onAdChoice = { on -> vm.setAdForCurrentTitle(on) },
                    onEpisode = { id -> vm.playEpisode(id) },
                    onFail = { resumeAt -> vm.onPlayerFailed(resumeAt) },
                    profile = vm.user?.name,
                    onDownload = { id -> vm.downloadEpisode(id) },
                    episodeProgress = { id ->
                        val e = vm.entryFor(id)
                        when {
                            e == null -> 0f
                            e.done -> 1f
                            e.dur > 0L -> (e.pos.toFloat() / e.dur).coerceIn(0f, 1f)
                            else -> 0f
                        }
                    },
                    episodeSeasonName = { s, eps -> vm.seasonNameOf(eps, s) },
                    episodeOverview = { v -> vm.episodeOverview(v) },
                    translate = { vm.title(it) },
                )
            }
        }

        AnimatedVisibility(visible = vm.preparing, enter = fadeIn(tween(200)), exit = fadeOut(tween(200))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Gold)
            }
        }
    }
}

/** Conteúdo de cada aba. Na televisão a navegação fica numa barra no topo, sobre o conteúdo. */
@Composable
private fun TabScreen(vm: AppViewModel, tab: Int) {
    when (tab) {
        0 -> if (BuildConfig.TV) TvHomeScreen(vm) else HomeScreen(vm)
        1 -> ClipsScreen(vm)
        2 -> if (BuildConfig.TV) TvSearchScreen(vm) else SearchScreen(vm)
        else -> ProfileScreen(vm)
    }
}

@Composable
private fun ToastHost(vm: AppViewModel) {
    val msg = vm.toastMsg
    var last by remember { mutableStateOf("") }
    if (msg != null) last = msg
    LaunchedEffect(msg) {
        if (msg != null) {
            // Mensagens longas ficam mais tempo na tela.
            kotlinx.coroutines.delay((1800L + msg.length * 55L).coerceAtMost(8000L))
            vm.clearToast()
        }
    }
    AnimatedVisibility(
        visible = msg != null,
        enter = fadeIn(tween(Motion.FadeInMs, easing = Motion.Decel)) + slideInVertically(tween(300, easing = Motion.Push)) { it / 2 },
        exit = fadeOut(tween(180)) + slideOutVertically(tween(200)) { it / 2 },
    ) {
        Box(Modifier.fillMaxSize().navigationBarsPadding().padding(bottom = 104.dp), contentAlignment = Alignment.BottomCenter) {
            Text(
                last,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 24.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xEE1E1E1E)).border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(14.dp)).padding(horizontal = 18.dp, vertical = 11.dp),
            )
        }
    }
}

@Composable
private fun NetcineNavBar(vm: AppViewModel, modifier: Modifier) {
    Row(
        modifier
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(32.dp))
            .background(Color(0xFF1B1B1B))
            .padding(horizontal = 4.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NavItem(vm, 0, "Início", "home")
        NavItem(vm, 1, "Clipes", "clips")
        NavItem(vm, 2, "Buscar", "search")
        NavItem(vm, 3, "Minha Netcine", "profile")
    }
}

@Composable
private fun RowScope.NavItem(vm: AppViewModel, index: Int, label: String, icon: String) {
    val selected = vm.tab == index
    val sel by animateFloatAsState(if (selected) 1f else 0f, tween(260, easing = Motion.Decel), label = "nav")
    val tint = lerp(Color.White.copy(alpha = 0.55f), Color.White, sel)
    Column(
        Modifier
            .weight(1f)
            .clickable { vm.selectTab(index) }
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.graphicsLayer { scaleX = 1f + 0.10f * sel; scaleY = 1f + 0.10f * sel }) {
            if (index == 3) {
                ProfileAvatar(vm.user?.name ?: "?", 26.dp)
            } else {
                LIcon(icon, tint, 25.dp, stroke = 1.8f)
            }
        }
        Text(
            label,
            color = tint,
            fontSize = 10.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.padding(top = 3.dp),
        )
        // Traço vermelho da aba ativa, embaixo do nome; ocupa sempre o mesmo espaço
        // para a barra não pular ao trocar de aba.
        Box(
            Modifier.padding(top = 3.dp).width(22.dp).height(3.dp).clip(RoundedCornerShape(50))
                .graphicsLayer { alpha = sel; scaleX = 0.55f + 0.45f * sel }
                .background(Gold),
        )
    }
}

/** Faixa lateral da edição de TV: marca no topo, abas grandes embaixo, feitas
 *  para serem alcançadas com as setas do controle remoto. O item em foco
 *  ganha moldura vermelha para a seleção ser visível de longe. */
@Composable
private fun TvSideRail(vm: AppViewModel) {
    Column(
        Modifier
            .width(92.dp)
            .fillMaxHeight()
            .background(Color(0xFF0D0D10))
            .border(1.dp, Color.White.copy(alpha = 0.06f))
            .padding(top = 26.dp, bottom = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        NetcineMark(height = 34.dp)
        Spacer(Modifier.height(34.dp))
        TvRailItem(vm, 0, "Início", "home")
        TvRailItem(vm, 1, "Clipes", "clips")
        TvRailItem(vm, 2, "Buscar", "search")
        TvRailItem(vm, 3, "Minha\nNetcine", "profile")
    }
}

@Composable
private fun TvRailItem(vm: AppViewModel, index: Int, label: String, icon: String) {
    val selected = vm.tab == index
    var focused by remember { mutableStateOf(false) }
    val tint = if (selected) Color.White else Color.White.copy(alpha = 0.62f)
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 5.dp)
            .onFocusChanged { focused = it.isFocused }
            .graphicsLayer {
                val s = if (focused) 1.10f else 1f
                scaleX = s; scaleY = s
            }
            .clip(shape)
            .background(
                when {
                    selected -> Color.White.copy(alpha = 0.14f)
                    focused -> Color.White.copy(alpha = 0.08f)
                    else -> Color.Transparent
                },
            )
            .border(if (focused) 2.dp else 0.dp, if (focused) Gold else Color.Transparent, shape)
            .clickable { vm.selectTab(index) }
            .padding(vertical = 11.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (index == 3) {
            ProfileAvatar(vm.user?.name ?: "?", 27.dp)
        } else {
            LIcon(icon, tint, 26.dp, stroke = 1.8f)
        }
        Text(
            label,
            color = tint,
            fontSize = 11.5.sp,
            lineHeight = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.padding(top = 5.dp),
        )
        Box(
            Modifier.padding(top = 5.dp).width(22.dp).height(3.dp).clip(RoundedCornerShape(50))
                .background(if (selected) Gold else Color.Transparent),
        )
    }
}
