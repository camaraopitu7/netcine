package com.lumen.app

import android.Manifest
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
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
import androidx.compose.animation.ExitTransition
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
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.RowScope
import com.lumen.app.ui.TvHomeScreen
import com.lumen.app.ui.TvSearchScreen
import com.lumen.app.ui.TvTopBar
import com.lumen.app.ui.TvDetailScreen
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.lumen.app.ui.SplashScreen
import com.lumen.app.ui.StartupGate
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.lumen.app.ui.bounceClick
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.ui.CloudOnboardingGate
import com.lumen.app.ui.PasswordResetGate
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
import com.lumen.app.ui.ProfileIntroController
import com.lumen.app.ui.ProfileIntroHost
import com.lumen.app.ui.LocalProfileIntro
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
        // Abertura nova: a espera pela capa do seletor de perfis recomeça zerada.
        if (savedInstanceState == null) StartupGate.reset()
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
    }

    override fun onStart() {
        super.onStart()
        // Conta/nuvem: ao voltar para o primeiro plano, agenda o sync contínuo (debounce/backoff).
        vm.onAppForeground()
    }

    override fun onResume() {
        super.onResume()
        UpdateRuntime.appResumed = true
        vm.onAppForeground()
    }

    override fun onStop() {
        super.onStop()
        // O som do trailer continua valendo enquanto o app fica aberto em segundo
        // plano; só é desligado no fechamento real (onDestroy com isFinishing).
        UpdateRuntime.appResumed = false
        vm.flushPush(waitForDisk = false)
        // Ao sair do app, tenta instalar em segundo plano a atualização já baixada.
        if (AppUpdateChecker.autoUpdateEnabled(this) && !UpdateRuntime.dialogActive) {
            AutoUpdate.scheduleSoon(this, 1500L)
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            TrailerSound.reset()
            PlaybackMedia.updatePip(false)
        }
        super.onDestroy()
    }

    /**
     * Celular: ao sair do app com o player tocando, entra na janela flutuante (PiP).
     * A TV nunca entra em PiP (e o manifesto TV desliga o recurso).
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (BuildConfig.TV) return
        if (!isInPictureInPictureMode && !PlaybackMedia.inPip && PlaybackMedia.canEnterPip) {
            val entered = runCatching {
                enterPictureInPictureMode(
                    PictureInPictureParams.Builder()
                        .setAspectRatio(PlaybackMedia.pipAspectRatio)
                        .build(),
                )
            }.getOrDefault(false)
            if (!entered) PlaybackMedia.updatePip(false)
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        PlaybackMedia.updatePip(!BuildConfig.TV && isInPictureInPictureMode)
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
        // Teclas de mídia (fone/Bluetooth/controle) seguem para a sessão de mídia ativa,
        // inclusive com o player em segundo plano ou no PiP.
        if (PlaybackMedia.handleKeyEvent(event)) return true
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
            // Só aceita a origem interna (notificação do app); extras de terceiros são ignorados.
            if (InternalLaunch.isInternal(intent, this)) {
                UpdateRuntime.installRequested = installVersion
            }
        }
        // Toque no aviso de download concluído: abre direto a página de Downloads.
        // Com o player aberto, não interrompe a reprodução nem deixa Downloads pendente
        // para aparecer sozinho quando o player fechar.
        if (intent.getBooleanExtra("open_downloads", false)) {
            intent.removeExtra("open_downloads")
            // Sem perfil autenticado fica pendente até a escolha (e PIN); nunca abre atrás do seletor.
            if (InternalLaunch.isInternal(intent, this)) {
                vm.requestOpenDownloads()
            }
        }
        intent.removeExtra(InternalLaunch.EXTRA_TOKEN)
        val data = intent.data ?: return
        if (data.scheme.equals("netcine", ignoreCase = true) &&
            data.host.equals("auth-callback", ignoreCase = true)
        ) {
            // Retorno do Google (PKCE), confirmação de cadastro ou recuperação de senha.
            intent.data = null
            vm.cloudManager?.handleAuthCallback(data.toString())
            return
        }
        if (data.scheme.equals("stremio", ignoreCase = true)) {
            vm.openStremioLink(data.toString())
        } else if (data.scheme.equals("https", ignoreCase = true) || data.scheme.equals("http", ignoreCase = true)) {
            // Link de momento compartilhado: https://camaraopitu7.github.io/netcine/#/assistir/...
            if (data.host.equals("camaraopitu7.github.io", ignoreCase = true)) {
                val p = data.path.orEmpty()
                if (p == "/netcine" || p.startsWith("/netcine/")) vm.openClipLink(data.toString())
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NetcineRoot(vm: AppViewModel) {
    // Uma única animação de entrada/troca de perfil para o app inteiro (celular e TV).
    val profileIntro = remember { ProfileIntroController() }
    // Marca de tempo até o primeiro quadro da interface (fica no Logcat como NetcinePerf).
    LaunchedEffect(Unit) {
        runCatching {
            PerfMetrics.record(
                "startup.first_frame_ms",
                android.os.SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis(),
            )
        }
    }
    CompositionLocalProvider(LocalProfileIntro provides profileIntro) {
    Surface(color = Color.Black, contentColor = Snow, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            var splash by rememberSaveable { mutableStateOf(true) }
            // A escolha de perfil começa a aparecer já quando a abertura entrega a cena (cruzamento suave).
            var handoff by rememberSaveable { mutableStateOf(false) }
            // Toda vez que o app abre (ou depois de Sair), aparece a escolha de perfil.
            var picker by rememberSaveable { mutableStateOf(true) }
            LaunchedEffect(vm.user == null) { if (vm.user == null) picker = true }

            // Onboarding da conta na nuvem: só no celular, só com Supabase configurado.
            // Aparece sempre sem sessão e também quando há sessão persistida porém ainda sem
            // perfis locais (instalação limpa ou restauração interrompida). "Continuar sem
            // conta" encerra só nesta abertura (a dispensa não é persistida).
            val cloud = vm.cloudManager
            val onboardingSupported = !BuildConfig.TV && cloud?.available == true
            val sessionUid = cloud?.session?.uid
            val localGateKey = "local"
            var gateOpen by rememberSaveable { mutableStateOf(sessionUid == null) }
            var gateDismissedUid by rememberSaveable { mutableStateOf<String?>(null) }
            LaunchedEffect(sessionUid, vm.profilesLoaded, vm.profiles.size) {
                // Sem sessão o gate já abre na abertura; depois de "Sair" na tela de conta
                // não reabre sozinho. Com sessão persistida e sem perfis locais (instalação
                // limpa/restauração interrompida), reabre para oferecer a restauração.
                if (sessionUid != null && vm.profilesLoaded && vm.profiles.isEmpty() &&
                    gateDismissedUid != sessionUid
                ) {
                    gateOpen = true
                }
            }
            val onboardingVisible = picker && onboardingSupported && gateOpen

            // Com a animação de entrada em curso o perfil já está autenticado no fim da
            // pausa central: a tela principal é montada por baixo do preto e aparece
            // enquanto o avatar voa até a barra. Sem perfil ativo, fica só um fundo preto.
            if (vm.user != null) {
                MainContent(vm)
            } else {
                Box(Modifier.fillMaxSize().background(Color.Black))
            }

            ToastHost(vm)
            // Na TV, a escolha de perfil é modal: o aviso de atualização só entra depois dela.
            if (!BuildConfig.TV || !picker) UpdateHost()

            // A escolha de perfil some no instante em que a entrada é autorizada (sob o
            // preto da animação), para a tela principal aparecer enquanto o avatar voa.
            val introEntered = profileIntro.entered
            AnimatedVisibility(
                visible = picker && !onboardingVisible && !introEntered,
                enter = fadeIn(tween(Motion.FadeInMs, easing = Motion.Decel)) +
                    scaleIn(tween(Motion.EnterMs, easing = Motion.Push), initialScale = 1.035f),
                exit = if (introEntered) ExitTransition.None
                else fadeOut(tween(Motion.ExitMs)) +
                    scaleOut(tween(Motion.ExitMs, easing = Motion.Pop), targetScale = 0.985f),
            ) {
                // Enquanto o logo cobre a tela, a escolha de perfil já é montada e
                // prepara as capas, mas não é desenhada: poupa trabalho durante a
                // abertura. No handoff ela aparece por baixo do fade do logo.
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        alpha = if (splash && !handoff) 0f else 1f
                    },
                ) {
                    ProfilePicker(vm, start = !splash || handoff) { picker = false }
                }
            }

            if (onboardingVisible && cloud != null) {
                CloudOnboardingGate(vm, cloud, onFinished = {
                    gateOpen = false
                    gateDismissedUid = sessionUid ?: localGateKey
                    cloud.clearOnboardingMessages()
                })
            }

            // Link de recuperação de senha: exige definir a nova senha antes de continuar.
            if (cloud?.passwordResetActive == true) {
                PasswordResetGate(cloud)
            }

            cloud?.authLinkNotice?.let { message ->
                AlertDialog(
                    onDismissRequest = { cloud.dismissAuthLinkNotice() },
                    containerColor = Color(0xFF2B2B2B),
                    titleContentColor = Color.White,
                    textContentColor = Color.White,
                    title = { Text("Aviso", fontWeight = FontWeight.Bold) },
                    text = { Text(message) },
                    confirmButton = {
                        TextButton(onClick = { cloud.dismissAuthLinkNotice() }) {
                            Text("Entendi", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    },
                )
            }

            AnimatedVisibility(visible = splash, exit = fadeOut(tween(300))) {
                SplashScreen(onHandoff = { handoff = true }) { splash = false }
            }

            // Animação única de entrada/troca de perfil por cima de todo o app (celular e TV).
            ProfileIntroHost(profileIntro, Modifier.fillMaxSize())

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
}

@Composable
private fun MainContent(vm: AppViewModel) {
    val detail = vm.detail
    val playing = vm.playing
    // O player já está na tela: ou tocando/preparando fonte ([playing]), ou
    // abrindo na hora em preto com spinner ([vm.playerOpening]).
    val playerVisible = playing != null || vm.playerOpening

    // Orientação presa à tela, sem esperar a animação de saída do player:
    // no celular o player deita na hora em que o player abre (inclusive antes de
    // a fonte chegar) e volta a ficar em pé ao sair; na TV fica sempre deitado.
    val activity = LocalContext.current as? Activity
    LaunchedEffect(playerVisible, activity) {
        if (activity != null) {
            val target = if (BuildConfig.TV || playerVisible) {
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

    ImeBackHandler(enabled = playerVisible) {
        if (playing != null) vm.stopPlaying() else vm.cancelPreparing()
    }
    // Enquanto a fonte de outro fluxo (ex.: link externo) prepara sobre os
    // detalhes, o primeiro voltar só cancela o carregamento.
    ImeBackHandler(enabled = !playerVisible && vm.preparing) { vm.cancelPreparing() }
    val noOverlay = !vm.showProfileSheet && !vm.notifOpen && vm.dlSub == null
    ImeBackHandler(enabled = !playerVisible && !vm.preparing && detail != null && noOverlay) { vm.closeDetail() }
    ImeBackHandler(enabled = !playerVisible && !vm.preparing && detail == null && vm.downloadsOpen && noOverlay) { vm.downloadsOpen = false }
    ImeBackHandler(enabled = !playerVisible && !vm.preparing && detail == null && vm.downloadsOpen && vm.dlSub != null && !vm.showProfileSheet && !vm.notifOpen) { vm.dlSub = null }
    ImeBackHandler(enabled = !playerVisible && !vm.preparing && detail == null && vm.notifOpen && !vm.showProfileSheet) { vm.notifOpen = false }
    ImeBackHandler(enabled = !playerVisible && !vm.preparing && detail == null && !vm.notifOpen && vm.dlSub == null && !vm.downloadsOpen && vm.tab == 3 && vm.page != null && !vm.showProfileSheet) { vm.backPage() }
    ImeBackHandler(enabled = !playerVisible && !vm.preparing && detail == null && !vm.notifOpen && vm.dlSub == null && !vm.downloadsOpen && vm.tab == 0 && vm.homeFilter != null && !vm.showProfileSheet) { vm.homeFilter = null }
    // Na aba Buscar, o primeiro voltar (botão ou gesto) limpa a pesquisa e volta
    // para a tela inicial de sugestões; só o próximo voltar sai da aba.
    val searchHasText = vm.tab == 2 && vm.query.isNotBlank()
    ImeBackHandler(enabled = !playerVisible && !vm.preparing && detail == null && !vm.notifOpen && vm.dlSub == null && !vm.downloadsOpen && searchHasText && !vm.showProfileSheet) {
        vm.onQuery("")
    }
    ImeBackHandler(enabled = !playerVisible && !vm.preparing && detail == null && !vm.notifOpen && vm.dlSub == null && !vm.downloadsOpen && vm.tab != 0 && vm.page == null && !searchHasText && !vm.showProfileSheet) { vm.goBackTab() }


    val intro = LocalProfileIntro.current
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .then(if (BuildConfig.TV) Modifier.tvFocusGate(intro.active) else Modifier),
    ) {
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
        // Guarda rolagem, filtros e estado de cada aba: trocar de aba não recria tudo do zero.
        val tabState = rememberSaveableStateHolder()
        // Na TV, o que está por trás de uma tela aberta não pode receber o foco das setas.
        val behind = detail != null || vm.downloadsOpen || vm.notifOpen || playerVisible || vm.showProfileSheet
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
                tabState.SaveableStateProvider(tab) {
                    if (BuildConfig.TV) {
                        // A tela que está saindo no fade não aceita mais o controle remoto: o foco
                        // só existe na aba ativa, então as setas nunca "escapam" para a antiga.
                        Box(Modifier.fillMaxSize().tvFocusGate(tab != vm.tab)) { TabScreen(vm, tab) }
                    } else {
                        TabScreen(vm, tab)
                    }
                }
            }
        }

        // Downloads: abre por cima da aba atual deslizando pela lateral; a barra de baixo continua visível.
        AnimatedVisibility(
            visible = vm.downloadsOpen && detail == null && !playerVisible,
            modifier = if (BuildConfig.TV) Modifier.tvFocusGate(!vm.downloadsOpen || detail != null || playerVisible) else Modifier,
            enter = slideInHorizontally(tween(Motion.EnterMs, easing = Motion.Push)) { it },
            exit = slideOutHorizontally(tween(Motion.ExitMs, easing = Motion.Pop)) { it },
        ) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                DownloadsScreen(vm) { vm.downloadsOpen = false }
            }
        }

        // Notificações: abre por cima, igual à tela de Downloads.
        AnimatedVisibility(
            visible = vm.notifOpen && detail == null && !playerVisible,
            modifier = if (BuildConfig.TV) Modifier.tvFocusGate(!vm.notifOpen || detail != null || playerVisible) else Modifier,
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
            enter = fadeIn(tween(Motion.FadeInMs)),
            exit = fadeOut(tween(Motion.FadeOutMs)),
            modifier = Modifier.align(if (BuildConfig.TV) Alignment.TopCenter else Alignment.BottomCenter),
        ) {
            if (BuildConfig.TV) TvTopBar(vm, Modifier.tvFocusGate(behind)) else NetcineNavBar(vm, Modifier)
        }

        // Perfil: abre por cima da barra, como na Netflix. Ao voltar das telas
        // internas ele já aparece pronto, para não piscar a Minha Netcine atrás.
        ProfileSheetHost(vm) {
            vm.showProfileSheet = false
            vm.profileSheetInstant = false
        }

        // Detalhes entram deslizando pela direita e voltam pelo mesmo caminho.
        var shownDetail by remember { mutableStateOf<DetailState?>(null) }
        val activeDetail = detail ?: shownDetail
        LaunchedEffect(detail) { if (detail != null) shownDetail = detail }
        AnimatedVisibility(
            visible = detail != null,
            modifier = if (BuildConfig.TV) Modifier.tvFocusGate(detail == null || playerVisible || vm.showProfileSheet) else Modifier,
            enter = slideInHorizontally(tween(Motion.EnterMs, easing = Motion.Push)) { it },
            exit = slideOutHorizontally(tween(Motion.ExitMs, easing = Motion.Pop)) { it },
        ) {
            activeDetail?.let { d ->
                Box(
                    Modifier.fillMaxSize().then(
                        if (BuildConfig.TV) Modifier.tvFocusGate(playerVisible || vm.showProfileSheet) else Modifier,
                    ),
                ) {
                    key(d) { if (BuildConfig.TV) TvDetailScreen(vm, d) else DetailScreen(vm, d) }
                }
            }
        }

        var shownPlaying by remember { mutableStateOf<PlayRequest?>(null) }
        var hadPlaying by remember { mutableStateOf(false) }
        LaunchedEffect(playing) {
            if (playing != null) {
                shownPlaying = playing
                hadPlaying = true
            }
        }
        // Numa abertura nova (preto com spinner) o pedido antigo não pode voltar
        // para a tela durante a saída anterior nem antes de a fonte chegar.
        LaunchedEffect(vm.playerOpening) { if (vm.playerOpening) hadPlaying = false }
        val activePlaying = playing ?: if (hadPlaying && !vm.playerOpening) shownPlaying else null
        // Troca rápida entre a tela preta (enquanto a fonte é resolvida) e a
        // reprodução: o player entra em fade curto assim que fica pronto.
        val contentAlpha by animateFloatAsState(
            targetValue = if (activePlaying != null) 1f else 0f,
            animationSpec = tween(140, easing = Motion.Decel),
            label = "playerContentAlpha",
        )
        val spinnerAlpha by animateFloatAsState(
            targetValue = if (activePlaying != null) 0f else 1f,
            animationSpec = tween(110, easing = Motion.Decel),
            label = "playerSpinnerAlpha",
        )
        AnimatedVisibility(
            visible = playerVisible,
            modifier = if (BuildConfig.TV) Modifier.tvFocusGate(!playerVisible) else Modifier,
            // Abertura suave e rápida da tela de reprodução (inclusive pelo
            // "Assistir"): fade de 180 ms com escala bem discreta, sem cortes.
            enter = fadeIn(tween(180, easing = Motion.Decel)) +
                scaleIn(tween(200, easing = Motion.Decel), initialScale = 0.985f),
            exit = fadeOut(tween(Motion.ExitMs)) +
                scaleOut(tween(Motion.ExitMs, easing = Motion.Pop), targetScale = 0.985f),
        ) {
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                if (activePlaying != null) {
                    val req = activePlaying
                    // Sem key(req): trocar de fonte recria o ExoPlayer por dentro (remember(req)),
                    // mas mantém o overlay montado e evita a tela ficar virando ao tentar outra fonte.
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = contentAlpha }) {
                        PlayerOverlay(
                            req = req,
                            onClose = { vm.stopPlaying() },
                            onProgress = { key, pos, dur, force -> vm.saveProgress(key, pos, dur, force) },
                            onNext = if (req.hasNext) ({ vm.playNext() }) else null,
                            onPrefetchNext = { vm.prefetchNext() },
                            onWarmEpisode = { id -> vm.warmEpisode(id) },
                            onAdChoice = { on -> vm.setAdForCurrentTitle(on) },
                            onAudioManual = { choice -> vm.setManualAudioChoice(choice) },
                            manualAudioHint = vm.manualAudioHint,
                            onAudioState = { state, _ -> vm.onAudioState(state) },
                            onEpisode = { id -> vm.playEpisode(id) },
                            onFail = { resumeAt -> vm.onPlayerFailed(resumeAt) },
                            profile = vm.user?.name,
                            onDownload = { id -> vm.downloadEpisode(id) },
                            episodeProgress = { id ->
                                val e = vm.episodeEntry(id)
                                when {
                                    e == null -> 0f
                                    e.done -> 1f
                                    e.dur > 0L -> (e.pos.toFloat() / e.dur).coerceIn(0f, 1f)
                                    else -> 0f
                                }
                            },
                            episodeSeasonName = { s, eps -> vm.seasonNameOf(eps, s) },
                            episodeOverview = { v -> vm.episodeOverview(v) },
                            episodeTitle = { v -> vm.curEpisodeTitle(v) },
                            translate = { vm.title(it) },
                            closing = playing == null,
                        )
                    }
                }
                // Enquanto a fonte ainda é resolvida, tela preta com spinner; ele
                // some em fade quando a reprodução assume a tela.
                if (spinnerAlpha > 0.001f) {
                    Box(
                        Modifier.fillMaxSize().background(Color.Black)
                            .graphicsLayer { alpha = spinnerAlpha },
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = Gold, modifier = Modifier.size(44.dp))
                    }
                }
            }
        }

        // Spinner antigo: fica só para failover/link externo; a abertura do
        // player pelo "Assistir" já tem a própria tela preta com spinner.
        AnimatedVisibility(visible = vm.preparing && !vm.playerOpening, enter = fadeIn(tween(200)), exit = fadeOut(tween(200))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Gold)
            }
        }
    }
}

/**
 * Folha "Perfil": com a animação de troca em curso o preto já cobre a tela, então a
 * folha some na hora (sem deslizar por baixo do avatar).
 */
@Composable
private fun ProfileSheetHost(vm: AppViewModel, onDismiss: () -> Unit) {
    val intro = LocalProfileIntro.current
    AnimatedVisibility(
        visible = vm.showProfileSheet,
        modifier = if (BuildConfig.TV) Modifier.tvFocusGate(!vm.showProfileSheet) else Modifier,
        enter = if (vm.profileSheetInstant) EnterTransition.None
        else fadeIn(tween(Motion.FadeInMs)) + slideInVertically(tween(Motion.EnterMs, easing = Motion.Push)) { it },
        exit = if (intro.active) ExitTransition.None
        else fadeOut(tween(Motion.FadeInMs)) + slideOutVertically(tween(Motion.ExitMs, easing = Motion.Pop)) { it },
    ) {
        ProfileSheet(vm, onDismiss)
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
    LaunchedEffect(msg) {
        if (msg != null) {
            last = msg
            // Mensagens longas ficam mais tempo na tela.
            kotlinx.coroutines.delay((1800L + msg.length * 55L).coerceAtMost(8000L))
            vm.clearToast()
        }
    }
    AnimatedVisibility(
        visible = msg != null,
        enter = fadeIn(tween(Motion.FadeInMs, easing = Motion.Decel)) + slideInVertically(tween(Motion.EnterMs, easing = Motion.Push)) { it / 2 },
        exit = fadeOut(tween(Motion.FadeOutMs)) + slideOutVertically(tween(Motion.ExitMs, easing = Motion.Pop)) { it / 2 },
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
    // Paleta original da barra inferior (referência): carvão liso #2D2D2D,
    // pílula da aba ativa #383838, item inativo #999999 e ativo branco puro.
    val shape = RoundedCornerShape(32.dp)
    Box(
        modifier
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .height(62.dp)
            .clip(shape)
            .background(Color(0xFF2D2D2D)),
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavItem(vm, 0, "Início", "home")
            NavItem(vm, 1, "Clipes", "clips")
            NavItem(vm, 2, "Buscar", "search")
            NavItem(vm, 3, "Minha Netcine", "profile")
        }
    }
}

@Composable
private fun RowScope.NavItem(vm: AppViewModel, index: Int, label: String, icon: String) {
    val selected = vm.tab == index
    val sel = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(Motion.ExitMs + 20, easing = Motion.Decel),
        label = "nav",
    )
    // A pílula da aba ativa e o alpha dos ícones/textos são lidos só no desenho
    // (drawBehind/graphicsLayer): o item não recompõe a cada quadro da animação.
    Box(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .clip(RoundedCornerShape(26.dp))
            .drawBehind {
                val s = sel.value
                if (s > 0.001f) {
                    drawRoundRect(
                        color = Color(0xFF383838).copy(alpha = s),
                        cornerRadius = CornerRadius(size.height / 2f),
                    )
                }
            }
            .clickable { vm.selectTab(index) },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                Modifier.graphicsLayer {
                    val sc = 0.97f + 0.05f * sel.value
                    scaleX = sc
                    scaleY = sc
                },
                contentAlignment = Alignment.Center,
            ) {
                if (index == 3) {
                    // O avatar real da barra informa onde o avatar da animação de
                    // perfil deve pousar (coordenadas reais, sem fórmula fixa).
                    val intro = LocalProfileIntro.current
                    DisposableEffect(intro) { onDispose { intro.clearDestination() } }
                    ProfileAvatar(
                        vm, 27.dp,
                        modifier = Modifier.onGloballyPositioned { intro.noteDestination(it.boundsInRoot()) },
                    )
                } else {
                    Box(Modifier.graphicsLayer { alpha = 0.52f + 0.48f * sel.value }) {
                        LIcon(icon, Color.White, 25.dp, stroke = 2.0f)
                    }
                }
            }
            Text(
                label,
                color = Color.White,
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                modifier = Modifier
                    .padding(top = 3.dp)
                    .graphicsLayer { alpha = 0.52f + 0.48f * sel.value },
            )
        }
    }
}
