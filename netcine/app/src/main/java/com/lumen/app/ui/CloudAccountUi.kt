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

private enum class AuthMode { Code, CodeVerify, Password, Reset }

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
    var mode by remember {
        mutableStateOf(if (cloud.codeSentTo != null) AuthMode.CodeVerify else AuthMode.Code)
    }
    var email by remember { mutableStateOf(cloud.codeSentTo.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    val busy = cloud.busy
    val codeSentTo = cloud.codeSentTo

    LaunchedEffect(codeSentTo) {
        if (codeSentTo != null && mode == AuthMode.Code) {
            email = codeSentTo
            code = ""
            localError = null
            mode = AuthMode.CodeVerify
        }
    }
    LaunchedEffect(code, mode) {
        if (mode == AuthMode.CodeVerify && code.length == 6 && !cloud.busy) {
            cloud.verifyEmailCode(code)
        }
    }

    fun backToCode() {
        cloud.clearEmailCode()
        cloud.clearMessages()
        code = ""
        localError = null
        mode = AuthMode.Code
    }

    AccountCard("Conta na nuvem") {
        Text(
            "Entre para sincronizar seus perfis entre aparelhos. Você recebe um código no e-mail, " +
                "sem precisar de senha. Seus dados continuam salvos neste aparelho mesmo sem conta.",
            color = Muted,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
        val pendingEmail = cloud.pendingVerificationEmail
        if (pendingEmail != null && cloud.session == null) {
            Text(
                "Falta confirmar o e-mail $pendingEmail. Abra o link enviado e depois entre na conta. " +
                    "Se não encontrou, peça para reenviar.",
                color = Muted,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
            AccountButton(
                text = if (busy) "Enviando..." else "Reenviar e-mail de confirmação",
                onClick = { cloud.resendVerification() },
                enabled = !busy,
                primary = false,
            )
        }
        when (mode) {
            AuthMode.Code -> {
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
                    text = if (busy) "Enviando código..." else "Receber código",
                    onClick = {
                        val check = validateEmail(email)
                        localError = check
                        if (check == null) {
                            cloud.clearMessages()
                            code = ""
                            cloud.sendEmailCode(email.trim())
                        }
                    },
                    enabled = !busy,
                )
                if (cloud.googleAvailable) {
                    AccountButton(
                        text = "Continuar com Google",
                        onClick = {
                            localError = null
                            cloud.clearMessages()
                            cloud.startGoogleSignIn()
                        },
                        enabled = !busy,
                        primary = false,
                    )
                }
                AccountButton(
                    text = "Entrar com senha",
                    onClick = {
                        password = ""
                        localError = null
                        cloud.clearMessages()
                        mode = AuthMode.Password
                    },
                    enabled = !busy,
                    primary = false,
                )
            }
            AuthMode.CodeVerify -> {
                Text(
                    "Informe o código de 6 dígitos que enviamos para ${cloud.codeSentTo ?: email}.",
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
                OtpCodeField(
                    code = code,
                    onCodeChange = { next ->
                        code = next
                        if (localError != null) localError = null
                        if (cloud.errorMessage != null) cloud.clearMessages()
                    },
                    enabled = !busy,
                    autoFocus = !BuildConfig.TV,
                    boxHeight = 50.dp,
                )
                localError?.let { ErrorLine(it) }
                AccountMessages(cloud)
                val now by produceState(initialValue = System.currentTimeMillis(), key1 = cloud.codeResendAvailableAt) {
                    while (true) {
                        value = System.currentTimeMillis()
                        delay(1000)
                    }
                }
                val remaining = ((cloud.codeResendAvailableAt - now + 999L) / 1000L).coerceAtLeast(0L)
                AccountButton(
                    text = if (busy) "Enviando..." else if (remaining > 0L) "Reenviar código em ${remaining}s" else "Reenviar código",
                    onClick = {
                        if (remaining <= 0L && !busy) {
                            cloud.clearMessages()
                            cloud.resendEmailCode()
                        }
                    },
                    enabled = !busy && remaining <= 0L,
                    primary = false,
                )
                AccountButton(
                    text = "Trocar e-mail",
                    onClick = { backToCode() },
                    enabled = !busy,
                    primary = false,
                )
            }
            AuthMode.Password -> {
                AccountTextField(
                    value = email,
                    onValueChange = { email = it; localError = null },
                    label = "E-mail",
                    enabled = !busy,
                )
                AccountTextField(
                    value = password,
                    onValueChange = { password = it; localError = null },
                    label = "Senha",
                    enabled = !busy,
                    isPassword = true,
                )
                localError?.let { ErrorLine(it) }
                AccountMessages(cloud)
                AccountButton(
                    text = if (busy) "Entrando..." else "Entrar",
                    onClick = {
                        val check = validateEmail(email)
                        localError = when {
                            check != null -> check
                            password.isEmpty() -> "Digite sua senha."
                            else -> null
                        }
                        if (localError == null) {
                            cloud.clearMessages()
                            cloud.signIn(email.trim(), password)
                        }
                    },
                    enabled = !busy,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AccountButton(
                        text = "Esqueci a senha",
                        onClick = {
                            localError = null
                            cloud.clearMessages()
                            mode = AuthMode.Reset
                        },
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                        primary = false,
                    )
                    AccountButton(
                        text = "Usar código",
                        onClick = { backToCode() },
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                        primary = false,
                    )
                }
                TextButton(
                    onClick = { backToCode() },
                    enabled = !busy,
                    modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
                ) { Text("Voltar para entrar com código", color = Muted, fontSize = 13.sp) }
            }
            AuthMode.Reset -> {
                Text(
                    "Informe o e-mail da conta para receber as instruções de redefinição de senha.",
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
                    text = if (busy) "Enviando..." else "Enviar instruções",
                    onClick = {
                        val check = validateEmail(email)
                        if (check != null) {
                            localError = check
                        } else {
                            localError = null
                            cloud.clearMessages()
                            cloud.sendPasswordReset(email.trim())
                        }
                    },
                    enabled = !busy,
                )
                AccountButton(
                    text = "Voltar para entrar com senha",
                    onClick = {
                        localError = null
                        cloud.clearMessages()
                        mode = AuthMode.Password
                    },
                    enabled = !busy,
                    primary = false,
                )
                AccountButton(
                    text = "Voltar para entrar com código",
                    onClick = { backToCode() },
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
        AccountCard("Confirme seu e-mail") {
            Text(
                "Enviamos um link de verificação para ${session.email ?: "seu e-mail"}. " +
                    "Abra o link e toque em “Já verifiquei”.",
                color = Muted,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AccountButton(
                    text = if (busy) "Enviando..." else "Reenviar e-mail",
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
