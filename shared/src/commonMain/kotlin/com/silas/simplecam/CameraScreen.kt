package com.silas.simplecam

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Tela da camera (igual no Android, no TV box e no PC), a mais limpa possivel: so o video, a engrenagem e,
 * se a opcao Som estiver ligada, o icone de volume. Toque no meio da tela troca o modo das 2 lentes.
 */
@Composable
fun CameraScreen(
    platform: Platform,
    cameras: List<CameraCfg>,
    engines: List<CameraEngine>,
    video: VideoLayer,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    defaultMode: Int = -1,
    showGear: Boolean = true,
    tapToCycle: Boolean = true,            // toque no meio troca o modo (no PC o clique duplo e outra coisa)
    cycleTick: Int = 0,                    // incrementar pede para trocar o modo (menu do PC)
    onModesChange: (List<Int>) -> Unit = {},
    iconSize: androidx.compose.ui.unit.Dp = 44.dp,
    status: String = "",                   // mensagem da busca automatica (sem camera ainda, senha, ...)
) {
    var muted by remember { mutableStateOf(true) } // o som sempre comeca desligado
    val modes = remember(cameras) {
        // guardado pela posicao (o IP pode mudar sozinho); o antigo por IP vale como valor inicial
        mutableStateListOf<Int>().apply {
            cameras.forEachIndexed { i, c -> add((platform.pref("dualMode_$i") ?: platform.pref("dualMode_${c.ip}"))?.toIntOrNull() ?: defaultMode) }
        }
    }

    DisposableEffect(engines) {
        engines.forEach { it.setMuted(muted); it.start() } // camera recriada (busca automatica): segue o icone de som
        onDispose { engines.forEach { it.stop() } }
    }

    fun cycleModes() {
        for (i in modes.indices) {
            val cur = if (modes[i] < 0) 0 else modes[i]
            modes[i] = DualLayout.next(cur)
            platform.setPref("dualMode_$i", modes[i].toString())
        }
    }

    LaunchedEffect(modes.toList()) { onModesChange(modes.toList()) }
    LaunchedEffect(cycleTick) { if (cycleTick > 0) cycleModes() }

    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    val uis = engines.map { it.ui.collectAsState().value }
    val anyAudioOption = cameras.any { it.audio }
    val showInfo = cameras.any { it.showInfo }
    val engineLabel = uis.firstOrNull { it.label.isNotEmpty() }?.label ?: ""
    // a mensagem da busca aparece junto (ex.: camera antiga reconectando enquanto procura o IP novo)
    val label = listOf(engineLabel, status).filter { it.isNotEmpty() }.joinToString("\n\n")

    BoxWithConstraints(
        modifier.fillMaxSize().background(Color.Black)
            .focusRequester(focus)
            .onPreviewKeyEvent { ev -> // controle remoto / teclado: setas trocam o modo; OK, Enter ou Menu abrem a configuracao
                if (ev.type != KeyEventType.KeyDown) false
                else when (ev.key) {
                    Key.DirectionLeft, Key.DirectionRight -> { cycleModes(); true }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Menu -> { if (showGear) onSettings(); showGear }
                    else -> false
                }
            }
            .focusable()
            .pointerInput(Unit) {
            detectTapGestures { p ->
                if (tapToCycle && p.x > size.width * 0.25f && p.x < size.width * 0.75f && p.y > size.height * 0.25f && p.y < size.height * 0.75f) cycleModes()
            }
        },
    ) {
        val d = LocalDensity.current
        val w = with(d) { maxWidth.toPx() }
        val h = with(d) { maxHeight.toPx() }
        val n = engines.size.coerceAtLeast(1)
        val horizontal = w >= h || n == 1
        val margin = with(d) { 12.dp.toPx() }
        engines.forEachIndexed { i, e ->
            val aw = if (n > 1 && horizontal) w / n else w
            val ah = if (n > 1 && !horizontal) h / n else h
            val o = Offset(if (n > 1 && horizontal) i * aw else 0f, if (n > 1 && !horizontal) i * ah else 0f)
            val (r1, r2) = DualLayout.rects(modes.getOrElse(i) { defaultMode }, aw, ah, margin)
            video(e, r1.translate(o), r2.translate(o), Modifier.fillMaxSize())
            if (uis.getOrNull(i)?.let { it.rendered && !it.live } == true) { // reconectando: o quadro na tela e velho
                Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(o.x.toInt(), o.y.toInt()) }
                    .size(with(d) { aw.toDp() }, with(d) { ah.toDp() }).background(Color(0xC0000000)))
            }
        }

        if (label.isNotEmpty()) {
            Text(label, color = Color(0xCCFFFFFF), fontSize = 14.sp, textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.Center).padding(24.dp))
        }
        Row(Modifier.align(Alignment.TopEnd).padding(top = 16.dp, end = 16.dp)) {
            if (anyAudioOption) {
                IconDot(if (muted) Icons.volumeOff else Icons.volumeUp, if (muted) "Ligar o som" else "Desligar o som", {
                    muted = !muted; engines.forEach { it.setMuted(muted) }
                }, Modifier.padding(end = 8.dp).alpha(0.75f), iconSize)
            }
            if (showGear) IconDot(Icons.gear, "Configurações", onSettings, Modifier.alpha(0.75f), iconSize)
        }
        if (showInfo) {
            val badge = uis.firstOrNull()?.badge ?: ""
            if (badge.isNotEmpty()) {
                Text(badge, color = Color.White, fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 12.dp)
                        .background(Color(0x99000000)).clickable { engines.forEach { it.cycleQuality() } }.padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
    }
}
