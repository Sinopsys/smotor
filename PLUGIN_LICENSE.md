# Лицензия для плагинов

Чтобы сторонним разработчикам было легко и безопасно писать дополнения к smotor,
**интерфейс для плагинов распространяется по лицензии MIT**, а не по AGPL.

## На что это распространяется

- На всё, что лежит в папке `plugin-sdk/` этого репозитория: описания
  интерфейсов, заголовки, примеры и вспомогательный код для плагинов.
- На HTTP-интерфейс сервера как таковой. Программа, которая только обращается
  к серверу smotor по сети через его HTTP API и не включает в себя его код,
  является самостоятельным произведением, и AGPL на неё не распространяется.

Сейчас отдельного интерфейса для плагинов ещё нет: папка `plugin-sdk/` появится
вместе с ним. Этот файл заранее фиксирует условия, на которых он будет открыт.

## Что это значит на практике

Вы можете свободно писать, выкладывать и продавать плагины для smotor и
выбирать для них любую лицензию, открытую или закрытую, пока плагин
пользуется только интерфейсом для плагинов или HTTP API.

Это разрешение не распространяется на остальной код smotor (сервер и
приложение): он остаётся под GNU AGPL v3, и плагин, в который скопирован этот
код, тоже подпадает под AGPL. Название smotor в названии плагина — по правилам
из `TRADEMARK.md` («плагин для smotor» можно, «smotor что-то» нельзя).

## Текст лицензии MIT

```
MIT License

Copyright (c) 2026 sinopsys

Permission is hereby granted, free of charge, to any person obtaining a copy
of the smotor plugin interface (the contents of the plugin-sdk directory and
the associated documentation files, the "Software"), to deal in the Software
without restriction, including without limitation the rights to use, copy,
modify, merge, publish, distribute, sublicense, and/or sell copies of the
Software, and to permit persons to whom the Software is furnished to do so,
subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
