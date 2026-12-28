package com.lumen.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.AvatarHistoryItem
import com.lumen.app.PinResult
import com.lumen.app.ProfilePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val CardDark = Color(0xFF1A1A1A)
private val SubText = Color(0xFFB3B3B3)
private val SwitchBlue = Color(0xFF0072EB)

private class Opt(val key: String, val label: String)

private val AUDIO_OPTS = listOf(Opt("pt", "Português"), Opt("en", "English"), Opt("es", "Español"))
private val SUB_OPTS = listOf(Opt("pt", "Português"), Opt("en", "English"), Opt("es", "Español"), Opt("off", "Desativadas"))
private val SIZE_OPTS = listOf(Opt("small", "Pequeno"), Opt("medium", "Médio"), Opt("large", "Grande"))
private val STYLE_OPTS = listOf(
    Opt("default", "Padrão (branco com contorno)"),
    Opt("box", "Texto branco com fundo preto"),
    Opt("yellow", "Amarelo com contorno"),
)
private val PARENTAL_OPTS = listOf(
    Opt("free", "Sem restrições"),
    Opt("10", "10 anos"),
    Opt("12", "12 anos"),
    Opt("14", "14 anos"),
    Opt("16", "16 anos"),
    Opt("18", "18 anos"),
)
private val DISPLAY_OPTS = listOf(Opt("pt", "Português"), Opt("en", "English"), Opt("es", "Español"))

/**
 * Tela "Editar perfil": avatar (ícones prontos ou foto da galeria), nome, bloqueio com PIN e
 * ajustes de reprodução deste perfil. Tudo o que aparece aqui funciona de verdade.
 */
@Composable
fun EditProfileScreen(
    vm: AppViewModel,
    profileName: String,
    create: Boolean = false,
    onCreated: (String) -> Unit = {},
    pin: String? = null,
    guardianPin: String? = null,
    onBack: () -> Unit,
) {
    // Todo o estado da tela pertence ao perfil aberto: trocar de perfil não reaproveita
    // nome/PIN/ajustes do perfil anterior.
    key(profileName, create) {
        EditProfileScreenContent(vm, profileName, create, onCreated, pin, onBack, guardianPin)
    }
}

@Composable
private fun EditProfileScreenContent(
    vm: AppViewModel,
    profileName: String,
    create: Boolean,
    onCreated: (String) -> Unit,
    pin: String?,
    onBack: () -> Unit,
    guardianPin: String? = null,
) {
    val name = profileName
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var authPin by remember { mutableStateOf(pin) }
    var page by remember { mutableStateOf("main") }
    var nameInput by remember { mutableStateOf(if (create) "" else name) }

    var autoNext by remember { mutableStateOf(if (create) true else ProfilePrefs.autoNext(name)) }
    var autoPreview by remember { mutableStateOf(if (create) true else ProfilePrefs.autoPreview(name)) }
    var audio by remember { mutableStateOf(if (create) "pt" else ProfilePrefs.audioLang(name)) }
    var sub by remember { mutableStateOf(if (create) "pt" else ProfilePrefs.subLang(name)) }
    var subSize by remember { mutableStateOf(if (create) "medium" else ProfilePrefs.subSize(name)) }
    var subStyle by remember { mutableStateOf(if (create) "default" else ProfilePrefs.subStyle(name)) }
    var gameIdInput by remember { mutableStateOf(if (create) "" else ProfilePrefs.gameId(name)) }
    var parental by remember { mutableStateOf(if (create) "free" else ProfilePrefs.parental(name)) }
    var displayLang by remember { mutableStateOf(if (create) "pt" else ProfilePrefs.displayLang(name)) }
    val shownGameId = gameIdInput.ifBlank {
        if (create) ProfilePrefs.defaultGameId(ProfilePrefs.normalizeName(nameInput).ifBlank { "Perfil" })
        else ProfilePrefs.defaultGameId(name)
    }
    var hasPin by remember { mutableStateOf(if (create) false else ProfilePrefs.hasPin(name)) }
    // Digital: só existe como atalho do PIN, nunca sem ele. O sensor é consultado
    // uma vez; sem sensor utilizável a opção simplesmente não aparece.
    val bioAvailable = remember(ctx) { biometricAvailable(ctx) }
    var bioOn by remember { mutableStateOf(if (create) false else ProfilePrefs.biometricEnabled(name)) }
    var offerBio by remember { mutableStateOf(false) }
    // Modo criar: avatar escolhido localmente até salvar.
    var pendingAvatar by remember { mutableStateOf("p" + kotlin.random.Random.nextInt(AVATAR_PRESETS.size)) }
    var pendingPhotoUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var pendingHistory by remember { mutableStateOf<AvatarHistoryItem?>(null) }

    var dlg by remember { mutableStateOf<String?>(null) } // "gameid", "parental", "display", "lang", "subs", "delete"
    var pinInput by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf(false) }
    var pinErrorMsg by remember { mutableStateOf<String?>(null) }
    var pinStep by remember { mutableStateOf("intro") } // intro, manage, new, confirm, verify_change, verify_remove
    var firstPin by remember { mutableStateOf("") }

    fun save() {
        val n = ProfilePrefs.normalizeName(nameInput)
        if (create) {
            if (n.isEmpty()) { vm.toast("Digite um nome para o perfil."); return }
            if (!vm.createProfile(n, guardianPin)) return
            // salva ajustes do novo perfil
            ProfilePrefs.setAutoNext(n, autoNext)
            ProfilePrefs.setAutoPreview(n, autoPreview)
            ProfilePrefs.setAudioLang(n, audio)
            ProfilePrefs.setSubLang(n, sub)
            ProfilePrefs.setSubSize(n, subSize)
            ProfilePrefs.setSubStyle(n, subStyle)
            ProfilePrefs.setGameId(n, gameIdInput.ifBlank { ProfilePrefs.defaultGameId(n) })
            ProfilePrefs.setParental(n, parental)
            vm.refreshParental()
            ProfilePrefs.setDisplayLang(n, displayLang)
            val uri = pendingPhotoUri
            if (uri != null) {
                scope.launch {
                    val saved = withContext(Dispatchers.IO) { ProfilePrefs.savePhoto(ctx, n, uri) }
                    if (saved) {
                        ProfilePrefs.recordAvatarHistory(n, AvatarHistoryItem("photo", "Galeria"))
                    } else {
                        ProfilePrefs.setAvatar(n, pendingAvatar)
                        ProfilePrefs.recordAvatarHistory(n, pendingHistory ?: AvatarHistoryItem(pendingAvatar, "Clássico"))
                    }
                    onCreated(n)
                    onBack()
                }
            } else {
                ProfilePrefs.setAvatar(n, pendingAvatar)
                ProfilePrefs.recordAvatarHistory(n, pendingHistory ?: AvatarHistoryItem(pendingAvatar, "Clássico"))
                onCreated(n)
                onBack()
            }
            return
        }
        if (n.isNotEmpty() && n != name) {
            if (vm.renameProfile(name, n, authPin)) onBack()
        } else {
            onBack()
        }
    }

    // Voltar/cancelar no criar descarta; no editar, o nome digitado é salvo
    // automaticamente ao sair (os demais ajustes já são salvos na hora).
    fun cancel() = onBack()

    fun finishEdit() {
        val n = ProfilePrefs.normalizeName(nameInput)
        if (n.isNotEmpty() && n != name) {
            // Ao voltar, tenta salvar o nome; se for inválido/repetido/PIN recusado, sai sem
            // renomear em vez de prender o botão Voltar (o Salvar explícito continua exigindo sucesso).
            vm.renameProfile(name, n, authPin)
        }
        onBack()
    }

    fun pinHome() = if (hasPin) "manage" else "intro"
    fun setPinError(msg: String? = null) {
        pinError = true; pinErrorMsg = msg; pinInput = ""
    }
    fun onPinDigits(d: String) {
        pinInput = d
        pinError = false; pinErrorMsg = null
        if (d.length < 4) return
        when (pinStep) {
            "new" -> { firstPin = d; pinInput = ""; pinStep = "confirm" }
            "confirm" -> if (d == firstPin) {
                ProfilePrefs.setPin(name, d); hasPin = true; authPin = d
                bioOn = ProfilePrefs.biometricEnabled(name)
                vm.toast("Bloqueio de perfil criado.")
                pinInput = ""; page = "main"
                // Ao criar/ativar o PIN numérico num aparelho com sensor, oferece a digital.
                if (bioAvailable && !bioOn) offerBio = true
            } else { pinError = true; pinErrorMsg = null; pinInput = "" }
            "verify_change" -> when (val r = vm.verifyProfilePin(name, d)) {
                is PinResult.Ok -> { pinInput = ""; pinStep = "new" }
                is PinResult.Locked -> setPinError(vm.pinLockedText(r.remainingMs))
                is PinResult.Wrong -> setPinError()
            }
            "verify_remove" -> when (val r = vm.verifyProfilePin(name, d)) {
                is PinResult.Ok -> {
                    ProfilePrefs.setPin(name, null); hasPin = false; authPin = null; bioOn = false
                    vm.toast("Bloqueio de perfil removido.")
                    pinInput = ""; page = "main"
                }
                is PinResult.Locked -> setPinError(vm.pinLockedText(r.remainingMs))
                is PinResult.Wrong -> setPinError()
            }
        }
    }

    BackHandler {
        when {
            page == "pin" && pinStep != "intro" && pinStep != "manage" -> { pinInput = ""; pinError = false; pinStep = pinHome() }
            page == "pin" || page == "avatar" -> page = "main"
            else -> if (create) cancel() else finishEdit()
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            if (create) {
                pendingPhotoUri = uri
                pendingHistory = AvatarHistoryItem("photo", "Galeria")
                page = "main"
            } else scope.launch {
                val ok = withContext(Dispatchers.IO) { ProfilePrefs.savePhoto(ctx, name, uri) }
                if (ok) {
                    ProfilePrefs.recordAvatarHistory(name, AvatarHistoryItem("photo", "Galeria"))
                    page = "main"
                } else vm.toast("Não consegui usar essa foto.")
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .then(if (com.lumen.app.BuildConfig.TV) Modifier.focusProperties { canFocus = false } else Modifier)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        if (page == "pin") {
            PinPage(
                step = pinStep,
                value = pinInput,
                error = pinError,
                errorMessage = pinErrorMsg,
                onBack = {
                    if (pinStep != "intro" && pinStep != "manage") { pinInput = ""; pinError = false; pinErrorMsg = null; pinStep = pinHome() } else page = "main"
                },
                onStart = {
                    pinInput = ""; pinError = false; pinStep = "new"
                    // PIN novo nasce sem digital; a oferta aparece depois de confirmar.
                    bioOn = false
                    ProfilePrefs.setBiometric(name, false)
                },
                onChange = { pinInput = ""; pinError = false; pinStep = "verify_change" },
                onRemove = { pinInput = ""; pinError = false; pinStep = "verify_remove" },
                onDigits = ::onPinDigits,
                biometricAvailable = bioAvailable,
                biometricOn = bioOn,
                onToggleBiometric = {
                    val next = !bioOn
                    if (ProfilePrefs.setBiometric(name, next)) {
                        bioOn = next
                        vm.toast(if (next) "Entrada por digital ativada." else "Entrada por digital desativada.")
                    }
                },
            )
        } else if (page == "avatar") {
            val hasPendingPhoto = create && pendingPhotoUri != null
            val currentSpec = if (create) (if (hasPendingPhoto) "photo" else pendingAvatar) else ProfilePrefs.avatar(name)
            val history = remember(name, page, ProfilePrefs.version) {
                if (create) emptyList() else ProfilePrefs.avatarHistory(name)
            }
            val photoModel: Any? = if (create) pendingPhotoUri else ProfilePrefs.photoFile(name)
            IconPickerScreen(
                vm = vm,
                profileName = name,
                create = create,
                currentSpec = currentSpec,
                history = history,
                photoModel = photoModel,
                onPicked = { item ->
                    if (create) {
                        pendingAvatar = item.spec
                        pendingPhotoUri = null
                        pendingHistory = item
                    } else {
                        ProfilePrefs.setAvatar(name, item.spec)
                        ProfilePrefs.recordAvatarHistory(name, item)
                    }
                    page = "main"
                },
                onGallery = { pick.launch("image/*") },
                onBack = { page = "main" },
            )
        } else if (com.lumen.app.BuildConfig.TV) {
            // Televisão: formulário no estilo da Netflix de TV, tudo na tela de uma vez.
            TvProfileForm(
                create = create,
                name = nameInput,
                onName = { nameInput = it },
                avatar = {
                    if (create) {
                        val uri = pendingPhotoUri
                        if (uri != null) {
                            coil.compose.AsyncImage(
                                model = uri, contentDescription = "Foto do perfil",
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            AvatarSpecArt(
                                spec = pendingAvatar,
                                size = 84.dp,
                                corner = 0.02f,
                                seed = nameInput.ifBlank { name },
                            )
                        }
                    } else {
                        ProfileAvatar(name, 104.dp, corner = 0.02f)
                    }
                },
                onAvatar = { page = "avatar" },
                audioOpts = AUDIO_OPTS.map { it.key to it.label },
                audio = audio,
                onAudio = { audio = it; if (!create) ProfilePrefs.setAudioLang(name, it) },
                subOpts = SUB_OPTS.map { it.key to it.label },
                sub = sub,
                onSub = { sub = it; if (!create) ProfilePrefs.setSubLang(name, it) },
                autoNext = autoNext,
                onAutoNext = { autoNext = it; if (!create) ProfilePrefs.setAutoNext(name, it) },
                autoPreview = autoPreview,
                onAutoPreview = { autoPreview = it; if (!create) ProfilePrefs.setAutoPreview(name, it) },
                hasPin = hasPin,
                onPin = { pinInput = ""; pinError = false; pinStep = if (hasPin) "manage" else "intro"; page = "pin" },
                onSubStyle = { dlg = "subs" },
                canDelete = !create && vm.profiles.size > 1,
                onDelete = { dlg = "delete" },
                onSave = { save() },
                onCancel = { cancel() },
            )
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
                TopBar(
                    if (create) "Adicionar perfil" else "Editar perfil",
                    onSave = if (create) { { save() } } else null,
                    onBack = { if (create) cancel() else finishEdit() },
                )
                Spacer(Modifier.height(10.dp))
                Box(Modifier.align(Alignment.CenterHorizontally).size(118.dp).clickable { page = "avatar" }) {
                    if (create) {
                        val uri = pendingPhotoUri
                        if (uri != null) {
                            coil.compose.AsyncImage(
                                model = uri,
                                contentDescription = "Foto do perfil",
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape((118.dp.value * 0.07f).dp)),
                            )
                        } else {
                            AvatarSpecArt(
                                spec = pendingAvatar,
                                size = 118.dp,
                                corner = 0.07f,
                                seed = nameInput.ifBlank { name },
                            )
                        }
                    } else {
                        ProfileAvatar(name, 118.dp, corner = 0.07f)
                    }
                    Box(
                        Modifier.align(Alignment.BottomEnd).offset(x = 5.dp, y = 5.dp).size(29.dp)
                            .clip(RoundedCornerShape(6.dp)).background(Color.White),
                        contentAlignment = Alignment.Center,
                    ) { LIcon("edit", Color.Black, 18.dp) }
                }
                Spacer(Modifier.height(24.dp))
                Box(
                    Modifier.align(Alignment.CenterHorizontally).fillMaxWidth(0.68f).height(58.dp)
                        .clip(RoundedCornerShape(4.dp)).background(Color(0xFF1A1A1A)),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    BasicTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it.take(20) },
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 20.sp),
                        cursorBrush = SolidColor(Color.White),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp),
                    )
                }
                Spacer(Modifier.height(22.dp))

                SettingRow("gamepad", "Game ID", shownGameId) { dlg = "gameid" }
                SettingRow(
                    "shield", "Controle parental",
                    PARENTAL_OPTS.firstOrNull { it.key == parental }?.label ?: "Sem restrições",
                ) { dlg = "parental" }
                if (!create) {
                    SettingRow(
                        "lock", "Bloqueio de perfil",
                        if (hasPin) "Este perfil pede um PIN de 4 dígitos para entrar"
                        else "Adicione um PIN de 4 dígitos a este perfil",
                    ) {
                        pinInput = ""; pinError = false; pinStep = if (hasPin) "manage" else "intro"; page = "pin"
                    }
                }
                SettingRow(
                    "translate", "Idioma de exibição",
                    "Altere o idioma do texto que você vê na Netcine em todos os aparelhos.",
                ) { dlg = "display" }
                SettingRow(
                    "audioSubs", "Idiomas de áudio e legendas",
                    "Escolha seus idiomas preferidos para assistir a séries e filmes.",
                ) { dlg = "lang" }
                SettingRow(
                    "subsDisplay", "Exibição das legendas",
                    "Altere a forma como as legendas aparecem em celulares e tablets.",
                ) { dlg = "subs" }
                SwitchRow("autoNext", "Reprodução automática do próximo episódio", autoNext) {
                    autoNext = it
                    if (!create) ProfilePrefs.setAutoNext(name, it)
                }
                SwitchRow("autoPreview", "Reprodução automática das prévias", autoPreview) {
                    autoPreview = it
                    if (!create) ProfilePrefs.setAutoPreview(name, it)
                }
                if (!create && vm.profiles.size > 1) {
                    Text(
                        "Excluir perfil",
                        color = Color(0xFFFF6B6B),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 14.dp).clickable { dlg = "delete" }.padding(vertical = 14.dp),
                    )
                }
            }
        }
    }

    // ---- diálogos
    when (dlg) {
        "gameid" -> GameIdDialog(
            value = shownGameId,
            onCancel = { dlg = null },
            onConfirm = { v ->
                gameIdInput = ProfilePrefs.normalizeGameId(v)
                if (!create) ProfilePrefs.setGameId(name, gameIdInput)
                dlg = null
            },
        )
        "parental" -> PickDialog(
            "Controle parental",
            listOf(Triple("Classificação indicativa", PARENTAL_OPTS, parental)),
            onPick = { _, k ->
                parental = k
                if (!create) {
                    ProfilePrefs.setParental(name, k)
                    vm.refreshParental()
                }
            },
            onClose = { dlg = null },
        )
        "display" -> PickDialog(
            "Idioma de exibição",
            listOf(Triple("Idioma", DISPLAY_OPTS, displayLang)),
            onPick = { _, k ->
                displayLang = k
                if (!create) ProfilePrefs.setDisplayLang(name, k)
            },
            onClose = { dlg = null },
        )
        "lang" -> PickDialog(
            "Idiomas de áudio e legendas",
            listOf(Triple("Áudio", AUDIO_OPTS, audio), Triple("Legendas", SUB_OPTS, sub)),
            onPick = { g, k ->
                if (g == 0) {
                    audio = k
                    if (!create) ProfilePrefs.setAudioLang(name, k)
                } else {
                    sub = k
                    if (!create) ProfilePrefs.setSubLang(name, k)
                }
            },
            onClose = { dlg = null },
        )
        "subs" -> PickDialog(
            "Exibição das legendas",
            listOf(Triple("Tamanho", SIZE_OPTS, subSize), Triple("Estilo", STYLE_OPTS, subStyle)),
            onPick = { g, k ->
                if (g == 0) {
                    subSize = k
                    if (!create) ProfilePrefs.setSubSize(name, k)
                } else {
                    subStyle = k
                    if (!create) ProfilePrefs.setSubStyle(name, k)
                }
            },
            onClose = { dlg = null },
        )
        "delete" -> {
            val deleteFocus = remember { FocusRequester() }
            if (com.lumen.app.BuildConfig.TV) {
                LaunchedEffect(Unit) {
                    delay(150)
                    runCatching { deleteFocus.requestFocus() }
                }
            }
            AlertDialog(
                onDismissRequest = { dlg = null },
                containerColor = Color(0xFF2B2B2B),
                titleContentColor = Color.White,
                textContentColor = SubText,
                title = { Text("Excluir perfil?", fontWeight = FontWeight.Bold) },
                text = { Text("O histórico, a lista e as notas de $name serão apagados deste aparelho.") },
                confirmButton = {
                    TextButton(modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)), onClick = { dlg = null; if (vm.deleteProfile(name, authPin)) onBack() }) {
                        Text("Excluir", color = Color(0xFFFF6B6B), fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(
                        modifier = Modifier
                            .then(if (com.lumen.app.BuildConfig.TV) Modifier.focusRequester(deleteFocus) else Modifier)
                            .tvFocusRing(RoundedCornerShape(8.dp)),
                        onClick = { dlg = null },
                    ) { Text("Cancelar", color = Color.White) }
                },
            )
        }
    }

    // Depois de criar/ativar o PIN num aparelho com sensor, oferece a digital
    // (opcional). O PIN já está salvo; qualquer escolha aqui não desfaz o bloqueio.
    if (offerBio) {
        val offerFocus = remember { FocusRequester() }
        if (com.lumen.app.BuildConfig.TV) {
            LaunchedEffect(Unit) {
                delay(140)
                runCatching { offerFocus.requestFocus() }
            }
        }
        AlertDialog(
            onDismissRequest = { offerBio = false },
            containerColor = Color(0xFF2B2B2B),
            titleContentColor = Color.White,
            textContentColor = Color(0xFFCFCFCF),
            title = { Text("Usar impressão digital?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Além do PIN, você pode entrar em $name usando a digital cadastrada neste aparelho. O PIN continua valendo como alternativa.",
                    color = Color(0xFFCFCFCF), fontSize = 14.sp, lineHeight = 20.sp,
                )
            },
            confirmButton = {
                TextButton(
                    modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
                    onClick = {
                        if (ProfilePrefs.setBiometric(name, true)) bioOn = true
                        offerBio = false
                    },
                ) { Text("Ativar", color = Gold, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(
                    modifier = Modifier
                        .then(if (com.lumen.app.BuildConfig.TV) Modifier.focusRequester(offerFocus) else Modifier)
                        .tvFocusRing(RoundedCornerShape(8.dp)),
                    onClick = { offerBio = false },
                ) { Text("Agora não", color = Color.White) }
            },
        )
    }
}

@Composable
private fun TopBar(title: String, onSave: (() -> Unit)? = null, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 10.dp, top = 10.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(24.dp)).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
            LIcon("back", Color.White, 26.dp)
        }
        Text(
            title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, modifier = Modifier.weight(1f).padding(start = 10.dp, end = 8.dp),
        )
        if (onSave != null) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(Gold)
                    .clickable(onClick = onSave).padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LIcon("check", Color.White, 18.dp, stroke = 2.6f)
                Spacer(Modifier.width(6.dp))
                Text("Salvar", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
    }
}

@Composable
private fun SettingRow(icon: String, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 17.dp).padding(bottom = 9.dp)
            .clip(RoundedCornerShape(12.dp)).background(CardDark).clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) { LIcon(icon, Color.White, 26.dp, stroke = 1.6f) }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, lineHeight = 24.sp)
            Text(subtitle, color = SubText, fontSize = 15.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 3.dp))
        }
        LIcon("chev", Color.White, 22.dp, rotate = -90f)
    }
}

@Composable
private fun SwitchRow(icon: String, title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 17.dp).padding(bottom = 9.dp)
            .clip(RoundedCornerShape(12.dp)).background(CardDark).clickable { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) { LIcon(icon, Color.White, 26.dp, stroke = 1.6f) }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, lineHeight = 24.sp)
            Text("Em todos os aparelhos", color = SubText, fontSize = 15.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 2.dp))
        }
        Box(Modifier.width(if (com.lumen.app.BuildConfig.TV) 52.dp else 46.dp), contentAlignment = Alignment.Center) {
            Switch(
                checked = checked,
                onCheckedChange = onChange,
                modifier = Modifier
                    .then(if (com.lumen.app.BuildConfig.TV) Modifier.focusProperties { canFocus = false } else Modifier.scale(0.82f)),
                colors = SwitchDefaults.colors(
                    checkedTrackColor = SwitchBlue, checkedThumbColor = Color(0xFFE1E1E1),
                    checkedBorderColor = Color.Transparent,
                    uncheckedTrackColor = Color(0xFF3A3A3A), uncheckedThumbColor = Color(0xFF9A9AA5),
                    uncheckedBorderColor = Color.Transparent,
                ),
            )
        }
    }
}

@Composable
private fun GameIdDialog(value: String, onCancel: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    val fieldFocus = remember { FocusRequester() }
    if (com.lumen.app.BuildConfig.TV) {
        LaunchedEffect(Unit) {
            delay(150)
            runCatching { fieldFocus.requestFocus() }
        }
    }
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = Color(0xFF2B2B2B),
        titleContentColor = Color.White,
        textContentColor = SubText,
        title = { Text("Game ID", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(
                    "Seu Game ID aparece para outras pessoas. Use letras, números e _ (até 20).",
                    color = SubText, fontSize = 14.sp, lineHeight = 19.sp,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = ProfilePrefs.normalizeGameId(it) },
                    singleLine = true,
                    label = { Text("Game ID") },
                    modifier = Modifier.padding(top = 10.dp).focusRequester(fieldFocus),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = if (com.lumen.app.BuildConfig.TV) Color.White else Gold,
                        unfocusedBorderColor = SubText,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        cursorColor = Gold,
                    ),
                )
            }
        },
        confirmButton = {
            TextButton(modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)), onClick = { onConfirm(text) }) {
                Text("Salvar", color = Gold, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)), onClick = onCancel) {
                Text("Cancelar", color = Color.White)
            }
        },
    )
}

@Composable
private fun PickDialog(
    title: String,
    groups: List<Triple<String, List<Opt>, String>>,
    onPick: (Int, String) -> Unit,
    onClose: () -> Unit,
) {
    val firstFocus = remember { FocusRequester() }
    if (com.lumen.app.BuildConfig.TV) {
        LaunchedEffect(Unit) {
            delay(150)
            runCatching { firstFocus.requestFocus() }
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Color(0xFF2B2B2B),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                groups.forEachIndexed { gi, (gt, opts, selected) ->
                    Text(gt, color = SubText, fontSize = 13.sp, modifier = Modifier.padding(top = if (gi == 0) 0.dp else 14.dp, bottom = 4.dp))
                    opts.forEach { o ->
                        val isFirst = gi == 0 && o === opts.firstOrNull()
                        Row(
                            Modifier.fillMaxWidth()
                                .then(if (com.lumen.app.BuildConfig.TV && isFirst) Modifier.focusRequester(firstFocus) else Modifier)
                                .clip(RoundedCornerShape(8.dp)).clickable { onPick(gi, o.key) }.padding(vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(o.label, color = Color.White, fontSize = 16.sp, modifier = Modifier.weight(1f))
                            if (o.key == selected) LIcon("check", Gold, 22.dp)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)), onClick = onClose) { Text("Pronto", color = Gold, fontWeight = FontWeight.Bold) } },
    )
}


/** Página "Bloqueio de perfil": apresentação com cadeado e, depois, a digitação do PIN de 4 dígitos. */
@Composable
private fun PinPage(
    step: String,
    value: String,
    error: Boolean,
    errorMessage: String? = null,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onChange: () -> Unit,
    onRemove: () -> Unit,
    onDigits: (String) -> Unit,
    biometricAvailable: Boolean = false,
    biometricOn: Boolean = false,
    onToggleBiometric: () -> Unit = {},
) {
    val entering = step != "intro" && step != "manage"
    val firstBtnFocus = remember { FocusRequester() }
    if (com.lumen.app.BuildConfig.TV) {
        LaunchedEffect(step) {
            if (!entering) {
                delay(80)
                runCatching { firstBtnFocus.requestFocus() }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopBar("Bloqueio de perfil", onBack = onBack)
        if (!entering) {
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(Modifier.size(124.dp).clip(CircleShape).background(Color(0xFF2A2A2A)), contentAlignment = Alignment.Center) {
                    LIcon("lock", Color.White, 54.dp, stroke = 1.6f)
                }
                Text(
                    if (step == "manage") "Este perfil está bloqueado" else "Crie um bloqueio de perfil",
                    color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                    lineHeight = 34.sp, modifier = Modifier.padding(top = 28.dp),
                )
                Text(
                    if (step == "manage") "Um PIN de 4 dígitos é pedido sempre que alguém tentar entrar neste perfil."
                    else "Torne este perfil privado adicionando um PIN de 4 dígitos que deverá ser inserido para acessá-lo.",
                    color = SubText, fontSize = 16.sp, lineHeight = 23.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 14.dp),
                )
                if (step == "manage" && biometricAvailable) {
                    Text(
                        if (biometricOn) "A digital cadastrada no aparelho também desbloqueia este perfil."
                        else "Você pode ativar a digital cadastrada no aparelho como atalho, mantendo o PIN.",
                        color = SubText, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (step == "manage") {
                    PinButton(
                        "Alterar PIN", true, onChange,
                        if (com.lumen.app.BuildConfig.TV) Modifier.focusRequester(firstBtnFocus) else Modifier,
                    )
                    if (biometricAvailable) {
                        PinButton(
                            if (biometricOn) "Desativar entrada por digital" else "Usar digital para entrar",
                            false,
                            onToggleBiometric,
                        )
                    }
                    PinButton("Remover bloqueio", false, onRemove)
                } else {
                    PinButton(
                        "Criar bloqueio de perfil", true, onStart,
                        if (com.lumen.app.BuildConfig.TV) Modifier.focusRequester(firstBtnFocus) else Modifier,
                    )
                }
            }
        } else {
            val focus = remember { FocusRequester() }
            LaunchedEffect(step) {
                if (com.lumen.app.BuildConfig.TV) delay(120)
                runCatching { focus.requestFocus() }
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp)
                    .then(if (com.lumen.app.BuildConfig.TV) Modifier.focusProperties { canFocus = false } else Modifier)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() }, indication = null,
                    ) { focus.requestFocus() },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    when (step) {
                        "new" -> "Crie um PIN"
                        "confirm" -> "Confirme o PIN"
                        else -> "Digite o PIN atual"
                    },
                    color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                )
                Text(
                    if (error) (errorMessage ?: if (step == "confirm") "Os PINs não são iguais. Tente de novo." else "PIN incorreto. Tente de novo.")
                    else "Use 4 dígitos.",
                    color = if (error) Color(0xFFFF6B6B) else SubText, fontSize = 15.sp, modifier = Modifier.padding(top = 10.dp),
                )
                Row(Modifier.padding(top = 34.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    repeat(4) { i ->
                        Box(
                            Modifier.size(20.dp).clip(CircleShape)
                                .background(if (i < value.length) Color.White else Color.Transparent)
                                .border(2.dp, if (error) Color(0xFFFF6B6B) else Color.White.copy(alpha = 0.7f), CircleShape),
                        )
                    }
                }
                BasicTextField(
                    value = value,
                    onValueChange = { onDigits(it.filter(Char::isDigit).take(4)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.size(1.dp).alpha(0f).focusRequester(focus),
                )
            }
        }
    }
}

@Composable
private fun PinButton(text: String, primary: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp))
            .background(if (primary) Color.White else Color(0xFF333333))
            .clickable(onClick = onClick).padding(vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (primary) Color.Black else Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}
