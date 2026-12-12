package com.silas.simplecam

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow

/** O que cada plataforma (Android, PC) oferece ao codigo compartilhado. */
interface Platform {
    val name: String
    /** Dispatcher para trabalho bloqueante (rede, disco). */
    val ioDispatcher: CoroutineDispatcher
    /** Senha embutida no build (local.properties; pode ser vazia): uma das tentadas pela busca automatica. */
    val defaultPassword: String
    /** Versao do app para mostrar na tela (ex.: "v1.1.0 (build 12)"). */
    val version: String

    fun loadConfig(): String?
    fun saveConfig(json: String)

    /** Preferencias simples (modo de exibicao, etc.). */
    fun pref(key: String): String?
    fun setPref(key: String, value: String)

    /** Procura cameras na rede local. Bloqueante. Devolve false se nao ha rede. */
    fun scan(onFound: (String) -> Unit, onProgress: (Int) -> Unit, cancelled: () -> Boolean): Boolean

    /** Redes locais que a busca varre (ex.: "192.168.99.x"), para mostrar na tela. */
    fun networks(): List<String> = emptyList()

    /** Confere usuario/senha no IP com um RTSP DESCRIBE. Bloqueante. */
    fun auth(ip: String, password: String): AuthResult

    /** Texto do diagnostico do aparelho (decodificadores, tela, ...). */
    fun diagnostics(): String

    /** Fecha o aplicativo. */
    fun exit()
}

/** Resultado da conferencia da senha numa camera. */
enum class Auth { OK, BAD_PASSWORD, ERROR }
data class AuthResult(val auth: Auth, val detail: String = "")

/** Estado exibido por cima do video de uma camera. */
data class EngineUi(
    val label: String = "",        // mensagem central ("reconectando...", motivo da falha)
    val badge: String = "",        // "SD" ou "HD"
    val hasAudio: Boolean = false, // a camera esta mandando audio
    val rendered: Boolean = false, // ja mostrou imagem
) {
    /** Mostrando video ao vivo agora (sem mensagem de conexao/reconexao por cima). */
    val live: Boolean get() = rendered && label.isEmpty()
}

/** Uma camera ligada: cuida da rede, do decodificador e da reconexao. Implementado por plataforma. */
interface CameraEngine {
    val ui: StateFlow<EngineUi>
    fun setMuted(muted: Boolean)
    /** Alterna SD <-> HD (HD so onde o aparelho aguenta). */
    fun cycleQuality()
    fun start()
    fun stop()
}

/**
 * Area de video de UMA camera, desenhada pela plataforma (Android: duas TextureViews com MediaCodec;
 * PC: quadros decodificados pelo FFmpeg num Canvas). Recebe os retangulos das 2 lentes.
 */
typealias VideoLayer = @Composable (engine: CameraEngine, lens1: androidx.compose.ui.geometry.Rect,
                                    lens2: androidx.compose.ui.geometry.Rect, modifier: Modifier) -> Unit
