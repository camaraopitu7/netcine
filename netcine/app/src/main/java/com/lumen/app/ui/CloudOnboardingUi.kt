package com.lumen.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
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
import com.lumen.app.R
import com.lumen.app.cloud.CloudAccountLookup
import com.lumen.app.cloud.CloudManager
import com.lumen.app.cloud.CloudSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Crédito discreto do desenvolvedor nas telas iniciais (nome do GitHub, sem @). */
internal const val NC_DEV_CREDIT = "camaraopitu7"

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
 *   criar senha → confirmação por link no e-mail quando o servidor exige confirmação.
 * - "Continuar sem conta" (abaixo do Google) abre uma confirmação explícita antes de
 *   seguir só com os dados locais.
 * - Com sessão vinda deste fluxo: segue direto para o seletor de perfis. Sem perfis
 *   locais (instalação limpa/dados apagados), restaura automaticamente da nuvem os
 *   perfis da conta antes de abrir o seletor, sem perguntar. A oferta de migração de
 *   perfis locais continua disponível dentro da seção de conta no app.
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
                    onConfirmed = {
                        localError = null
                        cloud.clearPendingVerification()
                        password = ""
                        screen = AuthScreen.Login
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
 * Overlay obrigatório depois de abrir o link de recuperação: define a nova senha.
 * Modo temporário enquanto o projeto hospedado envia links; ao adotar OTP, o gate
 * volta a pedir o código de 6 dígitos antes da nova senha.
 */
@Composable
internal fun PasswordResetGate(cloud: CloudManager) {
    val busy = cloud.busy
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    val passwordFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        delay(200)
        runCatching { passwordFocus.requestFocus() }
    }
    BackHandler(enabled = true) {
        if (!busy) {
            localError = null
            cloud.clearMessages()
            cloud.cancelPasswordReset()
        }
    }

    fun submit() {
        if (busy) return
        localError = when {
            password.length < 6 -> "A senha precisa ter pelo menos 6 caracteres."
            password != confirmPassword -> "As senhas não são iguais."
            else -> null
        }
        if (localError == null) {
            cloud.clearMessages()
            cloud.completePasswordReset(password)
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
                text = "Crie uma nova senha",
                color = Color.White,
                fontSize = 31.sp,
                lineHeight = 35.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.4).sp,
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = "Você abriu o link de recuperação da sua conta Netcine. Defina a nova senha " +
                    "para entrar.",
                color = Muted,
                fontSize = 16.sp,
                lineHeight = 23.sp,
            )
            cloud.passwordResetEmail?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(10.dp))
                Text("Conta: $it", color = Subtle, fontSize = 14.sp, lineHeight = 20.sp)
            }
            Spacer(Modifier.height(28.dp))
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
            Spacer(Modifier.height(16.dp))
            OnboardingPrimaryButton(
                text = if (busy) "Salvando..." else "Salvar nova senha",
                enabled = !busy,
                onClick = { submit() },
            )
            Spacer(Modifier.height(12.dp))
            OnboardingSecondaryButton(
                text = "Cancelar e sair",
                enabled = !busy,
                onClick = {
                    localError = null
                    cloud.clearMessages()
                    cloud.cancelPasswordReset()
                },
            )
            Spacer(Modifier.height(52.dp))
        }
    }
}

// ---------------------------------------------------------------- telas

@Composable
private fun WelcomeStep(
    onContinue: () -> Unit,
) {
    // Retrato: logo, cartão com a colagem, título, benefícios e botão.
    // Paisagem (celular deitado/tablet): texto à esquerda e o mesmo cartão à direita.
    // Fundo preto puro, sem preço/assinatura: só conteúdo.
    val landscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    val animate = remember { Motion.enabled() }
    val cardIn = remember { Animatable(if (animate) 0f else 1f) }
    val textIn = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (!animate) return@LaunchedEffect
        // O cartão abre a cena e o texto entra junto (atraso curto de 90 ms).
        launch { textIn.animateTo(1f, tween(360, delayMillis = 90, easing = Motion.Decel)) }
        cardIn.animateTo(1f, tween(460, easing = Motion.Push))
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (landscape) {
            Row(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 40.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    Modifier.weight(1f).graphicsLayer {
                        alpha = textIn.value
                        translationY = (1f - textIn.value) * 16.dp.toPx()
                    },
                ) {
                    NetcineLogo(height = 28.dp)
                    Spacer(Modifier.height(26.dp))
                    WelcomeHeadline()
                    Spacer(Modifier.height(16.dp))
                    WelcomePoints()
                    Spacer(Modifier.height(28.dp))
                    Box(Modifier.width(300.dp)) {
                        OnboardingPrimaryButton(text = "Vamos lá", onClick = onContinue)
                    }
                }
                Spacer(Modifier.width(32.dp))
                BoxWithConstraints(
                    Modifier.weight(1f).fillMaxHeight().graphicsLayer {
                        alpha = cardIn.value
                        val s = 0.96f + 0.04f * cardIn.value
                        scaleX = s
                        scaleY = s
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    val cardW = minOf(
                        maxWidth * 0.94f,
                        (maxHeight - 40.dp).coerceAtLeast(120.dp) * 0.80f * WELCOME_ART_RATIO,
                        400.dp,
                    )
                    WelcomeCard(width = cardW)
                }
            }
        } else {
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 22.dp),
            ) {
                val cardW = minOf(maxWidth, (maxHeight * 0.38f * WELCOME_ART_RATIO).coerceIn(190.dp, 340.dp))
                Column(Modifier.fillMaxSize()) {
                    Spacer(Modifier.height(14.dp))
                    NetcineLogo(height = 28.dp)
                    Spacer(Modifier.weight(1f))
                    WelcomeCard(
                        width = cardW,
                        modifier = Modifier.align(Alignment.CenterHorizontally).graphicsLayer {
                            alpha = cardIn.value
                            val s = 0.96f + 0.04f * cardIn.value
                            scaleX = s
                            scaleY = s
                        },
                    )
                    Spacer(Modifier.weight(1f))
                    Column(
                        Modifier.graphicsLayer {
                            alpha = textIn.value
                            translationY = (1f - textIn.value) * 16.dp.toPx()
                        },
                    ) {
                        WelcomeHeadline()
                        Spacer(Modifier.height(12.dp))
                        WelcomePoints()
                        Spacer(Modifier.height(24.dp))
                        OnboardingPrimaryButton(text = "Vamos lá", onClick = onContinue)
                    }
                    // Espaço do crédito "Desenvolvido por camaraopitu7" (canto inferior direito).
                    Spacer(Modifier.height(52.dp))
                }
            }
        }
    }
}

private const val WELCOME_ART_RATIO = 887f / 661f

/**
 * Cartão único da tela de boas-vindas: colagem de pôsteres (arte local) e indicadores
 * de página decorativos. Fundo preto puro, igual ao fundo externo da tela.
 */
@Composable
private fun WelcomeCard(width: Dp, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier
            .width(width)
            .clip(shape)
            .background(Color.Black)
            .border(1.dp, Color.White.copy(alpha = 0.12f), shape),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painter = painterResource(R.drawable.welcome_posters),
            contentDescription = "Pôsteres de filmes e séries",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().height(width / WELCOME_ART_RATIO),
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Indicadores decorativos: a tela não navega entre páginas.
            repeat(3) { i ->
                if (i > 0) Spacer(Modifier.width(6.dp))
                Box(
                    Modifier
                        .height(6.dp)
                        .width(if (i == 0) 20.dp else 6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (i == 0) Gold else Color.White.copy(alpha = 0.28f)),
                )
            }
        }
    }
}

@Composable
private fun WelcomeHeadline() {
    Text(
        text = "Filmes, séries e muito mais.",
        color = Color.White,
        fontSize = 30.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.5).sp,
    )
}

@Composable
private fun WelcomePoints() {
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        WelcomeBullet("Descubra novos títulos todos os dias.")
        WelcomeBullet("Assista no celular ou na TV.")
    }
}

@Composable
private fun WelcomeBullet(text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            Modifier
                .padding(top = 8.dp)
                .size(6.dp)
                .clip(CircleShape)
                .background(Gold),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            color = Color(0xFFCFCFCF),
            fontSize = 15.5.sp,
            lineHeight = 21.sp,
        )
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
                    "Depois enviaremos um link de confirmação para ativar sua conta."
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
    onConfirmed: () -> Unit,
    onChangeEmail: () -> Unit,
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
            text = "Confirme seu e-mail",
            color = Color.White,
            fontSize = 31.sp,
            lineHeight = 35.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.4).sp,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Enviamos um link de confirmação para $email. Abra o link neste aparelho para " +
                "ativar sua conta e entrar. Confira também a caixa de spam.",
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
        Spacer(Modifier.height(26.dp))
        OnboardingPrimaryButton(
            text = if (busy) "Enviando..." else "Reenviar e-mail",
            enabled = !busy,
            onClick = onResend,
        )
        Spacer(Modifier.height(10.dp))
        OnboardingSecondaryButton(
            text = "Já confirmei, quero entrar",
            enabled = !busy,
            onClick = onConfirmed,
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
                text = "Enviamos um link de confirmação para $email. Abra o link neste aparelho para " +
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
            Spacer(Modifier.height(26.dp))
            OnboardingPrimaryButton(
                text = if (busy) "Enviando..." else "Reenviar e-mail",
                enabled = !busy,
                onClick = {
                    cloud.clearMessages()
                    cloud.resendVerification()
                },
            )
            Spacer(Modifier.height(10.dp))
            OnboardingSecondaryButton(
                text = "Já verifiquei",
                enabled = !busy,
                onClick = {
                    cloud.clearMessages()
                    cloud.refreshSession()
                },
            )
            Spacer(Modifier.height(8.dp))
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
    val uid = session.uid
    val restoreLoaded = cloud.restoreLoadedUid == uid
    var autoStarted by remember(uid) { mutableStateOf(false) }

    // Com sessão verificada, o login segue direto para o seletor de perfis. Só quando
    // não existe nenhum perfil local (instalação limpa ou dados apagados) consulta a
    // conta na nuvem e restaura os perfis automaticamente, sem tela de escolha.
    LaunchedEffect(profilesLoaded, hasLocalProfiles, session.emailVerified, uid) {
        if (!profilesLoaded || !session.emailVerified) return@LaunchedEffect
        if (hasLocalProfiles) onFinished() else cloud.loadRestoreProfiles()
    }

    LaunchedEffect(
        profilesLoaded,
        hasLocalProfiles,
        session.emailVerified,
        uid,
        restoreLoaded,
        cloud.restoreLoading,
        cloud.restoring,
        cloud.restoreCandidates,
        cloud.restoreError,
        cloud.busy,
    ) {
        if (!profilesLoaded || !session.emailVerified) return@LaunchedEffect
        if (hasLocalProfiles) {
            onFinished()
            return@LaunchedEffect
        }
        if (cloud.restoreError != null) return@LaunchedEffect
        if (cloud.restoring || cloud.restoreLoading || !restoreLoaded) return@LaunchedEffect
        val candidates = cloud.restoreCandidates
        if (candidates.isNotEmpty()) {
            if (!autoStarted && !cloud.busy) {
                autoStarted = true
                cloud.restoreCloudProfiles(candidates.map { it.profileId })
            }
            return@LaunchedEffect
        }
        onFinished()
    }

    if (profilesLoaded && hasLocalProfiles) return

    val restoring = cloud.restoring
    val error = cloud.restoreError
    val busy = restoring || cloud.restoreLoading
    BackHandler(enabled = !busy) { onFinished() }
    OnboardingBackdrop {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp),
        ) {
            Spacer(Modifier.height(20.dp))
            NetcineLogo(height = 22.dp)
            Spacer(Modifier.weight(1f))
            if (error == null) {
                Row(
                    Modifier.fillMaxWidth(),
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
                        if (restoring) "Restaurando seus perfis..." else "Preparando seus perfis...",
                        color = Muted,
                        fontSize = 15.sp,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Seus perfis e dados da conta são restaurados automaticamente neste aparelho.",
                    color = Subtle,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text(
                    "Não foi possível restaurar seus perfis agora.",
                    color = Color.White,
                    fontSize = 22.sp,
                    lineHeight = 26.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
                Spacer(Modifier.height(10.dp))
                OnboardingError(error)
                Spacer(Modifier.height(22.dp))
                OnboardingPrimaryButton(
                    text = if (busy) "Restaurando..." else "Tentar novamente",
                    enabled = !busy,
                    onClick = {
                        autoStarted = false
                        cloud.loadRestoreProfiles(force = true)
                    },
                )
                Spacer(Modifier.height(10.dp))
                OnboardingSecondaryButton(
                    text = "Continuar",
                    enabled = !busy,
                    onClick = onFinished,
                )
            }
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.height(56.dp))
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
