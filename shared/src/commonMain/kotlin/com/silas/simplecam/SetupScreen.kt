package com.silas.simplecam

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// escala de espacamento unica (dp): 8 / 12 / 16 / 24 / 32
private val S1 = 8.dp
private val S2 = 12.dp
private val S3 = 16.dp
private val S4 = 24.dp
private val S5 = 32.dp
private val BUTTON_RADIUS = RoundedCornerShape(14.dp)

/**
 * Configuracao (igual no Android, no TV box e no PC), pensada para controle remoto. Nao pede IP nem senha:
 * o app procura as cameras sozinho (CameraSupervisor). Aqui ficam so as opcoes. Rola quando nao cabe.
 */
@Composable
fun SetupScreen(platform: Platform, onDone: () -> Unit, onDiagnostics: () -> Unit) {
    val saved = remember { platform.loadConfig() }
    var cams by remember { mutableStateOf(Config.parseOrEmpty(saved)) }
    val oldOpt = remember { Config.options(saved ?: "") }
    var optAudio by remember { mutableStateOf(oldOpt.audio) }
    var optReason by remember { mutableStateOf(oldOpt.reason) }
    var optInfo by remember { mutableStateOf(oldOpt.info) }
    val doneFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { doneFocus.requestFocus() } } // o foco do controle remoto ja comeca no botao principal

    /** Opcoes valem na hora: nao dependem de apertar nenhum botao. */
    fun persist(list: List<CameraCfg> = cams) {
        platform.saveConfig(Config.toJson(list.map { CameraFound(it.ip, it.user, it.password) }, Options(optInfo, optReason, optAudio)))
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(BG)) {
        val minH = maxHeight - S5 * 2
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = S5 + S3, vertical = S4),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("SimpleCam", color = MUTED, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.size(S1))
                Text(platform.version, color = MUTED, fontSize = 14.sp)
            }
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(min = minH - 48.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CameraIcon()
                Spacer(Modifier.height(S3))
                Text(if (cams.isEmpty()) "Procurando câmeras" else if (cams.size == 1) "Câmera dupla" else "${cams.size} câmeras",
                    color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(S1))
                Text(if (cams.isEmpty()) "na rede, automaticamente" else cams.joinToString("  ·  ") { it.ip },
                    color = MUTED, fontSize = 16.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(S1))
                Hint("O app acha as câmeras e a senha sozinho e reconecta se o IP mudar.", 14)
                Spacer(Modifier.height(S5))

                PrimaryButton("Ver câmeras", onDone, Modifier.fillMaxWidth().height(64.dp).focusRequester(doneFocus))
                Spacer(Modifier.height(S4))

                OptionRow("Som", if (optAudio) "Ligado" else "Desligado", if (optAudio) ACCENT else MUTED) { optAudio = !optAudio; persist() }
                OptionRow("Mostrar SD/FHD na tela", if (optInfo) "Sim" else "Não", if (optInfo) ACCENT else MUTED) { optInfo = !optInfo; persist() }
                OptionRow("Mostrar o motivo das falhas", if (optReason) "Sim" else "Não", if (optReason) ACCENT else MUTED) { optReason = !optReason; persist() }
                OptionRow("Diagnóstico do aparelho", "›", MUTED, onDiagnostics)
                Spacer(Modifier.height(S2))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S2)) {
                    // esquece as cameras atuais: a busca comeca do zero (as senhas que ja funcionaram continuam guardadas)
                    ActionButton("Buscar de novo", {
                        CameraSupervisor.rememberPasswords(platform, cams.map { it.password })
                        cams = emptyList(); persist(emptyList()); onDone()
                    }, Modifier.weight(1f))
                    ActionButton("Sair", platform::exit, Modifier.weight(1f), DANGER)
                }
            }
        }
    }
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
private fun CameraIcon() {
    Box(Modifier.size(72.dp).clip(CircleShape).background(Color(0xFF1B2230)), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Image(rememberVectorPainter(Icons.camera), "Câmera", Modifier.size(36.dp))
    }
}
