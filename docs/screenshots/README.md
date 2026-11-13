# Снимки для README

README ссылается на эти файлы; пока их нет, соответствующие строки в нём закомментированы.

| Файл | Что на нём |
|---|---|
| `home.png` | главный экран с полками |
| `title.png` | страница фильма или сериала |
| `player.png` | плеер с панелью управления |
| `search.png` | поиск с клавиатурой |
| `server.png` | страница сервера в браузере |
| `demo.gif` | короткая запись: главная → страница → плеер |

Снять с телевизора (нужен adb, адрес телевизора в `local.mk`):

```sh
make shot NAME=home                 # снимок экрана → docs/screenshots/home.png
make record NAME=demo SECONDS=20    # запись экрана → docs/screenshots/demo.mp4 и demo.gif
```
