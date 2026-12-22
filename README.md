# LumaPlay Android (Celular/Tablet + Android TV)

Versão nativa Android em **Kotlin + Jetpack Compose + Media3 (ExoPlayer)** do **LumaPlay** — 100% standalone (conecta direto no servidor Xtream Codes, funcionando em 4G/5G fora de casa e na Android TV / Google TV / Fire Stick no mesmo APK).

## Recursos Incluídos
- **Identidade Visual LumaPlay:** Logo vetorial customizada, wordmark **LUMAPLAY** e ícone único no launcher (compatível com smartphones e Android TV).
- **Layout Adaptativo:**
  - **Celular (Retrato):** Top Bar compacta de 1 linha + Bottom Navigation Bar.
  - **Celular (Paisagem) / Tablet / Android TV:** Top Bar de 1 linha com suporte completo a toque e controle remoto (D-Pad).
- **Multi-Perfis** como tela inicial (*Quem está assistindo?*), com favoritos, *Continuar Assistindo* (long-press para remover) e preferências isoladas por perfil.
- **Perfil Infantil (Kids)** com allowlist curada até 10 anos (editável nas Configurações) e blocklist de segurança com regex pré-compilada.
- **Catálogo Completo & Performance:**
  - Filtros por categoria, ordenação (Padrão, A–Z, Recentes) e grades responsivas de pôsteres em **Filmes**, **Séries** e **TV ao Vivo**.
  - Cache em disco de 30 minutos para catálogo, carregamento assíncrono em paralelo e cache de imagens (RAM + 120 MB disco) com remoção de `Referer` para ícones Imgur.
  - Aba **Live Streaming** (Twitch + Kick) desativada por padrão no Android e ativável em **Configurações**.
- **Player Nativo Media3 / ExoPlayer:**
  - Suporte a `.m3u8`, `.mp4`, `.mkv`, 4K HDR (badge 4K CinemaScope), faixas de **Áudio** e **Legendas**, **Proporção de Tela**, **Controle de Buffer** (`DefaultLoadControl`) e **Pular Abertura** (AniSkip + IntroDB).
  - **Transmitir / Espelhar para TV:** Descoberta automática de TVs **DLNA/UPnP** na Wi-Fi com controles remotos (Play/Pause/Stop) + atalho direto para **Smart View / Cast** do Android.
  - **Picture-in-Picture (PiP):** Janelinha flutuante automática ao trocar de app (ou pelo botão `⧉ PiP`), com controles remotos de Play/Pause e ±10s.
  - **Downloads Offline & Modo Offline Automático:** Baixe filmes e episódios em segundo plano pelo `DownloadManager` nativo; ao abrir o app sem internet, entra automaticamente na tela de **Downloads** para assistir tudo offline.

## Estrutura do Projeto
- `app/src/main/java/com/lumaplay/app/data/` — Cliente Xtream com cache em disco, armazenamento de perfis, filtro Kids e serviço Skip Intro.
- `app/src/main/java/com/lumaplay/app/player/` — `PlayerActivity` (ExoPlayer + PiP + Cast UI), `DlnaCaster` (SSDP/AVTransport) e `KickEmbedActivity`.
- `app/src/main/java/com/lumaplay/app/ui/` — Telas Compose adaptativas (`Screens.kt`), logo vetorial (`LumaBranding.kt`) e tema (`Theme.kt`).
- `.github/workflows/build-apk.yml` — Build automático de APK no GitHub Actions.

## Como Compilar e Instalar
```bash
# Compilar APK de debug localmente (JDK 17 + Gradle 8.9 + Android SDK 35)
gradle assembleDebug

# Instalar no celular via ADB (USB ou Depuração por Wi-Fi)
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
O APK gerado fica em `app/build/outputs/apk/debug/app-debug.apk`.
