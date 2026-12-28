package com.lumen.app.ui

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.BuildConfig
import com.lumen.app.ClipExport
import com.lumen.app.cloud.CloudManager
import com.lumen.app.cloud.CloudPayload
import com.lumen.app.cloud.CloudSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Seção de conta/nuvem exibida dentro da página "Conta" (só com perfil desbloqueado).
 * Distinta de "Sair do perfil": sair da conta na nuvem nunca apaga dados locais.
 * Padrão visual do app (Panel/Panel2/Gold), teclado Material3 + D-pad na TV via tvFocusRing.
 */
@Composable
internal fun CloudAccountSection(vm: AppViewModel) {
    val profileId = vm.user?.profileId.orEmpty()
    val cloud = vm.cloudManager
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (cloud == null || !cloud.available) {
            CloudUnavailableCard()
        } else {
            key(profileId) {
                val session = cloud.session
                if (session == null) SignedOutCard(cloud) else SignedInCard(vm, cloud, session, profileId)
            }
        }
    }
}

private enum class AuthMode { Email, Login, Create, ConfirmEmail, Reset }

internal val CloudErrorRed = Color(0xFFFF6B6B)

@Composable
private fun CloudUnavailableCard() {
    AccountCard("Conta na nuvem") {
        Text("Conta na nuvem indisponível neste build", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Text(
            "Este aplicativo foi compilado sem a configuração da conta na nuvem. Tudo continua funcionando " +
                "e seus perfis, listas, histórico e preferências ficam guardados só neste aparelho.",
            color = Muted,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
    }
}

@Composable
private fun SignedOutCard(cloud: CloudManager) {
    val pending = cloud.pendingVerificationEmail
    var mode by remember {
        mutableStateOf(if (pending != null) AuthMode.ConfirmEmail else AuthMode.Email)
    }
    var email by remember { mutableStateOf(pending.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    var confirmCode by remember { mutableStateOf("") }
    val busy = cloud.busy
    val check = cloud.accountCheck
    val lookup = check?.lookup
    val context = LocalContext.current

    fun clearFields() {
        password = ""
        confirmPassword = ""
        localError = null
    }

    LaunchedEffect(check) {
        val c = check ?: return@LaunchedEffect
        email = c.email
        clearFields()
        cloud.clearMessages()
        mode = if (c.lookup.exists) AuthMode.Login else AuthMode.Create
    }

    LaunchedEffect(pending) {
        if (pending != null && cloud.session == null) {
            email = pending
            clearFields()
            confirmCode = ""
            mode = AuthMode.ConfirmEmail
        }
    }

    fun backToEmail(clearPending: Boolean = false) {
        if (clearPending) cloud.clearPendingVerification()
        cloud.clearAccountCheck()
        cloud.clearMessages()
        clearFields()
        mode = AuthMode.Email
    }

    fun submitEmail() {
        if (busy) return
        val invalid = validateEmail(email)
        localError = invalid
        if (invalid == null) {
            cloud.clearPendingVerification()
            clearFields()
            cloud.checkAccount(email.trim())
        }
    }

    fun submitLogin() {
        if (busy) return
        val invalid = validateEmail(email)
        localError = when {
            invalid != null -> invalid
            password.isEmpty() -> "Digite sua senha."
            else -> null
        }
        if (localError == null) {
            cloud.clearMessages()
            cloud.signIn(email.trim(), password)
        }
    }

    fun submitCreate() {
        if (busy) return
        val invalid = validateEmail(email)
        localError = when {
            invalid != null -> invalid
            password.length < 6 -> "A senha precisa ter pelo menos 6 caracteres."
            password != confirmPassword -> "As senhas não são iguais."
            else -> null
        }
        if (localError == null) {
            cloud.clearMessages()
            cloud.register(email.trim(), password)
        }
    }

    AccountCard("Conta na nuvem") {
        when (mode) {
            AuthMode.Email -> {
                Text(
                    "Entre para sincronizar seus perfis entre aparelhos. Se já tiver conta, você " +
                        "digita sua senha; se ainda não tiver, cria uma senha agora. Seus dados " +
                        "continuam salvos neste aparelho mesmo sem conta.",
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
                AccountTextField(
                    value = email,
                    onValueChange = {
                        email = it
                        localError = null
                        if (cloud.errorMessage != null) cloud.clearMessages()
                    },
                    label = "E-mail",
                    enabled = !busy,
                )
                localError?.let { ErrorLine(it) }
                AccountMessages(cloud)
                AccountButton(
                    text = if (busy) "Verificando..." else "Continuar",
                    onClick = { submitEmail() },
                    enabled = !busy,
                )
                if (cloud.googleAvailable) {
                    AccountButton(
                        text = "Continuar com Google",
                        onClick = {
                            localError = null
                            cloud.clearMessages()
                            cloud.startGoogleSignIn(context)
                        },
                        enabled = !busy,
                        primary = false,
                    )
                }
            }

            AuthMode.Login -> {
                val canUsePassword = lookup?.hasPassword != false
                Text(
                    if (canUsePassword) {
                        "Já existe uma conta com este e-mail. Digite sua senha para entrar."
                    } else {
                        "Esta conta foi criada com o Google. Entre com o Google ou use “Esqueci a senha” para criar uma senha."
                    },
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(email, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    TextButton(
                        onClick = { backToEmail() },
                        enabled = !busy,
                        modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
                    ) { Text("Trocar e-mail", color = Color.White, fontSize = 13.sp) }
                }
                if (canUsePassword) {
                    AccountTextField(
                        value = password,
                        onValueChange = { password = it; localError = null },
                        label = "Senha",
                        enabled = !busy,
                        isPassword = true,
                    )
                }
                localError?.let { ErrorLine(it) }
                AccountMessages(cloud)
                if (canUsePassword) {
                    AccountButton(
                        text = if (busy) "Entrando..." else "Entrar",
                        onClick = { submitLogin() },
                        enabled = !busy && password.isNotEmpty(),
                    )
                }
                if (cloud.googleAvailable) {
                    AccountButton(
                        text = "Continuar com Google",
                        onClick = {
                            localError = null
                            cloud.clearMessages()
                            cloud.startGoogleSignIn(context)
                        },
                        enabled = !busy,
                        primary = !canUsePassword,
                    )
                }
                AccountButton(
                    text = "Esqueci a senha",
                    onClick = {
                        localError = null
                        cloud.clearMessages()
                        mode = AuthMode.Reset
                    },
                    enabled = !busy,
                    primary = false,
                )
            }

            AuthMode.Create -> {
                Text(
                    if (cloud.emailConfirmationRequired) {
                        "Ainda não há conta com este e-mail. Crie uma senha com pelo menos 6 caracteres. " +
                            "Depois enviaremos um código de 6 dígitos para ativar sua conta."
                    } else {
                        "Ainda não há conta com este e-mail. Crie uma senha com pelo menos 6 caracteres " +
                            "para ativar sua conta agora."
                    },
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(email, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    TextButton(
                        onClick = { backToEmail() },
                        enabled = !busy,
                        modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
                    ) { Text("Trocar e-mail", color = Color.White, fontSize = 13.sp) }
                }
                AccountTextField(
                    value = password,
                    onValueChange = { password = it; localError = null },
                    label = "Criar senha",
                    enabled = !busy,
                    isPassword = true,
                )
                AccountTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it; localError = null },
                    label = "Confirmar senha",
                    enabled = !busy,
                    isPassword = true,
                )
                localError?.let { ErrorLine(it) }
                AccountMessages(cloud)
                AccountButton(
                    text = if (busy) "Criando conta..." else "Criar conta",
                    onClick = { submitCreate() },
                    enabled = !busy,
                )
            }

            AuthMode.ConfirmEmail -> {
                Text(
                    "Enviamos um código de 6 dígitos para ${cloud.pendingVerificationEmail ?: email}. " +
                        "Digite o código abaixo para ativar sua conta. Confira também a caixa de spam.",
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
                OtpCodeField(
                    code = confirmCode,
                    onCodeChange = { next ->
                        confirmCode = next
                        if (cloud.errorMessage != null) cloud.clearMessages()
                    },
                    enabled = !busy,
                    autoFocus = false,
                    boxHeight = 46.dp,
                )
                AccountMessages(cloud)
                AccountButton(
                    text = if (busy) "Confirmando..." else "Confirmar código",
                    onClick = {
                        cloud.clearMessages()
                        cloud.confirmSignupCode(confirmCode)
                    },
                    enabled = !busy && confirmCode.length == 6,
                )
                AccountButton(
                    text = if (busy) "Enviando..." else "Reenviar código",
                    onClick = {
                        cloud.clearMessages()
                        cloud.resendVerification()
                    },
                    enabled = !busy,
                    primary = false,
                )
                AccountButton(
                    text = "Já confirmei, quero entrar",
                    onClick = {
                        clearFields()
                        cloud.clearPendingVerification()
                        mode = AuthMode.Login
                    },
                    enabled = !busy,
                    primary = false,
                )
                AccountButton(
                    text = "Usar outro e-mail",
                    onClick = { backToEmail(clearPending = true) },
                    enabled = !busy,
                    primary = false,
                )
            }

            AuthMode.Reset -> {
                Text(
                    "Informe o e-mail da conta. Enviaremos um código de 6 dígitos para você criar uma nova senha.",
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
                AccountTextField(
                    value = email,
                    onValueChange = { email = it; localError = null },
                    label = "E-mail",
                    enabled = !busy,
                )
                localError?.let { ErrorLine(it) }
                AccountMessages(cloud)
                AccountButton(
                    text = if (busy) "Enviando..." else "Enviar código de recuperação",
                    onClick = {
                        val checkEmail = validateEmail(email)
                        if (checkEmail != null) {
                            localError = checkEmail
                        } else {
                            localError = null
                            cloud.clearMessages()
                            cloud.sendPasswordReset(email.trim())
                        }
                    },
                    enabled = !busy,
                )
                AccountButton(
                    text = "Voltar para entrar",
                    onClick = {
                        localError = null
                        cloud.clearMessages()
                        mode = if (check?.lookup?.exists == true) AuthMode.Login else AuthMode.Email
                    },
                    enabled = !busy,
                    primary = false,
                )
            }
        }
    }
}

@Composable
private fun SignedInCard(vm: AppViewModel, cloud: CloudManager, session: CloudSession, profileId: String) {
    val busy = cloud.busy
    val syncing = cloud.syncing
    val migrating = cloud.migrating || cloud.migrationLoading
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }
    var exportError by remember { mutableStateOf<String?>(null) }
    var showDelete by remember { mutableStateOf(false) }

    // Ao abrir a seção de conta (ou trocar de perfil), atualiza a oferta de migração.
    LaunchedEffect(session.uid, profileId) { cloud.refreshMigrationOffer() }

    AccountCard("Conta na nuvem") {
        Text(session.email ?: "Conta conectada", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        Text(
            if (session.emailVerified) "E-mail verificado" else "E-mail ainda não verificado",
            color = if (session.emailVerified) Muted else CloudErrorRed,
            fontSize = 12.5.sp,
        )
    }

    // Migração consentida (Fase 5): resultado/andamento quando há estado persistido;
    // senão oferta de perfis locais não vinculados (compacta; nada para usuário novo).
    if (cloud.migrationState != null) {
        MigrationResultCard(vm, cloud)
    } else if (!cloud.migrationOfferDismissed) {
        if (cloud.migrationCandidates.isNotEmpty() || cloud.migrationError != null) {
            MigrationOfferCard(vm, cloud, session)
        }
    } else if (cloud.migrationCandidates.isNotEmpty()) {
        val unlockedCount = cloud.migrationCandidates.count { it.unlocked }
        MigrationReopenCard(cloud, unlockedCount)
    }

    if (profileId.isNotBlank() && !cloud.isRemoteProfileLinked(profileId)) {
        AccountCard("Este perfil") {
            Text(
                "Este perfil ainda não está vinculado à conta. Vincule para enviar e receber os dados " +
                    "dele na nuvem. Perfis protegidos por PIN só são vinculados quando você está dentro " +
                    "deles, já desbloqueados.",
                color = Muted,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
            AccountButton(
                text = "Vincular este perfil à conta",
                onClick = { cloud.linkCurrentProfile(profileId) },
                enabled = !busy && !migrating,
                primary = false,
            )
        }
    }

    if (!session.emailVerified) {
        var emailCode by remember(session.uid) { mutableStateOf("") }
        AccountCard("Confirme seu e-mail") {
            Text(
                "Enviamos um código de 6 dígitos para ${session.email ?: "seu e-mail"}. " +
                    "Digite o código abaixo para ativar a sincronização.",
                color = Muted,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
            OtpCodeField(
                code = emailCode,
                onCodeChange = { next ->
                    emailCode = next
                    if (cloud.errorMessage != null) cloud.clearMessages()
                },
                enabled = !busy,
                autoFocus = false,
                boxHeight = 46.dp,
            )
            AccountButton(
                text = if (busy) "Confirmando..." else "Confirmar código",
                onClick = {
                    cloud.clearMessages()
                    cloud.confirmSignupCode(emailCode)
                },
                enabled = !busy && emailCode.length == 6,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AccountButton(
                    text = if (busy) "Enviando..." else "Reenviar código",
                    onClick = { cloud.resendVerification() },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    primary = false,
                )
                AccountButton(
                    text = "Já verifiquei",
                    onClick = { cloud.refreshSession() },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    primary = false,
                )
            }
        }
    }

    AccountCard("Sincronização") {
        val statusText = when {
            syncing -> "Sincronizando..."
            cloud.lastSyncAt > 0L -> "Última sincronização: ${formatTime(cloud.lastSyncAt)}"
            else -> "Sincronização automática ativada."
        }
        Text(statusText, color = Muted, fontSize = 13.sp)
        if (cloud.pendingCount > 0) {
            Text(
                "${cloud.pendingCount} exclusão(ões) de perfil aguardando envio para a nuvem.",
                color = Muted,
                fontSize = 12.5.sp,
            )
        }
        if (cloud.conflictCount > 0) {
            Text(
                "${cloud.conflictCount} conflito(s) preservado(s) neste aparelho.",
                color = Muted,
                fontSize = 12.5.sp,
            )
        }
        AccountMessages(cloud)
        AccountButton(
            text = if (syncing) "Sincronizando..." else "Sincronizar agora",
            onClick = { cloud.syncNow() },
            enabled = !busy && !syncing,
        )
        AccountButton(
            text = "Atualizar perfis e dispositivos",
            onClick = {
                cloud.refreshRemoteProfiles()
                cloud.refreshDevices()
            },
            enabled = !busy,
            primary = false,
        )
        AccountButton(
            text = if (exporting) "Exportando..." else "Exportar dados",
            onClick = {
                if (exporting) return@AccountButton
                exportError = null
                exporting = true
                scope.launch {
                    val result = runCatching {
                        val json = cloud.exportJsonFresh(profileId)
                        val file = withContext(Dispatchers.IO) {
                            writeExportFile(context, json)
                        }
                        ClipExport.uriFor(context, file)
                    }
                    result.onSuccess { uri ->
                        runCatching {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                putExtra(Intent.EXTRA_SUBJECT, "Dados Netcine")
                                clipData = ClipData.newUri(context.contentResolver, "Dados Netcine", uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(
                                Intent.createChooser(send, "Compartilhar dados")
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                            )
                        }.onFailure { exportError = "Não foi possível exportar os dados agora." }
                    }.onFailure { exportError = "Não foi possível exportar os dados agora." }
                    exporting = false
                }
            },
            enabled = !busy && !exporting,
            primary = false,
        )
        exportError?.let { ErrorLine(it) }
        Text(
            "A exportação inclui os dados do perfil atual e preferências sincronizáveis, nunca PIN, senha, avatar ou foto.",
            color = Subtle,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )
    }

    AccountCard("Perfis na nuvem") {
        val list = cloud.remoteProfiles
        if (list.isEmpty()) {
            Text("Nenhum perfil encontrado na nuvem ainda.", color = Muted, fontSize = 13.sp)
        } else {
            list.forEach { rec ->
                val name = (rec.payload as? CloudPayload.ProfileName)?.name ?: "Perfil"
                val linked = cloud.isRemoteProfileLinked(rec.ref.key)
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(
                            if (linked) "Já está neste aparelho" else "Disponível para importar",
                            color = Muted,
                            fontSize = 12.sp,
                        )
                    }
                    if (!linked) {
                        AccountButton(
                            text = "Importar",
                            onClick = { cloud.importProfile(rec.ref.key) },
                            enabled = !busy && !syncing && !migrating,
                            primary = false,
                        )
                    }
                }
            }
        }
        AccountButton(
            text = "Atualizar perfis da nuvem",
            onClick = { cloud.refreshRemoteProfiles() },
            enabled = !busy,
            primary = false,
        )
    }

    AccountCard("Dispositivos") {
        val list = cloud.devices
        if (list.isEmpty()) {
            Text("Nenhum dispositivo registrado ainda.", color = Muted, fontSize = 13.sp)
        } else {
            list.forEach { d ->
                val current = d.deviceId.isNotBlank() && d.deviceId == cloud.localDeviceId
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Panel2).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        d.label + if (current) " (este aparelho)" else "",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                    )
                    Text(
                        (if (d.platform == "tv") "TV" else "Celular") +
                            if (d.revoked) " · revogado" else "",
                        color = Muted,
                        fontSize = 12.sp,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!d.revoked) {
                            AccountButton(
                                text = "Revogar",
                                onClick = { cloud.revokeDevice(d.deviceId) },
                                modifier = Modifier.weight(1f),
                                enabled = !busy,
                                primary = false,
                            )
                        }
                        AccountButton(
                            text = "Remover",
                            onClick = { cloud.removeDevice(d.deviceId) },
                            modifier = Modifier.weight(1f),
                            enabled = !busy,
                            primary = false,
                        )
                    }
                }
            }
        }
        AccountButton(
            text = "Atualizar dispositivos",
            onClick = { cloud.refreshDevices() },
            enabled = !busy,
            primary = false,
        )
    }

    AccountCard("Sair ou excluir") {
        Text(
            "Sair da conta desconecta só a nuvem neste aparelho. Seus perfis e dados continuam guardados. " +
                "Para trocar de perfil local, use “Sair do perfil” abaixo.",
            color = Subtle,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )
        AccountButton(
            text = "Sair da conta",
            onClick = { cloud.signOutAccount() },
            enabled = !busy,
            primary = false,
        )
        Text(
            "Excluir a conta apaga os dados da conta na nuvem. Os dados salvos neste aparelho continuam.",
            color = Subtle,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )
        Button(
            onClick = { showDelete = true },
            enabled = !busy && !migrating,
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFF3A1416),
                contentColor = Color(0xFFFF8A8A),
                disabledContainerColor = Panel2,
                disabledContentColor = Muted,
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().tvFocusRing(RoundedCornerShape(12.dp)),
        ) { Text("Excluir conta", fontWeight = FontWeight.Bold) }
    }

    if (showDelete) {
        DeleteAccountDialog(
            cloud = cloud,
            email = session.email,
            onDismiss = { showDelete = false },
        )
    }
}

@Composable
private fun DeleteAccountDialog(
    cloud: CloudManager,
    email: String?,
    onDismiss: () -> Unit,
) {
    val busy = cloud.busy
    var code by remember { mutableStateOf("") }
    var requested by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    if (BuildConfig.TV && requested) {
        LaunchedEffect(requested) {
            delay(160)
            runCatching { focus.requestFocus() }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Color(0xFF2B2B2B),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = { Text("Excluir conta", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Os dados da conta na nuvem serão apagados. Os perfis e dados salvos neste " +
                        "aparelho continuam guardados. Para confirmar, enviaremos um código de 6 dígitos " +
                        "para ${email ?: "o e-mail da conta"}.",
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
                if (requested) {
                    Spacer(Modifier.height(4.dp))
                    OtpCodeField(
                        code = code,
                        onCodeChange = { next ->
                            code = next
                            if (cloud.errorMessage != null) cloud.clearMessages()
                        },
                        enabled = !busy,
                        autoFocus = !BuildConfig.TV,
                        boxHeight = 46.dp,
                        modifier = if (BuildConfig.TV) Modifier.focusRequester(focus) else Modifier,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                        TextButton(
                            onClick = {
                                if (!busy) {
                                    cloud.clearMessages()
                                    cloud.sendDeleteAccountCode()
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
                        ) { Text("Reenviar código", color = Color.White, fontSize = 13.sp) }
                    }
                }
                cloud.errorMessage?.takeIf { it.isNotBlank() }?.let { ErrorLine(it) }
                cloud.statusMessage?.takeIf { it.isNotBlank() }?.let {
                    Text(it, color = Muted, fontSize = 12.5.sp, lineHeight = 17.sp)
                }
            }
        },
        confirmButton = {
            if (!requested) {
                TextButton(
                    onClick = {
                        cloud.clearMessages()
                        code = ""
                        requested = true
                        cloud.sendDeleteAccountCode()
                    },
                    enabled = !busy,
                    modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
                ) { Text("Enviar código", color = Color.White, fontWeight = FontWeight.Bold) }
            } else {
                TextButton(
                    onClick = { cloud.deleteAccountWithCode(code) },
                    enabled = !busy && code.length == 6,
                    modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
                ) { Text("Excluir conta", color = Color(0xFFFF8A8A), fontWeight = FontWeight.Bold) }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    if (!busy) {
                        cloud.clearMessages()
                        onDismiss()
                    }
                },
                enabled = !busy,
                modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
            ) { Text("Cancelar", color = Color.White) }
        },
    )
}

// ---------------------------------------------------------------- componentes comuns

@Composable
internal fun AccountCard(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        content()
    }
}

@Composable
internal fun AccountMessages(cloud: CloudManager) {
    cloud.errorMessage?.takeIf { it.isNotBlank() }?.let { ErrorLine(it) }
    cloud.statusMessage?.takeIf { it.isNotBlank() }?.let {
        Text(it, color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
    }
}

@Composable
internal fun ErrorLine(text: String) {
    Text(text, color = CloudErrorRed, fontSize = 13.sp, lineHeight = 18.sp)
}

@Composable
private fun netcineCloudFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = if (BuildConfig.TV) Color.White else Gold,
    unfocusedBorderColor = Muted,
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
    cursorColor = Gold,
)

@Composable
private fun AccountTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isPassword: Boolean = false,
    keyboardType: KeyboardType = if (isPassword) KeyboardType.Password else KeyboardType.Text,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        enabled = enabled,
        label = { Text(label) },
        visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = modifier.fillMaxWidth(),
        colors = netcineCloudFieldColors(),
    )
}

@Composable
internal fun AccountButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) Gold else Panel2,
            contentColor = Color.White,
            disabledContainerColor = Panel2,
            disabledContentColor = Muted,
        ),
        modifier = modifier.tvFocusRing(RoundedCornerShape(12.dp)),
    ) { Text(text, fontWeight = FontWeight.Bold) }
}

// ---------------------------------------------------------------- utilitários

private fun validateEmail(raw: String): String? {
    val mail = raw.trim()
    if (mail.length !in 3..254 || mail.any { it.isWhitespace() }) return "Digite um e-mail válido."
    val at = mail.indexOf('@')
    if (at <= 0 || at != mail.lastIndexOf('@')) return "Digite um e-mail válido."
    val domain = mail.substring(at + 1)
    if (!domain.contains('.') || domain.startsWith('.') || domain.endsWith('.')) {
        return "Digite um e-mail válido."
    }
    return null
}

private fun formatTime(ms: Long): String =
    runCatching { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms)) }.getOrDefault("agora")

/** Grava o JSON exportado em cacheDir/exports (coberto pelo FileProvider) e mantém só os 3 últimos. */
private fun writeExportFile(context: android.content.Context, json: String): File {
    val dir = File(context.cacheDir, "exports")
    if (!dir.exists()) dir.mkdirs()
    dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(3)?.forEach {
        runCatching { it.delete() }
    }
    val file = File(dir, "netcine_dados_${System.currentTimeMillis()}.json")
    file.writeText(json)
    return file
}
