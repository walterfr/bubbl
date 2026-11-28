# Publicação no F-Droid e IzzyOnDroid

O repositório já está configurado com os requisitos do **F-Droid** e do **IzzyOnDroid**:

1. **Fastlane Metadata** em [`fastlane/metadata/android/`](../fastlane/metadata/android/) (`en-US` e `pt-BR`):
   - `title.txt`, `short_description.txt` (≤ 80 caracteres), `full_description.txt` (≤ 4000 caracteres)
   - `changelogs/2.txt` (para `versionCode = 2`)
   - `images/icon.png` (512×512 PNG) e `images/phoneScreenshots/1.png`
   - O F-Droid e o IzzyOnDroid importam esses textos, changelogs e imagens automaticamente do repositório a cada release.
2. **Reproducible Builds**:
   - `dependenciesInfo { includeInApk = false; includeInBundle = false }` em [`app/build.gradle.kts`](../app/build.gradle.kts) desativa o bloco binário proprietário do AGP que quebraria a verificação do F-Droid.
   - Sem Google Play Services, sem Firebase, sem rastreadores e sem permissão `INTERNET`.
3. **Receita pronta (`fdroiddata`)**:
   - [`docs/fdroid/com.bubbl.reader.yml`](com.bubbl.reader.yml)

---

## Opção 1: Submeter ao F-Droid oficial (`gitlab.com/fdroid/fdroiddata`)

### Via Request For Packaging (RFP — mais simples, sem precisar rodar `fdroidserver`)
1. Acesse <https://gitlab.com/fdroid/rfp/-/issues/new>
2. Escolha o template **Request for Packaging** e preencha:
   - **App Name:** `Bubbl.`
   - **Source Code:** `https://github.com/walterfr/bubbl`
   - **License:** `MIT`
   - Cole o conteúdo de [`docs/fdroid/com.bubbl.reader.yml`](com.bubbl.reader.yml) como sugestão de metadados.

### Via Merge Request direto no `fdroiddata`
1. Faça fork de <https://gitlab.com/fdroid/fdroiddata>.
2. Copie [`docs/fdroid/com.bubbl.reader.yml`](com.bubbl.reader.yml) para `metadata/com.bubbl.reader.yml` (atualizando o campo `commit:` para a tag mais recente, ex.: `v0.2.1`).
3. Nota sobre o **OpenCV**: o `org.opencv:opencv:4.10.0` do Maven Central distribui `libopencv_java4.so` pré-compilada dentro do `.aar`. A política do F-Droid oficial exige compilar bibliotecas C/C++ a partir do código-fonte ou removê-las no `prebuild`:
   - Como o `BalloonDetector` do Bubbl. trata o OpenCV como **opcional** (tem fallback automático em Kotlin puro com `localBalloonBounds` + `floodFillBounds` + `regionMask`), se os revisores do F-Droid pedirem a remoção do `.aar` pré-compilado do OpenCV na receita do F-Droid, basta adicionar uma linha no `Builds:` do `com.bubbl.reader.yml`:
     ```yaml
     prebuild: sed -i '/org.opencv:opencv/d' build.gradle.kts
     ```
     …ou compilá-lo via NDK no `build:`.

---

## Opção 2: IzzyOnDroid (Repositório F-Droid rápido, aceita `.aar` do Maven Central)

Enquanto o F-Droid oficial revisa o app, o **IzzyOnDroid** (o maior repositório complementar do ecossistema F-Droid/Droid-ify/Neo Store) publica apps em menos de 24h direto das GitHub Releases:

1. Crie uma nova tag com os metadados Fastlane na `main` (ex.: `v0.2.1`) para que o GitHub Actions publique o APK assinado na Release.
2. Abra uma issue em <https://gitlab.com/IzzyOnDroid/repo/-/issues/new> pedindo a inclusão de `https://github.com/walterfr/bubbl`.
3. O IzzyOnDroid lê automaticamente a pasta `fastlane/metadata/android/` e puxa cada nova GitHub Release automaticamente.
