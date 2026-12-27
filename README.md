<div align="center">

# Bubbl.

**Leitor de mangás e quadrinhos para Android — toque no balão, zoom na hora.**

[![CI](https://github.com/walterfr/bubbl/actions/workflows/android.yml/badge.svg)](https://github.com/walterfr/bubbl/actions/workflows/android.yml)
![minSdk](https://img.shields.io/badge/minSdk-26-blue)
![Kotlin](https://img.shields.io/badge/Kotlin-2.1-7F52FF)
![License](https://img.shields.io/badge/license-MIT-green)

<img src="docs/img/home.png" width="640" alt="Tela inicial do Bubbl."/>

</div>

---

## O que é

Bubbl. abre arquivos de quadrinho/mangá e deixa a leitura fluida numa ideia central: **um toque no balão de diálogo amplia só ele, no lugar e no próprio formato**. Toca de novo, ele volta pra página. Pinça e toque duplo continuam lá para o zoom comum.

A detecção é heurística: acerta melhor balões de contorno fechado, pode perder balões abertos e às vezes amplia outra forma fechada, como um rosto ou um objeto.

## Instalação

1. Baixe o `bubbl-vX.Y.Z.apk` mais recente na página [Releases](https://github.com/walterfr/bubbl/releases) do GitHub.
2. Abra o APK no celular. Na primeira vez o Android pede para **permitir a instalação de fontes desconhecidas** para o app que abriu o arquivo (navegador ou gerenciador de arquivos) — permita e confirme a instalação.
3. Requer **Android 8.0+ (API 26)**.

**Atualizações automáticas:** com o [Obtainium](https://github.com/ImranR98/Obtainium) instalado, toque no botão abaixo e ele passa a acompanhar as releases daqui.

[![Adicionar ao Obtainium](https://img.shields.io/badge/Obtainium-adicionar-7F52FF?logo=obtainium&logoColor=white)](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22com.bubbl.reader%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fwalterfr%2Fbubbl%22%2C%22author%22%3A%22walterfr%22%2C%22name%22%3A%22Bubbl.%22%7D)

Depois de instalado, o Bubbl. aparece no **"Abrir com…"** de gerenciadores de arquivos e outros apps para CBZ, CBR, CB7, CBT, PDF e EPUB.

## Recursos

- **Zoom no balão** com um toque, ancorado onde ele está, com animação suave.
- **Tiling de imagens grandes** — páginas de mangá em alta resolução sem estourar memória.
- **Leitura imersiva** — barras de sistema escondidas, chrome auto-ocultável com painel de ajustes (`BottomSheet`), prévia ao arrastar o slider, brilho independente, dimmer noturno e tela sempre ligada.
- **Modos de exibição** — página única, página dupla automática em paisagem (com deslocamento de capa), corte automático de bordas e modo webtoon (rolagem vertical contínua).
- **Continuar de onde parou** — cada livro guarda a última página; a Home lista até 10 recentes com capa e barra de progresso (grade de 3 colunas em tablets) e lê título de `ComicInfo.xml`.
- **Direita→esquerda (mangá)** — alterna a direção de leitura por livro; o slider acompanha o sentido.
- **Abertura com progresso** — "Abrindo… 12 / 80" e botão Cancelar.
- **Sobrevive à morte do processo** — o leitor recarrega o livro sozinho ao voltar do segundo plano.
- **Vários formatos** num pipeline único.
- **"Abrir com…"** — abre quadrinhos e PDFs direto do gerenciador de arquivos, Drive etc.
- **Material 3** (tema escuro), ícone adaptativo vetorial.

## Formatos suportados

| Formato | Como é lido |
|---|---|
| **CBZ / ZIP** | Imagens no arquivo (`java.util.zip`) |
| **CBR / RAR (RAR4/RAR5)** | [libarchive](https://github.com/zhanghai/libarchive-android) (100% FOSS) |
| **CB7 / 7z · CBT / TAR** | [libarchive](https://github.com/zhanghai/libarchive-android) (100% FOSS) |
| **PDF** | `PdfRenderer` nativo do Android (sem lib) |
| **EPUB** (fixed-layout) | Imagens do container, ordem por nome |
| **Imagens** | JPG · PNG · WEBP · GIF · BMP |
| **Pasta** | Seletor de árvore (SAF / `DocumentFile`) |

Tudo é convertido numa **lista única de páginas** (`Uri`), então o visualizador trata todo formato igual. Detalhes em [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Gestos e controles

| Gesto / controle | Ação |
|---|---|
| **Toque** | Amplia o balão sob o dedo (no formato dele); sem balão, mostra/oculta o chrome |
| **Toque duplo** | Zoom normal do documento |
| **Pinça** | Zoom livre |
| **Arrastar** | Pan (quando com zoom) |
| **Deslizar horizontal / vertical** | Trocar de página, mesmo com um balão aberto (ou rolar no modo webtoon) |
| **Botões de volume** | Avançar/voltar página (ou spread em página dupla) |
| **Slider inferior** | Pular para qualquer página com prévia em miniatura (invertido em direita→esquerda) |
| **Botão de ajustes** (topo do leitor) | Direção, brilho, dimmer noturno, tela ligada, corte de bordas, página dupla e modo webtoon |
| **Botão de direção** (topo do leitor) | Alterna esquerda→direita / direita→esquerda (mangá), salvo por livro |
| **Toque em "Continuar lendo"** (Home) | Reabre o livro na última página |
| **Toque longo em "Continuar lendo"** | Remove da lista (com Desfazer) |
| **Cancelar** (ao abrir) | Interrompe a extração do livro |

## Build & Run

Requisitos: **JDK 17**, Android SDK (platform 36), um dispositivo/emulador **Android 8.0+ (API 26)**.

```bash
git clone https://github.com/walterfr/bubbl.git
cd bubbl
./gradlew installDebug     # compila e instala no dispositivo conectado
```

Só gerar o APK:

```bash
./gradlew assembleDebug    # app/build/outputs/apk/debug/app-debug.apk
```

Rodar os testes:

```bash
./gradlew test
```

> No Windows, use `gradlew.bat`. Ou abra a pasta no **Android Studio** (Meerkat+) e rode a config `app`.

## Stack

- **Kotlin** · Android Views · Material 3
- [SubsamplingScaleImageView](https://github.com/davemorrissey/subsampling-scale-image-view) — pan/zoom + tiling
- [OpenCV](https://opencv.org/) — contornos na detecção de balão
- ViewPager2 · Coroutines · DocumentFile
- `PdfRenderer` (nativo) · libarchive (CBR, CB7, CBT)

## Roadmap

- [x] Zoom no balão: **toque único** isola o balão (flood-fill) e infla ~2x no seu formato; **toque duplo** dá o zoom normal do documento.
- [x] Detecção em cascata: flood-fill local → contornos OpenCV → flood-fill global.
- [ ] Tocar no fundo da página às vezes amplia outro elemento (rosto, objeto, cenário) em vez de mostrar os controles.
- [ ] Detecção robusta de balão (modelo ML) para os casos que a heurística erra.
- [x] Direção de leitura direita→esquerda (mangá), por livro.
- [x] Continuar de onde parou + histórico de recentes ("Continuar lendo").
- [ ] Biblioteca completa / marcadores.
- [ ] Carga de páginas sob demanda (hoje extrai o livro inteiro pro cache ao abrir).
- [ ] EPUB baseado em texto (parse de OPF/spine + render HTML).

Veja limitações detalhadas em [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#limitações-conhecidas).

## Contribuindo

PRs e issues são bem-vindos. Leia [CONTRIBUTING.md](CONTRIBUTING.md).

## Apoie o projeto

Este projeto é gratuito e de código aberto. Se ele te ajudou, considere apoiar pelo [GitHub Sponsors](https://github.com/sponsors/walterfr), pelo [Ko-fi](https://ko-fi.com/walterfr) ou pelo [Buy Me a Coffee](https://buymeacoffee.com/walterfr).

Pix e transferências em dólar ou euro (Wise): [walterfr.com.br/apoie](https://walterfr.com.br/apoie)

## Licença

[MIT](LICENSE) © Walter Rebouças
