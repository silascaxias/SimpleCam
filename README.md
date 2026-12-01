# SimpleCam

Visualizador de cameras IP (RTSP) simples, para **celular, TV box Android e PC**. Substitui o Yoosee e o antigo `camcanto`.
Um so projeto Kotlin Multiplatform: as telas (configuracao, camera, diagnostico) sao as mesmas nas tres plataformas.

- **Camera dupla** (1 IP, 2 lentes empilhadas no mesmo quadro): modos lado a lado, empilhadas, sobreposta e invertida.
- **Tela limpa**: so o video e a engrenagem. O icone de volume so existe se a opcao **Som** estiver ligada (comeca sempre mudo).
- **SD/HD** pelo indicador (opcional); UDP/TCP e decoder de hardware/software o app escolhe sozinho.

## Estrutura

| Modulo | O que e |
|---|---|
| `core` | JVM puro: RTSP/RTP/SDP, autenticacao, G.711, varredura da rede |
| `shared` | KMP (Android + PC): configuracao, layout das lentes e telas em Compose |
| `app` | Android (celular/TV box): decoder `MediaCodec`, audio, `MainActivity` |
| `desktop` | PC: mini-janela sempre no topo (como o camcanto), decoder FFmpeg (JavaCV) |

## Android

```
gradlew :app:assembleRelease          # app/build/outputs/apk/release/app-release.apk
adb install -r SimpleCam.apk
```
Controle remoto: setas esquerda/direita trocam o modo; OK, Enter ou Menu abrem a configuracao.
Abre sozinho no boot (alguns boxes exigem permitir "iniciar automaticamente").
Para testes ha um emulador parecido com o TV box (`TVBox_RK3228`: Android TV API 25, 1280x720, x86).

## PC

```
gradlew :desktop:run                       # roda direto
gradlew :desktop:createDistributable       # pasta com SimpleCam.exe (JDK completo: COMPOSE_JAVA_HOME)
```
Janela sem borda, sempre no topo: arraste (gruda no canto), bordas ou roda do mouse mudam o tamanho, duplo clique
alterna pequeno/grande, botao direito abre o menu (canto, modo, qualidade, opacidade, clicar atraves, travar,
configuracoes). Icone da bandeja: unico jeito de desligar o "clicar atraves". Dados em `~/.simplecam`.

## Senha padrao da camera

Para o app ja vir com a senha preenchida, crie/edite `local.properties` (fica fora do git):

```
camera.password=SUA_SENHA
```

Sem isso o campo de senha comeca vazio. Os builds do GitHub Actions saem sem a senha.

## Notas
- A camera pode limitar sessoes simultaneas: feche outros visualizadores se nao conectar.
- No Android, `cameras.json` em `/sdcard/Android/data/com.silas.simplecam/files/` (via adb) tem prioridade sobre a configuracao salva.
- O decoder de hardware de alguns TV boxes (Rockchip) nao aguenta o HD da camera dupla (1920x2160): o app usa o SD e,
  se preciso, o decoder de software.
