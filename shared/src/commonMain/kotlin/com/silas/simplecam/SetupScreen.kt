package com.silas.simplecam

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.border
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Configuracao (igual no Android, no TV box e no PC): busca as cameras sozinha, pede so a senha e tem foco
 * bem visivel. Normalmente basta apertar OK em "Entrar".
 */
@Composable
fun SetupScreen(platform: Platform, initialError: String? = null, onDone: () -> Unit, onDiagnostics: () -> Unit) {
    val saved = remember { platform.loadConfig() }
    val old = remember { runCatching { Config.parse(saved ?: "") }.getOrDefault(emptyList()) }
    val oldOpt = remember { Config.options(saved ?: "") }
    val user = remember { old.firstOrNull()?.user ?: Config.DEFAULT_USER }

    val oldIps = remember { old.map { it.ip } }
    // so as cameras que respondem agora: a lista comeca vazia e "Buscar" a refaz do zero
    val found = remember { mutableStateListOf<String>() }
    val selected = remember { mutableStateListOf<String>() }
    val lock = remember { Any() }
    var password by remember { mutableStateOf(old.firstOrNull()?.password ?: platform.defaultPassword) }
    var showPass by remember { mutableStateOf(false) }
    var optAudio by remember { mutableStateOf(oldOpt.audio) }
    var optReason by remember { mutableStateOf(oldOpt.reason) }
    var optInfo by remember { mutableStateOf(oldOpt.info) }
    var status by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf(0) }
    var scanning by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf(initialError?.let { "Falha ao conectar: $it" } ?: "") }
    var errIsError by remember { mutableStateOf(initialError != null) }
    val scope = rememberCoroutineScope()

    fun startScan() {
        if (scanning) return
        synchronized(lock) { found.clear(); selected.clear() }
        scanning = true; progress = 0; status = "Procurando câmeras na rede…"
        scope.launch {
            val hadNet = try {
                withContext(platform.ioDispatcher) {
                    platform.scan(
                        onFound = { ip ->
                            synchronized(lock) {
                                if (ip !in found) {
                                    val sorted = (found + ip).sortedBy { it.substringAfterLast('.').toIntOrNull() ?: 0 }
                                    found.clear(); found.addAll(sorted)
                                    // mantem marcadas as que ja estavam na configuracao salva
                                    if (ip in oldIps && selected.size < 2 && ip !in selected) selected.add(ip)
                                }
                            }
                        },
                        onProgress = { progress = it },
                        cancelled = { false },
                    )
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
            scanning = false
            synchronized(lock) { // nenhuma da configuracao antiga apareceu: marca as primeiras encontradas
                if (selected.isEmpty()) found.take(2).forEach { selected.add(it) }
            }
            status = when {
                !hadNet -> "Sem rede. Conecte ao Wi-Fi da câmera e aperte Buscar."
                found.isEmpty() -> "Nenhuma câmera encontrada. Aperte Buscar."
                else -> "OK para marcar ou desmarcar (até 2)."
            }
        }
    }
    LaunchedEffect(Unit) { startScan() }

    fun toggle(ip: String) {
        if (ip in selected) selected.remove(ip) else {
            if (selected.size >= 2) selected.removeAt(0)
            selected.add(ip)
        }
    }

    fun enter() {
        if (selected.isEmpty()) { errIsError = true; err = "Selecione ao menos uma câmera"; return }
        errIsError = false; err = "Verificando senha…"
        val ip = selected.first()
        scope.launch {
            val r = withContext(platform.ioDispatcher) { platform.checkPassword(ip, password) }
            if (r == null) {
                platform.saveConfig(Config.toJson(selected.toList(), user, password, Options(optInfo, optReason, optAudio)))
                onDone()
            } else { errIsError = true; err = r }
        }
    }

    val camsCard: @Composable () -> Unit = {
        Card {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box1(Modifier.weight(1f)) { Title("Câmeras na rede") }
                Pressable(::startScan, Modifier.height(52.dp)) {
                    Text("Buscar", color = ACCENT, fontSize = 18.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp).align(Alignment.Center))
                }
            }
            Spacer(Modifier.height(8.dp))
            if (scanning) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth().height(4.dp), color = ACCENT, trackColor = LINE)
            else Spacer(Modifier.height(4.dp))
            Hint(status, 15)
            Spacer(Modifier.height(4.dp))
            for (ip in found) {
                val on = ip in selected
                Pressable({ toggle(ip) }, Modifier.fillMaxWidth().padding(top = 8.dp), stroke = if (on) ACCENT else LINE) {
                    Text((if (on) "●  " else "○  ") + "Câmera $ip", color = Color.White, fontSize = 20.sp,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp))
                }
            }
            if (selected.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Hint(if (selected.size == 1) "1 câmera: toque no meio da tela para trocar o modo" else "2 câmeras: tela dividida automaticamente", 15, ACCENT)
            }
        }
    }

    val passCard: @Composable () -> Unit = {
        Card {
            Title("Senha da câmera")
            Spacer(Modifier.height(10.dp))
            BasicTextField(
                value = password, onValueChange = { password = it }, singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 22.sp),
                cursorBrush = SolidColor(Color.White),
                visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(INNER)
                    .border(1.dp, LINE, RoundedCornerShape(12.dp)).padding(18.dp),
            )
            Spacer(Modifier.height(2.dp))
            Pressable({ showPass = !showPass }, fill = CARD, stroke = CARD) {
                Text(if (showPass) "🙈  Ocultar senha" else "👁  Mostrar senha", color = ACCENT, fontSize = 18.sp,
                    modifier = Modifier.padding(14.dp))
            }
            if (err.isNotEmpty()) { Spacer(Modifier.height(4.dp)); Hint(err, 16, if (errIsError) DANGER else MUTED) }
            Spacer(Modifier.height(10.dp))
            PrimaryButton("Entrar", ::enter, Modifier.fillMaxWidth().height(64.dp))
        }
    }

    val optsCard: @Composable () -> Unit = {
        Card {
            Title("Opções")
            Toggle("Som", "Liga o áudio da câmera e mostra o ícone de volume na tela (sempre começa mudo). Desligado: só vídeo.", optAudio) { optAudio = it }
            Toggle("Mostrar o motivo das falhas", "Exibe na tela o erro técnico quando não conecta.", optReason) { optReason = it }
            Toggle("Mostrar a qualidade em uso", "Indicador no canto da tela (SD ou HD). Toque nele para alternar.", optInfo) { optInfo = it }
            Spacer(Modifier.height(10.dp))
            Pressable(onDiagnostics, Modifier.fillMaxWidth().height(60.dp), RoundedCornerShape(14.dp)) {
                Text("Diagnóstico do aparelho", color = ACCENT, fontSize = 20.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(BG)) {
        val wide = maxWidth > maxHeight
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Title("SimpleCam", 28)
                    Hint("Escolha a câmera, confira a senha e aperte Entrar")
                }
                Pressable(platform::exit, Modifier.height(56.dp), RoundedCornerShape(14.dp), stroke = Color(0xFF6B2E33)) {
                    Row(Modifier.padding(horizontal = 22.dp, vertical = 10.dp).align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.foundation.Image(androidx.compose.ui.graphics.vector.rememberVectorPainter(Icons.power), "Sair", Modifier.size(28.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Sair", color = DANGER, fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (wide) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f)) { camsCard() }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) { passCard(); optsCard() }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { camsCard(); passCard(); optsCard() }
            }
        }
    }
}

@Composable
private fun Box1(modifier: Modifier, content: @Composable () -> Unit) =
    androidx.compose.foundation.layout.Box(modifier) { content() }

@Composable
private fun Card(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(CARD).padding(horizontal = 22.dp, vertical = 14.dp), content = content)

@Composable
private fun Toggle(label: String, hint: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Pressable({ onChange(!value) }, Modifier.fillMaxWidth().padding(top = 6.dp), fill = CARD, stroke = CARD) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text((if (value) "☑  " else "☐  ") + label, color = if (value) ACCENT else Color.White, fontSize = 18.sp)
            Text(hint, color = MUTED, fontSize = 13.sp)
        }
    }
}
