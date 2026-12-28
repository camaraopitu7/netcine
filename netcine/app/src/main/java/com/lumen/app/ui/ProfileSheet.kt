package com.lumen.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.BuildConfig
import com.lumen.app.ParentalPolicy
import com.lumen.app.ProfilePrefs
import kotlinx.coroutines.delay

private val SheetBg = Color(0xFF232323)
private val CardBg = Color(0xFF2D2D2D)
private val RowBg = Color(0xFF2D2D2D)
private val Handle = Color(0xFF7A7A7A)
private val GameIdGray = Color(0xFFBFBFBF)
private val CloseBg = Color(0xFF484848)

// Medidas da referência (folha "Perfil"): tudo em dp para bater com a captura.
private val CardCorner = 30.dp

private sealed interface ProfileDialog {
    data object New : ProfileDialog
    data class Rename(val name: String) : ProfileDialog
    data class Delete(val name: String) : ProfileDialog
}

private sealed interface ProfilePinNeed {
    val name: String
    data class Switch(override val name: String) : ProfilePinNeed
    data class OpenEdit(override val name: String) : ProfilePinNeed
    data class Rename(override val name: String, val value: String) : ProfilePinNeed
    data class Delete(override val name: String) : ProfilePinNeed
}

/** Folha "Perfil", aberta ao tocar no avatar/nome no topo da tela inicial. */
@Composable
fun ProfileSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val u = vm.user ?: return
    var manage by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<ProfileDialog?>(null) }
    var input by remember { mutableStateOf("") }
    var editName by remember { mutableStateOf<String?>(null) }
    var editPin by remember { mutableStateOf<String?>(null) }
    var shownEdit by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(editName) {
        if (editName == null) {
            shownEdit = null
            editPin = null
        } else {
            shownEdit = editName
        }
    }
    var createNew by remember { mutableStateOf(false) }
    var createPin by remember { mutableStateOf<String?>(null) }
    var guardianForCreate by remember { mutableStateOf(false) }
    // Mantém a tela de criar perfil montada durante a animação de saída.
    var shownCreate by remember { mutableStateOf(false) }
    LaunchedEffect(createNew) { if (createNew) shownCreate = true }
    var pinNeed by remember { mutableStateOf<ProfilePinNeed?>(null) }
    var dialogPin by remember { mutableStateOf<String?>(null) }

    // Entrada/troca animada compartilhada: um único voo de avatar para todas as telas.
    val intro = LocalProfileIntro.current
    var switching by remember { mutableStateOf<String?>(null) }
    // Posição real de cada avatar na folha: o voo parte exatamente de onde ele está.
    val avatarBounds = remember { mutableMapOf<String, Rect>() }
    fun enterWithAnimation(name: String, enter: () -> Boolean) {
        if (switching != null) return
        switching = name
        intro.play(
            name = name,
            start = avatarBounds[name]?.toProfileStart(),
            enter = enter,
            onDone = { switching = null },
            onCancelled = { switching = null },
        )
    }

    // Troca com digital: o prompt nativo adapta-se ao sensor do aparelho; erro,
    // cancelamento ou "Usar PIN" caem no diálogo de PIN de sempre.
    val unlock = rememberBiometricUnlock(
        onSuccess = { name -> enterWithAnimation(name) { vm.switchProfileWithBiometric(name) } },
        onFallback = { name -> pinNeed = ProfilePinNeed.Switch(name) },
    )

    fun beginCreate() {
        if (!vm.profilesLoaded) { vm.toast("Carregando perfis..."); return }
        createPin = null
        when (vm.createGuard()) {
            ParentalPolicy.CreateGuard.Open -> { createPin = null; createNew = true }
            ParentalPolicy.CreateGuard.BlockedNoGuardian -> vm.toast(NEED_GUARDIAN_PIN_MSG)
            ParentalPolicy.CreateGuard.RequireGuardianPin -> guardianForCreate = true
        }
    }
    fun openEdit(name: String) {
        if (vm.profileNeedsPin(name)) pinNeed = ProfilePinNeed.OpenEdit(name)
        else {
            editPin = null
            editName = name
        }
    }
    fun requestSwitch(name: String) {
        when {
            !vm.profileNeedsPin(name) -> enterWithAnimation(name) { vm.switchProfile(name) }
            vm.profileCanUseBiometric(name) -> unlock(name)
            else -> pinNeed = ProfilePinNeed.Switch(name)
        }
    }
    fun requestRename(name: String, value: String) {
        input = value
        if (vm.profileNeedsPin(name)) pinNeed = ProfilePinNeed.Rename(name, value)
        else {
            dialogPin = null
            dialog = ProfileDialog.Rename(name)
        }
    }
    fun requestDelete(name: String) {
        if (vm.profileNeedsPin(name)) pinNeed = ProfilePinNeed.Delete(name)
        else {
            dialogPin = null
            dialog = ProfileDialog.Delete(name)
        }
    }
    val firstFocus = remember { FocusRequester() }
    if (BuildConfig.TV) {
        // Abre com o botão de fechar em foco e volta para ele ao fechar diálogos ou
        // as telas internas de editar/criar perfil.
        LaunchedEffect(dialog, createNew, editName, guardianForCreate) {
            if (dialog == null && editName == null && !createNew && !guardianForCreate) {
                delay(100)
                runCatching { firstFocus.requestFocus() }
            }
        }
    }

    BackHandler {
        if (manage) manage = false else onDismiss()
    }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.62f))
                .then(if (BuildConfig.TV) Modifier.focusProperties { canFocus = false } else Modifier)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.952f)
                .then(if (BuildConfig.TV) Modifier.tvFocusGate(editName != null || createNew || guardianForCreate || switching != null) else Modifier)
                .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                .background(SheetBg)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Box(Modifier.fillMaxWidth().padding(top = 28.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.width(31.dp).height(4.dp).clip(RoundedCornerShape(50)).background(Handle))
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(34.dp))
                Text(
                    "Perfil",
                    modifier = Modifier.weight(1f),
                    color = Color.White,
                    fontSize = 25.sp,
                    lineHeight = 30.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(CloseBg)
                        .focusRequester(firstFocus)
                        .clickable { if (manage) manage = false else onDismiss() },
                    contentAlignment = Alignment.Center,
                ) { LIcon("close", Color.White, 24.dp, stroke = 1.5f) }
            }
            Spacer(Modifier.height(8.dp))

            ProfileContent(
                vm = vm,
                manage = manage,
                switchingName = switching,
                onAvatarBounds = { name, rect -> avatarBounds[name] = rect },
                onCloseMenus = onDismiss,
                onManage = { manage = true },
                onAdd = { beginCreate() },
                onRename = { name -> requestRename(name, name) },
                onDelete = { name -> requestDelete(name) },
                onDone = { manage = false },
                onEdit = { requestRename(u.name, u.name) },
                onEditProfile = { name -> openEdit(name) },
                onSwitch = { name -> requestSwitch(name) },
            )
            Spacer(Modifier.height(28.dp))
        }

        // Criar perfil novo (tela cheia, igual editar perfil)
        AnimatedVisibility(
            visible = createNew,
            enter = slideInHorizontally(tween(Motion.EnterMs, easing = Motion.Push)) { it } + fadeIn(tween(260)),
            exit = slideOutHorizontally(tween(Motion.ExitMs, easing = Motion.Pop)) { it } + fadeOut(tween(220)),
        ) {
            if (shownCreate) {
                key("create", createPin) {
                    EditProfileScreen(
                        vm, profileName = "", onBack = { createNew = false; createPin = null },
                        create = true, onCreated = {}, guardianPin = createPin,
                    )
                }
            }
        }

        // Tela "Editar perfil" por cima da folha (lápis do perfil atual ou de qualquer perfil em "Gerenciar perfis")
        AnimatedVisibility(
            visible = editName != null,
            enter = slideInHorizontally(tween(Motion.EnterMs, easing = Motion.Push)) { it } + fadeIn(tween(260)),
            exit = slideOutHorizontally(tween(Motion.ExitMs, easing = Motion.Pop)) { it } + fadeOut(tween(220)),
        ) {
            shownEdit?.let { n ->
                key(n, editPin) {
                    EditProfileScreen(vm, n, pin = editPin) {
                        editName = null
                        shownEdit = null
                        editPin = null
                        manage = false
                    }
                }
            }
        }
    }

    ProfileDialogs(
        vm = vm,
        dialog = dialog,
        input = input,
        onInput = { input = it },
        onDismiss = { dialog = null; dialogPin = null; createPin = null },
        renamePin = dialogPin,
        deletePin = dialogPin,
        createPin = createPin,
    )

    pinNeed?.let { need ->
        ProfilePinDialog(
            vm = vm,
            name = need.name,
            onDismiss = { pinNeed = null },
            onOk = { pin ->
                pinNeed = null
                when (need) {
                    is ProfilePinNeed.Switch -> enterWithAnimation(need.name) { vm.switchProfile(need.name, pin) }
                    is ProfilePinNeed.OpenEdit -> {
                        editPin = pin
                        editName = need.name
                    }
                    is ProfilePinNeed.Rename -> {
                        dialogPin = pin
                        input = need.value
                        dialog = ProfileDialog.Rename(need.name)
                    }
                    is ProfilePinNeed.Delete -> {
                        dialogPin = pin
                        dialog = ProfileDialog.Delete(need.name)
                    }
                }
            },
        )
    }

    if (guardianForCreate) {
        GuardianPinDialog(
            vm = vm,
            onDismiss = { guardianForCreate = false },
            onOk = { pin ->
                guardianForCreate = false
                createPin = pin
                createNew = true
            },
        )
    }
}

/** Aba "Minha Netcine": o mesmo perfil da inspiração, ocupando a tela inteira. */
@Composable
fun ProfileTab(vm: AppViewModel) {
    val u = vm.user ?: return
    var manage by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<ProfileDialog?>(null) }
    var input by remember { mutableStateOf("") }
    var dialogPin by remember { mutableStateOf<String?>(null) }
    var pinNeed by remember { mutableStateOf<ProfilePinNeed?>(null) }
    var createPin by remember { mutableStateOf<String?>(null) }
    var guardianForCreate by remember { mutableStateOf(false) }

    // Entrada/troca animada compartilhada (mesmo voo de avatar do seletor e da folha).
    val intro = LocalProfileIntro.current
    var switching by remember { mutableStateOf<String?>(null) }
    val avatarBounds = remember { mutableMapOf<String, Rect>() }
    fun enterWithAnimation(name: String, enter: () -> Boolean) {
        if (switching != null) return
        switching = name
        intro.play(
            name = name,
            start = avatarBounds[name]?.toProfileStart(),
            enter = enter,
            onDone = { switching = null },
            onCancelled = { switching = null },
        )
    }

    val unlock = rememberBiometricUnlock(
        onSuccess = { name -> enterWithAnimation(name) { vm.switchProfileWithBiometric(name) } },
        onFallback = { name -> pinNeed = ProfilePinNeed.Switch(name) },
    )

    fun beginCreate() {
        if (!vm.profilesLoaded) { vm.toast("Carregando perfis..."); return }
        createPin = null
        when (vm.createGuard()) {
            ParentalPolicy.CreateGuard.Open -> { createPin = null; input = ""; dialog = ProfileDialog.New }
            ParentalPolicy.CreateGuard.BlockedNoGuardian -> vm.toast(NEED_GUARDIAN_PIN_MSG)
            ParentalPolicy.CreateGuard.RequireGuardianPin -> guardianForCreate = true
        }
    }
    fun requestSwitch(name: String) {
        when {
            !vm.profileNeedsPin(name) -> enterWithAnimation(name) { vm.switchProfile(name) }
            vm.profileCanUseBiometric(name) -> unlock(name)
            else -> pinNeed = ProfilePinNeed.Switch(name)
        }
    }
    fun requestRename(name: String, value: String) {
        input = value
        if (vm.profileNeedsPin(name)) pinNeed = ProfilePinNeed.Rename(name, value)
        else { dialogPin = null; dialog = ProfileDialog.Rename(name) }
    }
    fun requestDelete(name: String) {
        if (vm.profileNeedsPin(name)) pinNeed = ProfilePinNeed.Delete(name)
        else { dialogPin = null; dialog = ProfileDialog.Delete(name) }
    }

    BackHandler(enabled = manage) { manage = false }

    Column(
        Modifier.fillMaxSize().background(Color.Black).statusBarsPadding()
            .then(if (BuildConfig.TV) Modifier.tvFocusGate(switching != null) else Modifier)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (manage) "Gerenciar perfis" else "Minha Netcine",
                color = Color.White,
                fontSize = 28.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.weight(1f),
            )
            if (manage) {
                TextButton(modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)), onClick = { manage = false }) {
                    Text("Concluir", color = Gold, fontWeight = FontWeight.Bold)
                }
            }
        }
        ProfileContent(
            vm = vm,
            manage = manage,
            switchingName = switching,
            onAvatarBounds = { name, rect -> avatarBounds[name] = rect },
            onCloseMenus = {},
            onManage = { manage = true },
            onAdd = { beginCreate() },
            onRename = { name -> requestRename(name, name) },
            onDelete = { name -> requestDelete(name) },
            onDone = { manage = false },
            onEdit = { requestRename(u.name, u.name) },
            onSwitch = { name -> requestSwitch(name) },
        )
        Spacer(Modifier.height(120.dp))
    }

    ProfileDialogs(
        vm = vm,
        dialog = dialog,
        input = input,
        onInput = { input = it },
        onDismiss = { dialog = null; dialogPin = null; createPin = null },
        renamePin = dialogPin,
        deletePin = dialogPin,
        createPin = createPin,
    )

    pinNeed?.let { need ->
        ProfilePinDialog(
            vm = vm,
            name = need.name,
            onDismiss = { pinNeed = null },
            onOk = { pin ->
                pinNeed = null
                when (need) {
                    is ProfilePinNeed.Switch -> enterWithAnimation(need.name) { vm.switchProfile(need.name, pin) }
                    is ProfilePinNeed.Rename -> {
                        dialogPin = pin
                        input = need.value
                        dialog = ProfileDialog.Rename(need.name)
                    }
                    is ProfilePinNeed.Delete -> {
                        dialogPin = pin
                        dialog = ProfileDialog.Delete(need.name)
                    }
                    is ProfilePinNeed.OpenEdit -> {}
                }
            },
        )
    }

    if (guardianForCreate) {
        GuardianPinDialog(
            vm = vm,
            onDismiss = { guardianForCreate = false },
            onOk = { pin ->
                guardianForCreate = false
                createPin = pin
                input = ""
                dialog = ProfileDialog.New
            },
        )
    }
}

@Composable
private fun ProfileContent(
    vm: AppViewModel,
    manage: Boolean,
    switchingName: String? = null,
    onAvatarBounds: (String, Rect) -> Unit = { _, _ -> },
    onCloseMenus: () -> Unit,
    onManage: () -> Unit,
    onAdd: () -> Unit,
    onRename: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDone: () -> Unit,
    onEdit: () -> Unit,
    onSwitch: (String) -> Unit,
    onEditProfile: ((String) -> Unit)? = null,
) {
    val u = vm.user ?: return

    // O lápis do perfil atual abre a tela Editar perfil (e, se ela não estiver disponível, o nome).
    CurrentProfileCard(u.name, onEdit = { if (onEditProfile != null) onEditProfile(u.name) else onEdit() })

    val others = vm.profiles.filter { !it.equals(u.name, true) }
    val canAdd = manage && vm.profiles.size < 5
    val shownOthers = others.take(4)
    val itemCount = shownOthers.size + if (canAdd) 1 else 0
    if (itemCount > 0) {
        val centered = itemCount <= 2
        val avatarSize = if (itemCount > 4) 58.dp else 66.dp
        Row(
            Modifier.fillMaxWidth().padding(top = 24.dp, start = 13.dp, end = 13.dp),
            horizontalArrangement = if (centered) Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally) else Arrangement.spacedBy(2.dp),
        ) {
            shownOthers.forEach { name ->
                val itemMod = if (centered) Modifier.width(72.dp) else Modifier.weight(1f)
                Column(
                    itemMod.clickable {
                        if (manage && onEditProfile != null) onEditProfile(name) else onSwitch(name)
                    },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        ProfileAvatar(
                            name, avatarSize, corner = 0.24f,
                            modifier = Modifier
                                .onGloballyPositioned { onAvatarBounds(name, it.boundsInRoot()) }
                                // O avatar do overlay assume este ponto durante o voo.
                                .graphicsLayer { alpha = if (switchingName.equals(name, true)) 0f else 1f },
                        )
                        if (manage) {
                            val shape = RoundedCornerShape(avatarSize * 0.24f)
                            Box(
                                Modifier.size(avatarSize).clip(shape).background(Color.Black.copy(alpha = 0.66f))
                                    .border(1.5.dp, Color.White.copy(alpha = 0.38f), shape),
                                contentAlignment = Alignment.Center,
                            ) { LIcon("edit", Color.White, 26.dp, stroke = 2.2f) }
                        }
                    }
                    Text(
                        name,
                        color = Color.White,
                        fontSize = 16.sp,
                        lineHeight = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            if (canAdd) {
                val itemMod = if (centered) Modifier.width(72.dp) else Modifier.weight(1f)
                Column(itemMod.clickable(onClick = onAdd), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(avatarSize).clip(RoundedCornerShape(avatarSize * 0.24f)).background(Color.White.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) { LIcon("plus", Color.White, 30.dp) }
                    Text(
                        "Adicionar",
                        color = Color.White,
                        fontSize = 16.sp,
                        lineHeight = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            // mantém as colunas alinhadas quando há menos de 4 itens
            if (!centered) {
                repeat((4 - shownOthers.size - (if (canAdd) 1 else 0)).coerceAtLeast(0)) { Spacer(Modifier.weight(1f)) }
            }
        }
    }

    Box(Modifier.fillMaxWidth().padding(top = 63.dp), contentAlignment = Alignment.Center) {
        Text(
            if (manage) "Pronto" else "Gerenciar perfis",
            color = if (manage) Color.Black else Color.White,
            fontSize = 17.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(if (manage) Color.White else RowBg)
                .clickable(onClick = if (manage) onDone else onManage)
                .padding(horizontal = 18.dp, vertical = 11.dp),
        )
    }

    Column(Modifier.fillMaxWidth().padding(top = 45.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SheetMenuRow("cog", "Configurações do aplicativo") { vm.openPrefs(); onCloseMenus() }
        SheetMenuRow("user", "Conta") { vm.openAccount(); onCloseMenus() }
        SheetMenuRow("help", "Ajuda") { vm.openHelp(); onCloseMenus() }
        SheetMenuRow("logout", "Sair") { onCloseMenus(); vm.signOut() }
    }
}

@Composable
private fun ProfileDialogs(
    vm: AppViewModel,
    dialog: ProfileDialog?,
    input: String,
    onInput: (String) -> Unit,
    onDismiss: () -> Unit,
    renamePin: String? = null,
    deletePin: String? = null,
    createPin: String? = null,
) {
    when (val d = dialog) {
        ProfileDialog.New -> NameDialog(
            title = "Novo perfil",
            value = input,
            onValueChange = onInput,
            onCancel = onDismiss,
            onConfirm = {
                val name = ProfilePrefs.normalizeName(input)
                if (vm.createProfile(name, createPin)) {
                    onDismiss()
                    vm.enterProfile(name)
                }
            },
        )
        is ProfileDialog.Rename -> NameDialog(
            title = "Renomear perfil",
            value = input,
            onValueChange = onInput,
            onCancel = onDismiss,
            onConfirm = {
                if (vm.renameProfile(d.name, input, renamePin)) onDismiss()
            },
        )
        is ProfileDialog.Delete -> {
            val deleteFocus = remember(d.name) { FocusRequester() }
            if (BuildConfig.TV) {
                LaunchedEffect(d.name) {
                    delay(150)
                    runCatching { deleteFocus.requestFocus() }
                }
            }
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = CardBg,
                titleContentColor = Color.White,
                textContentColor = Muted,
                title = { Text("Excluir “${d.name}”?") },
                text = { Text("A lista, o histórico e as preferências deste perfil serão apagados deste aparelho.") },
                confirmButton = {
                    TextButton(modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)), onClick = { if (vm.deleteProfile(d.name, deletePin)) onDismiss() }) {
                        Text("Excluir", color = Gold, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(
                        modifier = Modifier
                            .then(if (BuildConfig.TV) Modifier.focusRequester(deleteFocus) else Modifier)
                            .tvFocusRing(RoundedCornerShape(8.dp)),
                        onClick = onDismiss,
                    ) { Text("Cancelar", color = Color.White) }
                },
            )
        }
        null -> Unit
    }
}

@Composable
private fun CurrentProfileCard(name: String, onEdit: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(CardCorner)).background(CardBg).padding(top = 16.dp, bottom = 22.dp),
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            ProfileAvatar(name, 100.dp, corner = 0.16f)
            Text(
                name,
                color = Color.White,
                fontSize = 18.sp,
                lineHeight = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 10.dp),
            )
            Row(
                Modifier.padding(top = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LIcon("gamepad", GameIdGray, 20.dp, stroke = 1.4f)
                Text(
                    ProfilePrefs.gameId(name),
                    color = GameIdGray,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 5.dp),
                )
            }
        }
        Box(
            Modifier.align(Alignment.TopEnd).padding(top = 38.dp, end = 18.dp)
                .size(42.dp).clip(CircleShape).clickable(onClick = onEdit),
            contentAlignment = Alignment.Center,
        ) { LIcon("pencil", Color.White, 28.dp, stroke = 1.4f) }
    }
}

@Composable
private fun ManageProfiles(
    vm: AppViewModel,
    onAdd: () -> Unit,
    onRename: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDone: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        vm.profiles.forEach { name ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(CardBg).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProfileAvatar(name, 52.dp)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(name, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val current = name.equals(vm.user?.name, true)
                    Text(
                        if (current) "Perfil atual" else "Toque no lápis para renomear",
                        color = Muted,
                        fontSize = 12.5.sp,
                    )
                }
                Box(
                    Modifier.size(40.dp).clip(CircleShape).clickable { onRename(name) },
                    contentAlignment = Alignment.Center,
                ) { LIcon("edit", Color.White, 20.dp) }
                if (vm.profiles.size > 1) {
                    Box(
                        Modifier.size(40.dp).clip(CircleShape).clickable { onDelete(name) },
                        contentAlignment = Alignment.Center,
                    ) { LIcon("trash", Color(0xFFFF6B6B), 20.dp) }
                }
            }
        }

        if (vm.profiles.size < 5) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(RowBg)
                    .clickable(onClick = onAdd).padding(horizontal = 16.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center,
                ) { LIcon("plus", Color.White, 22.dp) }
                Text(
                    "Adicionar perfil",
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 14.dp),
                )
            }
        } else {
            Text(
                "Limite de 5 perfis neste aparelho.",
                color = Muted,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        Text(
            "Concluir",
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(top = 18.dp)
                .clip(RoundedCornerShape(50))
                .background(RowBg)
                .clickable(onClick = onDone)
                .padding(horizontal = 26.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun SheetMenuRow(icon: String, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(10.dp)).background(RowBg)
            .clickable(onClick = onClick).padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Ícones com o mesmo peso visual da referência, cada um no seu tamanho.
        Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
            when (icon) {
                "user" -> LIcon(icon, Color.White, 30.dp, stroke = 1.35f)
                "help" -> LIcon(icon, Color.White, 28.dp, stroke = 1.5f)
                else -> LIcon(icon, Color.White, 26.dp, stroke = 1.6f)
            }
        }
        Text(
            label,
            color = Color.White,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f).padding(start = 11.dp),
        )
        LIcon("chev", Color.White, 26.dp, stroke = 1.5f, rotate = -90f)
    }
}

@Composable
private fun NameDialog(
    title: String,
    value: String,
    onValueChange: (String) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val fieldFocus = remember { FocusRequester() }
    if (BuildConfig.TV) {
        LaunchedEffect(Unit) {
            delay(150)
            runCatching { fieldFocus.requestFocus() }
        }
    }
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = CardBg,
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            OutlinedTextField(
                modifier = Modifier.focusRequester(fieldFocus),
                value = value,
                onValueChange = { onValueChange(it.take(20)) },
                singleLine = true,
                label = { Text("Nome do perfil") },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = if (BuildConfig.TV) Color.White else Gold,
                    unfocusedBorderColor = Muted,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    cursorColor = Gold,
                ),
            )
        },
        confirmButton = {
            TextButton(modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)), onClick = onConfirm) { Text("Salvar", color = Gold, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)), onClick = onCancel) { Text("Cancelar", color = Color.White) }
        },
    )
}

/** Tela "Quem está assistindo?" mostrada quando não há perfil ativo (primeira vez ou depois de Sair). */
@Composable
fun ProfileGate(vm: AppViewModel) {
    var dialog by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var pinName by remember { mutableStateOf<String?>(null) }
    var createPin by remember { mutableStateOf<String?>(null) }
    var guardianForCreate by remember { mutableStateOf(false) }

    // Mesmo voo de avatar compartilhado do seletor/folha (celular e TV).
    val intro = LocalProfileIntro.current
    var switching by remember { mutableStateOf<String?>(null) }
    val avatarBounds = remember { mutableMapOf<String, Rect>() }
    fun enterWithAnimation(name: String, enter: () -> Boolean) {
        if (switching != null) return
        switching = name
        intro.play(
            name = name,
            start = avatarBounds[name]?.toProfileStart(),
            enter = enter,
            onDone = { switching = null },
            onCancelled = { switching = null },
        )
    }

    val unlock = rememberBiometricUnlock(
        onSuccess = { name -> enterWithAnimation(name) { vm.enterProfileWithBiometric(name) } },
        onFallback = { name -> pinName = name },
    )

    fun beginCreate() {
        if (!vm.profilesLoaded) { vm.toast("Carregando perfis..."); return }
        createPin = null
        when (vm.createGuard()) {
            ParentalPolicy.CreateGuard.Open -> { createPin = null; input = ""; dialog = true }
            ParentalPolicy.CreateGuard.BlockedNoGuardian -> vm.toast(NEED_GUARDIAN_PIN_MSG)
            ParentalPolicy.CreateGuard.RequireGuardianPin -> guardianForCreate = true
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black).navigationBarsPadding()
            .then(if (BuildConfig.TV) Modifier.tvFocusGate(switching != null) else Modifier),
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("Quem está assistindo?", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(30.dp))
            val rows = vm.profiles.chunked(3)
            rows.forEach { row ->
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 20.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    row.forEach { name ->
                        Column(
                            Modifier.width(96.dp).clickable {
                                when {
                                    !vm.profileNeedsPin(name) -> enterWithAnimation(name) { vm.enterProfile(name) }
                                    vm.profileCanUseBiometric(name) -> unlock(name)
                                    else -> pinName = name
                                }
                            },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ProfileAvatar(
                                name, 88.dp,
                                modifier = Modifier
                                    .onGloballyPositioned { avatarBounds[name] = it.boundsInRoot() }
                                    .graphicsLayer { alpha = if (switching.equals(name, true)) 0f else 1f },
                            )
                            Text(
                                name,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
            }
            if (vm.profiles.size < 5) {
                Column(
                    Modifier.clickable { beginCreate() },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(88.dp).clip(RoundedCornerShape(21.dp)).background(RowBg),
                        contentAlignment = Alignment.Center,
                    ) { LIcon("plus", Color.White, 36.dp) }
                    Text("Criar perfil", color = Muted, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }

    if (dialog) {
        NameDialog(
            title = "Criar perfil",
            value = input,
            onValueChange = { input = it },
            onCancel = { dialog = false },
            onConfirm = {
                val name = ProfilePrefs.normalizeName(input)
                if (vm.createProfile(name, createPin)) {
                    dialog = false
                    vm.enterProfile(name)
                }
            },
        )
    }

    pinName?.let { n ->
        ProfilePinDialog(
            vm = vm,
            name = n,
            onDismiss = { pinName = null },
            onOk = { pin ->
                pinName = null
                enterWithAnimation(n) { vm.enterProfile(n, pin) }
            },
        )
    }

    if (guardianForCreate) {
        GuardianPinDialog(
            vm = vm,
            onDismiss = { guardianForCreate = false },
            onOk = { pin ->
                guardianForCreate = false
                createPin = pin
                input = ""
                dialog = true
            },
        )
    }
}
