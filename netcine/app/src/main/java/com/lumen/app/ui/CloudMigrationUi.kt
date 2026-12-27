package com.lumen.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.BuildConfig
import com.lumen.app.PinResult
import com.lumen.app.cloud.CloudManager
import com.lumen.app.cloud.CloudMigrationCandidate
import com.lumen.app.cloud.CloudMigrationClass
import com.lumen.app.cloud.CloudMigrationItem
import com.lumen.app.cloud.CloudMigrationItemStatus
import com.lumen.app.cloud.CloudMigrationState
import com.lumen.app.cloud.CloudMigrationSummary
import com.lumen.app.cloud.CloudSession
import kotlinx.coroutines.delay

/**
 * UI da migração consentida de perfis locais (Fase 5).
 *
 * Cartões inline na seção de conta (celular e Android TV), sem rota nova:
 * - oferta: lista perfis locais não vinculados, com seleção explícita e confirmação;
 * - resultado/andamento: progresso, conflitos/falhas com motivo e retomada;
 * - PIN: desbloqueio individual por perfil (nunca compartilha autorização entre perfis e
 *   nunca mostra contagem/classificação de perfil bloqueado).
 */

@Composable
internal fun MigrationOfferCard(vm: AppViewModel, cloud: CloudManager, session: CloudSession) {
    val candidates = cloud.migrationCandidates
    val loading = cloud.migrationLoading
    val busy = cloud.busy || cloud.migrating
    // Seleção explícita por perfil: elegíveis sem PIN já vêm marcados; perfis com PIN
    // nunca vêm marcados (nem depois de desbloquear — o usuário escolhe marcar).
    val selected = remember(session.uid) { mutableStateMapOf<String, Boolean>() }
    fun isChecked(c: CloudMigrationCandidate): Boolean =
        selected[c.profileId] ?: (c.selectable && !c.hasPin)

    var pinTarget by remember(session.uid) { mutableStateOf<CloudMigrationCandidate?>(null) }
    var confirming by remember(session.uid) { mutableStateOf(false) }
    val chosen = candidates.filter { it.selectable && isChecked(it) }
    val single = candidates.size == 1

    AccountCard(if (single) "Sincronizar este perfil?" else "Perfis neste aparelho") {
        if (loading) {
            Text(
                "Verificando perfis na nuvem...",
                color = Muted,
                fontSize = 13.sp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        } else {
            cloud.migrationError?.takeIf { it.isNotBlank() }?.let { ErrorLine(it) }
            if (candidates.isNotEmpty()) {
                Text(
                    "Escolha quais perfis deste aparelho enviar para ${session.email ?: "sua conta"}. " +
                        "Vão histórico, minha lista, avaliações, trailers e preferências. " +
                        "PIN, fotos, buscas e downloads nunca saem do aparelho. " +
                        "Perfis não selecionados continuam só aqui.",
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
                Spacer(Modifier.height(2.dp))
                candidates.forEach { c ->
                    key(c.profileId) {
                        MigrationCandidateRow(
                            candidate = c,
                            checked = isChecked(c),
                            enabled = c.selectable && !busy,
                            onCheckedChange = { selected[c.profileId] = it },
                            onUnlock = { pinTarget = c },
                            unlockEnabled = !busy,
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                AccountButton(
                    text = when {
                        chosen.isEmpty() -> if (single) "Ativar sincronização" else "Migrar perfis selecionados"
                        single -> "Ativar sincronização"
                        else -> "Migrar perfis selecionados (${chosen.size})"
                    },
                    onClick = { confirming = true },
                    enabled = chosen.isNotEmpty() && !busy,
                )
                AccountButton(
                    text = if (single) "Manter só neste aparelho" else "Agora não",
                    onClick = { cloud.dismissMigrationOffer() },
                    enabled = !busy,
                    primary = false,
                )
            } else if (cloud.migrationError != null) {
                AccountButton(
                    text = "Tentar novamente",
                    onClick = { cloud.refreshMigrationOffer() },
                    enabled = !busy,
                    primary = false,
                )
            }
        }
    }

    if (confirming) {
        MigrationConfirmDialog(
            accountLabel = session.email ?: "sua conta",
            selected = chosen,
            onDismiss = { confirming = false },
            onConfirm = {
                confirming = false
                cloud.startMigration(chosen.map { it.profileId }.toSet())
            },
        )
    }

    pinTarget?.let { target ->
        key(target.profileId) {
            MigrationPinDialog(
                vm = vm,
                cloud = cloud,
                profileId = target.profileId,
                name = target.name,
                onDismiss = { pinTarget = null },
            )
        }
    }
}

@Composable
private fun MigrationCandidateRow(
    candidate: CloudMigrationCandidate,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onUnlock: () -> Unit,
    unlockEnabled: Boolean,
) {
    val lockedByPin = candidate.hasPin && !candidate.unlocked
    if (lockedByPin) {
        // Nunca mostrar contagem/classificação de perfil bloqueado por PIN.
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                .background(Panel2).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(candidate.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text("Protegido por PIN", color = Muted, fontSize = 12.5.sp)
                Text(
                    "Desbloqueie este perfil para ver e escolher o que enviar.",
                    color = Subtle,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
            AccountButton(
                text = "Desbloquear",
                onClick = onUnlock,
                enabled = unlockEnabled,
                primary = false,
            )
        }
        return
    }

    val statusText = when (candidate.classification) {
        CloudMigrationClass.NEW -> "Novo na nuvem — será criado na conta"
        CloudMigrationClass.SAME -> "Igual à nuvem — só ativa a sincronização"
        CloudMigrationClass.CONFLICT ->
            "Conflito com a nuvem — não será migrado para não sobrescrever"
        CloudMigrationClass.REMOTE_DELETED -> "Excluído na nuvem — não será restaurado"
        CloudMigrationClass.LINKED_OTHER_ACCOUNT ->
            "Ligado a outra conta neste aparelho — não pode ser migrado"
    }
    val statusColor = when (candidate.classification) {
        CloudMigrationClass.CONFLICT, CloudMigrationClass.REMOTE_DELETED ->
            CloudErrorRed
        else -> Muted
    }
    val summary = summaryText(candidate.summary)

    val base = Modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .clip(RoundedCornerShape(10.dp))
        .background(Panel2)
        .tvFocusRing(RoundedCornerShape(10.dp))
    val rowModifier = if (candidate.selectable) {
        base.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Checkbox,
            onValueChange = onCheckedChange,
        )
    } else {
        base
    }
    Row(
        rowModifier.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(candidate.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text(statusText, color = statusColor, fontSize = 12.5.sp, lineHeight = 17.sp)
            if (summary.isNotEmpty()) {
                Text(summary, color = Muted, fontSize = 12.sp, lineHeight = 16.sp)
            }
            if (candidate.hasPin && candidate.unlocked) {
                Text("PIN confirmado nesta sessão", color = Muted, fontSize = 12.sp)
            }
        }
        if (candidate.selectable) {
            Text(
                if (checked) "Selecionado" else "Selecionar",
                color = if (checked) Gold else Muted,
                fontWeight = if (checked) FontWeight.Bold else FontWeight.Normal,
                fontSize = 12.5.sp,
            )
        }
    }
}

@Composable
internal fun MigrationResultCard(vm: AppViewModel, cloud: CloudManager) {
    val state = cloud.migrationState ?: return
    val busy = cloud.busy
    val migrating = cloud.migrating
    val loading = cloud.migrationLoading
    var pinTarget by remember(state.uid) { mutableStateOf<CloudMigrationItem?>(null) }

    val total = state.items.size
    val done = state.items.count { it.status == CloudMigrationItemStatus.DONE }
    val pending = state.items.count { it.status == CloudMigrationItemStatus.PENDING }
    val title = if (state.hasPending) "Migração de perfis" else "Resultado da migração"

    AccountCard(title) {
        val progress = when {
            migrating -> "$done de $total perfis migrados. Migrando..."
            pending > 0 -> "$done de $total perfis migrados. $pending aguardando."
            else -> "$done de $total perfis migrados."
        }
        Text(
            progress,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        state.items.forEach { item ->
            key(item.profileId) {
                MigrationResultRow(
                    item = item,
                    migrating = migrating,
                    onUnlock = { pinTarget = item },
                    unlockEnabled = !busy && !migrating && !loading,
                )
            }
        }
        cloud.migrationNotice?.takeIf { it.isNotBlank() }?.let {
            Text(
                it,
                color = Muted,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        cloud.migrationError?.takeIf { it.isNotBlank() }?.let { ErrorLine(it) }
        if (state.hasPending) {
            Text(
                "Os já migrados continuam na conta. Os pendentes podem ser retomados quando você quiser.",
                color = Subtle,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
            if (!migrating) {
                AccountButton(
                    text = if (loading) "Verificando..." else "Tentar agora",
                    onClick = { cloud.resumeMigration() },
                    enabled = !busy && !loading,
                )
                AccountButton(
                    text = "Deixar para depois",
                    onClick = { cloud.cancelPendingMigration() },
                    enabled = !busy && !loading,
                    primary = false,
                )
                Text(
                    "Deixar para depois cancela só os perfis pendentes: eles continuam guardados " +
                        "só neste aparelho, sem vínculo com a conta.",
                    color = Subtle,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        } else {
            if (done > 0) {
                Text(
                    "Seus dados continuam guardados neste aparelho. Perfis não selecionados também " +
                        "continuam só aqui.",
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            }
            AccountButton(
                text = "Concluir",
                onClick = { cloud.dismissMigrationResult() },
                enabled = !busy && !migrating && !loading,
            )
        }
    }

    pinTarget?.let { item ->
        key(item.profileId) {
            MigrationPinDialog(
                vm = vm,
                cloud = cloud,
                profileId = item.profileId,
                name = item.name,
                onDismiss = { pinTarget = null },
            )
        }
    }
}

@Composable
private fun MigrationResultRow(
    item: CloudMigrationItem,
    migrating: Boolean,
    onUnlock: () -> Unit,
    unlockEnabled: Boolean,
) {
    val pendingPin = item.status == CloudMigrationItemStatus.PENDING &&
        item.lastError == "pin_required"
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
            .background(Panel2).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(item.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            val status = migrationItemStatusText(item, migrating)
            Text(
                status.first,
                color = status.second,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            val detail = migrationItemDetail(item, migrating)
            if (detail.isNotEmpty()) {
                Text(detail, color = Muted, fontSize = 12.sp, lineHeight = 16.sp)
            }
        }
        if (pendingPin) {
            AccountButton(
                text = "Desbloquear",
                onClick = onUnlock,
                enabled = unlockEnabled,
                primary = false,
            )
        }
    }
}

@Composable
internal fun MigrationReopenCard(cloud: CloudManager, count: Int) {
    AccountCard("Perfis neste aparelho") {
        Text(
            when {
                count == 0 -> "Você tem perfis protegidos por PIN neste aparelho que ainda não estão na conta."
                count == 1 -> "Você tem 1 perfil neste aparelho que ainda não está na conta."
                else -> "Você tem $count perfis neste aparelho que ainda não estão na conta."
            },
            color = Muted,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
        AccountButton(
            text = when {
                count == 0 -> "Migrar perfis locais"
                count == 1 -> "Migrar perfil local (1)"
                else -> "Migrar perfis locais ($count)"
            },
            onClick = { cloud.openMigrationOffer() },
            enabled = !cloud.busy && !cloud.migrating && !cloud.migrationLoading,
            primary = false,
        )
    }
}

@Composable
private fun MigrationConfirmDialog(
    accountLabel: String,
    selected: List<CloudMigrationCandidate>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    if (BuildConfig.TV) {
        LaunchedEffect(Unit) {
            delay(100)
            runCatching { focus.requestFocus() }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF2B2B2B),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = {
            Text(
                if (selected.size == 1) "Sincronizar este perfil" else "Migrar perfis selecionados",
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Enviar para $accountLabel:",
                    color = Muted,
                    fontSize = 13.sp,
                )
                selected.forEach { c ->
                    Text("• ${c.name}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(
                    "Vão histórico, minha lista, avaliações, trailers e preferências de cada perfil. " +
                        "PIN, fotos, buscas e downloads nunca saem do aparelho. " +
                        "Os dados locais continuam guardados neste aparelho.",
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
            ) { Text("Enviar agora", color = Gold, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .focusRequester(focus)
                    .tvFocusRing(RoundedCornerShape(8.dp)),
            ) { Text("Voltar", color = Color.White) }
        },
    )
}

@Composable
private fun MigrationPinDialog(
    vm: AppViewModel,
    cloud: CloudManager,
    profileId: String,
    name: String,
    onDismiss: () -> Unit,
) {
    val initialLock = remember(profileId) {
        vm.pinLockedMs(name).takeIf { it > 0L }?.let { vm.pinLockedText(it) }
    }
    var input by remember(profileId) { mutableStateOf("") }
    var message by remember(profileId) { mutableStateOf(initialLock) }
    var verifying by remember(profileId) { mutableStateOf(false) }
    var open by remember(profileId) { mutableStateOf(true) }
    val focus = remember(profileId) { FocusRequester() }
    if (BuildConfig.TV) {
        LaunchedEffect(profileId) {
            delay(80)
            runCatching { focus.requestFocus() }
        }
    }
    fun dismiss() {
        if (verifying) return
        open = false
        onDismiss()
    }
    fun submit() {
        if (verifying || input.length != 4) return
        verifying = true
        message = null
        val pin = input
        input = ""
        cloud.authorizeMigrationProfile(profileId, pin) { result ->
            if (!open) return@authorizeMigrationProfile
            verifying = false
            when (result) {
                is PinResult.Ok -> {
                    open = false
                    onDismiss()
                }
                is PinResult.Wrong -> {
                    message = "PIN incorreto."
                }
                is PinResult.Locked -> {
                    message = vm.pinLockedText(result.remainingMs)
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = { dismiss() },
        containerColor = Color(0xFF2B2B2B),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = { Text("Desbloquear “$name”", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(
                    "Digite o PIN deste perfil para autorizar só ele nesta sessão. " +
                        "O PIN não é enviado para a nuvem.",
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it.filter(Char::isDigit).take(4)
                        message = null
                    },
                    singleLine = true,
                    enabled = !verifying,
                    isError = message != null,
                    label = { Text("PIN de 4 dígitos") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = if (BuildConfig.TV) Modifier.focusRequester(focus) else Modifier,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = if (BuildConfig.TV) Color.White else Gold,
                        unfocusedBorderColor = Muted,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        cursorColor = Gold,
                    ),
                )
                if (verifying) {
                    Text(
                        "Verificando...",
                        color = Muted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 6.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                message?.let {
                    Text(
                        it,
                        color = CloudErrorRed,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 6.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { submit() },
                enabled = !verifying && input.length == 4,
                modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
            ) {
                Text(
                    if (verifying) "Verificando..." else "Desbloquear",
                    color = if (!verifying && input.length == 4) Gold else Muted,
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = { dismiss() },
                enabled = !verifying,
                modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
            ) { Text("Cancelar", color = Color.White) }
        },
    )
}

private fun summaryText(s: CloudMigrationSummary): String {
    val parts = ArrayList<String>(4)
    if (s.historyCount > 0) parts += "Histórico: ${s.historyCount}"
    if (s.savedCount > 0) parts += "Minha lista: ${s.savedCount}"
    if (s.ratingCount > 0) parts += "Avaliações: ${s.ratingCount}"
    if (s.trailerCount > 0) parts += "Trailers: ${s.trailerCount}"
    return if (parts.isEmpty()) "Sem histórico, lista ou avaliações para enviar" else parts.joinToString(" · ")
}

private fun migrationItemStatusText(
    item: CloudMigrationItem,
    migrating: Boolean,
): Pair<String, Color> = when (item.status) {
    CloudMigrationItemStatus.DONE -> "Migrado para a conta." to Muted
    CloudMigrationItemStatus.CONFLICT -> "Conflito com a nuvem — não foi alterado." to CloudErrorRed
    CloudMigrationItemStatus.CANCELLED -> "Cancelado — este perfil continua só neste aparelho." to Muted
    CloudMigrationItemStatus.FAILED -> when (item.lastError) {
        "remote_deleted" -> "Excluído na nuvem — não será restaurado." to CloudErrorRed
        "local_missing" -> "Não está mais neste aparelho." to CloudErrorRed
        "other_account" -> "Já está ligado a outra conta neste aparelho." to CloudErrorRed
        else -> "Não foi possível concluir agora." to CloudErrorRed
    }
    CloudMigrationItemStatus.PENDING -> when {
        item.lastError == "pin_required" -> "Protegido por PIN." to Muted
        item.lastError == "offline" -> "Sem conexão — continua quando a internet voltar." to Muted
        migrating -> "Migrando..." to Muted
        else -> "Aguardando." to Muted
    }
}

private fun migrationItemDetail(item: CloudMigrationItem, migrating: Boolean): String = when {
    item.status == CloudMigrationItemStatus.CONFLICT ->
        "Já existe na nuvem com dados diferentes. Nada foi alterado para não sobrescrever."
    item.status == CloudMigrationItemStatus.FAILED && item.lastError == "backup_failed" ->
        "Não foi possível guardar uma cópia de segurança neste aparelho antes de enviar. Tente novamente."
    item.status == CloudMigrationItemStatus.FAILED && item.lastError == "sync_failed" ->
        "A nuvem recusou ou não respondeu como esperado. Tente novamente."
    item.status == CloudMigrationItemStatus.PENDING && item.lastError == "pin_required" ->
        "Desbloqueie este perfil para continuar. O PIN não sai do aparelho."
    item.status == CloudMigrationItemStatus.PENDING && item.lastError == "offline" ->
        "Os dados locais continuam guardados. A migração retoma sozinha ao reconectar."
    item.status == CloudMigrationItemStatus.PENDING && item.lastError == null && migrating ->
        "Enviando os dados deste perfil para a conta..."
    else -> ""
}
