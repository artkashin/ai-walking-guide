# Источники для прогулки по Оденсе

В пилоте Wikipedia ищет места по координатам, в том числе на датском. В APK есть ещё десять проверенных точек из трёх источников. Они появляются без ожидания сетевого ответа. Дополнительные сайты не получают координаты. Для нового рассказа через ChatGPT по-прежнему нужно подключение.

## Местные источники

| Источник | Что искать | Статус |
| --- | --- | --- |
| [VisitOdense](https://www.visitodense.dk/) | Объекты, связанные с Андерсеном, небольшие памятники и здания | Включены шесть точек ниже |
| [Coworking Plus](https://coworkingplus.dk/om-os/) | Бывшая велосипедная фабрика Smith & Co. | [Kochsgade 31 B](https://www.dingeo.dk/adresse/5000-odense-c/kochsgade-31b/), координаты здания |
| [Museum Odense](https://museumodense.dk/viden/) | Исследования истории улиц, быта и застройки | Кандидат для проверки фактов |
| [Фотоколлекция Museum Odense](https://samlinger.museumodense.dk/billeder), [Arkiv.dk](https://arkiv.dk/) | Датированные снимки с адресом и направлением съёмки | Кандидаты, права проверять для каждого снимка |
| [Historisk Atlas](https://historiskatlas.dk/) | Старые карты, исчезнувшие объекты и локальные истории | Кандидат для поиска точек |
| [Город Оденсе](https://www.odense.dk/) | Что изменилось после реконструкции | Кандидат для сверки современного состояния |

Проверочные точки взяты из датских карточек VisitOdense. В приложении сохранены координаты, ссылки и самостоятельно изложенные по-русски факты.

* [Vaskepladsen ved Odense Å](https://www.visitodense.dk/vaskepladsen-ved-odense-aa-gdk638984) — место стирки у реки. Различать реконструкцию и исторический берег.
* [Fattigskolen](https://www.visitodense.dk/fattigskolen-historisk-bygning-gdk664944) — бывшая школа для бедных на Paaskestræde.
* [Papirbåden](https://www.visitodense.dk/papirbaaden-skulptur-i-odense-aa-gdk638996) — скульптура на воде в Eventyrhaven.
* [Den standhaftige tinsoldat](https://www.visitodense.dk/den-standhaftige-tinsoldat-gdk633857) — бронзовый солдат на тележке у Overgade.
* [H.C. Andersens Hus](https://www.visitodense.dk/hc-andersens-hus-gdk1122804) — музей рядом с предполагаемым местом рождения.
* [H.C. Andersens Barndomshjem](https://www.visitodense.dk/hc-andersens-barndomshjem-gdk631940) — отдельная точка у дома детства.

Пример для будущей проверки изменений улицы — [снимок Fisketorvet 1978 года](https://samlinger.museumodense.dk/billeder/22282) и [описание проекта Fra Gade til By](https://www.odense.dk/presse/pressemeddelelser/pressemeddelelser-2024/odense-modtager-endnu-en-haederspris-for-fra-gade-til-by). Фотографии в сборку не входят.

## Глобальный путеводитель

Три записи о соборе, железнодорожном музее и предполагаемом месте рождения Андерсена адаптированы и переведены на русский из [Odense, авторы Wikivoyage, редакция 5445917](https://en.wikivoyage.org/w/index.php?title=Odense&oldid=5445917). Эти адаптации распространяются по [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). Идентификаторы Wikidata используются для сопоставления. При совпадении предпочтение получает содержательная статья Wikipedia.

## Проверка и обновление

Каталог находится в `app/src/main/assets/places/odense.json`. Обновляется при сборке после ручной сверки названия, координат, ссылки и фактов. Сохраняйте идентификаторы для истории прослушивания. Датские варианты названия помогают сопоставить точки в пределах 60 м. Видимость ограничена обычным радиусом прогулки до 2 км. Автостарт требует двух точных позиций в выбранном радиусе (по умолчанию 20 м).

Проверка `OdenseSourcesTest` читает каталог установленного приложения. На позиции 55.396, 10.391 все четыре местных объекта должны быть в «Рядом». В Копенгагене каталог должен вернуть пустой список.
