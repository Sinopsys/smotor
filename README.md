<h1 align="center">smotor</h1>

<p align="center">Домашний кинотеатр: сервер достаёт видео из торрент-раздачи, приложение для Android TV его показывает.</p>

<p align="center">
  <img alt="License: AGPL v3" src="https://img.shields.io/badge/license-AGPL--3.0-blue">
  <img alt="Android TV / Google TV" src="https://img.shields.io/badge/TV-Android%20TV%20%2F%20Google%20TV-3ddc84?logo=android&logoColor=white">
  <img alt="Server: Windows, macOS, Docker" src="https://img.shields.io/badge/server-Windows%20%7C%20macOS%20%7C%20Docker-555">
  <img alt="Go" src="https://img.shields.io/badge/Go-00add8?logo=go&logoColor=white">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-7f52ff?logo=kotlin&logoColor=white">
  <img alt="Non-commercial" src="https://img.shields.io/badge/use-non--commercial-f5b83d">
</p>

> **Только для материалов в общественном достоянии или тех, на просмотр которых у вас есть лицензия. Только для некоммерческого использования.** За то, что добавлено в библиотеку, отвечает тот, кто это добавил.

<p align="center"><img src="docs/screenshots/demo.gif" width="800" alt="smotor в работе"></p>

![Главный экран](docs/screenshots/home.png)

<!-- Ещё снимки: какие файлы ожидаются и как их сделать, см. docs/screenshots/README.md.
     Когда файл появится, раскомментируйте его строку.

| Страница тайтла | Плеер |
|---|---|
| ![Страница тайтла](docs/screenshots/title.png) | ![Плеер](docs/screenshots/player.png) |

![Поиск](docs/screenshots/search.png)

![Страница сервера](docs/screenshots/server.png)
-->

## Что умеет

- Играет из раздачи сразу, не дожидаясь загрузки: magnet-ссылка или `.torrent`.
- Полки, обложки, описания и рейтинги; сериалы по сезонам; выбор качества, озвучки и субтитров.
- Плеер под пульт, поиск с клавиатурой и голосом, каталог Internet Archive.
- История просмотра, «Избранное» и «Позже»; кеш чистится сам.
- Телевизор сам находит сервер в сети и сам обновляет приложение.

Перекодирования нет: телевизор играет файл как есть. Только для домашней сети.

## Установка

Скачать из **[релизов](https://github.com/Sinopsys/smotor/releases)** — других официальных источников нет.

1. **Сервер.** Распаковать архив для Windows или macOS и запустить `smotor` двойным щелчком: откроется страница в браузере. Пока идёт фильм, компьютер не уснёт.
2. **Телевизор.** Поставить `smotor-tv.apk` — он лежит в архиве рядом с программой. Два способа, оба с пульта:
   - **С флешки.** Скопировать файл на флешку, вставить её в телевизор и открыть файл любым файловым менеджером.
   - **Через Downloader.** Поставить на телевизор приложение Downloader из Google Play и ввести в нём адрес `http://<адрес компьютера>:8090/app.apk`. Точный адрес написан на странице сервера, в разделе «Дополнительно».

   Телевизор один раз спросит разрешение на установку из этого источника. Дальше приложение обновляется само.
3. Вставить на странице magnet-ссылку — фильм появится на телевизоре.

### Ключи

Работает и без них, но тогда вместо обложек одни названия файлов. Оба бесплатные.

| Ключ | Что даёт | Где взять |
|---|---|---|
| `TMDB_TOKEN` | обложки, описания, актёры, серии | [TMDB → Settings → API](https://www.themoviedb.org/settings/api), строка **API Read Access Token** |
| `OMDB_KEY` | рейтинги IMDb и Rotten Tomatoes | [omdbapi.com](https://www.omdbapi.com/apikey.aspx) |

Записать их в текстовый файл `smotor.env` или `smotor.env.txt` (`TMDB_TOKEN=…` и `OMDB_KEY=…`, по строке на ключ) и положить в `%AppData%\smotor\` на Windows или в `~/Library/Application Support/smotor/` на macOS. В Docker — в `.env`.

## Сборка из исходников

Нужен только Docker. Собранный APK ставится на телевизор так же, как из релиза — с флешки или через Downloader; `adb` не обязателен, с ним просто быстрее (`make install`).

```sh
cp .env.example .env && make up     # сервер: http://<этот компьютер>:8090
make tv-image && make tv            # приложение: tv/app/build/outputs/apk/release/app-release.apk
make publish                        # ...и выложить его на сервер: http://<этот компьютер>:8090/app.apk
make desktop                        # программы для Windows и macOS в dist/
```

Подробности — в [ARCHITECTURE.md](ARCHITECTURE.md).

## Лицензия и название

Код открыт, плагины приветствуются. Копирование без указания автора и выпуск клонов под названием smotor запрещены.

| | |
|---|---|
| Код | [GNU AGPL v3](LICENSE) с условиями из [NOTICE](NOTICE): строка об авторе остаётся в любой сборке |
| Название, логотип, иконки | принадлежат автору; свою сборку нужно переименовать — [TRADEMARK.md](TRADEMARK.md) |
| Плагины | интерфейс под MIT — [PLUGIN_LICENSE.md](PLUGIN_LICENSE.md) |

Оригинальный плеер и приложение smotor разработаны **sinopsys**.

<sub>Описания и обложки — TMDB. This product uses the TMDB API but is not endorsed or certified by TMDB. Рейтинги — OMDb. Каталог — Internet Archive.</sub>
