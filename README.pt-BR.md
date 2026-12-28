# LumaPlay Android

<p align="left">
  <a href="README.md">🇺🇸 English</a> | <strong>🇧🇷 Português (Brasil)</strong>
</p>

Cliente nativo de mídia para **Android (Smartphones, Tablets, Android TV, Google TV, Fire Stick e Projetores Android)** desenvolvido em **Kotlin + Jetpack Compose + Media3 (ExoPlayer)** com suporte à API **Xtream Codes**.

> Procurando a versão web para **Smart TVs Hisense (VIDAA OS)** com hospedagem via Docker / Cloudflare Workers / OpenWrt? Veja o projeto irmão: **[fksegundo/LumaPlay-TV](https://github.com/fksegundo/LumaPlay-TV)**.

> **Aviso Legal (Disclaimer):** O **LumaPlay** é estritamente um reprodutor de mídia (player/cliente) de código aberto. Este repositório **não** fornece, hospeda, distribui nem promove listas IPTV, canais, filmes, séries ou qualquer conteúdo protegido por direitos autorais. O usuário é integralmente responsável por fornecer suas próprias credenciais de servidor legalmente autorizadas.

---

## Screenshots

### Android TV / Projetores
| Seleção de Perfis | Downloads Offline & Top Bar |
| :---: | :---: |
| ![Seleção de Perfis](docs/screenshots/tv-profiles.png) | ![Downloads Offline](docs/screenshots/tv-downloads.png) |

### Smartphone (Retrato)
<p align="center">
  <img src="docs/screenshots/mobile-login.png" alt="Login Xtream Codes (Mobile)" width="280" />
</p>

---

## Principais Recursos

### Interface Adaptativa (Toque + Controle Remoto D-Pad)
- **Smartphone (Retrato):** barra superior compacta + navegação inferior (*Bottom Navigation Bar*).
- **Tablet / Paisagem / Android TV / Projetores:** barra superior unificada com relógio integrado, navegação 100% por controle remoto (D-Pad), anéis de foco de alto contraste e seletor de temporadas acessível.
- **Navegação hierárquica no botão Voltar:** retorna entre telas internas e exige **duplo clique no Voltar** (*"Pressione Voltar novamente para sair"*) na tela inicial para evitar saídas acidentais.

### Multi-Perfis & Controle Parental
- Tela inicial *"Quem está assistindo?"* com histórico, favoritos, **Continuar Assistindo** e preferências isoladas por perfil.
- **Perfil Infantil (Kids):** allowlist curada (editável nos Ajustes) combinada com blocklist de segurança via regex pré-compilada.

### Catálogo, Metadados & Continuar Assistindo
- **Continuar Assistindo inteligente:** retoma exatamente no episódio e minuto onde parou — ou avança automaticamente para o **próximo episódio** quando o anterior já foi concluído (`>= 90%`).
- Filtros por categoria, ordenação (*Padrão*, *Recentes*, *Melhor Nota*, *A–Z*), busca global e cache em disco de 30 minutos + cache de imagens Coil (RAM + 120 MB disco).
- Sinopses e notas por episódio via **TVMaze** (automático) com suporte opcional a chaves **TMDB (PT-BR)** e **OMDb (IMDb)**.

### Player Nativo Media3 / ExoPlayer
- Overlay unificado em Jetpack Compose (funciona igualmente bem por **toque** e **controle remoto D-Pad**), com ocultação automática durante a reprodução:
  - Barra de progresso com **aceleração progressiva** pelo D-Pad (`10s → 30s → 60s → 120s`);
  - Controles de **Episódio Anterior / Próximo Episódio**, `-10s`, `Play/Pause`, `+10s`, **Banner "Próximo Episódio"** nos últimos 20s e **auto-play** ao fim do episódio;
  - **Pular Abertura / Recap / Encerramento** (AniSkip + IntroDB) com atalho direto no botão **OK** do controle remoto;
  - Badge de resolução (`4K UHD`, `1080p FHD`, `720p HD`), previsão **"Termina às HH:MM"** e relógio integrado;
  - Seleção de **Proporção de Tela**, **Faixas de Áudio** e **Legendas** com memória automática do idioma preferido;
  - **TV ao Vivo estilo TiviMate:** zapping rápido com `▲`/`▼` (ou `CH+`/`CH-`), **Mini-Lista lateral de Canais** com filtro de Favoritos (`◀` ou `☰ Canais`) e reconexão automática em quedas de sinal.
- **Transmitir / Espelhar:** descoberta automática de TVs **DLNA/UPnP** na rede Wi-Fi + atalho para **Smart View / Cast** do Android.
- **Picture-in-Picture (PiP):** janela flutuante com controles remotos de Play/Pause e `±10s`.
- **Downloads Offline:** download em segundo plano pelo `DownloadManager` nativo e entrada automática no modo Offline quando sem internet.

---

## Estrutura do Projeto

- `app/src/main/java/com/lumaplay/app/data/` — Cliente Xtream com cache em disco, `ProfileStore`, `KidsFilter`, `SkipIntroService` (AniSkip/IntroDB/TMDB/TVMaze/OMDb), `DownloadStore` e `TwitchResolver`.
- `app/src/main/java/com/lumaplay/app/player/` — `PlayerActivity` (ExoPlayer + Overlay TV/Touch + PiP + Cast + Mini-Lista), `PlayerSession`, `DlnaCaster` e `KickEmbedActivity`.
- `app/src/main/java/com/lumaplay/app/ui/` — Telas Compose adaptativas (`Screens.kt`) e tema/branding vetorial (`Theme.kt`).
- `.github/workflows/build-apk.yml` — Build automático de APK debug em cada push na `main`.
- `.github/workflows/release.yml` — Build, assinatura automática e publicação de **GitHub Release** com `SHA256SUMS.txt` ao enviar tags `v*`.

---

## Como Compilar Localmente

Pré-requisitos: **JDK 17**, **Gradle 8.9** e **Android SDK 35**.

```bash
# Compilar APK de debug
gradle assembleDebug

# Instalar via ADB (USB ou Wi-Fi)
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Build de Release Assinado (opcional)
Crie um arquivo `.env` local (ignorado pelo git) com o caminho e credenciais da sua keystore:

```env
KEYSTORE_PATH=/caminho/para/sua-chave.jks
KEYSTORE_ALIAS=lumaplay
KEYSTORE_PASS=sua-senha
KEY_PASS=sua-senha
```

```bash
set -a && source .env && set +a
gradle assembleRelease -x lintVitalRelease
zipalign -f -p 4 app/build/outputs/apk/release/app-release-unsigned.apk /tmp/aligned.apk
apksigner sign \
  --ks "$KEYSTORE_PATH" \
  --ks-key-alias "$KEYSTORE_ALIAS" \
  --ks-pass "pass:$KEYSTORE_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --out LumaPlay-release.apk /tmp/aligned.apk
```

---

## Licença

Distribuído sob a licença **MIT**. Veja [LICENSE](LICENSE) para mais detalhes.
