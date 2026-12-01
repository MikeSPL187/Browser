<p align="center">
  <img src="docs/vola/brand/vola-mark.svg" width="112" alt="Vola logo">
</p>

<h1 align="center">Vola</h1>

<p align="center">
  <strong>Красивый, быстрый и приватный браузер для Android.</strong><br>
  <sub>A calm, private Android browser with a design inspired by Zen Browser.</sub>
</p>

<p align="center">
  <img alt="Android 12+" src="https://img.shields.io/badge/Android-12%2B-3DDC84?logo=android&logoColor=white">
  <img alt="GeckoView" src="https://img.shields.io/badge/engine-GeckoView-FF7139?logo=firefoxbrowser&logoColor=white">
  <img alt="Material 3" src="https://img.shields.io/badge/UI-Material%203-6D4CFF?logo=materialdesign&logoColor=white">
  <a href="LICENSE"><img alt="License: MPL 2.0" src="https://img.shields.io/badge/License-MPL%202.0-22D3EE.svg"></a>
</p>

<p align="center">
  <img src="docs/vola/screenshots/new-tab.png" width="200" alt="Новая вкладка">
  &nbsp;
  <img src="docs/vola/screenshots/tabs-light.png" width="200" alt="Обзор вкладок, светлая тема">
  &nbsp;
  <img src="docs/vola/screenshots/tabs-dark.png" width="200" alt="Обзор вкладок, тёмная тема">
  &nbsp;
  <img src="docs/vola/screenshots/settings-dark.png" width="200" alt="Настройки внешнего вида">
</p>

## Что такое Vola

Vola — браузер, в котором вокруг страницы нет ничего лишнего: плавающая адресная строка,
мягкие цвета, крупные скругления и пружинные анимации. Всё в духе Zen Browser и на базе
Material 3.

- **Дизайн v5 без шума.** Светлая и тёмно-серая темы, панель в цвете сайта, акцент профиля, стекло поверх размытой страницы, шрифт Inter и плавные пружинные анимации. Работает на телефоне и планшете на русском и английском.
- **Профили, группы и закреплённые сайты.** Отдельные профили со своими cookie, историей, закладками, цветовыми группами вкладок и до 12 закреплённых сайтов на новой вкладке.
- **Приватность по умолчанию.** Никакой телеметрии, аналитики и Google Play Services. Режим «Только HTTPS», локальная блокировка рекламы и трекеров (сайты банков и оплаты она не трогает), защита от отпечатков, приватные вкладки с замком по биометрии без записи на диск.
- **Чтение, перевод и файлы.** Режим чтения с прослушиванием на устройстве и «Скрыть отвлекающее», перевод страниц на устройстве, сохранение страниц в PDF, отдельный экран загрузок и библиотека «История · Избранное · Читать позже».
- **Пароли и синхронизация.** Встроенный менеджер паролей с проверкой утечек, перенос вкладок и закладок по QR в одной Wi-Fi или через свой WebDAV-сервер со сквозным шифрованием.
- **Расширения и жесты.** Движок GeckoView поддерживает расширения Firefox; переключение вкладок свайпом по адресной строке, визуальный обзор вкладок, тактильная отдача.

## Установка

Нужен Android 12 или новее на 64-битном ARM (arm64-v8a), то есть почти любой современный
телефон или планшет.

- **Релизы** публикуются на странице [Releases](https://github.com/MikeSPL187/Browser/releases)
  (актуальный выпуск — [v0.5.0](https://github.com/MikeSPL187/Browser/releases/tag/v0.5.0), список изменений — [`release-notes/0.5.0.md`](release-notes/0.5.0.md)).
  Для автообновления добавьте адрес этого репозитория в [Obtainium](https://github.com/ImranR98/Obtainium).
- **Свежие сборки** каждого изменения — в разделе **Artifacts** соответствующего запуска на вкладке
  [Actions](https://github.com/MikeSPL187/Browser/actions). Сборка **Vola Preview** ставится
  отдельным приложением и не мешает основной.

| Сборка | Движок |
| --- | --- |
| Vola | GeckoView, расширения Firefox |
| Vola WebView | Android System WebView, меньше размер |

## Разработка

Kotlin, Jetpack Compose, Material 3 Expressive, JDK 17. Каждое изменение собирается и проверяется
в GitHub Actions. Правила проекта — в [`CLAUDE.md`](CLAUDE.md), документация по устройству кода —
в [`docs/`](docs/).

```bash
bash scripts/ci/preflight.sh --fast                                                        # локальные гейты и скрипт-тесты
./gradlew testFullDebugUnitTest testSystemwebviewDebugUnitTest :shared:testDebugUnitTest   # юнит-тесты
./gradlew lintFullDebug lintSystemwebviewDebug                                             # lint
./gradlew assembleFullDebug                                                                # debug APK (GeckoView)
```

## Лицензия

[Mozilla Public License 2.0](LICENSE). Сторонние компоненты и списки фильтров распространяются под
своими лицензиями; перечень есть в приложении: **Настройки → О приложении**.
