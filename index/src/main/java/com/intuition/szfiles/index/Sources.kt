package com.intuition.szfiles.index

/**
 * Where apps put the files people receive or download (spec § Home 1), checked against current app versions
 * (2025–2026; sources in docs/INDEX.md). Paths are relative to a volume root (`/storage/emulated/0`) and compared
 * case-insensitively. A file belongs to the Unified Download if it is under one of these folders (minus
 * [Source.excludes]) or anywhere under `Download/`; its source app comes from the folder, else from MediaStore's
 * OWNER_PACKAGE_NAME.
 */
internal class Source(
    /** Stable id stored in the index ("wechat"). */
    val id: String,
    /** What people see ("WeChat"). */
    val label: String,
    /** Package names, main one first. */
    val packages: List<String>,
    val folders: List<String> = emptyList(),
    /** Path segments that are never downloads (sent copies, private, statuses...). */
    val excludes: Set<String> = emptySet(),
    /** Words in a query that mean this app (lower-case; Chinese and French too). */
    val words: List<String> = emptyList(),
    val browser: Boolean = false,
)

internal object Sources {
    /** Files under Download/ whose app is unknown. */
    const val GENERIC = "download"

    val all: List<Source> = listOf(
        Source("wechat", "WeChat", listOf("com.tencent.mm"),
            listOf("Download/WeiXin", "Pictures/WeiXin", "Movies/WeiXin", "tencent/MicroMsg/Download",
                "tencent/MicroMsg/WeiXin", "Android/data/com.tencent.mm/MicroMsg/Download"),
            words = listOf("wechat", "weixin", "微信", "微訊")),
        Source("whatsapp", "WhatsApp", listOf("com.whatsapp", "com.whatsapp.w4b"),
            listOf("WhatsApp Documents", "WhatsApp Images", "WhatsApp Video", "WhatsApp Audio").flatMap {
                listOf("Android/media/com.whatsapp/WhatsApp/Media/$it", "WhatsApp/Media/$it")
            } + listOf("Documents", "Images", "Video", "Audio").map {
                "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business $it"
            },
            excludes = setOf("sent", "private", ".statuses"),
            words = listOf("whatsapp")),
        Source("telegram", "Telegram",
            listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram"),
            listOf("Download/Telegram", "Pictures/Telegram", "Movies/Telegram", "Music/Telegram",
                "Android/media/org.telegram.messenger/Telegram", "Android/media/org.telegram.messenger.web/Telegram",
                "Telegram"),
            words = listOf("telegram", "电报", "飞机")),
        Source("signal", "Signal", listOf("org.thoughtcrime.securesms"),
            listOf("Download/Signal", "Pictures/Signal", "Movies/Signal", "Music/Signal", "Documents/Signal"),
            words = listOf("signal")),
        Source("qq", "QQ", listOf("com.tencent.mobileqq", "com.tencent.tim"),
            listOf("Download/QQ", "Tencent/QQfile_recv", "Tencent/TIMfile_recv", "Pictures/QQ",
                "Android/data/com.tencent.mobileqq/Tencent/QQfile_recv"),
            words = listOf("qq", "tim")),
        Source("dingtalk", "DingTalk", listOf("com.alibaba.android.rimet"),
            listOf("Download/DingTalk", "DingTalk"), words = listOf("dingtalk", "钉钉", "釘釘")),
        Source("feishu", "Feishu", listOf("com.ss.android.lark"), listOf("Download/Feishu"),
            words = listOf("feishu", "飞书", "飛書")),
        Source("lark", "Lark", listOf("com.larksuite.suite"), listOf("Download/Lark"), words = listOf("lark")),
        Source("friends", "Shenzhen Friends", listOf("com.intuition.szfiles"), listOf("Download/Shenzhen Friends"),
            words = listOf("friends", "shenzhen friends", "sz friends", "好友", "amis")),
        Source("bluetooth", "Bluetooth", listOf("com.android.bluetooth", "com.google.android.bluetooth"),
            listOf("Download/Bluetooth", "bluetooth"), words = listOf("bluetooth", "蓝牙", "藍牙")),
        Source("quickshare", "Quick Share", listOf("com.google.android.gms", "com.samsung.android.app.sharelive"),
            listOf("Download/Quick Share", "Download/Nearby Share"),
            words = listOf("quick share", "quickshare", "nearby share", "nearby", "快速分享")),
        Source("mishare", "Xiaomi Share", listOf("com.miui.mishare.connectivity", "com.xiaomi.midrop"),
            listOf("Download/MiShare", "MIUI/ShareMe", "ShareMe"),
            words = listOf("xiaomi share", "mishare", "shareme", "小米互传", "互传")),
        Source("localsend", "LocalSend", listOf("org.localsend.localsend_app"), listOf("Download/LocalSend"),
            words = listOf("localsend")),
        Source("quark", "Quark", listOf("com.quark.browser"), listOf("Quark/Download", "Download/Quark"),
            words = listOf("quark", "夸克"), browser = true),
        Source("uc", "UC Browser", listOf("com.UCMobile", "com.UCMobile.intl"), listOf("UCDownloads", "Download/UCDownloads"),
            words = listOf("uc", "uc browser", "uc浏览器"), browser = true),
        Source("chrome", "Chrome", listOf("com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary"),
            words = listOf("chrome", "谷歌浏览器"), browser = true),
        Source("firefox", "Firefox", listOf("org.mozilla.firefox", "org.mozilla.fenix", "org.mozilla.firefox_beta", "org.mozilla.focus"),
            words = listOf("firefox", "火狐"), browser = true),
        Source("edge", "Edge", listOf("com.microsoft.emmx"), words = listOf("edge"), browser = true),
        Source("samsung", "Samsung Internet", listOf("com.sec.android.app.sbrowser"),
            words = listOf("samsung internet"), browser = true),
        Source("opera", "Opera", listOf("com.opera.browser", "com.opera.mini.native", "com.opera.gx"),
            words = listOf("opera"), browser = true),
        Source("brave", "Brave", listOf("com.brave.browser"), words = listOf("brave"), browser = true),
        Source("via", "Via", listOf("mark.via.gp", "mark.via"), words = listOf("via browser"), browser = true),
        Source("mibrowser", "Mi Browser", listOf("com.mi.globalbrowser", "com.android.browser"),
            words = listOf("mi browser", "小米浏览器"), browser = true),
        Source("gmail", "Gmail", listOf("com.google.android.gm"), words = listOf("gmail")),
        Source("outlook", "Outlook", listOf("com.microsoft.office.outlook"), words = listOf("outlook")),
        Source("discord", "Discord", listOf("com.discord"), words = listOf("discord")),
        Source("baidu", "Baidu Netdisk", listOf("com.baidu.netdisk"), listOf("BaiduNetdisk"),
            words = listOf("baidu", "百度网盘", "百度")),
        Source("thunder", "Thunder", listOf("com.xunlei.downloadprovider"), listOf("ThunderDownload", "Download/Thunder"),
            words = listOf("thunder", "xunlei", "迅雷")),
        Source(GENERIC, "Download", listOf("com.android.providers.downloads")),
    )

    val byId: Map<String, Source> = all.associateBy { it.id }
    private val byPackage: Map<String, Source> = all.flatMap { s -> s.packages.map { it to s } }.toMap()

    /** Known folders, longest first, lower-case with a trailing slash. */
    private val folderTable: List<Pair<String, Source>> =
        all.flatMap { s -> s.folders.map { it.lowercase() + "/" to s } }.sortedByDescending { it.first.length }

    private val screenshots = listOf("pictures/screenshots/", "dcim/screenshots/", "screenshots/")

    /** The source a package stands for, in filters and badges (any SZ app stands for Shenzhen Friends there). */
    fun bySourcePackage(pkg: String?): Source? = when {
        pkg == null -> null
        pkg.startsWith("com.intuition.") -> byId["friends"]
        else -> byPackage[pkg]
    }

    /**
     * The source a file's MediaStore owner says. Files our own apps write (SZ Files saving or copying, Friends
     * publishing) say nothing: Friends' files are known by path ([FriendsReceived]), the rest keep no source.
     */
    private fun byOwner(owner: String?): Source? =
        if (owner == null || owner.startsWith("com.intuition.")) null else byPackage[owner]

    /** The result of [classify]: source id (null = none known) and whether the file is a download. */
    data class Verdict(val source: String?, val download: Boolean)

    /**
     * Classifies a file by [rel] (path relative to its volume root, no leading slash) and MediaStore's [owner]
     * package (null when unknown); [received]: Shenzhen Friends received this file. Folders and hidden files are
     * never downloads.
     */
    fun classify(rel: String, owner: String?, isDir: Boolean, hidden: Boolean, received: Boolean = false): Verdict {
        val lower = rel.lowercase()
        if (received && !isDir && !hidden) return Verdict("friends", true)
        val ownerSource = byOwner(owner)
        if (isDir || hidden || screenshots.any { lower.startsWith(it) }) return Verdict(ownerSource?.id, false)
        for ((prefix, s) in folderTable) {
            if (!lower.startsWith(prefix)) continue
            val inside = lower.substring(prefix.length).split('/')
            val excluded = inside.dropLast(1).any { it in s.excludes }
            return Verdict(s.id, !excluded)
        }
        if (lower.startsWith("download/") || lower.startsWith("downloads/")) {
            return Verdict(ownerSource?.id ?: GENERIC, true)
        }
        return Verdict(ownerSource?.id, false)
    }

    /** The package to show for a source (its main package, or the owner when it is one of the source's). */
    fun packageFor(sourceId: String?, owner: String?): String? {
        val s = sourceId?.let(byId::get) ?: return owner
        if (s.id == GENERIC) return null
        return if (owner != null && owner in s.packages) owner else s.packages.first()
    }
}
