package com.lumen.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.lumen.app.Addon
import com.lumen.app.AppViewModel
import com.lumen.app.DirEntry

@Composable
fun AddonsScreen(vm: AppViewModel) {
    var text by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { vm.loadDirectory() }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importAddonFile(uri)
    }

    val trimmed = text.trim()
    val isUrl = trimmed.startsWith("http", true) ||
        trimmed.startsWith("stremio:", true) ||
        trimmed.contains("manifest.json", true)
    val filter = if (isUrl) "" else trimmed.lowercase()

    val installedUrls = vm.addons.map { it.transportUrl }.toSet()
    val installed = vm.addons.filter {
        filter.isEmpty() || it.name.lowercase().contains(filter) ||
            it.description.lowercase().contains(filter) || it.transportUrl.lowercase().contains(filter)
    }
    val store = vm.directory.filter {
        filter.isEmpty() || it.name.lowercase().contains(filter) ||
            it.description.lowercase().contains(filter) || it.url.lowercase().contains(filter)
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { Text("Add-ons", style = MaterialTheme.typography.headlineMedium) }
        item {
            Text(
                "Catálogo oficial + lista comunitária, sem filtro. Pesquise, cole o link de qualquer " +
                    "add-on (inclusive a página do site) ou importe o arquivo baixado no navegador. " +
                    "Add-ons de terceiros são responsabilidade de quem os instala.",
                color = Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        item {
            TextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                placeholder = { Text("Pesquisar, colar URL ou importar arquivo") },
                shape = RoundedCornerShape(14.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Panel,
                    unfocusedContainerColor = Panel,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    cursorColor = Gold,
                    focusedPlaceholderColor = Muted,
                    unfocusedPlaceholderColor = Muted,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            Button(
                onClick = { importLauncher.launch(arrayOf("*/*")) },
                enabled = !vm.installBusy,
                colors = ButtonDefaults.buttonColors(containerColor = Panel2, contentColor = Color.White),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().tvFocusRing(RoundedCornerShape(12.dp)),
            ) {
                Text(
                    if (vm.installBusy) "Importando…" else "Importar arquivo do add-on",
                    fontWeight = FontWeight.Bold,
                )
            }
            Text(
                "Baixe o arquivo do add-on no navegador (.json, .txt ou página salva) e importe aqui. " +
                    "O Netcine lê o link dentro do arquivo e instala de verdade.",
                color = Muted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (isUrl) {
            item {
                Button(
                    onClick = { vm.installAddon(trimmed); text = "" },
                    enabled = !vm.installBusy,
                    colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.White),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().tvFocusRing(RoundedCornerShape(12.dp)),
                ) { Text(if (vm.installBusy) "Instalando…" else "Instalar este add-on", fontWeight = FontWeight.Bold) }
            }
        }
        vm.installMessage?.let { msg ->
            item { Text(msg, color = Gold, style = MaterialTheme.typography.bodyMedium) }
        }

        if (!isUrl) {
            item { SectionLabel("Preferências") }
            item { AdSwitch(vm) }

            item { SectionLabel("Instalados") }
            items(installed, key = { it.transportUrl }) { a ->
                AddonCard(
                    a,
                    onRemove = { vm.removeAddon(a) },
                    onRetry = { vm.retryAddon(a) },
                    onOpenSite = { vm.openAddonSite(a) },
                )
            }

            item { SectionLabel("Catálogo de add-ons") }
            when {
                vm.directoryLoading && vm.directory.isEmpty() -> item {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Gold, modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                    }
                }
                vm.directoryError != null -> item {
                    Column {
                        Text(vm.directoryError ?: "", color = Muted, style = MaterialTheme.typography.bodyMedium)
                        Button(
                            onClick = { vm.loadDirectory(force = true) },
                            colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.White),
                            modifier = Modifier.padding(top = 10.dp).tvFocusRing(RoundedCornerShape(10.dp)),
                        ) { Text("Tentar de novo", fontWeight = FontWeight.Bold) }
                    }
                }
                store.isEmpty() -> item { Text("Nenhum add-on encontrado.", color = Muted) }
                else -> items(store, key = { it.url }) { e ->
                    DirectoryCard(e, installed = e.url in installedUrls, enabled = !vm.installBusy) {
                        vm.installAddon(e.url)
                    }
                }
            }
        }
    }
}

@Composable
private fun AdSwitch(vm: AppViewModel) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Audiodescrição", style = MaterialTheme.typography.titleSmall)
            Text(
                "Ligar automaticamente quando o filme ou a série tiver faixa de audiodescrição. " +
                    "Também dá para ligar e desligar dentro do player.",
                color = Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Switch(
            checked = vm.adPreferred,
            onCheckedChange = vm::setAdPreferred,
            modifier = Modifier.tvFocusRing(RoundedCornerShape(50)),
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Gold,
                uncheckedThumbColor = Muted,
                uncheckedTrackColor = Panel2,
                uncheckedBorderColor = Panel2,
            ),
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text.uppercase(),
        color = Gold,
        fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(top = 10.dp),
    )
}

@Composable
private fun Avatar(logo: String?, name: String) {
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(Panel2),
        contentAlignment = Alignment.Center,
    ) {
        if (logo != null) {
            AsyncImage(model = logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(6.dp))
        } else {
            Text(name.take(1).uppercase(), color = Gold, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun AddonCard(
    a: Addon,
    onRemove: () -> Unit,
    onRetry: () -> Unit,
    onOpenSite: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(a.logo, a.name)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                if (a.version.isNotEmpty()) "${a.name}  ·  v${a.version}" else a.name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (a.description.isNotEmpty()) {
                Text(a.description, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (a.loadError != null) {
                Text(
                    a.loadError,
                    color = Color(0xFFFF8A80),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Button(
                    onClick = onRetry,
                    colors = ButtonDefaults.buttonColors(containerColor = Panel2, contentColor = Color.White),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.padding(top = 6.dp).tvFocusRing(RoundedCornerShape(8.dp)),
                ) { Text("Tentar de novo", style = MaterialTheme.typography.bodySmall) }
            } else {
                val has = listOf("catalog" to "Catálogo", "meta" to "Detalhes", "stream" to "Vídeo", "subtitles" to "Legendas")
                    .filter { (key, _) -> a.resources.any { it.name == key } || (key == "catalog" && a.catalogs.isNotEmpty()) }
                    .joinToString("  ·  ") { it.second }
                if (has.isNotEmpty()) {
                    Text(has, color = Gold, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                }
                if (a.configRequired) {
                    Text(
                        "Requer configuração no site do add-on",
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                } else if (a.configurable) {
                    Text(
                        "Personalizável no site do add-on",
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (a.configRequired || a.configurable) {
                    Button(
                        onClick = onOpenSite,
                        colors = ButtonDefaults.buttonColors(containerColor = Panel2, contentColor = Color.White),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.padding(top = 6.dp).tvFocusRing(RoundedCornerShape(8.dp)),
                    ) { Text("Configurar no site", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        if (!a.builtin) {
            IconButton(onClick = onRemove, modifier = Modifier.tvFocusRing(RoundedCornerShape(50))) {
                Icon(Icons.Default.Delete, contentDescription = "Remover", tint = Muted)
            }
        }
    }
}

@Composable
private fun DirectoryCard(e: DirEntry, installed: Boolean, enabled: Boolean, onInstall: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(e.logo, e.name)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(e.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (e.description.isNotEmpty()) {
                Text(e.description, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            val hasVideo = "stream" in e.resources
            val hint = when {
                e.configRequired -> "Requer configuração no site do add-on antes de fornecer vídeo"
                e.resources.isEmpty() -> ""
                hasVideo -> "Fornece vídeo"
                else -> "Sem fontes de vídeo (só catálogo, capas ou legendas)"
            }
            if (hint.isNotEmpty()) {
                Text(
                    hint,
                    color = if (hasVideo && !e.configRequired) Gold else Muted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
        if (installed) {
            Text("Instalado", color = Gold, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
        } else {
            Button(
                onClick = onInstall,
                enabled = enabled,
                colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.White),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.tvFocusRing(RoundedCornerShape(10.dp)),
            ) { Text("Instalar", fontWeight = FontWeight.Bold) }
        }
    }
}
