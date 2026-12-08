# APK Lingua

Aplicație Android (Kotlin + Jetpack Compose) pentru traducerea resurselor din fișiere APK din engleză în rusă și reconstruirea unui pachet APK semnat.

## Configurare obligatorie în GitHub pentru Firebase AI Logic

La exportul către GitHub, fișierul `app/google-services.json` este omis de obicei din motive de securitate. Pentru ca APK-ul construit de GitHub Actions să poată apela Firebase AI Logic:

1. Deschide `app/google-services.json` în editorul AI Studio și copiază tot conținutul JSON.
2. Pe GitHub, mergi la **Settings → Secrets and variables → Actions → New repository secret**.
3. Creează secretul **`GOOGLE_SERVICES_JSON`** și lipește conținutul JSON copiat.
4. Rulează din nou fluxul **Build Debug APK & GitHub Release** din fila **Actions**.

## Construire automată APK și descărcare directă (GitHub Actions & Releases)

Fluxul `.github/workflows/build-debug-apk.yml` rulează automat la fiecare `push` pe `main`/`master`, la tag-uri `v*` sau manual din fila **Actions** (`workflow_dispatch`):

1. Configurează `app/google-services.json` (din repo sau din secretul `GOOGLE_SERVICES_JSON`).
2. Decodifică `debug.keystore.base64` în `debug.keystore` pentru semnarea de depanare.
3. Rulează testele unitare (`./gradlew :app:testDebugUnitTest`).
4. Construiește APK-ul de depanare (`./gradlew :app:assembleDebug`).
5. Încarcă `APK-Lingua-debug.apk` ca artifact în **GitHub Actions** și îl publică în **GitHub Releases** (`latest-debug` sau tag-ul selectat) pentru descărcare directă.
