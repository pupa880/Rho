package app.rho.core.protocol.connectors.bili

import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.cliPermissionTag

/**
 * Progressive-disclosure help text, usage strings, and accurate `--json` schemas for `bili`.
 * Kept separate from [BiliConnector] to keep command routing concise.
 */
internal object BiliCliHelp {
    const val USAGE_SEARCH = "bili search \"<query>\" [--type video|user] [--page 1] [--limit 8] [--sort default|pubdate|click|dm] [--json]"
    const val USAGE_RECOMMEND = "bili recommend [--page 1] [--limit 10] [--json]"
    const val USAGE_POPULAR = "bili popular [--page 1] [--limit 10] [--json]"
    const val USAGE_VIDEO_INFO = "bili video info <BV|av|url> [--json]"
    const val USAGE_VIDEO_RELATED = "bili video related <BV|av|url> [--limit 8] [--json]"
    const val USAGE_VIDEO_SUBTITLE = "bili video subtitle <BV|av|url> [--part 1] [--lang zh-CN] [--offset 0] [--limit 4000] [--timestamps] [--json]"
    const val USAGE_VIDEO_COMMENTS = "bili video comments <BV|av|url> [--sort hot|new] [--page 1] [--limit 10] [--full] [--json]"
    const val USAGE_VIDEO_DANMAKU = "bili video danmaku <BV|av|url> [--part 1] [--limit 80] [--json]"
    const val USAGE_USER_INFO = "bili user info <UID|space_url> [--json]"
    const val USAGE_USER_VIDEOS = "bili user videos <UID|space_url> [--keyword <query>] [--page 1] [--limit 8] [--sort pubdate|click|stow] [--json]"
    const val USAGE_USER_SEARCH = "bili user search <UID|space_url> \"<query>\" [--page 1] [--limit 8] [--sort pubdate|click|stow] [--json]"
    const val USAGE_USER_DYNAMICS = "bili user dynamics <UID|space_url> [--offset <cursor>] [--limit 10] [--since YYYY-MM-DD] [--until YYYY-MM-DD] [--keyword <q>] [--type word|draw|av|forward|article] [--max-pages 5] [--json]"
    const val USAGE_DYNAMIC_DETAIL = "bili dynamic detail <dynamic_id|url> [--json]"
    const val USAGE_DYNAMIC_COMMENTS = "bili dynamic comments <dynamic_id|url> [--sort hot|new] [--page 1] [--limit 10] [--full] [--json]"
    const val USAGE_ME_INFO = "bili me info [--json]"
    const val USAGE_ME_TIMELINE = "bili me timeline [--type all|video|pgc|article|word|draw|forward] [--offset <cursor>] [--limit 10] [--since YYYY-MM-DD] [--until YYYY-MM-DD] [--keyword <q>] [--max-pages 5] [--json]"
    const val USAGE_ME_HISTORY = "bili me history [--limit 10] [--json]"
    const val USAGE_ME_FAVORITES = "bili me favorites [folder_id] [--page 1] [--limit 10] [--json]"

    private const val VIDEO_ITEM_SCHEMA = "{bvid, title, author, mid, duration, play, danmaku, pubdate, description}"
    private const val COMMENT_ITEM_SCHEMA = "{rpid, author, mid, message, like, replyCount, ctime, topReplies, isTruncated}"
    private const val NO_CACHE_LINE = "  --no-cache         Bypass saved results"

    const val HELP_SEARCH = """Usage: $USAGE_SEARCH
Flags:
  --type, -t    video (default) | user
  --page, -p    Page number (1-50, default 1)
  --limit, -n   Results per page (1-20, default 8)
  --sort, -s    Video sort: default | pubdate | click | dm
  --json        Return {query, page, totalResults, items: [$VIDEO_ITEM_SCHEMA | {mid, uname, sign, fans, videos, level}]}
$NO_CACHE_LINE"""

    const val HELP_RECOMMEND = """Usage: $USAGE_RECOMMEND
Flags:
  --page, -p    Page number (1-20, default 1)
  --limit, -n   Items per page (1-20, default 10)
  --json        Return [$VIDEO_ITEM_SCHEMA]"""

    const val HELP_POPULAR = """Usage: $USAGE_POPULAR
Flags:
  --page, -p    Page number (1-20, default 1)
  --limit, -n   Items per page (1-20, default 10)
  --json        Return [$VIDEO_ITEM_SCHEMA]
$NO_CACHE_LINE"""

    const val HELP_VIDEO_INFO = """Usage: $USAGE_VIDEO_INFO
Accepts BV ID, av ID, bilibili.com/video/... URLs, and b23.tv short URLs.
Flags:
  --json        Return {bvid, aid, title, ownerName, ownerMid, tname, pubdate, durationSec, cover, desc, view, like, coin, favorite, danmaku, reply, share, isUpowerExclusive, pages: [{page, cid, partTitle, durationSec}]}
$NO_CACHE_LINE"""

    const val HELP_VIDEO_RELATED = """Usage: $USAGE_VIDEO_RELATED
Flags:
  --limit, -n   Items (1-20, default 8)
  --json        Return [$VIDEO_ITEM_SCHEMA]
$NO_CACHE_LINE"""

    const val HELP_VIDEO_SUBTITLE = """Usage: $USAGE_VIDEO_SUBTITLE
Accepts BV ID, av ID, bilibili.com/video/... URLs, and b23.tv short URLs.
Flags:
  --part, -p         Part number (1-999, default 1)
  --lang, -l         Language code (e.g. zh-CN / ai-zh / en-US)
  --offset, -o       Start character offset (default 0)
  --limit, -n        Max characters per call (100-20000, default 4000)
  --timestamps, --ts Include timestamps in text output
  --json             Return {bvid, title, part, partTitle, lang, langDoc, availableLangs, offset, nextOffset, totalChars, hasMore, lines: [{sec, text}]}
$NO_CACHE_LINE"""

    const val HELP_VIDEO_COMMENTS = """Usage: $USAGE_VIDEO_COMMENTS
Flags:
  --sort, -s    hot (default) | new
  --page, -p    Page number (1-50, default 1)
  --limit, -n   Items per page (1-20, default 10)
  --full        Return untruncated comment text
  --json        Return {bvid, title, page, totalCount, sort, items: [$COMMENT_ITEM_SCHEMA]}
$NO_CACHE_LINE"""

    const val HELP_VIDEO_DANMAKU = """Usage: $USAGE_VIDEO_DANMAKU
Flags:
  --part, -p    Part number (1-999, default 1)
  --limit, -n   Items (1-300, default 80)
  --json        Return {bvid, title, part, totalCount, items: [{sec, text}]}
$NO_CACHE_LINE"""

    const val HELP_USER_INFO = """Usage: $USAGE_USER_INFO
Flags:
  --json        Return {mid, name, sign, level, follower, following, archiveCount, officialTitle}
$NO_CACHE_LINE"""

    const val HELP_USER_VIDEOS = """Usage: $USAGE_USER_VIDEOS
Flags:
  --keyword, -k Filter creator videos by keyword
  --page, -p    Page number (1-50, default 1)
  --limit, -n   Items per page (1-20, default 8)
  --sort, -s    pubdate (default) | click | stow
  --json        Return {mid, page, totalCount, keyword, items: [{bvid, title, length, play, comment, created}]}
$NO_CACHE_LINE"""

    const val HELP_USER_SEARCH = """Usage: $USAGE_USER_SEARCH
Flags:
  --page, -p    Page number (1-50, default 1)
  --limit, -n   Items per page (1-20, default 8)
  --sort, -s    pubdate (default) | click | stow
  --json        Return {mid, page, totalCount, keyword, items: [{bvid, title, length, play, comment, created}]}
$NO_CACHE_LINE"""

    const val HELP_USER_DYNAMICS = """Usage: $USAGE_USER_DYNAMICS
Flags:
  --offset, -o    Pagination cursor returned by previous call
  --limit, -n     Max matched items to return (1-20, default 10)
  --since         Include items on/after date (YYYY-MM-DD)
  --until         Include items on/before date (YYYY-MM-DD)
  --keyword, -k   Client-side keyword filter across text/title/origin
  --type, -t      word | draw | av | forward | article
  --max-pages     Scan budget in pages (1-10; default 1 unfiltered, 5 filtered)
  --json          Return {mid, offset, hasMore, pagesScanned, scannedCount, hitScanLimit, items: [{id, type, typeLabel, authorName, authorMid, pubTime, title, text, images, videoBvid, videoTitle, articleTitle, articleUrl, forwardCount, commentCount, likeCount, isTop, origin}]}
$NO_CACHE_LINE"""

    const val HELP_DYNAMIC_DETAIL = """Usage: $USAGE_DYNAMIC_DETAIL
Accepts numeric dynamic ID, t.bilibili.com/<id>, or bilibili.com/opus/<id>.
Flags:
  --json        Return {id, type, typeLabel, authorName, authorMid, pubTime, title, text, images: [{url, width, height}], videoBvid, videoTitle, articleTitle, articleUrl, forwardCount, commentCount, likeCount, isTop, origin}
$NO_CACHE_LINE"""

    const val HELP_DYNAMIC_COMMENTS = """Usage: $USAGE_DYNAMIC_COMMENTS
Flags:
  --sort, -s    hot (default) | new
  --page, -p    Page number (1-50, default 1)
  --limit, -n   Items per page (1-20, default 10)
  --full        Return untruncated comment text
  --json        Return {dynamicId, page, totalCount, sort, items: [$COMMENT_ITEM_SCHEMA]}
$NO_CACHE_LINE"""

    const val HELP_ME_INFO = """Usage: $USAGE_ME_INFO
Flags:
  --json        Return {isLogin, mid, uname, level, money, vipLabel}"""

    const val HELP_ME_TIMELINE = """Usage: $USAGE_ME_TIMELINE
Flags:
  --type, -t      all (default) | video | pgc | article (server-side) | word | draw | forward (client-side)
  --offset, -o    Pagination cursor returned by previous call
  --limit, -n     Max matched items to return (1-20, default 10)
  --since         Include items on/after date (YYYY-MM-DD)
  --until         Include items on/before date (YYYY-MM-DD)
  --keyword, -k   Client-side keyword filter across author/text/title/origin
  --max-pages     Scan budget in pages (1-10; default 1 unfiltered, 5 client-filtered)
  --json          Return {type, offset, hasMore, pagesScanned, scannedCount, hitScanLimit, items: [...]}"""

    const val HELP_ME_HISTORY = """Usage: $USAGE_ME_HISTORY
Flags:
  --limit, -n   Items (1-20, default 10)
  --json        Return [{bvid, title, author, progressSec, durationSec, viewAt}]"""

    const val HELP_ME_FAVORITES = """Usage: $USAGE_ME_FAVORITES
Flags:
  --page, -p    Page number when folder_id is set (1-50, default 1)
  --limit, -n   Items per page when folder_id is set (1-20, default 10)
  --json        Without folder_id: [{id, title, mediaCount}]; with folder_id: {folderTitle, folderId, page, totalCount, items: [{bvid, title, upperName, durationSec, play, favTime}]}
$NO_CACHE_LINE"""

    fun formatRootHelp(context: ConnectorExecutionContext): String {
        val auth = if (context.isLoggedIn) "signed in" else "signed out"
        return buildString {
            appendLine("bili — Bilibili connector (status: $auth)")
            appendLine()
            appendLine("Discover & search:")
            appendLine("  search           Search videos and creators [${cliPermissionTag(context, BiliConnector.PERM_SEARCH)}]")
            appendLine("  recommend        Home recommended videos [${cliPermissionTag(context, BiliConnector.PERM_RECOMMEND)}]")
            appendLine("  popular          Popular video feed [${cliPermissionTag(context, BiliConnector.PERM_POPULAR)}]")
            appendLine("Video (bili video -h):")
            appendLine("  video info       Video details and parts [${cliPermissionTag(context, BiliConnector.PERM_VIDEO_INFO)}]")
            appendLine("  video related    Related videos [${cliPermissionTag(context, BiliConnector.PERM_RECOMMEND)}]")
            appendLine("  video subtitle   Video subtitles [${cliPermissionTag(context, BiliConnector.PERM_VIDEO_SUBTITLE, true)}]")
            appendLine("  video comments   Video comments [${cliPermissionTag(context, BiliConnector.PERM_VIDEO_COMMENTS)}]")
            appendLine("  video danmaku    Video danmaku [${cliPermissionTag(context, BiliConnector.PERM_VIDEO_DANMAKU)}]")
            appendLine("Creator (bili user -h):")
            appendLine("  user info        Creator profile [${cliPermissionTag(context, BiliConnector.PERM_USER_INFO)}]")
            appendLine("  user videos      Creator videos [${cliPermissionTag(context, BiliConnector.PERM_USER_VIDEOS)}]")
            appendLine("  user search      Search creator videos [${cliPermissionTag(context, BiliConnector.PERM_USER_VIDEOS)}]")
            appendLine("  user dynamics    Creator dynamics & images [${cliPermissionTag(context, BiliConnector.PERM_USER_DYNAMICS)}]")
            appendLine("  user followings  User following list (subject to privacy) [${cliPermissionTag(context, BiliConnector.PERM_USER_FOLLOWINGS)}]")
            appendLine("Dynamic (bili dynamic -h):")
            appendLine("  dynamic detail   Dynamic detail & images [${cliPermissionTag(context, BiliConnector.PERM_USER_DYNAMICS)}]")
            appendLine("  dynamic comments Dynamic comments [${cliPermissionTag(context, BiliConnector.PERM_USER_DYNAMICS)}]")
            appendLine("Account (bili me -h):")
            appendLine("  me info          Signed-in account info [${cliPermissionTag(context, BiliConnector.PERM_ME_INFO, true)}]")
            appendLine("  me timeline      Following timeline (dynamics/videos) [${cliPermissionTag(context, BiliConnector.PERM_ME_TIMELINE, true)}]")
            appendLine("  me history       Watch history [${cliPermissionTag(context, BiliConnector.PERM_ME_HISTORY, true)}]")
            appendLine("  me favorites     Favorite folders and items [${cliPermissionTag(context, BiliConnector.PERM_ME_FAVORITES, true)}]")
            appendLine()
            append("Detailed flags and output schema: bili <command> -h")
        }
    }

    fun formatVideoHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("bili video — Video commands")
        appendLine("  info       [${cliPermissionTag(context, BiliConnector.PERM_VIDEO_INFO)}] Video details, stats, and parts")
        appendLine("  related    [${cliPermissionTag(context, BiliConnector.PERM_RECOMMEND)}] Related videos")
        appendLine("  subtitle   [${cliPermissionTag(context, BiliConnector.PERM_VIDEO_SUBTITLE, true)}] Video subtitles (paginated)")
        appendLine("  comments   [${cliPermissionTag(context, BiliConnector.PERM_VIDEO_COMMENTS)}] Video comments")
        appendLine("  danmaku    [${cliPermissionTag(context, BiliConnector.PERM_VIDEO_DANMAKU)}] Video danmaku")
        append("Detailed flags and output schema: bili video <subcommand> -h")
    }

    fun formatUserHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("bili user — Creator commands")
        appendLine("  info       [${cliPermissionTag(context, BiliConnector.PERM_USER_INFO)}] Creator profile and follower count")
        appendLine("  videos     [${cliPermissionTag(context, BiliConnector.PERM_USER_VIDEOS)}] Creator video list")
        appendLine("  search     [${cliPermissionTag(context, BiliConnector.PERM_USER_VIDEOS)}] Search creator videos")
        appendLine("  followings [${cliPermissionTag(context, BiliConnector.PERM_USER_FOLLOWINGS)}] Following list (subject to privacy)")
        appendLine("  dynamics   [${cliPermissionTag(context, BiliConnector.PERM_USER_DYNAMICS)}] Creator dynamics and image URLs")
        append("Detailed flags and output schema: bili user <subcommand> -h")
    }

    fun formatDynamicHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("bili dynamic — Dynamic commands")
        appendLine("  detail     [${cliPermissionTag(context, BiliConnector.PERM_USER_DYNAMICS)}] Dynamic detail, repost origin, and image URLs")
        appendLine("  comments   [${cliPermissionTag(context, BiliConnector.PERM_USER_DYNAMICS)}] Dynamic comments")
        append("Detailed flags and output schema: bili dynamic <subcommand> -h")
    }

    fun formatMeHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("bili me — Account commands (sign-in required)")
        appendLine("  info       [${cliPermissionTag(context, BiliConnector.PERM_ME_INFO, true)}] Signed-in account info")
        appendLine("  timeline   [${cliPermissionTag(context, BiliConnector.PERM_ME_TIMELINE, true)}] Following timeline")
        appendLine("  history    [${cliPermissionTag(context, BiliConnector.PERM_ME_HISTORY, true)}] Watch history")
        appendLine("  favorites  [${cliPermissionTag(context, BiliConnector.PERM_ME_FAVORITES, true)}] Favorite folders / items")
        append("Detailed flags and output schema: bili me <subcommand> -h")
    }
}
