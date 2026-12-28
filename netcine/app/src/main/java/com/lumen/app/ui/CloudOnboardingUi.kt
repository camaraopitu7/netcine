package com.lumen.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.BuildConfig
import com.lumen.app.cloud.CloudAccountLookup
import com.lumen.app.cloud.CloudManager
import com.lumen.app.cloud.CloudSession
import kotlinx.coroutines.delay

/** Crédito discreto do desenvolvedor nas telas iniciais (nome do GitHub, sem @). */
internal const val NC_DEV_CREDIT = "camaraopitu7"

internal const val NC_WELCOME_TITLE = "Filmes, séries e muito mais, sem limites."
internal const val NC_WELCOME_BODY = "Assista onde e quando quiser, direto no seu celular."
internal const val NC_LOCAL_ONLY_TITLE = "Continuar sem conta?"
internal const val NC_LOCAL_ONLY_BODY =
    "Sem uma conta, seus perfis, listas, histórico e preferências ficam salvos apenas neste " +
        "aparelho e não são sincronizados na nuvem."

private val OnboardingFieldBg = Color(0xFF161616)
private val OnboardingBorder = Color(0xFF6A6A6A)
private val OnboardingGradient = Color(0xFF3C0A0E)
private val OnboardingGradientMid = Color(0xFF190406)

private enum class AuthScreen { Welcome, Email, Login, Create, ConfirmEmail, LocalOnly }

/**
 * Porta de entrada da conta na nuvem (somente celular e somente com Supabase configurado).
 *
 * - Sem sessão: boas-vindas → e-mail/Google → (conta existente) senha ou (conta nova)
 *   criar senha → confirmação por código de 6 dígitos quando o servidor exige confirmação.
 * - "Continuar sem conta" (abaixo do Google) abre uma confirmação explícita antes de
 *   seguir só com os dados locais.
 * - Com sessão vinda deste fluxo: se houver perfis locais, mostra a oferta/resultado de
 *   migração antes do seletor; sem perfis locais (instalação limpa/dados apagados),
 *   consulta os perfis da conta na nuvem e oferece restaurá-los antes do seletor.
 *   Sem perfis para restaurar (ou ao pular), segue para o seletor.
 * - "Continuar sem conta" e a seta de voltar da tela de e-mail encerram o fluxo sem persistir
 *   dispensa: a cada abertura sem sessão o onboarding aparece de novo.
 */
@Composable
internal fun CloudOnboardingGate(
    vm: AppViewModel,
    cloud: CloudManager,
    onFinished: () -> Unit,
) {
    val session = cloud.session
    if (session != null) {
        if (session.emailVerified) {
            CloudPostLoginGate(vm, cloud, session, onFinished)
        } else {
            UnverifiedEmailGate(cloud, session)
        }
    } else {
        CloudAuthFlow(vm, cloud, onSkip = {
            cloud.clearAccountCheck()
            cloud.clearMessages()
            onFinished()
        })
    }
}

@Composable
private fun CloudAuthFlow(
    vm: AppViewModel,
    cloud: CloudManager,
    onSkip: () -> Unit,
) {
    var screen by remember {
        mutableStateOf(
            if (cloud.pendingVerificationEmail != null) AuthScreen.ConfirmEmail else AuthScreen.Welcome,
        )
    }
    var email by remember { mutableStateOf(cloud.pendingVerificationEmail.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    val busy = cloud.busy
    val hasLocalProfiles = vm.profiles.isNotEmpty()
    val context = LocalContext.current
    val emailFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }

    fun resetFields() {
        password = ""
        confirmPassword = ""
        localError = null
    }

    LaunchedEffect(cloud.accountCheck) {
        val check = cloud.accountCheck ?: return@LaunchedEffect
        email = check.email
        resetFields()
        cloud.clearMessages()
        screen = if (check.lookup.exists) AuthScreen.Login else AuthScreen.Create
    }

    LaunchedEffect(cloud.pendingVerificationEmail) {
        val pending = cloud.pendingVerificationEmail
        if (pending != null && cloud.session == null) {
            email = pending
            resetFields()
            screen = AuthScreen.ConfirmEmail
        }
    }

    fun submitEmail() {
        if (busy) return
        val invalid = ncValidateEmail(email)
        localError = invalid
        if (invalid == null) {
            cloud.clearPendingVerification()
            resetFields()
            cloud.checkAccount(email.trim())
        }
    }

    fun submitLogin() {
        if (busy) return
        val invalid = ncValidateEmail(email)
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
        val invalid = ncValidateEmail(email)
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

    fun goToEmail(clearPending: Boolean = false) {
        if (clearPending) cloud.clearPendingVerification()
        cloud.clearAccountCheck()
        cloud.clearMessages()
        resetFields()
        screen = AuthScreen.Email
    }

    fun goToWelcome() {
        cloud.clearAccountCheck()
        cloud.clearMessages()
        resetFields()
        screen = AuthScreen.Welcome
    }

    BackHandler(enabled = screen != AuthScreen.Welcome) {
        when (screen) {
            AuthScreen.Email -> goToWelcome()
            AuthScreen.ConfirmEmail -> goToEmail(clearPending = true)
            AuthScreen.Login, AuthScreen.Create, AuthScreen.LocalOnly -> goToEmail()
            AuthScreen.Welcome -> Unit
        }
    }

    OnboardingBackdrop {
        Crossfade(targetState = screen, animationSpec = tween(220), label = "onboarding") { current ->
            when (current) {
                AuthScreen.Welcome -> WelcomeStep(
                    hasLocalProfiles = hasLocalProfiles,
                    onContinue = {
                        resetFields()
                        cloud.clearMessages()
                        screen = AuthScreen.Email
                    },
                )

                AuthScreen.Email -> EmailStep(
                    email = email,
                    onEmailChange = {
                        email = it
                        localError = null
                    },
                    emailFocus = emailFocus,
                    localError = localError,
                    busy = busy,
                    googleAvailable = cloud.googleAvailable,
                    error = cloud.errorMessage,
                    status = cloud.statusMessage,
                    onBack = { goToWelcome() },
                    onSubmit = { submitEmail() },
                    onContinueWithoutAccount = {
                        if (!busy) {
                            localError = null
                            cloud.clearMessages()
                            screen = AuthScreen.LocalOnly
                        }
                    },
                    onGoogle = {
                        if (!busy) {
                            localError = null
                            cloud.clearMessages()
                            cloud.startGoogleSignIn(context)
                        }
                    },
                )

                AuthScreen.Login -> LoginStep(
                    email = email,
                    lookup = cloud.accountCheck?.lookup,
                    password = password,
                    onPasswordChange = { password = it; localError = null },
                    passwordFocus = passwordFocus,
                    localError = localError,
                    busy = busy,
                    googleAvailable = cloud.googleAvailable,
                    error = cloud.errorMessage,
                    status = cloud.statusMessage,
                    onBack = { goToEmail() },
                    onChangeEmail = { goToEmail() },
                    onSubmit = { submitLogin() },
                    onForgot = {
                        if (!busy) {
                            val invalid = ncValidateEmail(email)
                            localError = invalid
                            if (invalid == null) {
                                cloud.clearMessages()
                                cloud.sendPasswordReset(email.trim())
                            }
                        }
                    },
                    onGoogle = {
                        if (!busy) {
                            localError = null
                            cloud.clearMessages()
                            cloud.startGoogleSignIn(context)
                        }
                    },
                )

                AuthScreen.Create -> CreateStep(
                    email = email,
                    password = password,
                    onPasswordChange = { password = it; localError = null },
                    confirmPassword = confirmPassword,
                    onConfirmPasswordChange = { confirmPassword = it; localError = null },
                    passwordFocus = passwordFocus,
                    confirmFocus = confirmFocus,
                    localError = localError,
                    busy = busy,
                    emailConfirmationRequired = cloud.emailConfirmationRequired,
                    error = cloud.errorMessage,
                    onBack = { goToEmail() },
                    onChangeEmail = { goToEmail() },
                    onSubmit = { submitCreate() },
                )

                AuthScreen.ConfirmEmail -> ConfirmEmailStep(
                    email = cloud.pendingVerificationEmail ?: email.trim(),
                    busy = busy,
                    error = cloud.errorMessage,
                    status = cloud.statusMessage,
                    onBack = { goToEmail(clearPending = true) },
                    onResend = {
                        if (!busy) {
                            cloud.clearMessages()
                            cloud.resendVerification()
                        }
                    },
                    onConfirm = { code ->
                        if (!busy) {
                            cloud.clearMessages()
                            cloud.confirmSignupCode(code)
                        }
                    },
                    onChangeEmail = { goToEmail(clearPending = true) },
                )

                AuthScreen.LocalOnly -> LocalOnlyStep(
                    onBack = { goToEmail() },
                    onConfirm = { if (!busy) onSkip() },
                )
            }
        }
    }
}

/**
 * Overlay de recuperação de senha: digita o código OTP de 6 dígitos enviado por e-mail e
 * define a nova senha. Nunca aceita tokens vindos de deep link (esquema interceptável).
 */
@Composable
internal fun PasswordResetGate(cloud: CloudManager) {
    val busy = cloud.busy
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    val passwordFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }
    val resetEmail = cloud.passwordResetEmail?.takeIf { it.isNotBlank() }

    fun cancel() {
        localError = null
        cloud.clearMessages()
        cloud.cancelPasswordReset()
    }
    BackHandler(enabled = true) { if (!busy) cancel() }

    fun submit() {
        if (busy) return
        localError = when {
            code.length != 6 -> "Digite o código de 6 dígitos enviado por e-mail."
            password.length < 6 -> "A senha precisa ter pelo menos 6 caracteres."
            password != confirmPassword -> "As senhas não são iguais."
            else -> null
        }
        if (localError == null) {
            cloud.clearMessages()
            cloud.resetPasswordWithCode(code, password)
        }
    }

    OnboardingBackdrop {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp),
        ) {
            Spacer(Modifier.height(20.dp))
            NetcineLogo(height = 27.dp)
            Spacer(Modifier.height(56.dp))
            Text(
                text = "Redefina sua senha",
                color = Color.White,
                fontSize = 31.sp,
                lineHeight = 35.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.4).sp,
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = "Enviamos um código de 6 dígitos para redefinir a senha da sua conta Netcine. " +
                    "Digite o código e crie a nova senha.",
                color = Muted,
                fontSize = 16.sp,
                lineHeight = 23.sp,
            )
            resetEmail?.let {
                Spacer(Modifier.height(10.dp))
                Text("Conta: $it", color = Subtle, fontSize = 14.sp, lineHeight = 20.sp)
            }
            Spacer(Modifier.height(22.dp))
            OtpCodeField(
                code = code,
                onCodeChange = { code = it; localError = null },
                enabled = !busy,
                autoFocus = !BuildConfig.TV,
            )
            Spacer(Modifier.height(16.dp))
            OnboardingTextField(
                value = password,
                onValueChange = { password = it; localError = null },
                placeholder = "Nova senha",
                enabled = !busy,
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Next,
                onImeAction = { runCatching { confirmFocus.requestFocus() } },
                isPassword = true,
                modifier = Modifier.focusRequester(passwordFocus),
            )
            Spacer(Modifier.height(12.dp))
            OnboardingTextField(
                value = confirmPassword,
                onValueChange = { confirmPassword = it; localError = null },
                placeholder = "Confirmar nova senha",
                enabled = !busy,
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
                onImeAction = { submit() },
                isPassword = true,
                modifier = Modifier.focusRequester(confirmFocus),
            )
            localError?.let {
                Spacer(Modifier.height(8.dp))
                OnboardingError(it)
            }
            cloud.errorMessage?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(8.dp))
                OnboardingError(it)
            }
            cloud.statusMessage?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
            }
            Spacer(Modifier.height(16.dp))
            OnboardingPrimaryButton(
                text = if (busy) "Salvando..." else "Salvar nova senha",
                enabled = !busy,
                onClick = { submit() },
            )
            Spacer(Modifier.height(10.dp))
            OnboardingSecondaryButton(
                text = "Reenviar código",
                enabled = !busy && resetEmail != null,
                onClick = {
                    localError = null
                    cloud.clearMessages()
                    cloud.sendPasswordReset(resetEmail.orEmpty())
                },
            )
            Spacer(Modifier.height(8.dp))
            OnboardingLink(
                text = "Cancelar",
                enabled = !busy,
                onClick = { cancel() },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            Spacer(Modifier.height(52.dp))
        }
    }
}

// ---------------------------------------------------------------- telas

@Composable
private fun WelcomeStep(
    hasLocalProfiles: Boolean,
    onContinue: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
    ) {
        Spacer(Modifier.height(20.dp))
        NetcineLogo(height = 30.dp)
        Spacer(Modifier.height(64.dp))
        Text(
            text = "BEM-VINDO AO NETCINE",
            color = Gold,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.4.sp,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = NC_WELCOME_TITLE,
            color = Color.White,
            fontSize = 38.sp,
            lineHeight = 42.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.8).sp,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = NC_WELCOME_BODY,
            color = Muted,
            fontSize = 17.sp,
            lineHeight = 24.sp,
        )
        Spacer(Modifier.height(30.dp))
        WelcomeHighlight("Grátis e sem anúncios")
        WelcomeHighlight("Perfis separados para cada pessoa")
        WelcomeHighlight("Assista no celular e continue na TV")
        Spacer(Modifier.height(36.dp))
        OnboardingPrimaryButton(text = "Vamos lá", onClick = onContinue)
        Spacer(Modifier.height(12.dp))
        Text(
            text = if (hasLocalProfiles) {
                "Seus perfis e histórico deste aparelho continuam salvos. Entre para sincronizar."
            } else {
                "Na próxima tela você entra, cria sua conta ou continua sem conta."
            },
            color = Subtle,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(64.dp))
    }
}

@Composable
private fun WelcomeHighlight(text: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = "✓",
            color = Gold,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(end = 10.dp),
        )
        Text(text, color = Muted, fontSize = 15.sp, lineHeight = 21.sp)
    }
}

@Composable
private fun EmailStep(
    email: String,
    onEmailChange: (String) -> Unit,
    emailFocus: FocusRequester,
    localError: String?,
    busy: Boolean,
    googleAvailable: Boolean,
    error: String?,
    status: String?,
    onBack: () -> Unit,
    onSubmit: () -> Unit,
    onContinueWithoutAccount: () -> Unit,
    onGoogle: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp),
    ) {
        OnboardingTopBar(onBack = onBack)
        Spacer(Modifier.height(40.dp))
        Text(
            text = "Entre ou crie sua conta",
            color = Color.White,
            fontSize = 31.sp,
            lineHeight = 35.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.4).sp,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Digite seu e-mail para entrar ou criar sua conta. Você também pode continuar com o Google.",
            color = Muted,
            fontSize = 16.sp,
            lineHeight = 23.sp,
        )
        Spacer(Modifier.height(28.dp))
        OnboardingTextField(
            value = email,
            onValueChange = { value ->
                onEmailChange(ncSanitizeEmailInput(value))
            },
            placeholder = "E-mail",
            enabled = !busy,
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Done,
            onImeAction = onSubmit,
            modifier = Modifier.focusRequester(emailFocus),
        )
        localError?.let {
            Spacer(Modifier.height(8.dp))
            OnboardingError(it)
        }
        error?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(8.dp))
            OnboardingError(it)
        }
        status?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
        }
        Spacer(Modifier.height(14.dp))
        OnboardingPrimaryButton(
            text = if (busy) "Verificando..." else "Continuar",
            enabled = !busy,
            onClick = onSubmit,
        )
        if (googleAvailable) {
            Spacer(Modifier.height(14.dp))
            Text(
                "ou",
                color = Subtle,
                fontSize = 13.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            Spacer(Modifier.height(10.dp))
            GoogleCard(enabled = !busy, onClick = onGoogle)
        }
        Spacer(Modifier.height(10.dp))
        OnboardingSecondaryButton(
            text = "Continuar sem conta",
            enabled = !busy,
            onClick = onContinueWithoutAccount,
        )
        Spacer(Modifier.height(52.dp))
    }
}

@Composable
private fun LocalOnlyStep(
    onBack: () -> Unit,
    onConfirm: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp),
    ) {
        OnboardingTopBar(onBack = onBack)
        Spacer(Modifier.height(40.dp))
        Text(
            text = NC_LOCAL_ONLY_TITLE,
            color = Color.White,
            fontSize = 31.sp,
            lineHeight = 35.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.4).sp,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = NC_LOCAL_ONLY_BODY,
            color = Muted,
            fontSize = 16.sp,
            lineHeight = 23.sp,
        )
        Spacer(Modifier.height(18.dp))
        WelcomeHighlight("Seus dados ficam salvos somente neste aparelho.")
        WelcomeHighlight("Se trocar de aparelho ou desinstalar o aplicativo, perfis, listas e histórico não serão recuperados.")
        WelcomeHighlight("Você pode criar sua conta depois, quando quiser.")
        Spacer(Modifier.height(28.dp))
        OnboardingPrimaryButton(text = "Continuar sem conta", onClick = onConfirm)
        Spacer(Modifier.height(10.dp))
        OnboardingSecondaryButton(text = "Voltar e criar conta", onClick = onBack)
        Spacer(Modifier.height(52.dp))
    }
}

@Composable
private fun EmailPill(email: String, busy: Boolean, onChange: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(5.dp))
            .background(Color(0xFF2B2B2B))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = email,
            color = Color.White,
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.size(12.dp))
        Text(
            text = "Trocar",
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            textDecoration = TextDecoration.Underline,
            modifier = Modifier
                .clip(RoundedCornerShape(4.dp))
                .clickable(enabled = !busy, role = Role.Button) { onChange() }
                .padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun LoginStep(
    email: String,
    lookup: CloudAccountLookup?,
    password: String,
    onPasswordChange: (String) -> Unit,
    passwordFocus: FocusRequester,
    localError: String?,
    busy: Boolean,
    googleAvailable: Boolean,
    error: String?,
    status: String?,
    onBack: () -> Unit,
    onChangeEmail: () -> Unit,
    onSubmit: () -> Unit,
    onForgot: () -> Unit,
    onGoogle: () -> Unit,
) {
    val canUsePassword = lookup?.hasPassword != false
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp),
    ) {
        OnboardingTopBar(onBack = onBack)
        Spacer(Modifier.height(40.dp))
        Text(
            text = "Entrar na sua conta",
            color = Color.White,
            fontSize = 31.sp,
            lineHeight = 35.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.4).sp,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Já existe uma conta com este e-mail. Digite sua senha para entrar.",
            color = Muted,
            fontSize = 16.sp,
            lineHeight = 23.sp,
        )
        Spacer(Modifier.height(22.dp))
        EmailPill(email = email, busy = busy, onChange = onChangeEmail)
        Spacer(Modifier.height(18.dp))
        if (canUsePassword) {
            OnboardingTextField(
                value = password,
                onValueChange = onPasswordChange,
                placeholder = "Senha",
                enabled = !busy,
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
                onImeAction = onSubmit,
                isPassword = true,
                modifier = Modifier.focusRequester(passwordFocus),
            )
            Spacer(Modifier.height(6.dp))
            OnboardingLink(
                text = "Esqueci a senha",
                enabled = !busy,
                onClick = onForgot,
                modifier = Modifier.align(Alignment.End),
            )
        } else {
            Text(
                if (googleAvailable) {
                    "Esta conta foi criada com o Google. Use “Continuar com Google” para entrar."
                } else {
                    "Esta conta foi criada com o Google. Toque em “Esqueci a senha” para criar uma senha e entrar por e-mail."
                },
                color = Muted,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            )
            Spacer(Modifier.height(6.dp))
            OnboardingLink(
                text = "Esqueci a senha",
                enabled = !busy,
                onClick = onForgot,
                modifier = Modifier.align(Alignment.Start),
            )
        }
        localError?.let {
            Spacer(Modifier.height(8.dp))
            OnboardingError(it)
        }
        error?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(8.dp))
            OnboardingError(it)
        }
        status?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
        }
        if (canUsePassword) {
            Spacer(Modifier.height(14.dp))
            OnboardingPrimaryButton(
                text = if (busy) "Entrando..." else "Entrar",
                enabled = !busy && password.isNotEmpty(),
                onClick = onSubmit,
            )
        }
        if (googleAvailable) {
            Spacer(Modifier.height(14.dp))
            GoogleCard(enabled = !busy, onClick = onGoogle)
        }
        Spacer(Modifier.height(52.dp))
    }
}

@Composable
private fun CreateStep(
    email: String,
    password: String,
    onPasswordChange: (String) -> Unit,
    confirmPassword: String,
    onConfirmPasswordChange: (String) -> Unit,
    passwordFocus: FocusRequester,
    confirmFocus: FocusRequester,
    localError: String?,
    busy: Boolean,
    emailConfirmationRequired: Boolean,
    error: String?,
    onBack: () -> Unit,
    onChangeEmail: () -> Unit,
    onSubmit: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp),
    ) {
        OnboardingTopBar(onBack = onBack)
        Spacer(Modifier.height(40.dp))
        Text(
            text = "Crie sua senha",
            color = Color.White,
            fontSize = 31.sp,
            lineHeight = 35.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.4).sp,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = if (emailConfirmationRequired) {
                "Ainda não há conta com este e-mail. Crie uma senha com pelo menos 6 caracteres. " +
                    "Depois enviaremos um código de 6 dígitos para ativar sua conta."
            } else {
                "Ainda não há conta com este e-mail. Crie uma senha com pelo menos 6 caracteres " +
                    "para ativar sua conta agora."
            },
            color = Muted,
            fontSize = 16.sp,
            lineHeight = 23.sp,
        )
        Spacer(Modifier.height(22.dp))
        EmailPill(email = email, busy = busy, onChange = onChangeEmail)
        Spacer(Modifier.height(18.dp))
        OnboardingTextField(
            value = password,
            onValueChange = onPasswordChange,
            placeholder = "Criar senha",
            enabled = !busy,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Next,
            onImeAction = { runCatching { confirmFocus.requestFocus() } },
            isPassword = true,
            modifier = Modifier.focusRequester(passwordFocus),
        )
        Spacer(Modifier.height(12.dp))
        OnboardingTextField(
            value = confirmPassword,
            onValueChange = onConfirmPasswordChange,
            placeholder = "Confirmar senha",
            enabled = !busy,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done,
            onImeAction = onSubmit,
            isPassword = true,
            modifier = Modifier.focusRequester(confirmFocus),
        )
        localError?.let {
            Spacer(Modifier.height(8.dp))
            OnboardingError(it)
        }
        error?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(8.dp))
            OnboardingError(it)
        }
        Spacer(Modifier.height(14.dp))
        OnboardingPrimaryButton(
            text = if (busy) "Criando conta..." else "Criar conta",
            enabled = !busy,
            onClick = onSubmit,
        )
        Spacer(Modifier.height(52.dp))
    }
}

@Composable
private fun ConfirmEmailStep(
    email: String,
    busy: Boolean,
    error: String?,
    status: String?,
    onBack: () -> Unit,
    onResend: () -> Unit,
    onConfirm: (String) -> Unit,
    onChangeEmail: () -> Unit,
) {
    var code by remember(email) { mutableStateOf("") }
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp),
    ) {
        OnboardingTopBar(onBack = onBack)
        Spacer(Modifier.height(40.dp))
        Text(
            text = "Confirme seu e-mail",
            color = Color.White,
            fontSize = 31.sp,
            lineHeight = 35.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.4).sp,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Enviamos um código de 6 dígitos para $email. Digite o código abaixo para " +
                "ativar sua conta. Confira também a caixa de spam.",
            color = Muted,
            fontSize = 16.sp,
            lineHeight = 23.sp,
        )
        error?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(10.dp))
            OnboardingError(it)
        }
        status?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(10.dp))
            Text(it, color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
        }
        Spacer(Modifier.height(22.dp))
        OtpCodeField(
            code = code,
            onCodeChange = { code = it },
            enabled = !busy,
            autoFocus = !BuildConfig.TV,
        )
        Spacer(Modifier.height(22.dp))
        OnboardingPrimaryButton(
            text = if (busy) "Confirmando..." else "Confirmar código",
            enabled = !busy && code.length == 6,
            onClick = { onConfirm(code) },
        )
        Spacer(Modifier.height(10.dp))
        OnboardingSecondaryButton(
            text = "Reenviar código",
            enabled = !busy,
            onClick = onResend,
        )
        Spacer(Modifier.height(8.dp))
        OnboardingLink(
            text = "Usar outro e-mail",
            enabled = !busy,
            onClick = onChangeEmail,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        Spacer(Modifier.height(52.dp))
    }
}

@Composable
private fun UnverifiedEmailGate(cloud: CloudManager, session: CloudSession) {
    val busy = cloud.busy
    val email = session.email ?: "seu e-mail"
    var code by remember(session.uid) { mutableStateOf("") }
    BackHandler(enabled = !busy) { cloud.signOutAccount() }
    OnboardingBackdrop {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp),
        ) {
            OnboardingTopBar(onBack = { if (!busy) cloud.signOutAccount() })
            Spacer(Modifier.height(40.dp))
            Text(
                text = "Confirme seu e-mail",
                color = Color.White,
                fontSize = 31.sp,
                lineHeight = 35.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.4).sp,
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = "Enviamos um código de 6 dígitos para $email. Digite o código abaixo para " +
                    "ativar sua conta. Confira também a caixa de spam.",
                color = Muted,
                fontSize = 16.sp,
                lineHeight = 23.sp,
            )
            cloud.errorMessage?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(10.dp))
                OnboardingError(it)
            }
            cloud.statusMessage?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(10.dp))
                Text(it, color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
            }
            Spacer(Modifier.height(22.dp))
            OtpCodeField(
                code = code,
                onCodeChange = { code = it },
                enabled = !busy,
                autoFocus = !BuildConfig.TV,
            )
            Spacer(Modifier.height(22.dp))
            OnboardingPrimaryButton(
                text = if (busy) "Confirmando..." else "Confirmar código",
                enabled = !busy && code.length == 6,
                onClick = {
                    cloud.clearMessages()
                    cloud.confirmSignupCode(code)
                },
            )
            Spacer(Modifier.height(10.dp))
            OnboardingSecondaryButton(
                text = "Reenviar código",
                enabled = !busy,
                onClick = {
                    cloud.clearMessages()
                    cloud.resendVerification()
                },
            )
            Spacer(Modifier.height(8.dp))
            OnboardingLink(
                text = "Já confirmei no e-mail",
                enabled = !busy,
                onClick = {
                    cloud.clearMessages()
                    cloud.refreshSession()
                },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            Spacer(Modifier.height(4.dp))
            OnboardingLink(
                text = "Sair da conta",
                enabled = !busy,
                onClick = { cloud.signOutAccount() },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            Spacer(Modifier.height(52.dp))
        }
    }
}

@Composable
private fun CloudPostLoginGate(
    vm: AppViewModel,
    cloud: CloudManager,
    session: CloudSession,
    onFinished: () -> Unit,
) {
    val profilesLoaded = vm.profilesLoaded
    val hasLocalProfiles = vm.profiles.isNotEmpty()
    val ready = cloud.migrationOfferReadyUid == session.uid && !cloud.migrationLoading
    var seenResult by remember(session.uid) { mutableStateOf(false) }
    var restoreFlow by remember(session.uid) { mutableStateOf(false) }
    LaunchedEffect(cloud.migrationState) {
        if (cloud.migrationState != null) seenResult = true
    }
    val state = cloud.migrationState
    val candidates = cloud.migrationCandidates
    val migrationError = cloud.migrationError
    val restoreLoaded = cloud.restoreLoadedUid == session.uid

    // Sem perfis locais (instalação limpa ou dados apagados): consulta a conta na nuvem
    // para oferecer a restauração antes de seguir para o seletor de perfis.
    LaunchedEffect(profilesLoaded, hasLocalProfiles, session.emailVerified, session.uid) {
        if (!profilesLoaded || !session.emailVerified) return@LaunchedEffect
        if (!hasLocalProfiles) {
            restoreFlow = true
            cloud.loadRestoreProfiles()
        }
    }

    LaunchedEffect(
        profilesLoaded,
        restoreFlow,
        hasLocalProfiles,
        session.emailVerified,
        restoreLoaded,
        cloud.restoreLoading,
        cloud.restoring,
        cloud.restoreError,
        cloud.restoreCandidates,
        ready,
        state,
        candidates,
        migrationError,
        cloud.migrationOfferDismissed,
    ) {
        if (!profilesLoaded) return@LaunchedEffect
        if (!session.emailVerified) return@LaunchedEffect
        if (restoreFlow || !hasLocalProfiles) {
            if (cloud.restoring || cloud.restoreLoading) return@LaunchedEffect
            if (!restoreLoaded) return@LaunchedEffect
            if (cloud.restoreError != null) return@LaunchedEffect
            // Todos restaurados ou a conta não tem perfis: segue para o seletor.
            if (cloud.restoreCandidates.isEmpty()) onFinished()
            return@LaunchedEffect
        }
        if (!ready) return@LaunchedEffect
        if (state != null) return@LaunchedEffect
        if (cloud.migrationOfferDismissed || seenResult ||
            (candidates.isEmpty() && migrationError == null)
        ) {
            onFinished()
        }
    }

    if (profilesLoaded && !session.emailVerified) return

    if (restoreFlow || (profilesLoaded && !hasLocalProfiles)) {
        RestoreProfilesStep(vm, cloud, session, onFinished)
        return
    }

    val busy = cloud.busy || cloud.migrating
    BackHandler(enabled = !busy) {
        cloud.dismissMigrationOffer()
        onFinished()
    }
    OnboardingBackdrop {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(top = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { NetcineLogo(height = 22.dp) }
            Spacer(Modifier.height(32.dp))
            Text(
                text = "Sincronizar seus perfis?",
                color = Color.White,
                fontSize = 29.sp,
                lineHeight = 33.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.4).sp,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Sua conta foi conectada. Escolha os perfis deste aparelho que deseja enviar " +
                    "para a nuvem ou pule para escolher um perfil.",
                color = Muted,
                fontSize = 15.sp,
                lineHeight = 21.sp,
            )
            Spacer(Modifier.height(22.dp))

            val loading = !profilesLoaded || (!ready && state == null && cloud.migrationLoading)
            when {
                loading -> {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 28.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            color = Gold,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.size(12.dp))
                        Text("Verificando perfis na nuvem...", color = Muted, fontSize = 14.sp)
                    }
                }

                state != null -> {
                    MigrationResultCard(vm, cloud)
                    Spacer(Modifier.height(12.dp))
                    OnboardingSecondaryButton(
                        text = "Pular e escolher perfil",
                        enabled = !busy,
                        onClick = {
                            cloud.dismissMigrationOffer()
                            onFinished()
                        },
                    )
                }

                candidates.isNotEmpty() || migrationError != null -> {
                    MigrationOfferCard(vm, cloud, session)
                    Spacer(Modifier.height(12.dp))
                    OnboardingSecondaryButton(
                        text = "Pular e escolher perfil",
                        enabled = !busy,
                        onClick = {
                            cloud.dismissMigrationOffer()
                            onFinished()
                        },
                    )
                }

                else -> {
                    Text(
                        "Tudo certo. Abrindo os perfis...",
                        color = Muted,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun RestoreProfilesStep(
    vm: AppViewModel,
    cloud: CloudManager,
    session: CloudSession,
    onDone: () -> Unit,
) {
    val restoring = cloud.restoring
    val loaded = cloud.restoreLoadedUid == session.uid
    val loading = restoring || cloud.restoreLoading || (!loaded && cloud.restoreError == null)
    val busy = restoring || cloud.busy || cloud.restoreLoading
    val candidates = cloud.restoreCandidates
    val error = cloud.restoreError
    val notice = cloud.restoreNotice
    val hasLocal = vm.profiles.isNotEmpty()
    val accountLabel = session.email ?: "sua conta"

    BackHandler(enabled = !busy) { onDone() }
    OnboardingBackdrop {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(top = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { NetcineLogo(height = 22.dp) }
            Spacer(Modifier.height(32.dp))
            Text(
                text = "Perfis na sua conta",
                color = Color.White,
                fontSize = 29.sp,
                lineHeight = 33.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.4).sp,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = when {
                    restoring -> "Restaurando seus dados da nuvem..."
                    loading -> "Verificando os perfis de $accountLabel..."
                    candidates.isNotEmpty() ->
                        "Encontramos perfis salvos em $accountLabel. Restaure para continuar de onde parou neste aparelho."
                    else -> "Verificando os perfis de $accountLabel..."
                },
                color = Muted,
                fontSize = 15.sp,
                lineHeight = 21.sp,
            )
            Spacer(Modifier.height(22.dp))

            if (loading) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 28.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        color = Gold,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.size(12.dp))
                    Text(
                        if (restoring) "Baixando histórico, lista e preferências..." else "Consultando a nuvem...",
                        color = Muted,
                        fontSize = 14.sp,
                    )
                }
            } else {
                notice?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        color = Gold,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 20.sp,
                    )
                    Spacer(Modifier.height(12.dp))
                }
                error?.takeIf { it.isNotBlank() }?.let {
                    OnboardingError(it)
                    Spacer(Modifier.height(12.dp))
                }
                if (candidates.isNotEmpty()) {
                    candidates.forEach { candidate ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .background(OnboardingFieldBg)
                                .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = candidate.name,
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(if (busy) Color(0xFF44161A) else Gold)
                                    .clickable(enabled = !busy, role = Role.Button) {
                                        cloud.restoreCloudProfiles(listOf(candidate.profileId))
                                    }
                                    .padding(horizontal = 14.dp, vertical = 9.dp),
                            ) {
                                Text(
                                    "Restaurar",
                                    color = if (busy) Muted else Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                    OnboardingPrimaryButton(
                        text = if (candidates.size == 1) {
                            "Restaurar perfil"
                        } else {
                            "Restaurar todos (${candidates.size})"
                        },
                        enabled = !busy,
                        onClick = { cloud.restoreCloudProfiles() },
                    )
                    Spacer(Modifier.height(10.dp))
                    OnboardingSecondaryButton(
                        text = if (hasLocal) "Continuar" else "Criar novo perfil",
                        enabled = !busy,
                        onClick = onDone,
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "Histórico, minha lista, avaliações, trailers e preferências vêm da nuvem. " +
                            "O PIN fica só no aparelho antigo e não é copiado para este.",
                        color = Subtle,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                } else if (error != null) {
                    OnboardingPrimaryButton(
                        text = if (cloud.restoreLoading) "Verificando..." else "Tentar novamente",
                        enabled = !busy,
                        onClick = { cloud.loadRestoreProfiles(force = true) },
                    )
                    Spacer(Modifier.height(10.dp))
                    OnboardingSecondaryButton(
                        text = "Criar novo perfil",
                        enabled = !busy,
                        onClick = onDone,
                    )
                } else {
                    Text(
                        "Tudo certo. Abrindo os perfis...",
                        color = Muted,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                    if (hasLocal) {
                        Spacer(Modifier.height(8.dp))
                        OnboardingPrimaryButton(
                            text = "Continuar",
                            enabled = !busy,
                            onClick = onDone,
                        )
                    }
                }
            }
            Spacer(Modifier.height(60.dp))
        }
    }
}

// ---------------------------------------------------------------- componentes de onboarding

@Composable
private fun OnboardingBackdrop(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(360.dp)
                .background(
                    Brush.verticalGradient(
                        0f to OnboardingGradient,
                        0.55f to OnboardingGradientMid,
                        1f to Color.Black,
                    ),
                ),
        )
        content()
        CreditTag(
            Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 16.dp, bottom = 10.dp),
        )
    }
}

@Composable
internal fun CreditTag(modifier: Modifier = Modifier) {
    Text(
        text = "Desenvolvido por $NC_DEV_CREDIT",
        color = Color(0xFF8A8A8A),
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.2.sp,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0x66000000))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
private fun OnboardingTopBar(onBack: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(top = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (onBack != null) {
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .semantics { contentDescription = "Voltar" }
                    .clickable(role = Role.Button) { onBack() },
                contentAlignment = Alignment.Center,
            ) {
                LIcon("arrowBack", Color.White, 24.dp, stroke = 2.1f)
            }
        }
        NetcineLogo(height = 24.dp)
    }
}

@Composable
private fun OnboardingPrimaryButton(
    text: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(if (enabled) Gold else Color(0xFF44161A))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (enabled) Color.White else Muted,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun OnboardingSecondaryButton(
    text: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(4.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (enabled) Color.White else Subtle,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun OnboardingLink(
    text: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        color = if (enabled) Color.White else Subtle,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        textDecoration = TextDecoration.Underline,
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
    )
}

@Composable
private fun OnboardingError(text: String) {
    Text(text, color = CloudErrorRed, fontSize = 13.sp, lineHeight = 18.sp)
}

@Composable
private fun onboardingFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Color.White,
    unfocusedBorderColor = OnboardingBorder,
    disabledBorderColor = Color(0xFF444444),
    focusedContainerColor = OnboardingFieldBg,
    unfocusedContainerColor = OnboardingFieldBg,
    disabledContainerColor = Color(0xFF111111),
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
    disabledTextColor = Muted,
    cursorColor = Gold,
    focusedPlaceholderColor = Subtle,
    unfocusedPlaceholderColor = Muted,
    disabledPlaceholderColor = Subtle,
)

@Composable
private fun OnboardingTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Done,
    onImeAction: (() -> Unit)? = null,
    isPassword: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        enabled = enabled,
        placeholder = { Text(placeholder, color = Muted, fontSize = 16.sp) },
        visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        keyboardActions = KeyboardActions(
            onDone = { onImeAction?.invoke() },
            onNext = { onImeAction?.invoke() },
        ),
        shape = RoundedCornerShape(4.dp),
        colors = onboardingFieldColors(),
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun GoogleCard(enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(4.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .height(50.dp)
            .clip(shape)
            .background(Color(0xFF161616))
            .border(1.dp, Color(0xFF3C3C3C), shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GoogleMark()
        Spacer(Modifier.size(10.dp))
        Text(
            text = "Continuar com Google",
            color = if (enabled) Color.White else Muted,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun GoogleMark(size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val stroke = this.size.minDimension * 0.2f
        val inset = stroke / 2f
        val topLeft = Offset(inset, inset)
        val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
        val style = Stroke(width = stroke)
        drawArc(Color(0xFFEA4335), -35f, -95f, false, topLeft, arcSize, style = style)
        drawArc(Color(0xFFFBBC05), -130f, -70f, false, topLeft, arcSize, style = style)
        drawArc(Color(0xFF34A853), 150f, -70f, false, topLeft, arcSize, style = style)
        drawArc(Color(0xFF4285F4), 60f, -70f, false, topLeft, arcSize, style = style)
        drawRect(
            color = Color(0xFF4285F4),
            topLeft = Offset(this.size.width * 0.5f, this.size.height * 0.41f),
            size = Size(this.size.width * 0.44f, this.size.height * 0.18f),
        )
    }
}

/**
 * Campo de código OTP de 6 dígitos em caixas, com avanço automático, colagem e um único
 * campo de texto por baixo (teclado numérico). Usado no onboarding e na seção Conta.
 */
@Composable
internal fun OtpCodeField(
    code: String,
    onCodeChange: (String) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = true,
    boxHeight: Dp = 58.dp,
) {
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(autoFocus, enabled) {
        if (autoFocus && enabled) {
            delay(160)
            runCatching { focus.requestFocus() }
        }
    }
    val shape = RoundedCornerShape(5.dp)
    BasicTextField(
        value = code,
        onValueChange = { raw ->
            val digits = raw.filter { it.isDigit() }.take(6)
            if (digits != code) onCodeChange(digits)
        },
        enabled = enabled,
        singleLine = true,
        modifier = modifier
            .fillMaxWidth()
            .height(boxHeight)
            .semantics { contentDescription = "Código de 6 dígitos" }
            .focusRequester(focus)
            .onFocusChanged { focused = it.isFocused },
        textStyle = TextStyle(color = Color.Transparent, fontSize = 1.sp),
        cursorBrush = SolidColor(Color.Transparent),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        decorationBox = { inner ->
            Box(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (i in 0 until 6) {
                        val char = code.getOrNull(i)
                        val active = focused && enabled && i == code.length.coerceAtMost(5)
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(shape)
                                .background(OnboardingFieldBg)
                                .border(
                                    width = if (active) 1.5.dp else 1.dp,
                                    color = if (active) Color.White else OnboardingBorder,
                                    shape = shape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (char != null) {
                                Text(
                                    text = char.toString(),
                                    color = Color.White,
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
                Box(Modifier.matchParentSize()) { inner() }
            }
        },
    )
}

// ---------------------------------------------------------------- utilitários

internal fun ncValidateEmail(raw: String): String? {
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

internal fun ncSanitizeEmailInput(raw: String): String =
    raw.filter { !it.isWhitespace() }.take(254)
