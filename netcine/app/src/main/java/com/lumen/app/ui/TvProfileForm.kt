package com.lumen.app.ui

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.BuildConfig
import kotlinx.coroutines.delay

private val ProfilePanel = Color(0xFF141414)
private val ProfileLine = Color(0xFF2B2B2B)
private val ProfileFieldGray = Color(0xFF666666)
private val ProfileFaint = Color(0xFF808080)

/** Em telas estreitas (celular em pé) ou baixas, o formulário usa medidas compactas. */
internal fun tvProfileCompact(maxWidth: Dp, maxHeight: Dp): Boolean =
    maxWidth < 620.dp || maxHeight < 500.dp

/**
 * "Adicionar perfil" e "Editar perfil" na TV, no desenho da Netflix de televisão: faixa escura
 * no meio da tela, título grande, avatar quadrado, campo de nome cinza e botões em caixa alta.
 * As medidas se adaptam a telas em pé (celular) para nada ficar cortado ou fora da tela.
 */
@Composable
fun TvProfileForm(
    create: Boolean,
    name: String,
    onName: (String) -> Unit,
    avatar: @Composable () -> Unit,
    onAvatar: () -> Unit,
    audioOpts: List<Pair<String, String>>,
    audio: String,
    onAudio: (String) -> Unit,
    subOpts: List<Pair<String, String>>,
    sub: String,
    onSub: (String) -> Unit,
    autoNext: Boolean,
    onAutoNext: (Boolean) -> Unit,
    autoPreview: Boolean,
    onAutoPreview: (Boolean) -> Unit,
    hasPin: Boolean,
    onPin: () -> Unit,
    onSubStyle: () -> Unit,
    canDelete: Boolean,
    onDelete: () -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    val nameFocus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    val ctx = LocalContext.current
    LaunchedEffect(Unit) {
        if (BuildConfig.TV) delay(80)
        runCatching { (if (create) nameFocus else saveFocus).requestFocus() }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val compact = tvProfileCompact(maxWidth, maxHeight)
        Box(Modifier.fillMaxSize()) {
            // Barra de cima, como na referência: fechar à esquerda e compartilhar à direita.
            Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth()
                    .padding(
                        horizontal = if (compact) 16.dp else 28.dp,
                        vertical = if (compact) 12.dp else 20.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvRoundClose(compact, onCancel)
                Box(Modifier.weight(1f))
                TvSharePill(compact) { shareProfile(ctx, name) }
            }

            Box(
                Modifier.align(Alignment.Center).fillMaxWidth().background(ProfilePanel)
                    .padding(vertical = if (compact) 16.dp else 30.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    Modifier.widthIn(max = if (compact) 720.dp else 800.dp)
                        .fillMaxWidth()
                        .padding(horizontal = if (compact) 22.dp else 32.dp),
                ) {
                    Text(
                        if (create) "Adicionar perfil" else "Editar perfil",
                        color = Color.White,
                        fontSize = if (compact) 28.sp else 40.sp,
                        fontWeight = FontWeight.Normal,
                    )
                    if (create) {
                        Text(
                            "Adicione um perfil para outra pessoa assistir ao Netcine.",
                            color = ProfileFaint,
                            fontSize = if (compact) 12.5.sp else 14.sp,
                            modifier = Modifier.padding(top = if (compact) 4.dp else 6.dp),
                        )
                    }
                    Spacer(Modifier.height(if (compact) 8.dp else 10.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(ProfileLine))
                    Spacer(Modifier.height(if (compact) 10.dp else 16.dp))

                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        // Avatar com o lápis no canto: abre a escolha de ícone ou foto.
                        var avatarFocused by remember { mutableStateOf(false) }
                        Box(
                            Modifier.size(
                                if (compact) (if (create) 64.dp else 74.dp)
                                else (if (create) 84.dp else 104.dp),
                            )
                                .onFocusChanged { avatarFocused = it.isFocused }
                                .then(if (avatarFocused) Modifier.border(3.dp, Color.White) else Modifier)
                                .clickable(onClick = onAvatar),
                        ) {
                            avatar()
                            if (!create) {
                                Box(
                                    Modifier.align(Alignment.BottomStart)
                                        .offset(x = if (compact) 4.dp else 6.dp, y = if (compact) (-4).dp else (-6).dp)
                                        .size(if (compact) 20.dp else 26.dp)
                                        .clip(CircleShape).background(Color.Black)
                                        .border(if (compact) 1.dp else 1.5.dp, Color.White, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) { LIcon("edit", Color.White, if (compact) 11.dp else 14.dp, stroke = 2.2f) }
                            }
                        }
                        Spacer(Modifier.width(if (compact) 14.dp else 20.dp))
                        Column(Modifier.weight(1f)) {
                            if (compact) {
                                TvNameField(name, onName, nameFocus, Modifier.fillMaxWidth(), compact)
                                if (!create) {
                                    Spacer(Modifier.height(4.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        TvCheck("Próximo episódio automático", autoNext, onAutoNext, compact)
                                        TvCheck("Prévias automáticas", autoPreview, onAutoPreview, compact)
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                        TvSelect("Idioma do áudio:", audioOpts, audio, onAudio, compact)
                                        TvSelect("Idioma das legendas:", subOpts, sub, onSub, compact)
                                    }
                                }
                            } else {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    TvNameField(name, onName, nameFocus, Modifier.weight(1f), false)
                                    if (!create) {
                                        Spacer(Modifier.width(18.dp))
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            TvCheck("Próximo episódio automático", autoNext, onAutoNext, false)
                                            TvCheck("Prévias automáticas", autoPreview, onAutoPreview, false)
                                        }
                                    }
                                }
                                if (!create) {
                                    Spacer(Modifier.height(12.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                                        TvSelect("Idioma do áudio:", audioOpts, audio, onAudio, false)
                                        TvSelect("Idioma das legendas:", subOpts, sub, onSub, false)
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(if (compact) 10.dp else 18.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(ProfileLine))
                    Spacer(Modifier.height(if (compact) 10.dp else 18.dp))

                    if (compact) {
                        if (create) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                TvFormButton("Continuar", primary = true, light = true, focus = saveFocus, compact = true, onClick = onSave)
                                TvFormButton("Cancelar", compact = true, onClick = onCancel)
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    TvFormButton("Salvar", primary = true, focus = saveFocus, compact = true, onClick = onSave)
                                    TvFormButton("Cancelar", compact = true, onClick = onCancel)
                                    if (canDelete) TvFormButton("Excluir perfil", compact = true, onClick = onDelete)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    TvFormButton("Legendas", compact = true, onClick = onSubStyle)
                                    TvFormButton(if (hasPin) "Bloqueio ativo" else "Bloqueio", compact = true, onClick = onPin)
                                }
                            }
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (create) {
                                TvFormButton("Continuar", primary = true, light = true, focus = saveFocus, onClick = onSave)
                            } else {
                                TvFormButton("Salvar", primary = true, focus = saveFocus, onClick = onSave)
                            }
                            TvFormButton("Cancelar", onClick = onCancel)
                            if (!create) {
                                TvFormButton("Legendas", onClick = onSubStyle)
                                TvFormButton(if (hasPin) "Bloqueio ativo" else "Bloqueio", onClick = onPin)
                                if (canDelete) TvFormButton("Excluir perfil", onClick = onDelete)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun shareProfile(ctx: Context, name: String) {
    val link = "https://github.com/camaraopitu7/netcine/releases/latest"
    val text = if (name.isBlank()) "Conheça o Netcine: $link" else "Perfil \"$name\" no Netcine — $link"
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    runCatching {
        ctx.startActivity(Intent.createChooser(send, "Compartilhar").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        Toast.makeText(ctx, "Compartilhamento indisponível neste aparelho.", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun TvRoundClose(compact: Boolean, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    val size = if (compact) 40.dp else 48.dp
    Box(
        Modifier.size(size).clip(CircleShape).background(Color(0xFF1E1E1E))
            .onFocusChanged { f = it.isFocused }
            .then(if (f) Modifier.border(2.dp, Color.White, CircleShape) else Modifier)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { LIcon("close", Color.White, if (compact) 20.dp else 24.dp, stroke = 2f) }
}

@Composable
private fun TvSharePill(compact: Boolean, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    Box(
        Modifier.onFocusChanged { f = it.isFocused }
            .graphicsLayer { val s = if (f) 1.04f else 1f; scaleX = s; scaleY = s }
            .clip(RoundedCornerShape(50))
            .background(Color.White)
            .then(if (f) Modifier.border(2.dp, Gold, RoundedCornerShape(50)) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = if (compact) 18.dp else 26.dp, vertical = if (compact) 9.dp else 13.dp),
    ) {
        Text(
            "Compartilhar",
            color = Color(0xFF111111),
            fontSize = if (compact) 14.sp else 16.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun TvNameField(
    value: String,
    onChange: (String) -> Unit,
    focus: FocusRequester,
    modifier: Modifier,
    compact: Boolean,
) {
    var f by remember { mutableStateOf(false) }
    Box(
        modifier.height(if (compact) 36.dp else 44.dp).background(ProfileFieldGray)
            .then(if (f) Modifier.border(2.dp, Color.White) else Modifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicTextField(
            value = value,
            onValueChange = { onChange(it.take(20)) },
            singleLine = true,
            textStyle = TextStyle(color = Color.White, fontSize = if (compact) 15.sp else 18.sp),
            cursorBrush = SolidColor(Color.White),
            modifier = Modifier.fillMaxWidth()
                .padding(horizontal = if (compact) 10.dp else 12.dp)
                .focusRequester(focus)
                .onFocusChanged { f = it.isFocused },
            decorationBox = { inner ->
                if (value.isEmpty()) {
                    Text("Nome", color = Color(0xFFB0B0B0), fontSize = if (compact) 15.sp else 18.sp)
                }
                inner()
            },
        )
    }
}

@Composable
private fun TvCheck(label: String, checked: Boolean, onChange: (Boolean) -> Unit, compact: Boolean) {
    var f by remember { mutableStateOf(false) }
    Row(
        Modifier.onFocusChanged { f = it.isFocused }
            .then(if (f) Modifier.border(2.dp, Color.White) else Modifier)
            .clickable { onChange(!checked) }
            .padding(horizontal = if (compact) 2.dp else 4.dp, vertical = if (compact) 1.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(if (compact) 15.dp else 20.dp).border(1.5.dp, Color(0xFF9A9A9A)).background(Color.Black),
            contentAlignment = Alignment.Center,
        ) { if (checked) LIcon("check", Color.White, if (compact) 11.dp else 15.dp, stroke = 3f) }
        Text(
            label,
            color = Color.White,
            fontSize = if (compact) 11.5.sp else 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = if (compact) 6.dp else 8.dp),
        )
    }
}

@Composable
private fun TvSelect(
    label: String,
    options: List<Pair<String, String>>,
    value: String,
    onPick: (String) -> Unit,
    compact: Boolean,
) {
    var open by remember { mutableStateOf(false) }
    var f by remember { mutableStateOf(false) }
    val firstOptionFocus = remember { FocusRequester() }
    if (BuildConfig.TV) {
        LaunchedEffect(open) {
            if (open) {
                delay(80)
                runCatching { firstOptionFocus.requestFocus() }
            }
        }
    }
    Column {
        Text(label, color = Color(0xFFD0D0D0), fontSize = if (compact) 11.sp else 13.sp, maxLines = 1)
        Box(Modifier.padding(top = if (compact) 2.dp else 4.dp)) {
            Row(
                Modifier.onFocusChanged { f = it.isFocused }
                    .background(Color.Black)
                    .border(if (f) 2.dp else 1.dp, if (f) Color.White else Color(0xFF8A8A8A))
                    .clickable { open = true }
                    .padding(
                        horizontal = if (compact) 8.dp else 12.dp,
                        vertical = if (compact) 6.dp else 8.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    (options.firstOrNull { it.first == value }?.second ?: "").uppercase(),
                    color = Color.White,
                    fontSize = if (compact) 10.5.sp else 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = if (compact) 0.5.sp else 1.sp,
                    maxLines = 1,
                )
                Text(
                    "▾",
                    color = Color.White,
                    fontSize = if (compact) 10.sp else 12.sp,
                    modifier = Modifier.padding(start = if (compact) 10.dp else 16.dp),
                )
            }
            DropdownMenu(
                expanded = open,
                onDismissRequest = { open = false },
                modifier = Modifier.background(Color(0xFF222222)),
            ) {
                options.forEachIndexed { i, (k, v) ->
                    DropdownMenuItem(
                        text = { Text(v, color = Color.White) },
                        onClick = { onPick(k); open = false },
                        modifier = Modifier
                            .then(if (BuildConfig.TV && i == 0) Modifier.focusRequester(firstOptionFocus) else Modifier)
                            .tvFocusRing(RoundedCornerShape(8.dp)),
                    )
                }
            }
        }
    }
}

@Composable
private fun TvFormButton(
    label: String,
    primary: Boolean = false,
    light: Boolean = false,
    focus: FocusRequester? = null,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    var f by remember { mutableStateOf(false) }
    val bg = when {
        primary && light -> Color.White
        primary -> Color(0xFFCC0000)
        f -> Color.White.copy(alpha = 0.12f)
        else -> Color.Transparent
    }
    val fg = when {
        primary && light -> Color.Black
        primary -> Color.White
        f -> Color.White
        else -> Color(0xFF8A8A8A)
    }
    Box(
        Modifier
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .onFocusChanged { f = it.isFocused }
            .graphicsLayer { val s = if (f) 1.05f else 1f; scaleX = s; scaleY = s }
            .background(bg)
            .border(if (f) 2.dp else 1.dp, if (f) Color.White else if (primary) bg else Color(0xFF4A4A4A))
            .clickable(onClick = onClick)
            .padding(
                horizontal = if (compact) 10.dp else 22.dp,
                vertical = if (compact) 8.dp else 11.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (light) label else label.uppercase(),
            color = fg,
            fontSize = if (compact) 11.sp else 14.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = if (light) 0.8.sp else if (compact) 1.sp else 2.sp,
            maxLines = 1,
        )
    }
}
