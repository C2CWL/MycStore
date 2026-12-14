// 清单参考 Omnify（GPL-3.0）的内置仓库列表整理。地址和指纹已逐个对照各仓库
// 官方页面或签名索引核对（2026-12-15）。仅整理事实数据，未复制 Omnify 代码。
package com.c2cwl.mycstore

internal data class RecommendedRepo(
    val name: String,
    val url: String,
    val fingerprint: String,
    val descriptionZh: String,
    val descriptionEn: String,
    val iconPath: String? = null
) {
    // Relative paths keep icon URLs inside the repository directory.
    val icon = iconPath?.let { path ->
        val repo = FdroidRepo(id = url, name = name, url = url, fingerprint = fingerprint, builtIn = false)
        RepoImage(repo, path, ImageKind.Icon)
    }
}

internal class AddedRepoUrls(repos: List<FdroidRepo>) {
    private val urls = repos.mapTo(mutableSetOf()) { fdroidRepoUrl(it.url) }

    operator fun contains(url: String): Boolean = fdroidRepoUrl(url) in urls
}

internal val recommendedRepos = listOf(
    RecommendedRepo(
        "Guardian Project official releases",
        "https://guardianproject.info/fdroid/repo",
        "B7C2EEFD8DAC7806AF67DFCD92EB18126BC08312A7F2D6F3862E46013C7A6135",
        "Guardian Project 团队签名发布的隐私工具。",
        "Privacy tools signed by Guardian Project developers.",
        "icons/guardianproject.png"
    ),
    RecommendedRepo(
        "microG Project",
        "https://microg.org/fdroid/repo",
        "9BD06727E62796C0130EB6DAB39B73157451582CBD138E86C468ACC395D14165",
        "Google Play 服务的轻量开源实现。",
        "A lightweight open source alternative to Google Play services.",
        "icons/fdroid-icon.png"
    ),
    RecommendedRepo(
        "Molly",
        "https://molly.im/fdroid/foss/fdroid/repo",
        "5198DAEF37FC23C14D5EE32305B2AF45787BD7DF2034DE33AD302BDB3446DF74",
        "注重安全的 Signal 开源分支。",
        "A security-focused fork of Signal.",
        "icons/molly-icon.png"
    ),
    RecommendedRepo(
        "NewPipe",
        "https://archive.newpipe.net/fdroid/repo",
        "E2402C78F9B97C6C89E97DB914A2751FDA1D02FE2039CC0897A462BDB57E7501",
        "轻量播放器，支持 YouTube 和 PeerTube 等平台。",
        "A lightweight player for YouTube, PeerTube and more.",
        "icons/newpipe.png"
    ),
    RecommendedRepo(
        "Collabora Office",
        "https://pkgs.collaboraoffice.com/downloads/fdroid/repo",
        "573258C84E149B5F4D9299E7434B2B69A8410372921D4AE586BA91EC767892CC",
        "基于 LibreOffice 的移动办公套件。",
        "A mobile office suite based on LibreOffice."
    ),
    RecommendedRepo(
        "KDE Android",
        "https://cdn.kde.org/android/fdroid/repo",
        "B3EBE10AFA6C5C400379B34473E843D686C61AE6AD33F423C98AF903F056523F",
        "KDE 安卓应用的每夜构建版。",
        "Nightly builds of KDE apps for Android.",
        "icons/kde.png"
    ),
    RecommendedRepo(
        "CalyxOS repository",
        "https://calyxos.gitlab.io/calyx-fdroid-repo/fdroid/repo",
        "C44D58B4547DE5096138CB0B34A1CC99DAB3B4274412ED753FCCBFC11DC1B7B6",
        "Calyx Labs 为 CalyxOS 发布的应用。",
        "Apps published by Calyx Labs for CalyxOS.",
        "icons/fdroid-icon.png"
    ),
    RecommendedRepo(
        "Fedilab",
        "https://fdroid.fedilab.app/repo",
        "11F0A69910A4280E2CD3CCC3146337D006BE539B18E1A9FEACE15FF757A94FEB",
        "支持多账号的 Mastodon 和 PeerTube 客户端。",
        "A multi-account client for Mastodon and PeerTube.",
        "fr.gouv.etalab.mastodon/en-US/icon_2Jq-Bi5vXhNbP7Gd4VO4p77Ws9PviSLtxIt4aKMrAL0=.png"
    ),
    RecommendedRepo(
        "Kali Nethunter",
        "https://store.nethunter.com/repo",
        "FE7A23DFC003A1CF2D2ADD2469B9C0C49B206BA5DC9EDD6563B3B7EB6A8F5FAB",
        "Kali NetHunter 团队精选的原版应用。",
        "Original app builds selected by Kali NetHunter.",
        "icons/nethunter-git-logo.png"
    ),
    RecommendedRepo(
        "Patched Apps",
        "https://thecapslock.gitlab.io/fdroid-patched-apps/fdroid/repo",
        "313D9E6E789FF4E8E2D687AAE31EEF576050003ED67963301821AC6D3763E3AC",
        "为改善兼容性或隐私保护而修改的应用。",
        "Apps patched for compatibility or privacy."
    ),
    RecommendedRepo(
        "Bitwarden",
        "https://mobileapp.bitwarden.com/fdroid/repo",
        "BC54EA6FD1CD5175BCCCC47C561C5726E1C3ED7E686B6DB4B18BAC843A3EFE6C",
        "Bitwarden 密码管理器。",
        "The Bitwarden password manager.",
        "icons/icon.png"
    ),
    RecommendedRepo(
        "Briar",
        "https://briarproject.org/fdroid/repo",
        "1FB874BEE7276D28ECB2C9B06E8A122EC4BCB4008161436CE474C257CBF49BD6",
        "无需中心服务器，离线也能传递消息。",
        "Decentralized messaging that also works offline.",
        "icons/briar-icon.png"
    ),
    RecommendedRepo(
        "Wind Project",
        "https://guardianproject-wind.s3.amazonaws.com/fdroid/repo",
        "182CF464D219D340DA443C62155198E399FEC1BC4379309B775DD9FC97ED97E1",
        "可离线使用或无需服务器的应用合集。",
        "Apps that work offline or without a server."
    ),
    RecommendedRepo(
        "Threema Libre",
        "https://releases.threema.ch/fdroid/repo",
        "5734E753899B25775D90FE85362A49866E05AC4F83C05BEF5A92880D2910639E",
        "开源聊天客户端，需 Threema 商店许可。",
        "Open source messaging. Requires a Threema Shop license.",
        "icons/repo-icon.png"
    ),
    RecommendedRepo(
        "Session",
        "https://fdroid.getsession.org/fdroid/repo",
        "DB0E5297EB65CC22D6BD93C869943BDCFCB6A07DC69A48A0DD8C7BA698EC04E6",
        "注重隐私保护的开源即时通讯应用。",
        "An open source messenger focused on privacy.",
        "icons/icon.png"
    ),
    RecommendedRepo(
        "TwinHelix",
        "https://fdroid.twinhelix.com/fdroid/repo",
        "7B03B0232209B21B10A30A63897D3C6BCA4F58FE29BC3477E8E3D8CF8E304028",
        "提供 Signal 的开源分支 Signal-FOSS。",
        "Home of Signal-FOSS, an open source fork of Signal."
    ),
    RecommendedRepo(
        "PeterCxy's F-Droid",
        "https://fdroid.typeblog.net",
        "1A7E446C491C80BC2F83844A26387887990F97F2F379AE7B109679FEAE3DBC8C",
        "PeterCxy 维护的个人应用仓库。",
        "Apps maintained by PeterCxy.",
        "icons/fdroid-icon.png"
    ),
    RecommendedRepo(
        "SpiritCroc.de",
        "https://s2.spiritcroc.de/fdroid/repo",
        "6612ADE7E93174A589CF5BA26ED3AB28231A789640546C8F30375EF045BC9242",
        "SpiritCroc 的应用和修改版，部分含专有库。",
        "Apps and forks by SpiritCroc, some with proprietary libraries.",
        "chat.schildi.android/en-US/icon_F6cFvN-V4ZlfBHqQDDJ2ZTkxx24CwjkAN5gHZDFr_e8=.png"
    ),
    RecommendedRepo(
        "SpiritCroc.de test builds",
        "https://s2.spiritcroc.de/testing/fdroid/repo",
        "52D03F2FAB785573BB295C7AB270695E3A1BDD2ADC6A6DE8713250B33F231225",
        "SpiritCroc 应用的测试版本。",
        "Test versions of SpiritCroc apps.",
        "chat.schildi.next/en-US/icon_F6cFvN-V4ZlfBHqQDDJ2ZTkxx24CwjkAN5gHZDFr_e8=.png"
    ),
    RecommendedRepo(
        "Cryptomator",
        "https://static.cryptomator.org/android/fdroid/repo",
        "F7C3EC3B0D588D3CB52983E9EB1A7421C93D4339A286398E71D7B651E8D8ECDD",
        "用于加密云端文件的安卓客户端。",
        "An Android app for encrypting files in cloud storage.",
        "org.cryptomator/en-US/icon_7xJFlQlRtgL84gUfd2p_havFrUXO36Gb7Y00E21HhaA=.png"
    ),
    RecommendedRepo(
        "KDE Stables",
        "https://cdn.kde.org/android/stable-releases/fdroid/repo",
        "13784BA6C80FF4E2181E55C56F961EED5844CEA16870D3B38D58780B85E1158F",
        "KDE 安卓应用的稳定版。",
        "Stable releases of KDE apps for Android.",
        "icons/kde.png"
    ),
    RecommendedRepo(
        "Zimbelstern's F-Droid repository",
        "https://zimbelstern.eu/fdroid/repo",
        "285158DECEF37CB8DE7C5AF14818ACBF4A9B1FBE63116758EFC267F971CA23AA",
        "由 zimbelstern.eu 发布的应用。",
        "Apps published by zimbelstern.eu.",
        "icons/icon.png"
    ),
    RecommendedRepo(
        "SimpleX Chat",
        "https://app.simplex.chat/fdroid/repo",
        "9F358FF284D1F71656A2BFAF0E005DEAE6AA14143720E089F11FF2DDCFEB01BA",
        "SimpleX Chat 即时通讯客户端。",
        "The SimpleX Chat messaging app.",
        "icons/1.png"
    ),
    RecommendedRepo(
        "Monerujo Wallet",
        "https://f-droid.monerujo.io/fdroid/repo",
        "A82C68E14AF0AA6A2EC20E6B272EFF25E5A038F3F65884316E0F5E0D91E7B713",
        "安卓端门罗币钱包。",
        "A Monero wallet for Android.",
        "icons/fdroid-icon.png"
    ),
    RecommendedRepo(
        "Cake Labs",
        "https://fdroid.cakelabs.com/fdroid/repo",
        "EA44EFAEE0B641EE7A032D397D5D976F9C4E5E1ED26E11C75702D064E55F8755",
        "提供 Cake Wallet 和 Monero.com 钱包。",
        "Cake Wallet and Monero.com releases.",
        "com.cakewallet.cake_wallet/en-US/icon_bE9jI564FlPPouyY_mULU-3YXWTUqi1SqxxXjbBRCsE=.png"
    ),
    RecommendedRepo(
        "FUTO",
        "https://app.futo.org/fdroid/repo",
        "39D47869D29CBFCE4691D9F7E6946A7B6D7E6FF4883497E6E675744ECDFA6D6D",
        "FUTO 团队发布的安卓应用。",
        "Android apps published by FUTO.",
        "icons/FUTO.png"
    ),
    RecommendedRepo(
        "MM20 Apps",
        "https://fdroid.mm20.de/repo",
        "156FBAB952F6996415F198F3F29628D24B30E725B0F07A2B49C3A9B5161EEE1A",
        "由 MM20 开发和发布的应用。",
        "Apps developed and released by MM20.",
        "icons/icon.png"
    ),
    RecommendedRepo(
        "Breezy Weather",
        "https://breezy-weather.github.io/fdroid-repo/fdroid/repo",
        "3480A7BB2A296D8F98CB90D2309199B5B9519C1B31978DBCD877ADB102AF35EE",
        "Breezy Weather 天气预报应用。",
        "The Breezy Weather forecast app.",
        "org.breezyweather/en-US/icon_9s6OWodFUYb8-7w_fcaXpGLD1cw1YKEVneV4H1xpToI=.png"
    ),
    RecommendedRepo(
        "Keyguard Project",
        "https://gh.artemchep.com/keyguard-repo-fdroid/repo",
        "03941CE79B081666609C8A48AB6E46774263F6FC0BBF1FA046CCFFC60EA643BC",
        "Keyguard 在 GitHub 发布的安装包镜像。",
        "A mirror of Keyguard releases from GitHub.",
        "icons/icon.png"
    ),
    RecommendedRepo(
        "Fcitx5 for Android F-Droid Repo",
        "https://f5a.torus.icu/fdroid/repo",
        "5D87CE1FAD3772425C2A7ED987A57595A20B07543B9595A7FD2CED25DFF3CF12",
        "小企鹅输入法安卓版的扩展插件。",
        "Extra plugins for Fcitx5 on Android."
    ),
    RecommendedRepo(
        "PurpleI2P F-Droid repository",
        "https://fdroid.i2pd.xyz/fdroid/repo",
        "2B9564B0895EEAC039E854C6B065291B01E6A9CA02939CEDD0D35CF44BEE78E0",
        "PurpleI2P 团队开发和维护的应用。",
        "Apps developed and maintained by PurpleI2P.",
        "icons/purplei2p.png"
    ),
    RecommendedRepo(
        "IronFox",
        "https://fdroid.ironfoxoss.org/fdroid/repo",
        "C5E291B5A571F9C8CD9A9799C2C94E02EC9703948893F2CA756D67B94204F904",
        "基于 Firefox、注重隐私的安卓浏览器。",
        "A privacy-focused Android browser based on Firefox.",
        "icons/ironfox.png"
    ),
    RecommendedRepo(
        "Brave Browser",
        "https://brave-browser-apk-release.s3.brave.com/fdroid/repo",
        "3C60DE135AA19EC949E998469C908F7171885C1E2805F39EB403DDB0F37B4BD2",
        "Brave 浏览器稳定版。",
        "Stable releases of Brave for Android.",
        "icons/icon.png"
    ),
    RecommendedRepo(
        "Brave Browser Beta",
        "https://brave-browser-apk-beta.s3.brave.com/fdroid/repo",
        "C4675F87E60D58CECBECD884E43C4A089F2A3FDF58CAF823609B809AC1F90FAE",
        "Brave 浏览器测试版。",
        "Beta releases of Brave for Android.",
        "icons/icon.png"
    ),
    RecommendedRepo(
        "Brave Browser Nightly",
        "https://brave-browser-apk-nightly.s3.brave.com/fdroid/repo",
        "1735E2323FDE104A74F16D31C062DF75C30E79A706292FABEA1F94E6AF06EE62",
        "Brave 浏览器每夜构建版。",
        "Nightly builds of Brave for Android.",
        "icons/icon.png"
    ),
    RecommendedRepo(
        "F-Droid Archive",
        "https://f-droid.org/archive",
        "43238D512C1E5EB2D6569F4A3AFBF5523418B82E0A3ED1552770ABB9A9C9CCAB",
        "F-Droid 旧版存档，可能含已知漏洞。",
        "Older F-Droid releases that may have known vulnerabilities."
    ),
    RecommendedRepo(
        "Guardian Project Archive",
        "https://guardianproject.info/fdroid/archive",
        "B7C2EEFD8DAC7806AF67DFCD92EB18126BC08312A7F2D6F3862E46013C7A6135",
        "Guardian Project 旧版存档，可能含已知漏洞。",
        "Older Guardian Project releases that may have known vulnerabilities.",
        "icons/guardianproject.png"
    ),
)
