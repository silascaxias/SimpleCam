package com.silas.simplecam

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

/**
 * Busca automatica: o app nao pede IP nem senha. Fica em loop procurando as cameras na rede, confere a senha sozinho
 * (senhas ja usadas, a do build e as de fabrica) e troca o IP quando a camera volta com outro (queda de energia/internet).
 * Se as cameras ficam muito tempo sem imagem, recria tudo do zero (como fechar e abrir o app).
 */
class CameraSupervisor(private val platform: Platform, private val maxCameras: Int = MAX) {
    companion object {
        const val MAX = 2
        /** Senhas de fabrica comuns, tentadas depois das ja conhecidas. */
        val FACTORY_PASSWORDS = listOf("", "admin", "123456", "888888", "12345", "123")
        private const val PREF_PASSWORDS = "knownPasswords"

        /**
         * Nova lista de IPs: cada camera que continua na rede fica na mesma posicao; uma que sumiu cede a posicao
         * para uma camera nova (o mesmo aparelho que voltou com outro IP). Sem camera nova, a antiga fica (pode estar
         * so reiniciando).
         */
        fun merge(current: List<String>, found: List<String>, max: Int = MAX): List<String> {
            val fresh = found.filter { it !in current }.toMutableList()
            val out = current.map { ip -> if (ip in found) ip else fresh.removeFirstOrNull() ?: ip }.toMutableList()
            out += fresh
            return out.distinct().take(max)
        }

        private fun octet(ip: String) = ip.substringAfterLast('.').toIntOrNull() ?: 0

        fun knownPasswords(platform: Platform): List<String> =
            (platform.pref(PREF_PASSWORDS) ?: "").split('\n').filter { it.isNotEmpty() }

        /** Guarda senhas que funcionam/funcionaram: nunca se perdem, mesmo se a lista de cameras for apagada. */
        fun rememberPasswords(platform: Platform, passwords: List<String>) {
            val known = knownPasswords(platform)
            val add = passwords.filter { it.isNotEmpty() && it !in known }
            if (add.isNotEmpty()) platform.setPref(PREF_PASSWORDS, (known + add).takeLast(8).joinToString("\n"))
        }
    }

    private val clock = TimeSource.Monotonic.markNow()
    private fun now() = clock.elapsedNow().inWholeMilliseconds

    private val _cameras = MutableStateFlow(Config.parseOrEmpty(platform.loadConfig()).take(maxCameras).also { cams ->
        rememberPasswords(platform, cams.map { it.password }) // a senha da configuracao antiga (digitada a mao) fica guardada
    })
    /** Cameras em uso agora (muda quando a busca acha um IP novo). */
    val cameras: StateFlow<List<CameraCfg>> = _cameras

    private val _generation = MutableStateFlow(0)
    /** Muda quando as cameras devem ser recriadas do zero (mesmo IP, mas presas sem imagem). */
    val generation: StateFlow<Int> = _generation

    private val _status = MutableStateFlow("")
    /** Mensagem da busca para mostrar na tela ("procurando câmeras…"); vazia quando esta tudo bem. */
    val status: StateFlow<String> = _status

    /** O app informa: cada camera (na ordem de [cameras]) esta mostrando video ao vivo? */
    var health: () -> List<Boolean> = { emptyList() }

    /** false = app em segundo plano: nao procura nem reinicia nada. */
    var active: () -> Boolean = { true }

    /** Loop da busca; roda ate a coroutine ser cancelada (sair da tela da camera). */
    suspend fun run() = withContext(platform.ioDispatcher) {
        var lastScan = -1L
        var badSince = 0L
        var lastRestart = now()
        var lastProbe = now()
        if (_cameras.value.isEmpty()) _status.value = "Procurando câmeras na rede…"
        while (isActive) {
            if (!active()) { badSince = 0; delay(2000); continue }
            val cams = _cameras.value
            val h = health()
            val allLive = cams.isNotEmpty() && h.size == cams.size && h.all { it }
            val t = now()
            // video ao vivo: apaga o aviso da ultima busca (ex.: "nenhum aparelho" visto enquanto a camera reiniciava)
            if (allLive) { badSince = 0; _status.value = "" } else if (badSince == 0L) badSince = t
            val badFor = if (badSince == 0L) 0L else t - badSince
            val sinceScan = if (lastScan < 0) Long.MAX_VALUE else t - lastScan

            val due = when {
                cams.isEmpty() -> sinceScan >= 5_000                         // nenhuma camera: procura sem parar
                !allLive -> badFor >= 10_000 && sinceScan >= 10_000          // alguma sem imagem: o IP pode ter mudado
                cams.size < maxCameras -> sinceScan >= 60_000                // tudo ok: de vez em quando procura outra
                else -> sinceScan >= 5 * 60_000
            }
            if (due) {
                // conferir a senha de novo na camera em uso so de vez em quando: cada conferencia ocupa uma sessao dela
                val probe = badFor >= 60_000 && t - lastProbe >= 60_000
                if (probe) lastProbe = t
                val changed = scanOnce(cams, h, probe)
                lastScan = now()
                if (changed) { badSince = 0; lastRestart = now() }
            }
            // mesmo IP, mas sem imagem ha muito tempo (ex.: voltou a energia e o video travou): recria tudo
            if (cams.isNotEmpty() && badFor >= 45_000 && now() - lastRestart >= 45_000 && _cameras.value === cams) {
                _generation.value = _generation.value + 1
                lastRestart = now(); badSince = now()
            }
            delay(2000)
        }
    }

    /** Uma varredura. true = a lista de cameras mudou. */
    private fun scanOnce(cams: List<CameraCfg>, health: List<Boolean>, probeCurrent: Boolean): Boolean {
        if (cams.isEmpty()) _status.value = "Procurando câmeras na rede…"
        val open = mutableListOf<String>()
        val hadNet = try {
            platform.scan(onFound = { ip -> synchronized(open) { open.add(ip) } }, onProgress = {}, cancelled = { !active() })
        } catch (e: Exception) { false }
        if (!hadNet) {
            if (cams.isEmpty()) _status.value = "Sem rede. Procurando de novo…"
            return false
        }
        val live = cams.filterIndexed { i, _ -> health.getOrElse(i) { false } }.associateBy { it.ip }
        val found = linkedMapOf<String, CameraFound>()
        val wrongPassword = mutableListOf<String>()
        val noAnswer = mutableListOf<String>()
        for (ip in synchronized(open) { open.toList() }.sortedBy { octet(it) }) {
            val cur = live[ip]
            if (cur != null) { found[ip] = CameraFound(ip, cur.user, cur.password); continue } // ja funcionando: nem confere
            val inUse = cams.firstOrNull { it.ip == ip }
            if (inUse != null && !probeCurrent) { found[ip] = CameraFound(ip, inUse.user, inUse.password); continue } // reconectando
            when (val p = findPassword(ip, cams)) {
                null -> noAnswer += ip
                WRONG -> wrongPassword += ip
                else -> found[ip] = CameraFound(ip, Config.DEFAULT_USER, p)
            }
        }
        // camera ao vivo que a varredura nao viu (timeout curto): continua
        for (c in live.values) if (c.ip !in found) found[c.ip] = CameraFound(c.ip, c.user, c.password)

        // sem camera utilizavel: mostra o que a busca viu (rede varrida, quem tem a porta 554 aberta), para diagnosticar
        val nets = runCatching { platform.networks() }.getOrDefault(emptyList()).joinToString().ifEmpty { "?" }
        _status.value = when {
            found.isNotEmpty() -> ""
            wrongPassword.isNotEmpty() -> "Câmera em ${wrongPassword.joinToString()}, mas nenhuma senha conhecida funcionou."
            noAnswer.isNotEmpty() -> "Rede $nets · porta 554 aberta em ${noAnswer.joinToString()}\nconferência da senha falhou (${noAnswer.joinToString { lastError[it] ?: "?" }}): tentando conectar direto…"
            else -> "Procurando câmeras… rede $nets\nNenhum aparelho com a porta 554 aberta."
        }
        // a porta 554 responde mas a conferencia falhou: tenta mesmo assim com o melhor palpite de senha
        // (o cliente do video e outro; se ele tambem falhar, o motivo aparece na tela)
        if (found.isEmpty() && noAnswer.isNotEmpty()) for (ip in noAnswer) found[ip] = CameraFound(ip, Config.DEFAULT_USER, guessPassword(ip, cams))
        if (found.isEmpty()) return false // nada na rede agora (camera reiniciando?): mantem as atuais tentando

        val ips = merge(cams.map { it.ip }, found.keys.toList(), maxCameras)
        val next = ips.map { ip ->
            found[ip] ?: cams.first { it.ip == ip }.let { CameraFound(it.ip, it.user, it.password) }
        }
        val same = next.map { it.ip to it.password } == cams.map { it.ip to it.password }
        if (same) return false
        val opt = Config.options(platform.loadConfig() ?: "")
        val json = Config.toJson(next, opt)
        platform.saveConfig(json)
        _cameras.value = Config.parseOrEmpty(json)
        return true
    }

    private val WRONG = "\u0000wrong"
    private val lastError = HashMap<String, String>()

    /** Melhor palpite de senha para uma camera que nao respondeu a conferencia (o video usa outro cliente RTSP). */
    private fun guessPassword(ip: String, cams: List<CameraCfg>): String =
        cams.firstOrNull { it.ip == ip }?.password ?: cams.firstOrNull()?.password
            ?: knownPasswords(platform).lastOrNull() ?: platform.defaultPassword

    /** Senha que a camera aceita; null = nao e camera (ou nao respondeu); [WRONG] = camera, mas nenhuma senha serve. */
    private fun findPassword(ip: String, cams: List<CameraCfg>): String? {
        val known = knownPasswords(platform)
        val candidates = LinkedHashSet<String>().apply {
            cams.firstOrNull { it.ip == ip }?.let { add(it.password) }
            cams.forEach { add(it.password) }
            addAll(known)
            add(platform.defaultPassword)
            addAll(FACTORY_PASSWORDS)
        }
        var anyAnswer = false
        var errors = 0
        for (p in candidates) {
            var res = platform.auth(ip, p)
            if (res.auth == Auth.ERROR) { Thread.sleep(1500); res = platform.auth(ip, p) } // camera ocupada/lenta: tenta de novo
            if (res.auth == Auth.ERROR) lastError[ip] = res.detail
            when (res.auth) {
                Auth.OK -> { rememberPasswords(platform, listOf(p)); return p }
                Auth.BAD_PASSWORD -> anyAnswer = true
                Auth.ERROR -> if (!anyAnswer || ++errors >= 2) return if (anyAnswer) WRONG else null // nao respondeu como camera
            }
        }
        return if (anyAnswer) WRONG else null
    }
}
