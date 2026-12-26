package com.lumen.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.BuildConfig
import com.lumen.app.ParentalPolicy
import com.lumen.app.PinResult
import kotlinx.coroutines.delay

internal const val NEED_GUARDIAN_PIN_MSG =
    "Configure um PIN em um perfil responsável antes de adicionar perfis."

/**
 * Diálogo único de PIN para entrar, editar, renomear ou excluir um perfil.
 * A conferência passa pelo AppViewModel, a mesma usada pelas ações protegidas.
 */
@Composable
internal fun ProfilePinDialog(
    vm: AppViewModel,
    name: String,
    title: String = "Perfil bloqueado",
    onDismiss: () -> Unit,
    onOk: (String) -> Unit,
) {
    val initialLock = remember(name) {
        vm.pinLockedMs(name).takeIf { it > 0L }?.let { vm.pinLockedText(it) }
    }
    var input by remember(name) { mutableStateOf("") }
    var error by remember(name) { mutableStateOf(initialLock != null) }
    var message by remember(name) { mutableStateOf(initialLock) }
    val focus = remember { FocusRequester() }
    if (BuildConfig.TV) {
        LaunchedEffect(name) {
            delay(80)
            runCatching { focus.requestFocus() }
        }
    }
    fun confirm() {
        when (val r = vm.verifyProfilePin(name, input)) {
            is PinResult.Ok -> { error = false; message = null; onOk(input) }
            is PinResult.Locked -> { error = true; message = vm.pinLockedText(r.remainingMs); input = "" }
            is PinResult.Wrong -> { error = true; message = null; input = "" }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF2B2B2B),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            androidx.compose.foundation.layout.Column {
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it.filter(Char::isDigit).take(4)
                        error = false; message = null
                    },
                    singleLine = true,
                    isError = error,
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
                if (error) {
                    Text(
                        message ?: "PIN incorreto.",
                        color = Color(0xFFFF6B6B),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
                onClick = { confirm() },
            ) { Text("Confirmar", color = Gold, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(
                modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
                onClick = onDismiss,
            ) { Text("Cancelar", color = Color.White) }
        },
    )
}

/**
 * Pede o PIN de um perfil responsável antes de criar um perfil novo. Só é
 * mostrado quando [AppViewModel.createGuard] exige PIN; o bloqueio progressivo
 * vale para o conjunto de perfis com PIN.
 */
@Composable
internal fun GuardianPinDialog(
    vm: AppViewModel,
    onDismiss: () -> Unit,
    onOk: (String) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    if (BuildConfig.TV) {
        LaunchedEffect(Unit) {
            delay(80)
            runCatching { focus.requestFocus() }
        }
    }
    fun confirm() {
        when (val r = vm.verifyGuardianPin(input)) {
            is PinResult.Ok -> { message = null; onOk(input) }
            is PinResult.Locked -> { message = vm.pinLockedText(r.remainingMs); input = "" }
            is PinResult.Wrong -> {
                message = if (vm.createGuard() == ParentalPolicy.CreateGuard.BlockedNoGuardian) NEED_GUARDIAN_PIN_MSG
                else "PIN do responsável incorreto."
                input = ""
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF2B2B2B),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = { Text("PIN do responsável", fontWeight = FontWeight.Bold) },
        text = {
            androidx.compose.foundation.layout.Column {
                Text(
                    "Para adicionar um perfil, informe o PIN de um perfil responsável.",
                    color = Color(0xFFCFCFCF), fontSize = 13.5.sp,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it.filter(Char::isDigit).take(4)
                        message = null
                    },
                    singleLine = true,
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
                message?.let {
                    Text(
                        it,
                        color = Color(0xFFFF6B6B),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
                onClick = { confirm() },
            ) { Text("Confirmar", color = Gold, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(
                modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)),
                onClick = onDismiss,
            ) { Text("Cancelar", color = Color.White) }
        },
    )
}
