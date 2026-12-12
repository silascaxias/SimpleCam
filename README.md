# SimpleCam

Visualizador de cameras IP (RTSP) simples, para **celular, TV box Android e PC**. Substitui o Yoosee e o antigo `camcanto`.
Um so projeto Kotlin Multiplatform: as telas (configuracao, camera, diagnostico) sao as mesmas nas tres plataformas.

- **Camera dupla** (1 IP, 2 lentes empilhadas no mesmo quadro): modos lado a lado, empilhadas, sobreposta e invertida.
- **Tela limpa**: so o video e a engrenagem. O icone de volume so existe se a opcao **Som** estiver ligada (comeca sempre mudo).
- **SD/HD** pelo indicador (opcional); UDP/TCP e decoder de hardware/software o app escolhe sozinho.
- **Busca automatica**: nao pede IP nem senha. Fica em loop procurando as cameras na rede (porta 554), confere a senha
  sozinho e, se a camera voltar com outro IP (queda de energia/internet), troca para o IP novo. Se a imagem ficar
  travada sem voltar, recria a conexao do zero sozinho.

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
Abre sozinho no boot (alguns boxes exigem permitir "iniciar automaticamente") e liga o Wi-Fi se ele voltar desligado
(queda de energia; ate o Android 9). Tambem reabre sozinho depois de atualizar.
Para testes ha um emulador parecido com o TV box (`TVBox_RK3228`: Android TV API 25, 1280x720, x86).

## PC

```
gradlew :desktop:run                       # roda direto
gradlew :desktop:createDistributable       # pasta com SimpleCam.exe (JDK completo: COMPOSE_JAVA_HOME)
```
Janela sem borda, sempre no topo: arraste (gruda no canto), bordas ou roda do mouse mudam o tamanho, duplo clique
alterna pequeno/grande, botao direito abre o menu (canto, modo, qualidade, opacidade, clicar atraves, travar,
configuracoes). Icone da bandeja: unico jeito de desligar o "clicar atraves". Dados em `~/.simplecam`.

## Senha da camera (automatica)

Nao ha campo de senha. A busca tenta, nesta ordem: as senhas que ja funcionaram neste aparelho (ficam guardadas),
a senha embutida no build e algumas senhas de fabrica comuns. Para embutir a senha num build local,
crie/edite `local.properties` (fica fora do git):

```
camera.password=SUA_SENHA
```

Nos builds do GitHub Actions a senha vem do segredo `CAMERA_PASSWORD` do repositorio
(Settings > Secrets and variables > Actions).

## Notas
- A camera pode limitar sessoes simultaneas: feche outros visualizadores se nao conectar.
- No Android, `cameras.json` em `/sdcard/Android/data/com.silas.simplecam/files/` (via adb) tem prioridade sobre a configuracao salva.
- O decoder de hardware de alguns TV boxes (Rockchip) nao aguenta o HD da camera dupla (1920x2160): o app usa o SD e,
  se preciso, o decoder de software.
- Um decoder so por camera: o quadro inteiro (2 lentes empilhadas) vai para uma textura e o OpenGL desenha cada lente
  no seu lugar (`GlVideoRenderer`). Com a opcao "Mostrar SD/FHD" a etiqueta mostra tambem HW/SW (decoder), a perda de
  pacotes e os quadros descartados a cada 2 s.
