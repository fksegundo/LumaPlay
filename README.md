# LumaPlay Android (Celular/Tablet + Android TV)

Versão nativa Android em **Kotlin + Jetpack Compose + Media3 (ExoPlayer)** do **LumaPlay** — 100% standalone (conecta direto no servidor Xtream Codes, funcionando em 4G/5G fora de casa e na Android TV / Google TV / Fire Stick no mesmo APK).

## Recursos Incluídos
- **Multi-Perfis** como tela inicial (*Quem está assistindo?*), com favoritos, *Continuar Assistindo* e streamers isolados por perfil.
- **Perfil Infantil (Kids)** com allowlist curada até 10 anos (editável nas Configurações) e blocklist de segurança.
- **Top Bar com 3 Contextos:** `On Demand` (sem Hero Banner, com *Continuar Assistindo* + long-press para remover, *Minha Lista*, *Recentes*, número absoluto `Ep. #` em séries), `TV ao Vivo` (★ Favoritos + ícones Imgur sem bloqueio de Referer) e `Live Streaming` (Twitch nativo no ExoPlayer + Kick fullscreen automático).
- **Player Nativo Media3 / ExoPlayer:** suporta `.m3u8`, `.mp4`, `.mkv`, 4K HDR (badge 4K CinemaScope corrigido), seleção nativa de **Áudio** e **Legendas**, **Proporção de Tela**, **Controle de Buffer** (`DefaultLoadControl`: Rápido / Padrão / Alto) e **Pular Abertura** (AniSkip + IntroDB).

## Como Gerar o APK
### Opção 1: Automático na Nuvem (GitHub Actions — sem instalar nada no PC)
1. Suba este repositório para um repositório no seu GitHub (`git remote add origin ... && git push -u origin main`).
2. Na aba **Actions** do GitHub, o workflow [build-apk.yml](.github/workflows/build-apk.yml) gera automaticamente o artefato **`LumaPlay-debug-apk`** pronto para instalar no celular ou Android TV!

### Opção 2: Localmente (Android Studio ou Gradle)
1. Abra a pasta `/home/filons/Documentos/Codigos/lumaplay-android` no **Android Studio** (com JDK 17 e Android SDK 35) e clique em **Build → Build APK(s)**.
2. Ou via terminal com Gradle 8.9+:
   ```bash
   gradle assembleDebug
   ```
   O APK será gerado em `app/build/outputs/apk/debug/app-debug.apk`.
