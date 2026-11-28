# SimpleCam

Visualizador RTSP minimo para TV Box (substitui o Yoosee). Sem UI: abre, conecta e mostra.
1 camera = tela cheia; 2 cameras = tela dividida automaticamente (SD por padrao); ate 4 (grade 2x2).

## Instalar
```
adb connect <ip-do-tvbox>
adb install -r SimpleCam.apk
```

## Configurar cameras
Copie `cameras.example.json` para `cameras.json`, edite e envie:
```
adb push cameras.json /sdcard/Android/data/com.silas.simplecam/files/cameras.json
```
(abra o app uma vez antes para a pasta existir). Sem esse arquivo, usa a config embutida em
`app/src/main/assets/cameras.default.json` (fora do git; contem a senha).
`quality`: `auto` (HD com 1 camera, SD com 2+), `hd` ou `sd`.

## Notas
- A camera so aceita RTSP via UDP (TCP falha), como no camcanto desktop.
- A camera pode limitar sessoes simultaneas: feche Yoosee/camcanto se o TV Box nao conectar.
- Abre sozinho no boot (`BOOT_COMPLETED`); alguns boxes exigem permitir "iniciar automaticamente".

## Build
`gradlew assembleRelease` (JDK 17+, Android SDK; ajuste `local.properties`).

## Senha padrao da camera

Para o app ja vir com a senha preenchida, crie/edite `local.properties` (fica fora do git) e adicione:

```
camera.password=SUA_SENHA
```

Sem isso o campo de senha comeca vazio.
