# Changelog

Formato baseado em [Keep a Changelog](https://keepachangelog.com/pt-BR/1.1.0/),
versionamento [SemVer](https://semver.org/lang/pt-BR/).

## [Não lançado]

## [0.3.2] - 2026-12-27

### Adicionado
- Deslizar com um balão aberto fecha o balão e troca de página.
- Webtoon guarda também a posição dentro da página, ao girar e ao reabrir.
- Dica na Home de que segurar um recente o remove da lista.

### Alterado
- Página dupla: as duas páginas encostam na lombada, sem vão no meio.
- Painel de ajustes abre inteiro em paisagem; brilho automático mostra o
  controle desativado; "Deslocar página dupla" virou "Página dupla: capa sozinha".

### Corrigido
- "Cortar bordas" não cortava páginas que cabem na tela, e o toque no balão
  errava o alvo.
- Em páginas sem margem, tocar no fundo ou fora da página ampliava um pedaço do
  cenário e não havia como abrir os controles.
- Arquivo corrompido mostrava erro técnico em inglês.
- Ícones da barra de status ilegíveis com o sistema no tema claro.
- Acessibilidade: slider informa a página certa em direita→esquerda, páginas e
  botão Voltar têm descrição, botões do leitor com 48 dp e controles que não
  somem com leitor de tela ativo.

## [0.3.1] - 2026-12-26

### Adicionado
- Splash com a arte do app ao abrir pelo ícone (retrato e paisagem).

### Alterado
- OpenCV 4.10.0 → 4.14.0: libs `arm64-v8a` alinhadas a páginas de 16 KB.
- Build debug usa o id `com.bubbl.reader.debug` e instala ao lado do release.
- Releases passam a ser enviadas ao itch.io pela CI (`itch.yml`).

### Corrigido
- Capas não apareciam na Home: a miniatura nunca era gravada.
- Prévia do slider não aparecia, pelo mesmo erro ao ler as dimensões.
- Crash ao tocar num balão depois que o Android limpava o cache por falta de
  espaço. O livro aberto agora fica em `noBackupFilesDir`.

## [0.3.0] - 2026-12-26

### Adicionado
- **Capas e progresso na Home ("Continuar lendo")**: miniaturas JPEG da página
  0 (`CoverStore`), barra de progresso linear e grade de 3 colunas em tablets
  (`sw600dp`).
- **Metadados `ComicInfo.xml`**: leitura de série, número, volume e título em
  CBZ/CBR/CB7/CBT (persistidos em `.title` no cache).
- **Chrome auto-ocultável e painel de ajustes**: barras superior/inferior somem
  após 2,5 s e alternam com toque fora de balões; `BottomSheetDialog` Material 3
  reúne direção, brilho, dimmer noturno, tela ligada e modos de exibição.
- **Prévia no slider**: miniatura flutuante decodificada em background ao
  arrastar a barra de página.
- **Brilho independente, dimmer noturno e manter tela ligada** (`ReaderPrefs`).
- **Página dupla (paisagem) com deslocamento de capa (`Spread Shift`)**
  (`Spreads`, `item_spread.xml`), respeitando LTR/RTL automaticamente.
- **Corte automático de bordas (`CropBorders` + `CroppingRegionDecoder`)**:
  remove margens brancas ou pretas mantendo alinhamento do zoom no balão.
- **Modo Webtoon (`WebtoonAdapter`)**: rolagem vertical contínua com zoom no
  balão mapeado para as coordenadas originais.

## [0.2.4] - 2026-12-25

### Adicionado
- **CBR/RAR (RAR4 e RAR5), CB7 (7z) e CBT (TAR)** via `libarchive`
  (`me.zhanghai.android.libarchive:library:1.1.6`, Apache-2.0 / BSD-2-Clause,
  100% FOSS — sem código non-free do UnRAR/`junrar`).

## [0.2.3] - 2026-12-25

### Adicionado
- **Grade de células anti-vazamento (`cellGridBounds`)**: fecha micro-frestas
  de até 2px no contorno dos balões durante a detecção (adaptado do MihonWT).
- **Detecção de balões com retícula (*screentone*)**: imagem integral
  (`boxMeanLuminance` + `screentoneBalloonBounds` + `regionMaskFromLum`) suaviza
  pontilhados P&B antes do flood-fill local.
- **Redução em metades sucessivas (`shrunkTo`)** para preservar traços finos de
  contorno e filtro `MIN_BALLOON_PX` para rejeitar pontos isolados/ruído.

## [0.2.2] - 2026-11-28

### Alterado
- **Conformidade F-Droid (100% FOSS)**: removida a dependência `junrar` (licença
  UnRAR não-livre no scanner do F-Droid), mantendo suporte 100% nativo a
  CBZ/ZIP, PDF, EPUB, imagens e pastas.
- **Gradle Wrapper 8.11.1 verificado**: atualizado `gradle-wrapper.jar` para
  8.11.1 e adicionado `distributionSha256Sum` em `gradle-wrapper.properties`.

## [0.2.1] - 2026-11-28

### Adicionado
- **Metadados Fastlane e preparação F-Droid**: descrições (`pt-BR` e `en-US`),
  changelogs, ícone 512×512, screenshot, `dependenciesInfo` desativado no APK
  de release e receita `com.bubbl.reader.yml`.
- **Enquadramento do balão nas bordas da tela (`BalloonLayout`)**: balões
  próximos às bordas da página deslizam o necessário ao inflar 2x para nunca
  cortarem para fora da tela.
- **Troca direta entre balões**: com um balão ampliado aberto, tocar em outro
  balão da página já abre o novo balão direto sem precisar fechar o anterior.
- **Navegação por botões de volume**: Volume - avança página e Volume + volta
  página no leitor.
- **Reuso instantâneo do cache (`cacheDir/book/.source`)**: reabrir o último
  livro (pelo "Continuar lendo" ou após morte do processo) reusa as páginas já
  extraídas em 0 ms.
- **Balões escuros/invertidos, buracos internos e contornos internos de quadros**:
  `adjustSeed` re-semeia ao tocar em texto claro dentro de balão escuro;
  `regionMask` preenche buracos internos de letras grossas (`fillInteriorHoles`);
  OpenCV usa `RETR_LIST` com bônus de justeza para detectar balões dentro de
  quadros fechados.
- **Continuar de onde parou**: a última página de cada livro é salva (ao trocar
  de página e no `onPause`) e o reader reabre nela.
- **"Continuar lendo"** na Home: até 10 livros recentes com título e
  "página x de N"; toque reabre, toque longo remove (com Desfazer); livro que
  não abre mais oferece remoção.
- **Direção direita→esquerda (mangá)** por livro, com botão no chrome superior;
  slider invertido em RTL.
- **Progresso ao abrir** ("Abrindo… 12 / 80" ou "12 páginas") e botão
  **Cancelar**.
- Persistência do estado de leitura (`ReadingStore`, SharedPreferences + JSON)
  e permissão persistente do Uri escolhido.
- Testes JVM da lista de recentes e do mapeamento do slider em RTL.
- **Zoom no balão**: o toque isola o balão sob o dedo (flood-fill), recorta
  **no formato da silhueta do balão** (máscara alpha) e o **infla ~2x no lugar**
  sobre a página. Toque único só amplia balão; zoom do documento é no toque
  duplo.
- Detecção de balão em cascata: flood-fill local → contornos **OpenCV** →
  flood-fill global.
- Leitor com pan/zoom e tiling de imagens grandes via
  `SubsamplingScaleImageView`.
- Suporte a **CBZ/ZIP, CBR/RAR, PDF, EPUB (fixed-layout), imagens e pasta**,
  convergindo num pipeline único de páginas (`Uri`).
- Ordenação **natural** de páginas (1, 2, 10) com teste.
- **Home Material 3** (tema escuro) e **reader imersivo** com barra translúcida,
  contador e slider de página.
- **Logo/ícone** balão + lupa como ícone adaptativo vetorial (com monochrome
  para ícones temáticos do Android 13+).
- **Tela Sobre** com versão, links (GitHub, Instagram, contato) e apoio ao
  projeto: GitHub Sponsors, Ko-fi, Buy Me a Coffee e PIX copia-e-cola.
- CI (GitHub Actions): `test` + `lintDebug` + `assembleDebug`, com relatório
  de lint como artefato.
- **"Abrir com…"**: o Bubbl. aparece para CBZ, CBR, PDF e EPUB vindos de
  gerenciadores de arquivos e outros apps (`ACTION_VIEW`).
- Formato deduzido pelo **MIME** quando o arquivo recebido não tem extensão.
- **APK de release assinado**: workflow `release.yml` publica uma GitHub
  Release com `bubbl-vX.Y.Z.apk` a cada tag `v*` (keystore via secrets).
- Instruções de instalação (README) e de release (CONTRIBUTING).

### Alterado
- `PageLoader.load`/`loadFolder` agora são `suspend`, canceláveis e reportam
  progresso.
- A Home rola (`ScrollView`) para caber em telas pequenas.
- `compileSdk`/`targetSdk` 36, AGP 8.10, Kotlin 2.1, Gradle 8.11 e
  dependências AndroidX atualizadas.
- Telas em **edge-to-edge** (obrigatório no targetSdk 35+), respeitando barras
  do sistema e recorte da câmera.
- Release só com libs nativas ARM (`abiFilters`), reduzindo o APK.
- Removido o repositório JitPack (dependências vêm do Maven Central/Google).
- Versão **0.2.0** (`versionCode` 2).
- Release com **R8** (minify + shrink de recursos) e regras para OpenCV e
  junrar; a CI agora também roda `assembleRelease` em todo PR.

### Corrigido
- O reader não fecha mais ao voltar depois que o Android matou o processo:
  recarrega o livro a partir do Uri de origem.
- OpenCV não escolhe mais contornos próximos cujo bbox apenas contém o toque;
  o ponto precisa estar dentro do próprio contorno.
- O raio da busca local agora usa `LOCAL_SEARCH_RADIUS_FACTOR`, evitando um
  limite duplicado e não aplicado.
- Balão ampliado aparecia **invisível** quando detectado pelo flood-fill local
  ou pelo OpenCV (a máscara da silhueta saía vazia). A silhueta agora é
  calculada dentro do bbox, qualquer que seja o detector; teste de regressão.
- Crash ao tocar num balão quando a lib nativa do OpenCV não carrega (o
  retorno de `initDebug()` era ignorado). Agora o passo OpenCV é pulado.
- Vazamento de memória nativa do OpenCV a cada toque (`hierarchy`, `kernel` e
  contornos não eram liberados).

### Notas
- `minSdk` 26 (Android 8.0) para usar ícone adaptativo vetorial puro.

[Não lançado]: https://github.com/walterfr/bubbl/commits/main
