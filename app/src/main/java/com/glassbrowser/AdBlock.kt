package com.glassbrowser

/** Блокировка запросов к известным рекламным и трекерным доменам. */
object AdBlock {

    private val domains: HashSet<String> = hashSetOf(
        // Google
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com",
        "googletagmanager.com", "googletagservices.com", "adservice.google.com", "pagead2.googlesyndication.com",
        "2mdn.net", "admob.com", "adsense.com", "app-measurement.com", "crashlytics.com",
        // Яндекс
        "mc.yandex.ru", "an.yandex.ru", "yandexadexchange.net", "adfox.ru", "adfox.yandex.ru",
        "awaps.yandex.net", "appmetrica.yandex.com", "mobile.yandexadexchange.net", "bs.yandex.ru",
        // VK / Mail.ru
        "top-fwz1.mail.ru", "top.mail.ru", "ad.mail.ru", "an.mail.ru", "counter.yadro.ru",
        "tns-counter.ru", "mediascope.net", "rs.mail.ru",
        // Facebook / Meta
        "connect.facebook.net", "pixel.facebook.com", "an.facebook.com",
        // Крупные рекламные сети
        "adnxs.com", "adsrvr.org", "rubiconproject.com", "pubmatic.com", "openx.net", "criteo.com",
        "criteo.net", "taboola.com", "outbrain.com", "revcontent.com", "mgid.com", "adform.net",
        "casalemedia.com", "contextweb.com", "advertising.com", "adition.com", "smartadserver.com",
        "bidswitch.net", "indexww.com", "sharethrough.com", "teads.tv", "moatads.com", "adsafeprotected.com",
        "scorecardresearch.com", "quantserve.com", "quantcount.com", "zedo.com", "yieldmo.com",
        "media.net", "amazon-adsystem.com", "serving-sys.com", "sizmek.com", "lijit.com", "33across.com",
        "gumgum.com", "triplelift.com", "conversantmedia.com", "undertone.com", "spotxchange.com",
        "advertising.amazon.com", "adcolony.com", "applovin.com", "unityads.unity3d.com", "vungle.com",
        "chartboost.com", "ironsrc.com", "inmobi.com", "mopub.com", "smaato.net", "startapp.com",
        // Трекеры и аналитика
        "hotjar.com", "mouseflow.com", "fullstory.com", "crazyegg.com", "mixpanel.com", "segment.io",
        "segment.com", "amplitude.com", "heap.io", "heapanalytics.com", "newrelic.com", "nr-data.net",
        "branch.io", "adjust.com", "appsflyer.com", "kochava.com", "singular.net", "tenjin.io",
        "bluekai.com", "demdex.net", "omtrdc.net", "everesttech.net", "krxd.net", "exelator.com",
        "rlcdn.com", "tapad.com", "agkn.com", "mathtag.com", "turn.com", "bounceexchange.com",
        "chartbeat.com", "chartbeat.net", "parsely.com", "optimizely.com", "marketo.net", "pardot.com",
        "hs-analytics.net", "hs-banner.com", "hsadspixel.net",
        // Всплывающие и агрессивная реклама
        "popads.net", "popcash.net", "propellerads.com", "exoclick.com", "juicyads.com", "trafficjunky.com",
        "adsterra.com", "clickadu.com", "hilltopads.net", "adcash.com", "revenuehits.com", "pushwoosh.com",
        "mc.webvisor.org", "ad.doubleclick.net", "ads.yahoo.com", "analytics.yahoo.com",
        "ads.twitter.com", "analytics.twitter.com", "static.ads-twitter.com", "ads.linkedin.com",
        "px.ads.linkedin.com", "ads.tiktok.com", "analytics.tiktok.com", "business-api.tiktok.com",
        "ads.pinterest.com", "ct.pinterest.com", "adsymptotic.com", "ads.reddit.com", "events.redditmedia.com"
    )

    @Volatile
    var blocked: Long = 0
        private set

    fun resetCounter(start: Long) {
        blocked = start
    }

    /** true, если запрос к этому хосту надо отбросить. */
    fun shouldBlock(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        var h = host.lowercase()
        while (true) {
            if (domains.contains(h)) {
                blocked++
                return true
            }
            val dot = h.indexOf('.')
            if (dot < 0 || h.indexOf('.', dot + 1) < 0) return false
            h = h.substring(dot + 1)
        }
    }
}
