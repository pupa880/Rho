package app.rho.core.protocol.connectors.bili

data class BiliDialCode(
    val id: Int,
    val name: String,
    val countryId: Int,
)

/**
 * Common Bilibili SMS dial prefixes (sourced from passport.bilibili.com/web/generic/country/list,
 * matching PiliPlus's dial_prefix ordering with China & popular regions first).
 */
object BiliDialCodes {
    val ALL: List<BiliDialCode> = listOf(
        BiliDialCode(1, "中国大陆", 86),
        BiliDialCode(5, "中国香港特别行政区", 852),
        BiliDialCode(2, "中国澳门特别行政区", 853),
        BiliDialCode(3, "中国台湾", 886),
        BiliDialCode(4, "美国", 1),
        BiliDialCode(9, "加拿大", 1),
        BiliDialCode(10, "日本", 81),
        BiliDialCode(12, "韩国", 82),
        BiliDialCode(11, "新加坡", 65),
        BiliDialCode(13, "马来西亚", 60),
        BiliDialCode(7, "澳大利亚", 61),
        BiliDialCode(19, "新西兰", 64),
        BiliDialCode(14, "英国", 44),
        BiliDialCode(16, "德国", 49),
        BiliDialCode(8, "法国", 33),
        BiliDialCode(15, "意大利", 39),
        BiliDialCode(6, "比利时", 32),
        BiliDialCode(18, "俄罗斯", 7),
        BiliDialCode(198, "西班牙", 34),
        BiliDialCode(152, "葡萄牙", 351),
        BiliDialCode(156, "瑞士", 41),
        BiliDialCode(155, "瑞典", 46),
        BiliDialCode(149, "挪威", 47),
        BiliDialCode(178, "泰国", 66),
        BiliDialCode(212, "越南", 84),
        BiliDialCode(210, "印尼", 62),
        BiliDialCode(209, "印度", 91),
    )

    val DEFAULT: BiliDialCode = ALL.first()
}
