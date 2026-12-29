# Выпуск CrossSync 2.0.0

1. Добавьте в GitHub Actions secrets `ANDROID_KEYSTORE_BASE64` (содержимое файла keystore в Base64), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` и `ANDROID_KEY_PASSWORD`. Используйте ключ предыдущих релизов, чтобы APK устанавливался как обновление. Убедитесь, что versionCode 20000 больше кода последнего опубликованного APK.
2. Закоммитьте все изменения версии и отправьте тег `v2.0.0` в GitHub. Workflow соберёт подписанный APK и два DMG и создаст GitHub Release с описанием из CHANGELOG.md после успешной сборки всех трёх файлов.

Обе сборки macOS предназначены для Apple Silicon. Нативный DMG подписан ad-hoc; Developer ID и notarization не настроены, поэтому Gatekeeper может блокировать запуск. Подпись и notarization JVM DMG также не настроены.
