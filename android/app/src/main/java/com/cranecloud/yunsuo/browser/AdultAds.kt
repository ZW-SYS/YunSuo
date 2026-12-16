package com.cranecloud.yunsuo.browser

/**
 * 内置规则组「成人网站弹窗广告」：成人站常用的广告联盟 / 弹窗（popunder）/ 推送 / 跳转网络。
 * 作为一组域名并入 AdBlock；同时下发给页面脚本，用来拦截 window.open、广告链接和透明遮罩。
 */
object AdultAds {
    val DOMAINS: List<String> = listOf(
        // ExoClick
        "exoclick.com", "exosrv.com", "exdynsrv.com", "realsrv.com", "magsrv.com", "pemsrv.com", "notifysrv.com",
        "exoticads.com", "exe.bid",
        // JuicyAds
        "juicyads.com", "juicyads.me", "jads.co",
        // TrafficJunky / TrafficFactory
        "trafficjunky.com", "trafficjunky.net", "trafficfactory.biz", "contentabc.com",
        // TrafficStars
        "trafficstars.com", "tsyndicate.com", "adtng.com",
        // Adsterra
        "adsterra.com", "adsterratech.com", "highperformanceformat.com", "highcpmgate.com", "toprevenuegate.com",
        "profitablecpmgate.com", "profitablegatecpm.com", "effectiveratecpm.com",
        // PopAds / PopCash / PopMyAds
        "popads.net", "popcash.net", "popmyads.com", "popunder.net", "poptm.com",
        // PropellerAds / Monetag
        "propellerads.com", "propellerclick.com", "onclickads.net", "onclkads.com", "onclickmax.com", "monetag.com",
        "whoopblew.com", "ptugnins.net", "hoglinsu.com",
        // HilltopAds / Clickadu / Clickadilla
        "hilltopads.net", "hilltopads.com", "clickadu.com", "clickadu.net", "clickadilla.com", "clickaine.com",
        // Adcash / AdMaven
        "adcash.com", "admaven.com", "ad-maven.com", "admvn.com",
        // 其他成人广告 / 推广网络
        "ero-advertising.com", "eroadvertising.com", "plugrush.com", "adxpansion.com", "trafficshop.com",
        "twinrdsrv.com", "twinrdengine.com", "adspyglass.com", "crakrevenue.com", "crakmedia.com",
        "trafficforce.com", "adultforce.com", "adnium.com", "kadam.net", "zeropark.com", "galaksion.com",
        "evadav.com", "richpush.co", "pushground.com", "push-sdk.com", "yllix.com", "ylx-1.com", "ylx-2.com",
        "ylx-3.com", "ylx-4.com", "bngprm.com", "bngpt.com", "awempire.com", "awejmp.com", "a-ads.com",
        "adxxx.com", "trafficbass.com", "lospollos.com", "datingpartner.com", "adsession.com", "dao.ad",
        "mobidea.com", "adbooth.com", "admeking.com", "smartpop.net", "popupads.ir", "rtmark.net",
        "go.mobisla.com", "displayvertising.com", "pushame.com", "adskeeper.com", "admeridianads.com",
    )
}
