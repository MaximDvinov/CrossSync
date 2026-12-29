# Исходное состояние macOS-клиентов

## Статус подэтапа 0.1

Подэтап 0.1 принят независимым проверяющим после сверки Compose и SwiftUI UI на синтетическом manifest. Оба приложения запускались из временных профилей; пользовательские профили не открывались и не менялись. Граница проверки: SwiftUI fixture DB была засеяна до запуска, поэтому первичная инициализация пустой SwiftUI DB не подтверждена.

## Ревизия и версии

- Ветка: `releases`; исходный HEAD: `34c80f5a0760b46117b4143daa4d4beddd31aa03`.
- Рабочее дерево до проверок уже содержало незакоммиченные правки в Compose-окнах, буфере, категориях и истории, нативных сервисах и прочих файлах, а также незакоммиченные `docs/native-macos-roadmap.md` и `desktopApp/src/main/kotlin/PaletteExperiment.kt`. Изменения исходников подэтапом 0.1 не вносились.
- Обе конфигурации объявляют версию приложения `1.5.1` (Compose: значение по умолчанию Gradle property; SwiftUI: `MARKETING_VERSION`). Проверялись собранные Debug-продукты из временных каталогов, не установленные пользовательские копии.
- macOS: `27.0.1 (26A434)`, MacBook Pro с Apple M4 Pro, 24 ГБ памяти. Xcode `27.2 (27B52)`, JDK `21.0.8`.
- При свежей проверке `system_profiler SPDisplaysDataType -json` обнаружены два онлайн-дисплея: HUAWEI AD80HW и C24F390, каждый 1920×1080 при 60 Гц.
- Pixel 9 Pro, Android 17, ранее подтверждён как разрешённое тестовое устройство. При последней проверке `adb` не видел подключённого устройства; сетевое сопряжение отложено до 0.2.
- Проект содержит `:desktopApp`, проекта `:composeApp` нет. `desktopApp` применяет Kotlin/JVM; каталог версий указывает Compose Multiplatform `1.12.0` и Kotlin `2.4.20`. Compose Hot Reload 1.2.0 отсутствует в текущем Gradle-конфиге, но его артефакты уже находились в локальном Gradle-кэше.

## Проверки сборок

- `:desktopApp:compileKotlin` — успешно через workflow `gradle-run`. Вывод содержал предупреждения AGP о выключенных host tests для `commonTest` и будущей совместимости с Gradle 10.
- Свежий `:shared:macos:linkDebugFrameworkMacosArm64` — успешно; временный init script перенаправил Gradle build directories в `/private/tmp/crosssync-0-1-gradle-build`. Штатный `macosApp/build/frameworks/Debug/CrossSyncShared.framework` не перезаписывался.
- Xcode Debug-сборка `CrossSync` — успешно с отдельным DerivedData `/private/tmp/crosssync-0-1-derived` и `FRAMEWORK_SEARCH_PATHS` на свежий временный framework. Продукт имеет версию `1.5.1` и build `1`. Для обхода ошибки запуска Swift macro sandbox потребовался запуск сборки вне ограниченной песочницы. Xcode также предупреждал, что CoreSimulator устарел относительно Xcode; цель `platform=macOS` при этом собрана.
- Оба macOS UI запущены с тестовым manifest. XCTest и Android tests не запускались.

### Повторяемые команды сборок

В этом возобновлении команды повторены, чтобы сохранить точные параметры. Рабочая директория для обеих команд — `/Users/maximdvinov/Desktop/MyPets/CrossSync`.

```sh
./gradlew --offline -I /private/tmp/crosssync-0-1-isolated-build.gradle :desktopApp:compileKotlin :shared:macos:linkDebugFrameworkMacosArm64
```

Gradle-команда завершилась с кодом 0. Запускалась через `gradle-run` workflow `ec45bfc25c41b0bcc5663d164d978d0e` (`run --scope targeted`; bounded-вывод подтвердил обе задачи без ошибок). Для нового воспроизведения сначала создаётся новый workflow, затем выполняется команда с новым ID:

```sh
python3 /Users/maximdvinov/.codex/plugins/cache/chrisbanes-skills/chrisbanes-skills/2026.12.4/skills/gradle-run/scripts/gradle_run.py create
python3 /Users/maximdvinov/.codex/plugins/cache/chrisbanes-skills/chrisbanes-skills/2026.12.4/skills/gradle-run/scripts/gradle_run.py run --workflow <new-workflow-id> --scope targeted --question 'Собираются ли текущие исходники desktopApp и свежий macOS Debug framework с изолированным временным Gradle build directory в offline режиме?' -- ./gradlew --offline -I /private/tmp/crosssync-0-1-isolated-build.gradle :desktopApp:compileKotlin :shared:macos:linkDebugFrameworkMacosArm64
```

Рабочая директория обеих команд — корень репозитория. Временный init script `/private/tmp/crosssync-0-1-isolated-build.gradle` задаёт каждому проекту `buildDirectory` внутри `/private/tmp/crosssync-0-1-gradle-build`; режим `--offline` не загружает зависимости.

Собранный framework находится по адресу `/private/tmp/crosssync-0-1-gradle-build/shared/macos/bin/macosArm64/debugFramework/CrossSyncShared.framework`.

```sh
CROSSSYNC_SKIP_KOTLIN_BUILD=YES xcodebuild -quiet -project macosApp/CrossSync.xcodeproj -scheme CrossSync -configuration Debug -destination 'platform=macOS,arch=arm64' -derivedDataPath /private/tmp/crosssync-0-1-xcode-verified FRAMEWORK_SEARCH_PATHS=/private/tmp/crosssync-0-1-gradle-build/shared/macos/bin/macosArm64/debugFramework CODE_SIGNING_ALLOWED=NO build
```

Xcode завершился с кодом 0. `CROSSSYNC_SKIP_KOTLIN_BUILD=YES` пропускает build phase, который иначе удаляет и копирует `macosApp/build/frameworks/Debug/CrossSyncShared.framework`; вместо этого используется явно указанный свежий временный framework. Продукт: `/private/tmp/crosssync-0-1-xcode-verified/Build/Products/Debug/CrossSync Native.app`. Его `Info.plist` подтверждает версию `1.5.1` и build `1`. У Xcode остались предупреждения о CoreSimulator, устаревшем относительно версии Xcode; цель `platform=macOS` собрана.

## Проверки при возобновлении 0.1

- Срез дерева снят командой `git status --short --branch` 2026-12-04 19:45:38 +07, HEAD `34c80f5`. Точный вывод на тот момент:

```text
## releases...origin/releases
 M desktopApp/src/main/kotlin/main.kt
 M desktopApp/src/main/kotlin/windows/GeneralWindow.kt
 M macosApp/Sources/PlatformServices/MacDesktopServices.swift
 M shared/core/db/src/commonMain/kotlin/com/cross/sync/core/db/CategoryDao.kt
 M shared/core/db/src/commonMain/kotlin/com/cross/sync/core/db/ClipboardDao.kt
 M shared/core/ui/src/commonMain/kotlin/com/cross/sync/theme/AppColors.kt
 M shared/features/clipboard/data/src/commonMain/kotlin/com/cross/sync/clipboard/data/repositories/LocalClipboardRepositoryImpl.kt
 M shared/features/clipboard/domain/src/commonMain/kotlin/com/cross/sync/clipboard/domain/repository/LocalClipboardRepository.kt
 M shared/features/clipboard/domain/src/commonMain/kotlin/com/cross/sync/clipboard/domain/usecase/ObserveCopiedDataByCategoryUseCase.kt
 M shared/features/clipboard/domain/src/commonMain/kotlin/com/cross/sync/clipboard/domain/usecase/ObserveCopiedDataUseCase.kt
 M shared/features/clipboard/domain/src/commonMain/kotlin/com/cross/sync/clipboard/domain/usecase/ObserveUncategorizedCopiedDataUseCase.kt
 M shared/features/clipboard/presentation/src/commonMain/kotlin/com/cross/sync/clipboard/presentation/ClipboardScreen.kt
 M shared/features/clipboard/presentation/src/commonMain/kotlin/com/cross/sync/clipboard/presentation/ui/ClipboardTopBar.kt
 M shared/features/clipboard/viewmodel/src/commonMain/kotlin/com/cross/sync/clipboard/presentation/ClipboardViewModel.kt
 M shared/features/setting/presentation/src/jvmMain/kotlin/com/cross/sync/setting/presentation/GeneralSettingDesktop.kt
 M shared/features/syncing/data/src/androidMain/kotlin/com/cross/sync/syncing/data/repository/SyncForegroundService.kt
 M shared/features/syncing/network/src/commonMain/kotlin/com/cross/sync/syncing/network/ClipboardClient.kt
?? desktopApp/src/main/kotlin/PaletteExperiment.kt
?? docs/native-macos-baseline.md
?? docs/native-macos-roadmap.md
```

- По сравнению с исходным снимком до предыдущей серии проверок четыре уже отслеживаемых пути появились в `git status`: `ObserveCopiedDataByCategoryUseCase.kt`, `ObserveCopiedDataUseCase.kt`, `ObserveUncategorizedCopiedDataUseCase.kt`, `ClipboardScreen.kt`. Авторство изменений не установлено. Остальные перечисленные тогда исходные пути присутствовали и в исходном снимке, и в последнем снимке после предыдущих проверок. `docs/native-macos-baseline.md` — отчёт, созданный в ходе предыдущей работы; план и `PaletteExperiment.kt` уже были незакоммиченными. Ни один исходник в этом возобновлении не менялся.
- Sandbox-вызов `adb devices -l` не смог запустить локальный adb daemon (`could not install *smartsocket* listener: Operation not permitted`). Проверка с доступом к Android Debug Bridge вернула один Pixel 9 Pro. Эти два наблюдения не противоречат друг другу: sandbox не имел доступа к сокету adb.
- В инструментах текущей сессии отдельного Compose Hot Reload MCP-сервера не было. Обычная проверка имён задач показала Kotlin/JVM задачу `:desktopApp:hotRun` (кандидат для `hotRunJvm`); `:desktopApp:hotMcpServerJvm` отсутствует (кандидат — `hotMcpServer`). Локальный Compose Hot Reload 1.2.0 был временно подключён через init script вне проекта, с Gradle `--offline`. Dry-run `:desktopApp:hotRun :desktopApp:hotMcpServer` прошёл; dry-run каждой задачи с суффиксом `Jvm` сообщил точное отсутствие соответствующей задачи.
- Повторный MCP handshake завершился успешно через свежие FIFO `/private/tmp/crosssync-0-1-handshake-20261204-1955/gradle-stdin.fifo` и `gradle-stdout.fifo`, без запуска приложения. Ответ `initialize`: `protocolVersion=2024-11-05`, `serverInfo.name=compose-hot-reload`, `serverInfo.version=1.2.0`. Ответ `tools/list`: 16 инструментов, без следующей страницы; первые восемь имён — `status`, `reload`, `await_reload`, `list_windows`, `get_ui_error`, `get_logs`, `take_screenshot`, `get_semantic_tree`. Сводка JSON сохранена в `/private/tmp/crosssync-0-1-handshake-20261204-1955/handshake-summary.json`; клиент — `client.py`, init script — `hotmcp.init.gradle` в том же каталоге. Из корня проекта workflow `gradle-run` `1cadf10dc6aba1417b6b1b47cba6e15c` выполнил вопрос `Возвращает ли локальный Compose Hot Reload MCP точный initialize и tools/list при подключении отдельного клиента через свежие FIFO без запуска приложения?` и задачу `./gradlew --offline -I /private/tmp/crosssync-0-1-handshake-20261204-1955/hotmcp.init.gradle :desktopApp:hotMcpServer`. После сохранения ответов серверный процесс остановлен SIGINT; exit 130 относится к остановке ожидающего MCP-сервера, handshake уже был завершён успешно. Workflow завершён, его wrapper-owned лог удалён.
- Этот ранний handshake был проверкой MCP без запущенного Compose UI: он подтверждал только сервер и инструменты, не соединение с приложением. Позднее Compose UI был запущен и проверен; актуальные результаты и снимки приведены в разделе «Результаты тестовых запусков». Первый вариант прямого назначения FIFO Gradle отклонил с `Unsupported file type`; рабочий init script использует отдельные локальные `cat`-реле.
- Gradle build/task invocations выполнялись через `gradle-run`. Для записи версии был также использован read-only вызов `./gradlew --version`: Gradle `9.7.0`, embedded Kotlin `2.4.0`, launcher JVM `21.0.8`. Bounded-выводы workflows показывали предупреждения AGP о выключенных host tests и о будущей несовместимости с Gradle 10. Успешный запуск и handshake, а также неуспешные запросы `hotRunJvm`/`hotMcpServerJvm` описаны выше; временные логи workflow удалены командой `finish`. Временные файлы init script и FIFO находились в `/private/tmp/crosssync-hot-reload.init.gradle`, `/private/tmp/crosssync-0-1-hotmcp` и `/private/tmp/crosssync-0-1-hotmcp-2`, вне дерева проекта.
- Ранее завершённые артефакты сборок остаются в `/private/tmp/crosssync-0-1-derived` (Xcode Build Logs и продукт) и `/private/tmp/crosssync-0-1-gradle-build` (свежий framework). Wrapper удалил свои Gradle-логи предыдущего workflow, поэтому их полного вывода больше нет; здесь приведены только ранее зафиксированные результаты и новые bounded-результаты.

## Фиксированный manifest тестовых данных

При возобновлении 0.1 завести ровно этот набор отдельно в каждом тестовом профиле. Уникальные маркеры и принадлежность к категории служат для сравнения; системные ID и timestamps не сравнивать.

| Тип | Стабильный маркер | Значение | Категория |
| --- | --- | --- | --- |
| Категория | `CAT-WORK` | `Baseline 0.1 / Work` | — |
| Категория | `CAT-LINKS` | `Baseline 0.1 / Links` | — |
| Текст | `BSL-01-TXT-001` | `CROSSSYNC-BASELINE-0.1::TEXT::ALPHA` | `CAT-WORK` |
| URL | `BSL-01-URL-002` | `https://example.invalid/crosssync-baseline-0.1/item/beta` | `CAT-LINKS` |
| Текст | `BSL-01-TXT-003` | `CROSSSYNC-BASELINE-0.1::UNCATEGORIZED::GAMMA` | Без категории |
| Уведомление | `baseline-0-1/notification/delta` | Заголовок: `CROSSSYNC-BASELINE-0.1::NOTIFICATION::DELTA`; текст: `Synthetic notification fixture` | Устройство/источник: тестовый fixture |

Для сверки записать по каждому клиенту число категорий, текстовых и URL-записей, уведомлений и список маркеров. Сравнить значения и категории без чтения пользовательских данных.

## Результаты тестовых запусков

Проверенные кадры Compose сохранены рядом с отчётом. [Главное окно](native-macos-evidence/compose-main-window.png) · [Уведомления](native-macos-evidence/compose-notifications.png)

- **SwiftUI:** запуск свежего изолированного профиля успешен. Временная копия находится в `/private/tmp/crosssync-0-1-swiftui-copy-20261204-2130`; её профиль данных — `profile/data`, preferences suite отдельный, pasteboard — именованный `CrossSyncBaseline0.1`. Fixture DB была заранее засеяна до запуска, поэтому первичная инициализация пустой SwiftUI DB этим прогоном не проверялась. Room v6 агрегаты: `2 category / 3 copied_data / 1 synced_notifications / 2 category bindings`. AX/UI показал три записи: ALPHA в Work, URL в Links, GAMMA в Uncategorized. В уведомлениях показано одно уведомление DELTA с текстом `Synthetic notification fixture`. Сводка AX-наблюдений: `/private/tmp/crosssync-0-1-swiftui-copy-20261204-2130/swiftui-ui-evidence.md`.
- SwiftUI diff в тестовой копии относительно исходников состоит из трёх изменений: `MacDesktopServices.dataDirectory`, preferences suite в `ScreenStores.swift`, именованный `NSPasteboard` в `MacDesktopServices`. Репозиторий не менялся этими изменениями. Сборка — `/private/tmp/crosssync-0-1-swiftui-copy-20261204-2130/DerivedData/Build/Products/Debug/CrossSync Native.app`.
- **Compose:** тестовый профиль `/private/tmp/crosssync-0-1-fixture-compose-clean-20261204/home` был создан отдельно; до seeded UI-прогона Room v6 содержала те же `2 категории / 3 записи / 1 уведомление`. JVM `user.home` и Java Preferences изолированы, Preferences in-memory; `CROSSSYNC_SHOW_WINDOW=1` открывает окно штатным launch hook. Compose Hot Reload MCP подключён через новые FIFO, `status` подтвердил соединение, `list_windows` — окно CrossSync. Снимок `/private/tmp/crosssync-0-1-compose-ui-pid-20261204-2220/compose-main-window.png` и раннее semantic tree показывают три manifest-записи и обе категории. Позднее системный general pasteboard добавил постороннее событие; его содержимое не записывалось в отчёт, и это ограничивает гарантию изоляции.
- Compose UI подтверждён полностью: в All показаны три fixture-записи и категории; экран Notifications показывает `Active (1)`, `Archive (0)`, заголовок DELTA и текст `Synthetic notification fixture`. Снимок вкладки: `/private/tmp/crosssync-0-1-compose-notif-shot-20261204-2300/compose-notifications.png`. MCP status был `connected=true`, окно — `CrossSync`, `get_ui_error` — `hasError=false`. Ранний снимок списка: `/private/tmp/crosssync-0-1-compose-ui-pid-20261204-2220/compose-main-window.png`.
- Пользовательские профили и их содержимое не проверялись и не менялись. SwiftUI тестовый профиль изолирован полностью, Compose DB/preferences изолированы, но системный pasteboard Compose остаётся внешним источником.
- Pixel 9 Pro Android 17 разрешён как тестовое устройство, однако последняя проверка adb показала отсутствие доступного устройства. Сетевое сопряжение отложено до 0.2. XCTest и Android tests не запускались.

### Повторяемые команды и артефакты тестового профиля

- Compose seeded UI запуск выполнен через workflow `gradle-run` `f66ecbace512f62ccbb1f3c2466188a6`; его временный init script задаёт `user.home`, in-memory Preferences factory и `CROSSSYNC_SHOW_WINDOW=1`: `/private/tmp/crosssync-0-1-fixture-compose-clean-20261204/hotrun.init.gradle`. Команда задачи: `./gradlew --offline -I /private/tmp/crosssync-0-1-fixture-compose-clean-20261204/hotrun.init.gradle :desktopApp:hotRun`.
- Compose notification UI проверен через workflows `gradle-run` с задачей `:desktopApp:hotMcpServer`; например финальный свежий FIFO bridge: `/private/tmp/crosssync-0-1-compose-notif-shot-20261204-2300/hotmcp.init.gradle` и одноразовый клиент `/private/tmp/crosssync-0-1-compose-notif-shot-20261204-2300/client.py`. Команда: `./gradlew --offline -I /private/tmp/crosssync-0-1-compose-notif-shot-20261204-2300/hotmcp.init.gradle :desktopApp:hotMcpServer`. Клиент сделал initialize, notifications/initialized, tools/list, status, list_windows, semantic check и снимок через MCP; снимок сохранён в `compose-notifications.png` внутри каталога сессии. Каждый сервер использовал собственные новые FIFO.
- Compose fixture DB: `/private/tmp/crosssync-0-1-fixture-compose-clean-20261204/home/Library/Application Support/CrossSync/clipboard.db`. SwiftUI fixture DB: `/private/tmp/crosssync-0-1-swiftui-copy-20261204-2130/profile/data/clipboard.db`. Обе содержали `2/3/1` категорий/записей/уведомлений; Compose позже получил внешний pasteboard event, поэтому подтверждение Compose использует раннее UI-изображение плюс отдельный notification screenshot.
- SwiftUI Debug продукт: `/private/tmp/crosssync-0-1-swiftui-copy-20261204-2130/DerivedData/Build/Products/Debug/CrossSync Native.app`; данные и UI evidence выше. Исходная копия приложения/профиля не переиспользовалась, пользовательская SwiftUI база не читалась.
- SwiftUI Debug build собран `xcodebuild` в `DerivedData` внутри временной копии выше; запуск UI выполнен через CUA по пути собранного `.app`. AX-сводка в `swiftui-ui-evidence.md` перечисляет точные значения и фильтры, наблюдавшиеся в UI.
- Seed был внесён до запуска UI транзакцией в новые одноразовые Room v6 DB после сверки схемы и маппинга. Временный скрипт сохранён в `/private/tmp/crosssync-0-1-fixture-compose-20261204/seed_fixture.py`, спецификация значений приведена в таблице manifest выше. Использовать эту процедуру только с новым тестовым каталогом.
- Агрегаты обеих fixture DB проверяются без чтения содержимого:

```sh
sqlite3 -readonly "/private/tmp/crosssync-0-1-fixture-compose-clean-20261204/home/Library/Application Support/CrossSync/clipboard.db" "SELECT 'category',COUNT(*) FROM category UNION ALL SELECT 'copied_data',COUNT(*) FROM copied_data UNION ALL SELECT 'synced_notifications',COUNT(*) FROM synced_notifications UNION ALL SELECT 'category_bindings',COUNT(*) FROM CategoryCopiedDataCrossRef;"
sqlite3 -readonly "/private/tmp/crosssync-0-1-swiftui-copy-20261204-2130/profile/data/clipboard.db" "SELECT 'category',COUNT(*) FROM category UNION ALL SELECT 'copied_data',COUNT(*) FROM copied_data UNION ALL SELECT 'synced_notifications',COUNT(*) FROM synced_notifications UNION ALL SELECT 'category_bindings',COUNT(*) FROM CategoryCopiedDataCrossRef;"
```
