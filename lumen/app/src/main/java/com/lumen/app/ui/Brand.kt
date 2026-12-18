package com.lumen.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumen.app.R

/**
 * Marca do Netcine: o "N" vermelho em degradê, igual ao novo ícone do app.
 * A arte vem em cada densidade de tela para ficar nítida em qualquer aparelho.
 */
@Composable
fun NetcineMark(
    height: Dp = 24.dp,
) {
    Image(
        painter = painterResource(R.drawable.n_cine_mark),
        contentDescription = "Netcine",
        contentScale = ContentScale.Fit,
        modifier = Modifier.height(height).width(height * 0.7174f),
    )
}
