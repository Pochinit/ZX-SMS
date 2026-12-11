# Безопасность

## Модель угроз в двух словах

ZX-SMS — **сжатие, а не шифрование**. Формат открыт ([docs/PROTOCOL.md](docs/PROTOCOL.md)): любой, у кого есть кадр
и этот репозиторий, прочитает сообщение. Оператор связи видит отправителя, получателя и время, как у обычной SMS.
Если нужна тайна переписки — ZX-SMS для этого не предназначен.

Главный риск любого SMS-приложения — доступ к чужим SMS (коды банков и Госуслуг). Поэтому ниже — что приложение
делает с этим доступом, со ссылками на код.

## Разрешения Android

| Разрешение | Зачем | Где в коде |
|---|---|---|
| `RECEIVE_SMS`, `READ_SMS` | принять ZX-кадры | [`SmsReceiver.java`](android/src/ru/pokrova/zxsms/SmsReceiver.java) |
| `SEND_SMS` | отправить ZX-кадры | [`Sender.java`](android/src/ru/pokrova/zxsms/Sender.java) |
| `WRITE_SMS`, `RECEIVE_MMS`, `RECEIVE_WAP_PUSH` | только режим «основное SMS-приложение» — этого требует Android | [`SmsStore.java`](android/src/ru/pokrova/zxsms/SmsStore.java) |
| `RECORD_AUDIO` | голосовое — только во время записи, которую вы сами запустили кнопкой MIC | [`VoiceIO.java`](android/src/ru/pokrova/zxsms/VoiceIO.java) |
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` | кнопка ГДЕ — только по нажатию; координаты вставляются в поле ввода, а не отправляются сами. Исключение — SOS-маяк, который вы включаете сами (с подтверждением): он шлёт координаты выбранному собеседнику по расписанию, пока вы его не остановите, и не дольше 12 часов | [`Locator.java`](android/src/ru/pokrova/zxsms/Locator.java), [`SosService.java`](android/src/ru/pokrova/zxsms/SosService.java) |
| `FOREGROUND_SERVICE_LOCATION`, `WAKE_LOCK` | только SOS-маяк: работать с выключенным экраном; пока он включён, висит уведомление со СТОП | [`SosService.java`](android/src/ru/pokrova/zxsms/SosService.java) |
| `RECEIVE_BOOT_COMPLETED` | после перезагрузки снова завести будильник отложенных сообщений | [`BootReceiver.java`](android/src/ru/pokrova/zxsms/BootReceiver.java) |
| `READ_PHONE_STATE` | список SIM на телефонах с двумя SIM | [`SimDialog.java`](android/src/ru/pokrova/zxsms/SimDialog.java) |
| `POST_NOTIFICATIONS`, `VIBRATE`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | уведомления и прослушивание голосового из шторки | [`Notifier.java`](android/src/ru/pokrova/zxsms/Notifier.java), [`PlayService.java`](android/src/ru/pokrova/zxsms/PlayService.java) |

**Разрешения `INTERNET` нет** — проверьте сами в [`AndroidManifest.xml`](android/AndroidManifest.xml)
или в настройках телефона. Без него приложение не может отправить данные в сеть ни одним способом.

## Что происходит с вашими SMS

- **Обычный режим.** Каждая входящая SMS проверяется на признак кадра `ZX` + 158 знаков. Всё остальное отбрасывается сразу:
  не сохраняется, не разбирается, не показывается.
- **Режим «основное SMS-приложение»** (необязательный, включается вручную). Android требует, чтобы основное приложение
  хранило всю переписку в общей базе SMS — как любое SMS-приложение. ZX-SMS при этом записывает туда расшифровку
  ZX-сообщений, а не кадры.
- Режим «Только эта SIM» ограничивает, какие кадры приложение обрабатывает. Ограничить системное разрешение одной SIM
  Android не позволяет.
- Серверов нет. Переписка хранится в базе приложения в телефоне и удаляется вместе с приложением.

## Проверка подлинности APK

Официальные сборки подписаны одним ключом. SHA-256 сертификата:

```
311e55289e863324cbb65d832283c8a6c243f9dfb9ba089ad03ababe6a682326
```

```bash
apksigner verify --print-certs ZX-SMS.apk
```

То же значение показывает приложение: МЕНЮ → ЧТО ВИДИТ ПРИЛОЖЕНИЕ. Если отпечаток другой — это не официальная сборка.

Сборка не воспроизводится побайтно (архив APK хранит время файлов), поэтому сверяется подпись, а содержимое —
по исходникам: соберите сами (`android/build.sh`) и сравните код.

## Сообщить об уязвимости

Используйте [закрытый отчёт об уязвимости](https://github.com/Pochinit/ZX-SMS/security/advisories/new) на GitHub,
а не публичный issue. Ответ — в течение недели.
