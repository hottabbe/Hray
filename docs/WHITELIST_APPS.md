# Авто-выбор российских приложений из белых списков

Кнопка **«Авто-выбор российских приложений»** в Центре приложений (раздельное
туннелирование) отмечает установленные приложения из пресета, не снимая
ручные отметки. Пресет работает в режимах «Только эти» и «Кроме этих».

Проверено 1 января 2027 года. Это пресет по `packageName` установленных
приложений, а не список сетевых адресов оператора и не проверка подписи
приложения. Публикации перечисляют сервисы и сайты; совпадение package ID
не гарантирует доступность всех функций приложения в конкретной сети или
регионе. Операторы публикуют собственные расширенные перечни, которые могут
отличаться от официального списка Минцифры.

Источники по доступности сервисов: [РИА Новости, 12.03.2026 (обновлено
28.07.2026)][ria], [РБК Тренды, обновлено 28.04.2026][rbc], [белый список
«МегаФона»][megafon], [новости Минцифры о расширении перечня][digital].
Package ID сверены с карточками RuStore; в таблице приведены основные ссылки.

## Государственные сервисы

| Сервис | Пакет |
|---|---|
| Госуслуги | `ru.rostel` |
| Госуслуги Дом / ГИС ЖКХ | `ru.sigma.gisgkh` |
| Госключ | `ru.gosuslugi.goskey` |
| Почта России | `com.octopod.russianpost.client.android` |
| ФНС, самозанятые, маркировка | `ru.fns.lkfl`, `com.gnivts.selfemployed`, `ru.fns.markirovka` |
| Честный знак | `ru.crptech.mark` |

Подсистемы Госуслуг (`ru.gosuslugi.*`) сопоставляются по префиксу с точкой
на границе.

## Банки, платежи и операторы

| Сервис | Пакет |
|---|---|
| Т-Банк | `com.idamob.tinkoff.android` |
| Альфа-Банк | `ru.alfabank.mobile.android` |
| Газпромбанк | `ru.gazprombank.android.mobilebank.app` |
| ВТБ | `ru.vtb24.mobilebanking.android` |
| ПСБ | `logo.com.mbanking` |
| СберБанк Онлайн | `ru.sberbankmobile` |
| Мир Pay, СБПэй | `ru.nspk.mirpay`, `ru.nspk.sbpay` |
| МТС Банк, МТС Деньги | `ru.mts.bank`, `ru.lewis.dbo` |
| СберМобайл, Т-Мобайл, Next Mobile | `ru.sber.telecom`, `ru.tinkoff.mvno`, `ru.simtelecom.next.client.android` |
| Мой МТС, билайн, МегаФон, T2 | `ru.mts.mymts`, `ru.beeline.services`, `ru.megafon.mlk`, `ru.tele2.mytele2` |
| Ростелеком, Мотив, ВТБ Мобайл | `com.dartit.RTcabinet`, `ru.filit.motiv.app`, `ru.vtbmobile.app` |

## Маркетплейсы, объявления и недвижимость

| Сервис | Пакет |
|---|---|
| Ozon | `ru.ozon.app.android` |
| Wildberries | `com.wildberries.ru` |
| Яндекс Маркет | `ru.beru.android` |
| Мегамаркет | `ru.megamarket.marketplace`, `ru.goods.marketplace` |
| Авито | `com.avito.android` |
| Домклик | `ru.domclick.mortgage` |
| ЦИАН | `ru.cian.main` |

## Продуктовые магазины, доставка и еда

| Сервис | Пакет |
|---|---|
| Пятёрочка | `ru.pyaterochka.app.browser` |
| Перекрёсток | `ru.perekrestok.app` |
| Перекрёсток Впрок | `ru.x5.perekrestok.darkstore` |
| Чижик | `club.chizhik` |
| Магнит, Магнит Доставка | `ru.tander.magnit`, `ru.magnit.express.android` |
| Дикси | `com.ru.dixy` |
| Лента | `com.icemobile.lenta.prod`, `ru.lenta.lentochka` |
| Ашан | `ru.myauchan.droid` |
| METRO | `www.metro.com` |
| О'КЕЙ | `ru.reksoft.okey` |
| Азбука вкуса | `ru.av.vkusomania` |
| SPAR | `ru.myspar` |
| ВкусВилл | `ru.vkusvill` |
| Самокат | `ru.sbcs.store` |
| Купер | `ru.instamart` |
| 5Post | `ru.x5.omni` |
| Достависта | `com.sebbia.delivery.client` |
| СДЭК | `com.logistic.sdek` |
| Деловые линии | `ru.dellin.cabinet`, `ru.dellin.b2c` |
| Вкусно — и точка | `com.apegroup.mcdonaldsrussia` |
| Бургер Кинг | `ru.burgerking` |
| Додо Пицца | `ru.dodopizza.app` |
| Яндекс Еда и Лавка | префиксы `ru.yandex.` и `com.yandex.` |

## Розница, детские товары и аптеки

| Сервис | Пакет |
|---|---|
| Детский мир | `ru.detmir.dmbonus` |
| Золотое Яблоко | `goldapple.ru.goldapple.customers` |
| DNS | `ru.dns.shop.android` |
| Ситилинк | `ru.citilink` |
| М.Видео | `ru.filit.mvideo.b2c` |
| Спортмастер | `ru.sportmaster.app` |
| Kari | `ru.kari.android` |
| Gloria Jeans | `com.gloriajeans.mobile` |
| Читай-город | `ru.chitaigorod.mobile` |
| ВсеИнструменты.ру | `com.notissimus.allinstruments.android` |
| Максидом | `ru.maxidom.ecomm` |
| Sunlight, Золотой 585 | `ru.sunlight.sunlight`, `ru.zolotoy585.customer` |
| Леруа Мерлен, OBI | `ru.leroymerlin.mobile`, `com.leroymerlin.mobile`, `air.ru.obi.mobile` |
| Аптека.ру, Все аптеки, Еаптека | `ru.apteka`, `ru.vseapteki`, `ru.getpharma.eapteka` |

## Транспорт, развлечения, связь и СМИ

| Группа | Сервисы и пакеты |
|---|---|
| Транспорт | 2ГИС `ru.dublgis.dgismobile`, РЖД `ru.rzd.pass`, Туту `ru.tutu.tutu_emp`, `ru.tutu.trainrusapp`, Максим `com.taxsee.taxsee`, Ситидрайв `youdrive.today`, Делимобиль `com.carshering`, BelkaCar `ru.belkacar.belkacar`, Аэрофлот `ru.aeroflot`, Победа `aero.pobeda.twa`, S7 `ru.s7.android` |
| Видео и музыка | Кинопоиск `ru.kinopoisk`, RUTUBE `ru.rutube.app`, Иви `ru.ivi.client`, Okko `ru.more.play`, Wink `ru.rt.video.app.mobile`, KION `ru.mts.mtstv`, PREMIER `gpm.tnt_premier`, KION Музыка `ru.mts.music.android`, Строки `ru.mts.books.droid`, МТС Live `ru.mts.live.app` |
| Соцсети и связь | ВКонтакте, VK Видео, VK Клипы, VK Мессенджер — префиксы `com.vk.`, `com.vkontakte.`, `ru.vk.`; VK Музыка `ru.vkmusic.audio`; Одноклассники `ru.ok.android`; MAX `ru.oneme.app`; Дзен `ru.zen.android`; Mail — префикс `ru.mail.` |
| Работа, погода и СМИ | HH `ru.hh.android`, Gismeteo `ru.gismeteo.gismeteo`, РБК `ru.rbc.news.starter`, РИА `ru.ria.ria`, Лента.ру `ru.rambler.lenta`, Газета.Ru `ru.ideast.gazeta`, КП `com.kp`, АиФ `ru.mobifactor.aifnews`, Ведомости `ru.vedomosti.android`, Российская газета `com.rg.android.newspaper.main`, Коммерсантъ `com.nsadv.kommersant`, Известия TV `tech.nut.izvestia_tv` |

Семейства Яндекса, VK, VK Музыки, Mail и подсистем Госуслуг сопоставляются по
префиксам с точкой на границе. Международный [Yango][yango] сохранил старый
пакет `com.yandex.yango`; он и его подпакеты исключены из пресета. Остальные
приложения сопоставляются по точному `packageName`. Пресет возвращает только
пакеты, которые реально установлены и доступны как приложения с главного экрана.

[ria]: https://ria.ru/20260312/belyy-spisok-saytov-2080159945.html
[rbc]: https://trends.rbc.ru/trends/social/68e7c60b9a7947b5d70998ce
[megafon]: https://moscow.megafon.ru/offline_services
[digital]: https://digital.gov.ru/news/belyj-spisok-dostupnyh-pri-ogranicheniyah-interneta-sajtov-vnov-rasshiren
[yango]: https://play.google.com/store/apps/details?id=com.yandex.yango
