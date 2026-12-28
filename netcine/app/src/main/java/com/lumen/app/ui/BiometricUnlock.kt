package com.lumen.app.ui

import android.content.Context
import androidx.biometric.AuthenticationRequest
import androidx.biometric.AuthenticationRequest.Biometric
import androidx.biometric.AuthenticationResult
import androidx.biometric.BiometricManager
import androidx.biometric.compose.rememberAuthenticationLauncher
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.lumen.app.BuildConfig

/** Existe sensor biométrico forte utilizável neste aparelho? Na TV nunca: lá só há PIN. */
internal fun biometricAvailable(ctx: Context): Boolean {
    if (BuildConfig.TV) return false
    return runCatching {
        BiometricManager.from(ctx)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }.getOrDefault(false)
}

/**
 * Fluxo "tocar no perfil → prompt nativo de digital → sucesso ou fallback".
 *
 * O próprio sistema desenha o pop-up de acordo com o aparelho (sensor na tela, na
 * lateral ou no botão) e oferece "Usar PIN" como opção negativa. Sucesso, erro,
 * cancelamento, "Usar PIN" ou ausência de sensor sempre terminam em [onSuccess] ou
 * [onFallback] (nunca deixam a tela travada). Quem chama revalida a política no
 * ViewModel; o fallback abre o diálogo de PIN do perfil.
 */
@Composable
internal fun rememberBiometricUnlock(
    onSuccess: (String) -> Unit,
    onFallback: (String) -> Unit,
): (String) -> Unit {
    val ctx = LocalContext.current
    var pending by remember { mutableStateOf<String?>(null) }
    val success by rememberUpdatedState(onSuccess)
    val fallback by rememberUpdatedState(onFallback)
    val launcher = rememberAuthenticationLauncher { result ->
        val name = pending
        pending = null
        if (name != null) {
            if (result is AuthenticationResult.Success) success(name) else fallback(name)
        }
    }
    val available = remember(ctx) { biometricAvailable(ctx) }
    return remember(launcher, available) {
        { name: String ->
            if (!available) {
                fallback(name)
            } else {
                pending = name
                val request = AuthenticationRequest.biometricRequest(
                    title = "Desbloquear perfil",
                    Biometric.Fallback.CustomOption("Usar PIN", Biometric.Fallback.ICON_TYPE_PASSWORD),
                ) {
                    setMinStrength(Biometric.Strength.Class3())
                    setSubtitle("Use sua digital para entrar em $name.")
                }
                runCatching { launcher.launch(request) }.onFailure {
                    pending = null
                    fallback(name)
                }
            }
        }
    }
}
