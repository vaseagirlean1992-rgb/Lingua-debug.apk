# APK Lingua

Aplicație Android (Kotlin + Jetpack Compose) pentru traducerea resurselor din fișiere APK din engleză în rusă și reconstruirea unui pachet APK semnat.

## Construire automată APK și descărcare directă (GitHub Actions & Releases)

Proiectul include fluxul de lucru `.github/workflows/build-debug-apk.yml`, care rulează automat la fiecare `push` pe `main`/`master`, la tag-uri `v*` sau manual din fila **Actions** (`workflow_dispatch`):

1. Decodifică `debug.keystore.base64` în `debug.keystore` pentru semnarea de depanare.
2. Rulează testele unitare (`./gradlew :app:testDebugUnitTest`).
3. Construiește APK-ul de depanare (`./gradlew :app:assembleDebug`).
4. Încarcă `APK-Lingua-debug.apk` ca artifact în **GitHub Actions** și îl publică în **GitHub Releases** (`latest-debug` sau tag-ul selectat) pentru descărcare directă.

### Link direct către cel mai recent APK
După prima rulare reușită pe GitHub, fișierul poate fi descărcat direct din secțiunea **Releases** a depozitului sau de la adresa:

```text
https://github.com/<UTILIZATOR>/<REPO>/releases/latest/download/APK-Lingua-debug.apk
```
