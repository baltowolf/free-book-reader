# Проверка версии 0.1.0

Среда — Android Emulator, Android 17, образ Google Play x86_64 с размером страницы памяти 16 КБ, профиль Pixel 6, 1080 × 2400. Для проверки использовался отдельный эмулятор. Охват тестовых файлов не означает совместимость со всеми версиями форматов.

## Повторить проверку

1. Установите зависимости по README. Выполните `npm test` и `./gradlew lintRelease`.
2. В Android Studio запустите отдельный эмулятор. Узнайте его имя через `adb devices`.
3. В PowerShell выполните `./tests/device.ps1 -Serial emulator-5554`. Проверка **сбрасывает каталог книг отладочной версии**. Подписанная версия использует отдельный идентификатор приложения.
4. Для расширенного прогона добавьте параметр `-Samples C:\путь\к\образцам`. Имена файлов указаны ниже. Открываемые книги не включены в APK и репозиторий.

[Модульные тесты](../tests/core.test.js) — шесть проверок поиска, сортировки, коллекций, кодировок, экранирования и RTF. [Android-тест](../app/src/androidTest/java/io/github/baltowolf/freebookreader/DeviceTest.java) создаёт тестовые TXT, Markdown, FB2, EPUB, DOCX, ODT, ZIP, RTF, HTML, CBZ и PDF. Он проверяет наличие текста либо отрисованной страницы, обработку одинаковых файлов, возврат из резервной копии, переход и возврат на страницу, миниатюры, поиск, выделение с комментарием, размер шрифта и поворот. Это короткие функциональные проверки, без оценки точности воспроизведения исходной вёрстки.

Внешние образцы для расширенной проверки взяты из тестовых каталогов библиотек.

| Имя на диске | Источник |
|---|---|
| extra.doc | [Apache POI · simple.doc](https://github.com/apache/poi/tree/trunk/test-data/document) |
| extra.djvu | [djvu-rs · DjVu3Spec_bundled.djvu](https://github.com/matyushkin/djvu-rs/tree/main/tests/fixtures) |
| extra.mobi, extra.azw3 | [lingo-reader · sample1.mobi и taoyong.azw3](https://github.com/hhk-png/lingo-reader/tree/main/example) |
| extra.chm | [Apache Tika · admin.chm](https://github.com/apache/tika/tree/main/tika-parsers/tika-parsers-standard/tika-parsers-standard-modules/tika-parser-microsoft-module/src/test/resources/test-documents/chm) |
| extra.cbr, extra.rar | [Apache Tika · testComicBook.cbr и test-documents.rar](https://github.com/apache/tika/tree/main/tika-parsers/tika-parsers-standard/tika-parsers-standard-modules/tika-parser-pkg-module/src/test/resources/test-documents) |

До стабильного выпуска нужны проверки на физических телефонах и планшетах разных версий Android. Важны полная потеря и восстановление доступа к SD-карте, переименование и перенос в разных файловых провайдерах, голосовые движки, библиотеки большого объёма, конфликт правок двух устройств, работа Google Диска в фоне, нехватка памяти и места при записи архива.
