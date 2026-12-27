# Arquitetura

Bubbl. é enxuto de propósito: duas telas, um pipeline. Sem banco, sem DI, sem
camadas especulativas. O estado de leitura é um JSON pequeno em
SharedPreferences.

## Visão geral

```
MainActivity ──arquivo/pasta/recente──▶ PageLoader ──List<Uri>──▶ BookHolder
     │                                                                │
     └──── Intent (Uri de origem + flag de pasta) ──────────▶ ReaderActivity
                                                        (ViewPager2 de páginas)
                                                                      │
                                                                      ▼
                                                     SubsamplingScaleImageView
                                                        (tiling + tap-to-zoom)

ReadingStore (SharedPreferences): página, direção e recentes por livro —
gravado pelo reader, lido pela Home ("Continuar lendo") e pelo reader.
```

## Componentes

| Arquivo | Papel |
|---|---|
| [`MainActivity.kt`](../app/src/main/java/com/bubbl/reader/MainActivity.kt) | Home. Abre arquivo (SAF `OpenDocument`), pasta (`OpenDocumentTree`) ou o que chega por "Abrir com…" (`ACTION_VIEW`), toma a permissão persistente do Uri, carrega em `Dispatchers.IO` com progresso/cancelar e lista "Continuar lendo". |
| [`PageLoader.kt`](../app/src/main/java/com/bubbl/reader/PageLoader.kt) | Converte qualquer entrada numa lista ordenada de `Uri` de página. Funções `suspend`, canceláveis, com callback de progresso. |
| [`BookHolder.kt`](../app/src/main/java/com/bubbl/reader/BookHolder.kt) | Singleton que passa as páginas (e o Uri de origem delas) entre Activities sem estourar o tamanho do Intent. |
| [`ReadingStore.kt`](../app/src/main/java/com/bubbl/reader/ReadingStore.kt) | Persistência por livro (chave = Uri de origem): pasta, título, última página, total, direção e último acesso. SharedPreferences + JSON (`org.json`). |
| [`Recents.kt`](../app/src/main/java/com/bubbl/reader/Recents.kt) | Lógica pura (testada em JVM): ordenar/deduplicar/limitar recentes a 10, mapear página ↔ slider e calcular o enquadramento (`BalloonLayout`) do balão ampliado dentro das bordas da tela. |
| [`CoverStore.kt`](../app/src/main/java/com/bubbl/reader/CoverStore.kt) | Miniaturas JPEG das capas em `filesDir/covers/<sha1>.jpg`, com `inSampleSize` limitado em largura e altura. |
| [`ComicInfo.kt`](../app/src/main/java/com/bubbl/reader/ComicInfo.kt) | Parser XML seguro de `ComicInfo.xml` (`Series`, `Number`, `Volume`, `Title`) para exibir o título real do quadrinho. |
| [`ReaderPrefs.kt`](../app/src/main/java/com/bubbl/reader/ReaderPrefs.kt) | Preferências globais do leitor (`SharedPreferences "reader_prefs"`): brilho, dimmer, tela ligada, crop, página dupla, spread shift e webtoon. |
| [`CropBorders.kt`](../app/src/main/java/com/bubbl/reader/CropBorders.kt) / [`CroppingRegionDecoder.kt`](../app/src/main/java/com/bubbl/reader/CroppingRegionDecoder.kt) | Detecção pura de margens brancas/pretas e decoders SSIV (por região e de bitmap inteiro, usado quando a página cabe na tela) que aplicam o recorte mantendo o cache de offset para mapear toques em balões. |
| [`Spreads.kt`](../app/src/main/java/com/bubbl/reader/Spreads.kt) | Agrupamento puro de páginas em spreads duplos (respeita páginas largas e deslocamento de capa) e mapeamento página ↔ spread. |
| [`WebtoonAdapter.kt`](../app/src/main/java/com/bubbl/reader/WebtoonAdapter.kt) | Adapter vertical para modo webtoon com decodificação em `Dispatchers.IO`, limite de textura e mapeamento linear de toque. |
| [`ReaderActivity.kt`](../app/src/main/java/com/bubbl/reader/ReaderActivity.kt) | Modos página única / dupla (paisagem) / webtoon, crop opcional, chrome auto-oculto com `BottomSheet` de ajustes, prévia no slider, brilho/dimmer, botões de volume e zoom no balão em todos os modos. |

## Pipeline de páginas

A decisão central: **todo formato vira uma `List<Uri>` de imagens**, então o
visualizador é único e burro. Estratégia por formato:

- **CBZ/ZIP/EPUB** — `ZipInputStream`, extrai entradas de imagem pro `noBackupFilesDir`.
- **CBR/RAR (RAR4/RAR5), CB7/7z, CBT/TAR** — `libarchive` (`me.zhanghai.android.libarchive`, 100% FOSS) lê via file descriptor no `noBackupFilesDir`.
- **PDF** — `PdfRenderer` renderiza cada página (~2000px de largura) em JPEG (q=90) no cache.
- **Imagem única** — copiada pro cache.
- **Pasta** — `DocumentFile.listFiles()` filtra imagens; usa os `content://` direto.
- **Reuso de cache (`noBackupFilesDir/book/.source`)** — ao terminar a extração, grava o `Uri` de origem e a ordem natural dos arquivos em `.source`; reabrir o mesmo livro (dos recentes ou após morte do processo) reusa o cache instantaneamente sem re-extrair.

Arquivos extraídos viram `file://` Uris, e o `SubsamplingScaleImageView` faz
**tiling** deles — essencial para páginas de mangá em alta resolução sem OOM.

### Ordenação natural

Páginas ordenam por nome com comparação natural (`1, 2, 10`, não `1, 10, 2`),
ignorando zeros à esquerda. Implementação e teste:
[`PageLoader.compareNatural`](../app/src/main/java/com/bubbl/reader/PageLoader.kt) ·
[`NaturalOrderTest.kt`](../app/src/test/java/com/bubbl/reader/NaturalOrderTest.kt).

### Progresso e cancelamento

`PageLoader.load`/`loadFolder` são `suspend` e chamam
`currentCoroutineContext().ensureActive()` a cada entrada/página, reportando
`onProgress(prontas, total?)` — `total` é nulo no ZIP (lido por stream). O
callback roda na thread de IO; a Home reposta na main e mostra
"Abrindo… 12 / 80" (ou "Abrindo… 12 páginas"). **Cancelar** cancela o `Job`; a
`CancellationException` é relançada (nunca vira toast de erro). Uma nova
abertura espera a anterior parar antes de reusar o `noBackupFilesDir/book`.

## Estado de leitura e reabertura

- **Chave do livro** = string do `Uri` de origem (arquivo ou árvore da pasta).
  Ao abrir pelo seletor, `takePersistableUriPermission` (em `runCatching`: Uris
  de "Abrir com" podem não ser persistíveis) mantém o acesso após reiniciar.
- **Continuar de onde parou** — o reader abre na página salva e salva a cada
  troca de página e no `onPause`.
- **Recentes** — até 10, por último acesso; quem sai da lista tem a permissão
  liberada. Toque reabre pelo mesmo fluxo de abertura; se falhar (arquivo
  movido/permissão perdida), um diálogo oferece remover.
- **Morte do processo** — o `Intent` do reader carrega o Uri de origem e o flag
  de pasta. Se o Android matou o processo, `BookHolder.pages` volta vazio: o
  reader mostra um indicador, recarrega via `PageLoader` em background e só
  fecha (com aviso) se a recarga falhar.

### Direção de leitura

O botão do chrome superior alterna LTR/RTL e salva por livro. Em RTL,
`ViewPager2.layoutDirection = RTL` (o deslize "avança" para a esquerda) e o
slider recebe o mesmo `layoutDirection`: a página 1 fica na ponta direita, e o
valor continua sendo o número real da página. O contador "x / N" sempre mostra o número real da página.

## Zoom no balão (o recurso central)

Toque numa página em `ReaderActivity`:

1. `viewToSourceCoord` converte o toque em coordenada da imagem.
2. [`BalloonDetector`](../app/src/main/java/com/bubbl/reader/BalloonDetector.kt)
   reduz a página em metades sucessivas (`shrunkTo`, preservando contornos
   finos), ajusta a semente se o toque caiu sobre texto escuro em balão
   claro/retícula ou texto claro em balão escuro/invertido (`adjustSeed`), e acha
   o bounding box do balão em cascata, parando no primeiro que acertar:
   1. **flood-fill local** — cresce a região de brilho parecido num raio em
      torno do toque; rejeita ruídos minúsculos e se vazar (fração/área de
      preenchimento);
   2. **grade de células anti-vazamento (`cellGridBounds`)** — cada célula só
      entra se todos os seus pixels combinarem com o brilho do toque, vedando
      micro-frestas de até `cellSize - 1` px no contorno (adaptado do MihonWT);
   3. **contornos OpenCV** — limiar adaptativo + fechamento morfológico +
      `findContours(RETR_LIST)` (inclui contornos internos aos quadros),
      considera apenas contornos que contêm o ponto tocado e prioriza contornos
      cheios, próximos e justos. Se a lib nativa não carregar, este passo é
      pulado;
   4. **retícula/screentone (`screentoneBalloonBounds`)** — imagem integral
      (`boxMeanLuminance`, O(1) por pixel) suaviza pontilhados de retícula em
      cinza uniforme antes do flood-fill local;
   5. **flood-fill global** — sem limite de raio.

   Região que alcança o raio de busca ou vai de uma borda da página à oposta
   (`spansPage`) é fundo, não balão. Toque fora da imagem nem entra na detecção.

   A silhueta sai de um flood-fill **restrito ao bbox** encontrado
   (`regionMask` ou `regionMaskFromLum` no caso de retícula), preenchendo
   buracos internos (`fillInteriorHoles`, para que letras grossas/kanji não
   fiquem vazados); se ficar esparsa, usa o bbox inteiro — a máscara nunca sai
   vazia.
3. Achou o balão: recorta nítido com `BitmapRegionDecoder` e **mascara no formato
   da silhueta** (máscara alpha da região dilatada, via `PorterDuff.DST_IN`),
   posiciona o recorte **sobre onde o balão está** (`sourceToViewCoord`) e
   **infla ~2x no lugar** com clampeamento nas bordas da tela (`BalloonLayout`),
   com a página levemente escurecida atrás. Tocar em outro balão com o overlay
   aberto já salta direto para ele; tocar fora ou dentro do balão ampliado fecha.
4. Não achou balão: o toque único mostra/oculta os controles.

**Toque único** só amplia balão; **toque duplo** dá o zoom normal do documento
(`SubsamplingScaleImageView`) — separados de propósito, pra não confundir. O
`OnTouchListener` retorna `false`, então o SSIV ainda processa pan/pinça/duplo-toque.

> A detecção é heurística (flood-fill + contornos OpenCV), boa em balão de
> interior uniforme com contorno fechado. Balão colorido/aberto/invertido pode
> não isolar → o toque só alterna os controles. Outra forma fechada (rosto, objeto) pode
> ser ampliada por engano. Upgrade: modelo ML de detecção de balão.

## Limitações conhecidas

- **Detecção de balão é heurística.** Flood-fill + contornos OpenCV isolam
  balão de interior uniforme; casos difíceis não detectam (use o toque duplo).
  Robustez real = modelo ML.
- **OpenCV pesa no APK.** O release filtra para `arm64-v8a`/`armeabi-v7a`; o
  debug leva todos os ABIs (emulador x86_64). Em ABI sem lib, a detecção segue
  sem o passo OpenCV.
- **Extração antecipada.** O livro inteiro é extraído pro `noBackupFilesDir` ao abrir —
  simples e robusto, mas usa disco e demora em livros grandes. Trocar por carga
  sob demanda por página se virar gargalo.
- **EPUB** é tratado como zip de imagens (ordem por nome); EPUB de quadrinho
  baseado em texto (HTML) não é renderizado.
- **Sem biblioteca nem marcadores.** Há só "Continuar lendo" (10 recentes) e
  a última página por livro.
- **Reabrir re-extrai.** Voltar a um livro (ou recarregar após a morte do
  processo) extrai tudo de novo para o cache; livros abertos via "Abrir com"
  sem permissão persistível não reabrem depois que o processo morre.
- **Conflito de swipe:** com a página ampliada, o arraste horizontal faz pan (não
  troca de página) até voltar ao enquadramento — comportamento esperado.

## Decisões

- **Views, não Compose.** O app é essencialmente o reader (uma `View` de
  terceiros); um rewrite em Compose não se paga. Material 3 via
  Material Components já entrega o visual atual.
- **`PdfRenderer` nativo** em vez de lib de PDF — zero dependência.
- **OpenCV como reforço, não requisito.** Só entra como 2º passo da detecção;
  se a lib nativa falhar ao carregar, o app segue só com flood-fill.
- **`minSdk` 26** para usar ícone adaptativo 100% vetorial (sem gerar PNGs).
