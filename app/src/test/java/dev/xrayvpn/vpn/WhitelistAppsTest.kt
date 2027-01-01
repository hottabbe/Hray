package dev.xrayvpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhitelistAppsTest {
    private val confirmedPackages = listOf(
        // Госуслуги, банки, связь и экосистемы.
        "ru.rostel", "ru.gosuslugi.goskey", "ru.sigma.gisgkh", "ru.fns.lkfl", "ru.nspk.sbpay",
        "ru.sberbankmobile", "ru.alfabank.mobile.android", "ru.vtb24.mobilebanking.android",
        "ru.mts.bank", "ru.mts.mymts", "ru.sber.telecom", "ru.tinkoff.mvno",
        "ru.oneme.app", "ru.zen.android", "ru.beru.android", "ru.foodfox.client",
        "ru.more.play", "ru.rt.video.app.mobile", "ru.mts.mtstv", "gpm.tnt_premier",
        "ru.mts.music.android", "ru.mts.books.droid", "ru.mts.live.app",
        "ru.rzd.pass", "youdrive.today", "aero.pobeda.twa", "ru.s7.android",
        "ru.sbcs.store", "com.logistic.sdek", "ru.megafon.mlk", "com.dartit.RTcabinet",
        "ru.ideast.gazeta", "ru.vedomosti.android", "com.rg.android.newspaper.main",

        // Маркетплейсы, продукты, доставка и розница.
        "ru.ozon.app.android", "com.wildberries.ru", "com.avito.android",
        "ru.megamarket.marketplace", "ru.goods.marketplace", "ru.domclick.mortgage", "ru.cian.main",
        "ru.pyaterochka.app.browser", "ru.perekrestok.app", "ru.x5.perekrestok.darkstore", "club.chizhik",
        "ru.tander.magnit", "ru.magnit.express.android", "com.ru.dixy", "com.icemobile.lenta.prod",
        "ru.myauchan.droid", "www.metro.com", "ru.reksoft.okey", "ru.av.vkusomania", "ru.myspar",
        "ru.vkusvill", "ru.instamart", "ru.x5.omni", "com.sebbia.delivery.client",
        "com.apegroup.mcdonaldsrussia", "ru.burgerking", "ru.dodopizza.app",
        "ru.detmir.dmbonus", "goldapple.ru.goldapple.customers", "ru.dns.shop.android",
        "ru.citilink", "ru.filit.mvideo.b2c", "ru.sportmaster.app",
    )

    @Test
    fun matchesExactPackagesAcrossCategoriesAndOnlyReturnsInstalledIds() {
        val others = listOf("com.android.chrome", "com.afishamedia.gazeta", "org.telegram.messenger", "ru.rzd")
        assertEquals(
            confirmedPackages.toSet(),
            WhitelistApps.match(confirmedPackages + others + confirmedPackages.first()),
        )
        assertTrue(WhitelistApps.match(emptyList()).isEmpty())
    }

    @Test
    fun familyMatchesRequireDotBoundaryAndExactMatchesRejectSuffixes() {
        val matching = listOf(
            "ru.yandex.taxi", "com.yandex.browser", "ru.vk.client", "com.vk.vkvideo",
            "com.vkontakte.android", "ru.vkmusic.audio", "ru.mail.mailapp", "ru.gosuslugi.auto",
            "ru.vkusvill",
        )
        val nearMisses = listOf(
            "ru.yandexfake.taxi", "com.yandexbrowser.app", "com.vkontakteclone.android",
            "ru.mailbox.client", "ru.vkmusicfake.audio", "ru.gosuslugifake.app",
            "ru.yandex.", "ru.yandex..taxi", "com.other.ru.yandex.taxi",
            "ru.vkusvill.clone", "ru.sberbankmobile.clone", "ru.Yandex.taxi", "ru.yandex",
            "com.yandex.yango", "com.yandex.yango.variant", "com.yango.lite",
            "ru.pyaterochka.app.browser.clone",
        )
        assertEquals(matching.toSet(), WhitelistApps.match(matching + nearMisses))
        assertTrue(WhitelistApps.packagePrefixes.all { it.endsWith(".") })
        assertTrue(WhitelistApps.exactPackages.all { it.isAppPackageName() })
    }

    @Test
    fun presetAddsOnlyInstalledMatchesAndKeepsManualSelection() {
        val installed = listOf(
            "ru.pyaterochka.app.browser", "ru.tander.magnit", "ru.ozon.app.android",
            "com.android.chrome", "ru.yandex.maps",
        )
        val result = applyWhitelistPreset(installed, setOf("com.android.chrome"))
        assertEquals(
            setOf("com.android.chrome", "ru.pyaterochka.app.browser", "ru.tander.magnit", "ru.ozon.app.android", "ru.yandex.maps"),
            result.packages,
        )
        assertEquals("Отмечено 4 российских приложения (всего выбрано 5)", result.message)

        val already = applyWhitelistPreset(installed, result.packages)
        assertEquals(result.packages, already.packages)
        assertEquals("Все найденные приложения уже отмечены (всего выбрано 5)", already.message)

        val none = applyWhitelistPreset(listOf("com.android.chrome"), setOf("com.android.chrome"))
        assertEquals(setOf("com.android.chrome"), none.packages)
        assertEquals("Среди установленных приложений нет совпадений с белыми списками", none.message)
    }

    @Test
    fun pluralMessageUsesRussianForms() {
        assertEquals("Отмечено 1 российское приложение (всего выбрано 2)", markedWhitelistMessage(1, 2))
        assertEquals("Отмечено 2 российских приложения (всего выбрано 5)", markedWhitelistMessage(2, 5))
        assertEquals("Отмечено 5 российских приложений (всего выбрано 6)", markedWhitelistMessage(5, 6))
        assertEquals("Отмечено 11 российских приложений (всего выбрано 20)", markedWhitelistMessage(11, 20))
        assertEquals("Отмечено 21 российское приложение (всего выбрано 30)", markedWhitelistMessage(21, 30))
    }

    @Test
    fun packageNameValidationRejectsMalformedIds() {
        assertTrue("ru.example.app".isAppPackageName())
        assertTrue("a.b".isAppPackageName())
        assertFalse("ru".isAppPackageName())
        assertFalse("ru..app".isAppPackageName())
        assertFalse("ru.example.".isAppPackageName())
        assertFalse("1ru.example".isAppPackageName())
        assertFalse("ru.example app".isAppPackageName())
    }
}
