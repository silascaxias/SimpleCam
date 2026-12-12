package com.silas.simplecam.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.silas.simplecam.CameraCfg
import com.silas.simplecam.CameraScreen
import com.silas.simplecam.CameraSupervisor
import com.silas.simplecam.Config
import com.silas.simplecam.DiagScreen
import com.silas.simplecam.DualLayout
import com.silas.simplecam.SetupScreen
import java.awt.AWTEvent
import java.awt.Cursor
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.SystemTray
import java.awt.Toolkit
import java.awt.TrayIcon
import java.awt.event.AWTEventListener
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.image.BufferedImage
import javax.swing.JCheckBoxMenuItem
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

/**
 * SimpleCam no PC: a mini-janela sem borda, sempre no topo, num canto do monitor (o antigo camcanto).
 * Botao direito: menu; arrastar: move e gruda no canto; bordas/roda do mouse: tamanho; duplo clique: pequeno/grande.
 * A configuracao (a mesma do Android) abre numa janela normal.
 */
fun main() = application {
    val platform = remember { DesktopPlatform { exitApplication() } }
    var configVersion by remember { mutableStateOf(0) }
    var showSettings by remember { mutableStateOf(false) } // nao ha IP nem senha para preencher: a busca e automatica
    var diag by remember { mutableStateOf(false) }

    key(configVersion) { CameraWindow(platform) { showSettings = true } }

    if (showSettings) {
        Window(
            onCloseRequest = { showSettings = false; diag = false },
            title = "SimpleCam — Configuração",
            state = rememberWindowState(size = DpSize(1000.dp, 760.dp)),
        ) {
            if (diag) DiagScreen(remember { platform.diagnostics() }) { diag = false }
            else SetupScreen(platform, onDone = { showSettings = false; configVersion++ }, onDiagnostics = { diag = true })
        }
    }
}

private const val MARGIN = 12
private const val GRIP = 8

private val CORNERS = listOf("top-left" to "Canto superior esquerdo", "top-right" to "Canto superior direito",
    "bottom-left" to "Canto inferior esquerdo", "bottom-right" to "Canto inferior direito")

@Composable
private fun ApplicationScope.CameraWindow(platform: DesktopPlatform, onSettings: () -> Unit) {
    // busca automatica: acha as cameras (e a senha) sozinha e troca o IP quando a camera volta com outro
    val sup = remember { CameraSupervisor(platform) }
    val cams by sup.cameras.collectAsState()
    val generation by sup.generation.collectAsState()
    val status by sup.status.collectAsState()
    LaunchedEffect(sup) { sup.run() }
    val engines = remember(cams, generation) { cams.map { DesktopCameraEngine(it, cams.size, platform) } }
    SideEffect { sup.health = { engines.map { it.ui.value.live } } }
    // modo de exibicao de cada camera, ja lido das preferencias: a janela nasce com a proporcao certa
    var modes by remember(cams) {
        mutableStateOf(cams.mapIndexed { i, c -> (platform.pref("dualMode_$i") ?: platform.pref("dualMode_${c.ip}"))?.toIntOrNull() ?: 1 })
    }
    var cycleTick by remember { mutableStateOf(0) }
    var opacity by remember { mutableStateOf(platform.pref("win.opacity")?.toFloatOrNull() ?: 1f) }
    var clickThrough by remember { mutableStateOf(platform.pref("win.clickthrough") == "1") }
    var locked by remember { mutableStateOf(platform.pref("win.locked") == "1") }
    var width by remember { mutableStateOf(platform.pref("win.width")?.toIntOrNull() ?: 480) }
    var corner by remember { mutableStateOf(platform.pref("win.corner") ?: "bottom-right") }
    val n = cams.size

    // proporcao da janela: a das lentes no modo atual (1 camera) ou as cameras lado a lado
    val aspect = remember(modes, n) {
        val a = cams.indices.map { DualLayout.aspect(modes.getOrElse(it) { 1 }.let { m -> if (m < 0) 1 else m }) }
        if (n == 0) 16f / 9f else if (n == 1) a[0] else a.sum()
    }

    Window(
        onCloseRequest = ::exitApplication,
        state = rememberWindowState(size = DpSize(width.dp, (width / aspect).dp)),
        undecorated = true, resizable = false, alwaysOnTop = true, title = "SimpleCam",
    ) {
        val win = window

        fun save() {
            platform.setPref("win.width", width.toString()); platform.setPref("win.corner", corner)
            platform.setPref("win.opacity", opacity.toString())
            platform.setPref("win.clickthrough", if (clickThrough) "1" else "0"); platform.setPref("win.locked", if (locked) "1" else "0")
        }

        /** Posiciona a janela no canto, com a largura e a proporcao atuais. */
        fun applyBounds() {
            val gc = win.graphicsConfiguration ?: GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
            val b = gc.bounds; val ins = Toolkit.getDefaultToolkit().getScreenInsets(gc)
            val h = (width / aspect).roundToInt()
            val x = if (corner.endsWith("left")) b.x + ins.left + MARGIN else b.x + b.width - ins.right - MARGIN - width
            val y = if (corner.startsWith("top")) b.y + ins.top + MARGIN else b.y + b.height - ins.bottom - MARGIN - h
            win.setBounds(x, y, width, h)
        }

        fun nearestCorner(): String {
            val gc = win.graphicsConfiguration ?: return corner
            val b = gc.bounds
            val cx = win.x + win.width / 2; val cy = win.y + win.height / 2
            return (if (cy < b.y + b.height / 2) "top" else "bottom") + "-" + (if (cx < b.x + b.width / 2) "left" else "right")
        }

        // o listener do mouse e criado uma vez so: sem isto ele guardaria a proporcao do 1o modo para sempre
        // e a janela ficaria maior que o video depois de trocar o modo (ou de redimensionar com a borda)
        val aspectNow by rememberUpdatedState(aspect)
        val applyNow by rememberUpdatedState<() -> Unit>({ applyBounds() })

        LaunchedEffect(width, aspect, corner) { applyBounds() }
        LaunchedEffect(opacity) { runCatching { win.opacity = opacity } }
        LaunchedEffect(clickThrough) { setClickThrough(win, clickThrough) }

        // ---- mouse (como o camcanto): arrastar, bordas, roda, duplo clique, botao direito ----
        DisposableEffect(win) {
            var drag: java.awt.Point? = null
            var rs: Pair<String, Rectangle>? = null
            fun edgeAt(x: Int, y: Int): String {
                val h = if (x < GRIP) "l" else if (x >= win.width - GRIP) "r" else ""
                val v = if (y < GRIP) "t" else if (y >= win.height - GRIP) "b" else ""
                return h + v
            }
            fun menu(e: MouseEvent) {
                val m = JPopupMenu()
                val cm = JMenu("Canto")
                for ((c, label) in CORNERS) cm.add(JMenuItem(label).apply { addActionListener { corner = c; save() } })
                m.add(cm)
                m.add(JMenuItem("Mudar o modo de exibição").apply { addActionListener { cycleTick++ } })
                m.add(JMenuItem(if (engines.firstOrNull()?.ui?.value?.badge == "FHD") "Qualidade baixa (SD)" else "Qualidade FHD")
                    .apply { addActionListener { engines.forEach { it.cycleQuality() } } })
                val om = JMenu("Opacidade")
                for (o in listOf(1.0f, 0.8f, 0.6f, 0.4f)) om.add(JMenuItem("${(o * 100).toInt()}%").apply { addActionListener { opacity = o; save() } })
                m.add(om)
                m.add(JCheckBoxMenuItem("Clicar através (reverter pelo ícone da bandeja)", clickThrough).apply { addActionListener { clickThrough = !clickThrough; save() } })
                m.add(JCheckBoxMenuItem("Travar posição", locked).apply { addActionListener { locked = !locked; save() } })
                m.addSeparator()
                m.add(JMenuItem("Configurações…").apply { addActionListener { onSettings() } })
                m.add(JMenuItem("Sair").apply { addActionListener { exitApplication() } })
                m.show(e.component, e.x, e.y)
            }
            var lastKey = 0L
            var lastWheelAt = 0L
            val l = AWTEventListener { ev ->
                if (ev !is MouseEvent) return@AWTEventListener
                val src = ev.component ?: return@AWTEventListener
                val key = ev.`when` * 31 + ev.id // o mesmo evento chega mais de uma vez (janela + painel de desenho)
                if (key == lastKey) return@AWTEventListener
                lastKey = key
                if (src is JMenuItem || src is JPopupMenu || (src !== win && SwingUtilities.getWindowAncestor(src) !== win)) return@AWTEventListener
                val p = SwingUtilities.convertPoint(src, ev.point, win)
                val gp = ev.locationOnScreen
                val inControls = p.x > win.width - 150 && p.y < 72 // icone de volume (Compose cuida do clique)
                when (ev.id) {
                    MouseEvent.MOUSE_PRESSED -> {
                        if (ev.isPopupTrigger) { menu(ev); return@AWTEventListener }
                        if (ev.button != MouseEvent.BUTTON1 || inControls) return@AWTEventListener
                        if (ev.clickCount == 2) { // duplo clique: pequeno <-> grande
                            width = if (width < 700) 800 else 480; save(); return@AWTEventListener
                        }
                        val edge = edgeAt(p.x, p.y)
                        if (edge.isNotEmpty()) rs = edge to Rectangle(win.bounds)
                        else if (!locked) drag = java.awt.Point(gp.x - win.x, gp.y - win.y)
                    }
                    MouseEvent.MOUSE_DRAGGED -> {
                        val r = rs
                        if (r != null) {
                            val (edge, g0) = r
                            var w = when {
                                "r" in edge -> gp.x - g0.x
                                "l" in edge -> g0.x + g0.width - gp.x
                                "b" in edge -> ((gp.y - g0.y) * aspectNow).roundToInt()
                                else -> ((g0.y + g0.height - gp.y) * aspectNow).roundToInt()
                            }
                            w = w.coerceIn(160, 3200)
                            val h = (w / aspectNow).roundToInt()
                            win.setBounds(if ("l" in edge) g0.x + g0.width - w else g0.x, if ("t" in edge) g0.y + g0.height - h else g0.y, w, h)
                            width = w
                        } else drag?.let { d -> win.setLocation(gp.x - d.x, gp.y - d.y) }
                    }
                    MouseEvent.MOUSE_RELEASED -> {
                        if (ev.isPopupTrigger) { menu(ev); return@AWTEventListener }
                        if (rs != null || drag != null) { rs = null; drag = null; corner = nearestCorner(); save(); applyNow() }
                    }
                    MouseEvent.MOUSE_MOVED -> {
                        val shapes = mapOf("l" to Cursor.W_RESIZE_CURSOR, "r" to Cursor.E_RESIZE_CURSOR, "t" to Cursor.N_RESIZE_CURSOR,
                            "b" to Cursor.S_RESIZE_CURSOR, "lt" to Cursor.NW_RESIZE_CURSOR, "rb" to Cursor.SE_RESIZE_CURSOR,
                            "rt" to Cursor.NE_RESIZE_CURSOR, "lb" to Cursor.SW_RESIZE_CURSOR)
                        win.cursor = Cursor.getPredefinedCursor(shapes[edgeAt(p.x, p.y)] ?: Cursor.DEFAULT_CURSOR)
                    }
                    MouseEvent.MOUSE_WHEEL -> {
                        val t = System.currentTimeMillis()
                        if (t - lastWheelAt < 60) return@AWTEventListener // a roda tambem chega duplicada
                        lastWheelAt = t
                        val up = (ev as MouseWheelEvent).wheelRotation < 0
                        width = (width + if (up) 40 else -40).coerceIn(160, 3200); save()
                    }
                }
            }
            Toolkit.getDefaultToolkit().addAWTEventListener(l, AWTEvent.MOUSE_EVENT_MASK or AWTEvent.MOUSE_MOTION_EVENT_MASK or AWTEvent.MOUSE_WHEEL_EVENT_MASK)
            onDispose { Toolkit.getDefaultToolkit().removeAWTEventListener(l) }
        }

        // ---- icone da bandeja: unico jeito de desligar o "clicar atraves" ----
        DisposableEffect(Unit) {
            var icon: TrayIcon? = null
            if (SystemTray.isSupported()) {
                val img = BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB).apply {
                    createGraphics().apply { color = java.awt.Color(0x1e90ff); fillRoundRect(0, 0, 32, 32, 8, 8); dispose() }
                }
                val pm = java.awt.PopupMenu()
                pm.add(java.awt.CheckboxMenuItem("Clicar através da janela", clickThrough).apply {
                    addItemListener { clickThrough = state; save() }
                })
                pm.add(java.awt.MenuItem("Configurações…").apply { addActionListener { onSettings() } })
                pm.add(java.awt.MenuItem("Sair").apply { addActionListener { exitApplication() } })
                icon = TrayIcon(img, "SimpleCam", pm)
                runCatching { SystemTray.getSystemTray().add(icon) }
            }
            onDispose { icon?.let { runCatching { SystemTray.getSystemTray().remove(it) } } }
        }

        CameraScreen(
            platform = platform, cameras = cams, engines = engines, video = DesktopVideoLayer,
            onSettings = onSettings, defaultMode = 1, showGear = false, tapToCycle = false,
            cycleTick = cycleTick, onModesChange = { modes = it }, iconSize = 28.dp, status = status,
        )
    }
}

/** Windows: deixa os cliques passarem pela janela (WS_EX_TRANSPARENT). */
private fun setClickThrough(win: java.awt.Window, on: Boolean) {
    runCatching {
        val hwnd = com.sun.jna.platform.win32.WinDef.HWND(com.sun.jna.Native.getComponentPointer(win))
        val u = com.sun.jna.platform.win32.User32.INSTANCE
        val idx = com.sun.jna.platform.win32.WinUser.GWL_EXSTYLE
        val style = u.GetWindowLong(hwnd, idx)
        val layered = 0x80000; val transparent = 0x20
        u.SetWindowLong(hwnd, idx, if (on) style or layered or transparent else style and transparent.inv())
    }
}
