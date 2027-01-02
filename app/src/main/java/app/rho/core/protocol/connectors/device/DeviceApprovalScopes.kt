package app.rho.core.protocol.connectors.device

enum class DeviceApprovalCategory(val label: String, val description: String) {
    WRITE(
        label = "常规写入",
        description = "创建或修改本机闹钟、提醒、日程及剪贴板内容",
    ),
    OPEN(
        label = "跨应用跳转",
        description = "唤起其他应用、网页、地图、拨号盘、短信草稿、分享或系统设置",
    ),
    DESTRUCTIVE(
        label = "高危 / 破坏性操作",
        description = "删除或取消已有数据，部分操作不可撤销，请谨慎开启默认允许",
    ),
}

data class DeviceApprovalScopeDef(
    val id: String,
    val label: String,
    val description: String,
    val category: DeviceApprovalCategory,
    val isHighRisk: Boolean = false,
)

/**
 * Single source of truth for all foreground device action approval scopes that users can
 * configure as "default allow" in Settings -> 权限与弹窗.
 */
object DeviceApprovalScopes {
    const val ALARM_SET = "alarm.set"
    const val ALARM_TIMER = "alarm.timer"
    const val REMIND_ADD = "remind.add"
    const val CALENDAR_ADD = "calendar.add"
    const val CALENDAR_UPDATE = "calendar.update"
    const val CLIPBOARD_WRITE = "clipboard.write"

    const val OPEN_APP = "open.app"
    const val OPEN_URI = "open.uri"
    const val OPEN_MAP = "open.map"
    const val OPEN_DIAL = "open.dial"
    const val OPEN_SMS = "open.sms"
    const val OPEN_SHARE = "open.share"
    const val OPEN_SETTINGS = "open.settings"

    const val REMIND_CANCEL = "remind.cancel"
    const val CALENDAR_DELETE = "calendar.delete"

    val ALL: List<DeviceApprovalScopeDef> = listOf(
        DeviceApprovalScopeDef(
            id = ALARM_SET,
            label = "设置闹钟",
            description = "在系统时钟中创建闹钟",
            category = DeviceApprovalCategory.WRITE,
        ),
        DeviceApprovalScopeDef(
            id = ALARM_TIMER,
            label = "设置倒计时",
            description = "在系统时钟中创建倒计时",
            category = DeviceApprovalCategory.WRITE,
        ),
        DeviceApprovalScopeDef(
            id = REMIND_ADD,
            label = "创建定时提醒",
            description = "安排本地定时通知提醒",
            category = DeviceApprovalCategory.WRITE,
        ),
        DeviceApprovalScopeDef(
            id = CALENDAR_ADD,
            label = "创建日历日程",
            description = "向系统日历新建或批量写入日程",
            category = DeviceApprovalCategory.WRITE,
        ),
        DeviceApprovalScopeDef(
            id = CALENDAR_UPDATE,
            label = "修改日历日程",
            description = "更新已有的系统日历日程",
            category = DeviceApprovalCategory.WRITE,
        ),
        DeviceApprovalScopeDef(
            id = CLIPBOARD_WRITE,
            label = "写入剪贴板",
            description = "覆盖当前系统剪贴板文本",
            category = DeviceApprovalCategory.WRITE,
        ),
        DeviceApprovalScopeDef(
            id = OPEN_APP,
            label = "打开应用",
            description = "跳转到其他已安装应用",
            category = DeviceApprovalCategory.OPEN,
        ),
        DeviceApprovalScopeDef(
            id = OPEN_URI,
            label = "打开链接 / 深链",
            description = "打开外部网页或应用内深链",
            category = DeviceApprovalCategory.OPEN,
            isHighRisk = true,
        ),
        DeviceApprovalScopeDef(
            id = OPEN_MAP,
            label = "打开地图",
            description = "唤起地图应用并搜索或定位",
            category = DeviceApprovalCategory.OPEN,
        ),
        DeviceApprovalScopeDef(
            id = OPEN_DIAL,
            label = "打开拨号盘",
            description = "预填号码到拨号盘（不会直接拨出）",
            category = DeviceApprovalCategory.OPEN,
        ),
        DeviceApprovalScopeDef(
            id = OPEN_SMS,
            label = "打开短信草稿",
            description = "打开短信编辑页（不会自动发送）",
            category = DeviceApprovalCategory.OPEN,
        ),
        DeviceApprovalScopeDef(
            id = OPEN_SHARE,
            label = "打开系统分享",
            description = "唤起系统分享面板发送文本",
            category = DeviceApprovalCategory.OPEN,
        ),
        DeviceApprovalScopeDef(
            id = OPEN_SETTINGS,
            label = "打开系统设置",
            description = "跳转到系统设置页面",
            category = DeviceApprovalCategory.OPEN,
        ),
        DeviceApprovalScopeDef(
            id = REMIND_CANCEL,
            label = "取消定时提醒",
            description = "取消并删除已安排的本地定时通知",
            category = DeviceApprovalCategory.DESTRUCTIVE,
            isHighRisk = true,
        ),
        DeviceApprovalScopeDef(
            id = CALENDAR_DELETE,
            label = "删除日历日程",
            description = "从系统日历中永久删除日程，不可撤销",
            category = DeviceApprovalCategory.DESTRUCTIVE,
            isHighRisk = true,
        ),
    )

    private val byId: Map<String, DeviceApprovalScopeDef> = ALL.associateBy { it.id }

    fun find(id: String?): DeviceApprovalScopeDef? = id?.let(byId::get)
}
