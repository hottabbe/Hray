package dev.xrayvpn.vpn

/**
 * Авто-выбор установленных российских приложений, которые обычно остаются
 * доступными при «белых списках» мобильного интернета.
 *
 * Источники и сопоставление пакетов: docs/WHITELIST_APPS.md. Это пресет по
 * package ID, а не проверка подписи приложения и не гарантия доступности
 * конкретного сервиса у оператора.
 */
internal object WhitelistApps {
    // Международный Yango сохранил пакет Яндекса и не входит в российский пресет.
    private const val INTERNATIONAL_YANGO = "com.yandex.yango"

    // Семейства приложений сопоставляются только по границе с точкой.
    internal val packagePrefixes: List<String> = listOf(
        "ru.yandex.", "com.yandex.",
        "ru.vk.", "com.vk.", "com.vkontakte.", "ru.vkmusic.",
        "ru.mail.",
        "ru.gosuslugi.",
    )

    internal val exactPackages: Set<String> = setOf(
        // Государственные, почтовые и маркировочные сервисы.
        "ru.rostel", "ru.sigma.gisgkh", "ru.gosuslugi.goskey",
        "com.octopod.russianpost.client.android", "ru.fns.lkfl", "com.gnivts.selfemployed",
        "ru.crptech.mark", "ru.fns.markirovka",

        // Банки, платежи и мобильные операторы.
        "com.idamob.tinkoff.android", "ru.alfabank.mobile.android", "ru.gazprombank.android.mobilebank.app",
        "ru.vtb24.mobilebanking.android", "logo.com.mbanking", "ru.sberbankmobile", "ru.nspk.mirpay", "ru.nspk.sbpay",
        "ru.mts.bank", "ru.lewis.dbo", "ru.sber.telecom", "ru.tinkoff.mvno",
        "ru.mts.mymts", "ru.beeline.services", "ru.megafon.mlk", "ru.tele2.mytele2",
        "com.dartit.RTcabinet", "ru.filit.motiv.app", "ru.vtbmobile.app", "ru.simtelecom.next.client.android",

        // Соцсети, связь и развлечения вне префиксов выше.
        "ru.ok.android", "ru.oneme.app", "ru.zen.android", "ru.kinopoisk",
        "ru.rutube.app", "ru.ivi.client", "ru.beru.android", "ru.foodfox.client",
        "ru.more.play", "ru.rt.video.app.mobile", "ru.mts.mtstv", "gpm.tnt_premier",
        "ru.mts.music.android", "ru.mts.books.droid", "ru.mts.live.app",

        // Транспорт, навигация и каршеринг.
        "ru.dublgis.dgismobile", "ru.rzd.pass", "ru.tutu.tutu_emp", "ru.tutu.trainrusapp",
        "com.taxsee.taxsee", "youdrive.today", "com.carshering", "ru.belkacar.belkacar",
        "ru.aeroflot", "aero.pobeda.twa", "ru.s7.android",

        // Маркетплейсы, объявления и недвижимость.
        "ru.ozon.app.android", "com.wildberries.ru", "com.avito.android",
        "ru.megamarket.marketplace", "ru.goods.marketplace", "ru.domclick.mortgage", "ru.cian.main",

        // Продуктовые магазины, доставка, фастфуд и розница.
        "ru.pyaterochka.app.browser", "ru.perekrestok.app", "ru.x5.perekrestok.darkstore", "club.chizhik",
        "ru.tander.magnit", "ru.magnit.express.android", "com.ru.dixy", "com.icemobile.lenta.prod",
        "ru.lenta.lentochka", "ru.myauchan.droid", "www.metro.com", "ru.reksoft.okey",
        "ru.av.vkusomania", "ru.myspar", "ru.vkusvill", "ru.sbcs.store", "ru.instamart",
        "ru.x5.omni", "com.sebbia.delivery.client", "com.logistic.sdek",
        "ru.dellin.cabinet", "ru.dellin.b2c",
        "com.apegroup.mcdonaldsrussia", "ru.burgerking", "ru.dodopizza.app",
        "ru.detmir.dmbonus", "goldapple.ru.goldapple.customers",
        "ru.dns.shop.android", "ru.citilink", "ru.filit.mvideo.b2c", "ru.sportmaster.app",
        "ru.kari.android", "com.gloriajeans.mobile", "ru.chitaigorod.mobile",
        "com.notissimus.allinstruments.android", "ru.maxidom.ecomm", "ru.sunlight.sunlight",
        "ru.zolotoy585.customer", "ru.leroymerlin.mobile", "com.leroymerlin.mobile",
        "air.ru.obi.mobile", "ru.apteka", "ru.vseapteki", "ru.getpharma.eapteka",

        // Погода, работа и СМИ.
        "ru.hh.android", "ru.gismeteo.gismeteo", "ru.rbc.news.starter", "ru.ria.ria",
        "ru.rambler.lenta", "ru.ideast.gazeta", "com.kp", "ru.mobifactor.aifnews",
        "ru.vedomosti.android", "com.rg.android.newspaper.main", "com.nsadv.kommersant",
        "tech.nut.izvestia_tv",
    )

    fun match(installed: Collection<String>): Set<String> = installed.filterTo(linkedSetOf()) { id ->
        id in exactPackages || (
            id.isAppPackageName() && packagePrefixes.any(id::startsWith) &&
                id != INTERNATIONAL_YANGO && !id.startsWith("$INTERNATIONAL_YANGO.")
        )
    }
}

internal data class WhitelistPresetResult(
    val packages: Set<String>,
    val message: String,
)

/** Объединяет найденные приложения с текущим выбором, не снимая ручные отметки. */
internal fun applyWhitelistPreset(installed: Collection<String>, current: Set<String>): WhitelistPresetResult {
    val matches = WhitelistApps.match(installed)
    val combined = current + matches
    val added = combined.size - current.size
    val message = when {
        matches.isEmpty() -> "Среди установленных приложений нет совпадений с белыми списками"
        added == 0 -> "Все найденные приложения уже отмечены (всего выбрано ${combined.size})"
        else -> markedWhitelistMessage(added, combined.size)
    }
    return WhitelistPresetResult(combined, message)
}

internal fun markedWhitelistMessage(added: Int, total: Int): String {
    val noun = when {
        added % 100 in 11..14 -> "российских приложений"
        added % 10 == 1 -> "российское приложение"
        added % 10 in 2..4 -> "российских приложения"
        else -> "российских приложений"
    }
    return "Отмечено $added $noun (всего выбрано $total)"
}

private val packageNamePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

internal fun String.isAppPackageName(): Boolean = packageNamePattern.matches(this)
