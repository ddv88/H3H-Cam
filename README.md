# H3H Camera Android Fork

Форк из версий Windows 5.0.8 и Android 5.0.4.

Оригинальный репозиторий и автор https://github.com/H3H-holylord/H3H-Cam
 
# Поиск настроек 60 FPS на новых устройствах

<img width="1134" height="899" alt="noroot-root-android" src="https://github.com/user-attachments/assets/d67957ba-33b2-4ad6-bd0c-e84d9725fe98" />


<img width="1081" height="381" alt="727955608-9511688f-11cb-4584-bfeb-69c7e41448e4" src="https://github.com/user-attachments/assets/19d8b9f8-60b5-4c84-a3a4-7ab807e656b6" />

На части телефонов (проверено на ASUS Zenfone 7, `ASUS_I002D`) драйвер камеры отдаёт стороннему приложению только 30 FPS,
хотя встроенная камера пишет 60 FPS в обычной (не high-speed) сессии. Разница в **настройках сессии**: режим работы
(operation mode) и набор потоков, по которым драйвер выбирает сценарий и режим сенсора. Эти настройки хранятся как
«рецепты» (`DeviceProfiles.kt`) и подбираются по отчётам с устройств.

## 1. Собрать отчёт (любой пользователь)

1. Откройте H3H CAM на телефоне, запустите поток из клиента Windows в режиме, который нужно проверить (например,
   Camera2, 1080p, 60 FPS), подождите 20 секунд.
2. На главном экране приложения нажмите «Сохранить отчёт о камерах». Файл появится в `Загрузки/H3H-CAM/`
   (на Android 9 и ниже: `Android/data/com.h3h.s8cam/files/reports/`).
3. Создайте issue и прикрепите логи или отправьте файл в лс (https://4pda.to/forum/index.php?showuser=536097). В нём нет личных данных: только модель, версия Android, параметры камер,
   свойства системы, связанные с камерой, пределы видеокодеков и журнал сессии.

В отчёте важно:
- `Camera2 ids visible to the app` и `all characteristics keys`: у производителей встречаются вендорные таблицы
  режимов сенсора и частот (например `org.quic.camera2.sensormode.info.SensorModeTable`,
  `org.quic.camera2.customhfrfps.info.CustomHFRFpsTable`);
- `highSpeedSizes`, `minFrameDuration`: что камера обещает через стандартный Camera2;
- `Video encoders`: до какой частоты кодек умеет 1080p и 4K;
- `Session log`: что приложение пробовало и сколько кадров получило (`Camera2 result FPS`).

## 2. Узнать, как открывает 60 FPS встроенная камера (нужен компьютер и adb)

Откройте приложение «Камера» производителя в режиме видео 1080p 60 FPS и начните запись, затем:

```
adb shell dumpsys media.camera > during.txt
```

В `during.txt` найдите:
- `Operation mode: CUSTOM (число)`: это режим работы сессии, его значение идёт в `operationMode` рецепта;
- список потоков: формат, размер, usage каждого потока (`Stream[0]`, `Stream[1]`, ...): это `extraStreams` рецепта
  (основной видеопоток уже создаёт приложение, добавляются остальные);
- в последнем запросе: `android.control.aeTargetFpsRange`.

Чтобы увидеть, что выбирает драйвер, очистите лог до запуска камеры и сохраните его после записи:

```
adb logcat -b all -c
(откройте камеру производителя, запишите 5 секунд)
adb logcat -b all -d -v time > stock.txt
```

Строки для сравнения: `GetMatchingUsecase`, `Session_parameters`, `FindBestSensorMode` (режим сенсора и FPS).

## 3. Проверить рецепт без пересборки

Создайте файл `profiles.json` и положите его на телефон:

```
adb push profiles.json /sdcard/Android/data/com.h3h.s8cam/files/h3h/profiles.json
```

Формат:

```json
{
  "profiles": [
    {
      "id": "vendor-model-60fps",
      "manufacturer": "asus",
      "models": ["ASUS_I002D"],
      "minSdk": 30,
      "maxSdk": 99,
      "operationMode": 360962,
      "minFps": 60,
      "cameraIds": [],
      "note": "что проверено и на каких камерах",
      "extraStreams": [
        {"format": 34, "width": 1920, "height": 1080, "maxImages": 4, "gpuSampled": true, "repeatingTarget": true},
        {"format": 256, "width": 3840, "height": 2160, "maxImages": 1}
      ]
    }
  ]
}
```

- `format`: `34` = PRIVATE, `35` = YUV_420_888, `256` = JPEG.
- `manufacturer`/`models` сравниваются без учёта регистра с `Build.MANUFACTURER` и `Build.MODEL`/`Build.DEVICE`.
- `cameraIds`: пустой список означает «любая камера».
- `repeatingTarget: true`: поток, который входит и в повторяющийся запрос (у встроенной камеры это «превью»).
- Выключить все рецепты для сравнения: `adb shell setprop debug.h3h.exp off` (включить обратно: `adb shell setprop debug.h3h.exp on`).
- После изменения профиля или флага остановите поток и обновите список камер в клиенте Windows.

## 4. Как понять, что рецепт работает

В журнале (`adb logcat -s S8Cam` или раздел `Session log` отчёта):
- `createSession: recipe=<id> streams=3 sessionType=<число>` рецепт применён;
- `Camera2 result FPS: 60.x` камера отдаёт 60 кадров в секунду.

В журнале системы камеры: `FindBestSensorMode … FPS:60` вместо `FPS:30`.
Если вместо этого `Failed to match usecase` или `failed to configure streams`, набор потоков не подходит к режиму.

