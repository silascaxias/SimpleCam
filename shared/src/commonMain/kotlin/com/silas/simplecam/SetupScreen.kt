package com.silas.simplecam

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Sub { Main, Options }

// escala de espacamento unica (dp): 8 / 12 / 16 / 24 / 32
private val S1 = 8.dp
private val S2 = 12.dp
private val S3 = 16.dp
private val S4 = 24.dp
private val S5 = 32.dp
private val BUTTON_RADIUS = RoundedCornerShape(14.dp)

/**
 * Tela inicial (igual no Android, no TV box e no PC), pensada para controle remoto: um foco so, o botao Entrar.
 * Uma camera achada = sem lista; varias = lista; as opcoes ficam numa subtela. Rola quando nao cabe.
 */
@Composable
fun SetupScreen(platform: Platform, initialError: String? = null, onDone: () -> Unit, onDiagnostics: () -> Unit) {
    val saved = remember { platform.loadConfig() }
    val old = remember { runCatching { Config.parse(saved ?: "") }.getOrDefault(emptyList()) }
    val oldOpt = remember { Config.options(saved ?: "") }
    val user = remember { old.firstOrNull()?.user ?: Config.DEFAULT_USER }
    val oldIps = remember { old.map { it.ip } }

    // so as cameras que respondem agora: a lista comeca vazia e "Buscar de novo" a refaz do zero
    val found = remember { mutableStateListOf<String>() }
    val selected = remember { mutableStateListOf<String>() }
    val lock = remember { Any() }
    var password by remember { mutableStateOf(old.firstOrNull()?.password ?: platform.defaultPassword) }
    var passOk by remember { mutableStateOf<Boolean?>(null) } // null = ainda nao conferida
    var editPassword by remember { mutableStateOf(false) }
    var showPass by remember { mutableStateOf(false) }
    var optAudio by remember { mutableStateOf(oldOpt.audio) }
    var optReason by remember { mutableStateOf(oldOpt.reason) }
    var optInfo by remember { mutableStateOf(oldOpt.info) }
    var sub by remember { mutableStateOf(Sub.Main) }
    var progress by remember { mutableStateOf(0) }
    var scanning by remember { mutableStateOf(false) }
    var scanned by remember { mutableStateOf(false) }
    var banner by remember { mutableStateOf(initialError?.let { "Falha ao conectar: $it" } ?: "") }
    var msg by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val entrarFocus = remember { FocusRequester() }
    val backFocus = remember { FocusRequester() }

    /** Opcoes valem na hora (quando ja existe configuracao): nao dependem de apertar Entrar. */
    fun persistOptions() {
        if (old.isNotEmpty()) platform.saveConfig(Config.toJson(oldIps, user, old.first().password, Options(optInfo, optReason, optAudio)))
    }

    fun checkPassword() {
        val ip = selected.firstOrNull() ?: return
        if (password.isBlank()) { passOk = false; return }
        passOk = null
        scope.launch {
            val r = withContext(platform.ioDispatcher) { platform.checkPassword(ip, password) }
            passOk = r == null
            if (r != null) msg = r
        }
    }

    fun startScan() {
        if (scanning) return
        synchronized(lock) { found.clear(); selected.clear() }
        scanning = true; scanned = false; progress = 0; msg = ""
        scope.launch {
            try {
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
            } catch (e: CancellationException) { throw e } catch (e: Exception) { /* sem rede: lista vazia */ }
            scanning = false; scanned = true
            synchronized(lock) { if (selected.isEmpty()) found.take(if (found.size == 1) 1 else 1).forEach { selected.add(it) } }
            checkPassword()
        }
    }
    LaunchedEffect(Unit) { startScan() }
    LaunchedEffect(sub, scanned, found.size, selected.size, passOk) { // o foco do controle remoto ja comeca no botao principal
        runCatching {
            if (sub == Sub.Options) backFocus.requestFocus()
            else if (scanned && (found.isEmpty() || (selected.isNotEmpty() && passOk != false))) entrarFocus.requestFocus()
        }
    }

    fun toggle(ip: String) {
        if (ip in selected) selected.remove(ip) else { if (selected.size >= 2) selected.removeAt(0); selected.add(ip) }
        checkPassword()
    }

    fun enter() {
        if (selected.isEmpty()) { msg = "Escolha uma câmera"; return }
        if (password.isBlank()) { editPassword = true; passOk = false; msg = "Digite a senha da câmera"; return }
        msg = "Conferindo a senha…"
        scope.launch {
            val r = withContext(platform.ioDispatcher) { platform.checkPassword(selected.first(), password) }
            if (r == null) {
                platform.saveConfig(Config.toJson(selected.toList(), user, password, Options(optInfo, optReason, optAudio)))
                onDone()
            } else { passOk = false; editPassword = true; msg = r }
        }
    }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(BG).onPreviewKeyEvent { ev -> // Voltar/Esc na subtela volta para a tela principal
            if (sub == Sub.Options && ev.type == KeyEventType.KeyDown && (ev.key == Key.Back || ev.key == Key.Escape)) { sub = Sub.Main; true } else false
        },
    ) {
        val minH = maxHeight - S5 * 2
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = S5 + S3, vertical = S4),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (sub == Sub.Options) {
                    Pressable({ sub = Sub.Main }, Modifier.focusRequester(backFocus).height(48.dp), BUTTON_RADIUS) {
                        Text("‹  Voltar", color = Color.White, fontSize = 18.sp, modifier = Modifier.padding(horizontal = S3).align(Alignment.Center))
                    }
                    Spacer(Modifier.size(S4))
                    Text("Opções", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Medium)
                } else Text("SimpleCam", color = MUTED, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(min = if (sub == Sub.Options) 0.dp else minH - 48.dp)
                    .padding(top = if (sub == Sub.Options) S4 else 0.dp),
                verticalArrangement = if (sub == Sub.Options) Arrangement.Top else Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (sub == Sub.Options) OptionsContent(
                    optAudio, optReason, optInfo, passOk, editPassword, password, showPass, msg,
                    onAudio = { optAudio = it; persistOptions() },
                    onReason = { optReason = it; persistOptions() },
                    onInfo = { optInfo = it; persistOptions() },
                    onPassword = { password = it; passOk = null },
                    onEditPassword = { editPassword = !editPassword },
                    onShowPass = { showPass = !showPass },
                    onDiagnostics = onDiagnostics,
                ) else MainContent(
                    platform, found, selected, scanning, scanned, progress, banner, msg, passOk, password, showPass, entrarFocus,
                    onToggle = ::toggle, onEnter = ::enter, onScan = ::startScan,
                    onOptions = { sub = Sub.Options }, onPassword = { password = it; passOk = null },
                    onShowPass = { showPass = !showPass },
                )
            }
        }
    }
}

@Composable
private fun MainContent(
    platform: Platform, found: List<String>, selected: List<String>, scanning: Boolean, scanned: Boolean, progress: Int,
    banner: String, msg: String, passOk: Boolean?, password: String, showPass: Boolean, entrarFocus: FocusRequester,
    onToggle: (String) -> Unit, onEnter: () -> Unit, onScan: () -> Unit, onOptions: () -> Unit,
    onPassword: (String) -> Unit, onShowPass: () -> Unit,
) {
    if (banner.isNotEmpty()) { Text(banner, color = DANGER, fontSize = 15.sp, textAlign = TextAlign.Center); Spacer(Modifier.height(S4)) }

    when {
        found.isEmpty() && !scanned -> { // procurando
            Text("Procurando câmeras na rede…", color = Color.White, fontSize = 20.sp)
            Spacer(Modifier.height(S3))
            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth().height(4.dp), color = ACCENT, trackColor = LINE)
        }
        found.isEmpty() -> { // nao achou nenhuma
            CameraIcon()
            Spacer(Modifier.height(S3))
            Text("Nenhuma câmera encontrada", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(S1))
            Hint("Confira se o aparelho está no mesmo Wi-Fi da câmera.", 16)
            Spacer(Modifier.height(S5))
            PrimaryButton("Buscar de novo", onScan, Modifier.fillMaxWidth().height(64.dp).focusRequester(entrarFocus))
        }
        found.size == 1 -> { // caso comum: so um alvo, sem lista
            val ip = found.first()
            CameraIcon()
            Spacer(Modifier.height(S3))
            Text("Câmera dupla", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(S1))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(passOk)
                Spacer(Modifier.size(S1))
                Text(ip, color = MUTED, fontSize = 16.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                Text(" · " + when (passOk) { true -> "pronta"; false -> "senha necessária"; null -> "conferindo…" }, color = MUTED, fontSize = 16.sp, maxLines = 1)
            }
            Spacer(Modifier.height(S5))
        }
        else -> { // varias: a lista so aparece aqui
            Text("Qual câmera?", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(S1))
            Hint("Marque até 2.", 15)
            Spacer(Modifier.height(S3))
            for (ip in found) {
                val on = ip in selected
                Pressable({ onToggle(ip) }, Modifier.fillMaxWidth().padding(bottom = S2), stroke = if (on) ACCENT else LINE) {
                    Row(Modifier.padding(horizontal = S3, vertical = S2).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (on) "●" else "○", color = if (on) ACCENT else MUTED, fontSize = 22.sp)
                        Spacer(Modifier.size(S2))
                        Column(Modifier.weight(1f)) {
                            Text("Câmera dupla", color = Color.White, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(ip, color = MUTED, fontSize = 14.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Spacer(Modifier.height(S3))
        }
    }

    if (found.isNotEmpty()) {
        if (passOk == false) { // so pede a senha quando precisa
            PasswordField(password, showPass, onPassword, onShowPass)
            Spacer(Modifier.height(S2))
        }
        if (msg.isNotEmpty()) { Text(msg, color = if (passOk == false) DANGER else MUTED, fontSize = 15.sp, textAlign = TextAlign.Center); Spacer(Modifier.height(S2)) }

        PrimaryButton("Entrar", onEnter, Modifier.fillMaxWidth().height(64.dp).focusRequester(entrarFocus))
        Spacer(Modifier.height(S3))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S2)) {
            ActionButton("Opções", onOptions, Modifier.weight(1f))
            ActionButton("Buscar de novo", onScan, Modifier.weight(1f))
            ActionButton("Sair", platform::exit, Modifier.weight(1f), DANGER)
        }
    } else if (scanned) {
        Spacer(Modifier.height(S3))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S2)) {
            ActionButton("Opções", onOptions, Modifier.weight(1f))
            ActionButton("Sair", platform::exit, Modifier.weight(1f), DANGER)
        }
    }
}

@Composable
private fun ColumnScope.OptionsContent(
    audio: Boolean, reason: Boolean, info: Boolean, passOk: Boolean?, editPassword: Boolean, password: String, showPass: Boolean, msg: String,
    onAudio: (Boolean) -> Unit, onReason: (Boolean) -> Unit, onInfo: (Boolean) -> Unit,
    onPassword: (String) -> Unit, onEditPassword: () -> Unit, onShowPass: () -> Unit, onDiagnostics: () -> Unit,
) {
    OptionRow("Som", if (audio) "Ligado" else "Desligado", if (audio) ACCENT else MUTED) { onAudio(!audio) }
    OptionRow("Mostrar SD/FHD na tela", if (info) "Sim" else "Não", if (info) ACCENT else MUTED) { onInfo(!info) }
    OptionRow("Mostrar o motivo das falhas", if (reason) "Sim" else "Não", if (reason) ACCENT else MUTED) { onReason(!reason) }
    OptionRow("Senha da câmera", if (editPassword) "Fechar" else "Alterar", ACCENT) { onEditPassword() }
    if (editPassword) {
        PasswordField(password, showPass, onPassword, onShowPass)
        Spacer(Modifier.height(S1))
        Hint("A nova senha é conferida ao apertar Entrar na tela principal.", 14)
        Spacer(Modifier.height(S2))
    }
    OptionRow("Diagnóstico do aparelho", "›", MUTED, onDiagnostics)
}

@Composable
private fun OptionRow(label: String, value: String, valueColor: Color, onClick: () -> Unit) {
    Pressable(onClick, Modifier.fillMaxWidth().padding(bottom = S2).heightIn(min = 56.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = S4, vertical = S2).align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Color.White, fontSize = 18.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.size(S2))
            Text(value, color = valueColor, fontSize = 18.sp, maxLines = 1)
        }
    }
}

/** Botao secundario: mesmo raio e familia do Entrar, so mais baixo e sem preenchimento. */
@Composable
private fun ActionButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Color(0xFFD5DAE5)) {
    Pressable(onClick, modifier.height(52.dp), BUTTON_RADIUS) {
        Text(text, color = color, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = S2).align(Alignment.Center))
    }
}

@Composable
private fun PasswordField(value: String, show: Boolean, onChange: (String) -> Unit, onToggleShow: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            textStyle = TextStyle(color = Color.White, fontSize = 20.sp),
            cursorBrush = SolidColor(Color.White),
            visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(BUTTON_RADIUS).background(INNER).border(1.dp, LINE, BUTTON_RADIUS).padding(horizontal = S3), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text("Senha da câmera", color = MUTED, fontSize = 20.sp)
                    inner()
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(S1))
        Pressable(onToggleShow, Modifier.heightIn(min = 44.dp), BUTTON_RADIUS, fill = BG, stroke = BG) {
            Text(if (show) "Ocultar senha" else "Mostrar senha", color = ACCENT, fontSize = 16.sp, modifier = Modifier.padding(horizontal = S3, vertical = S1).align(Alignment.Center))
        }
    }
}

@Composable
private fun CameraIcon() {
    Box(Modifier.size(72.dp).clip(CircleShape).background(Color(0xFF1B2230)), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Image(rememberVectorPainter(Icons.camera), "Câmera", Modifier.size(36.dp))
    }
}

@Composable
private fun StatusDot(ok: Boolean?) {
    val c = when (ok) { true -> Color(0xFF4ADE80); false -> Color(0xFFFBBF24); null -> MUTED }
    Box(Modifier.size(10.dp).clip(CircleShape).background(c))
}
