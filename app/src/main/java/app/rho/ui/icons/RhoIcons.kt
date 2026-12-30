package app.rho.ui.icons

import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Single Source of Truth (SSOT) semantic icon registry for Rho.
 *
 * Every UI screen and component must reference icons through [RhoIcons] rather than picking
 * ad-hoc Material icon glyphs, guaranteeing consistent 24x24 rounded-stroke Lucide geometry
 * and unambiguous 1-to-1 concept mapping across the entire app.
 */
object RhoIcons {
    // --- Navigation & Chrome ---
    val Back: ImageVector get() = LucideVectors.ArrowLeft
    val ChevronRight: ImageVector get() = LucideVectors.ChevronRight
    val ChevronLeft: ImageVector get() = LucideVectors.ChevronLeft
    val ChevronDown: ImageVector get() = LucideVectors.ChevronDown
    val UnfoldMore: ImageVector get() = LucideVectors.ChevronsUpDown
    val UnfoldLess: ImageVector get() = LucideVectors.ChevronsDownUp
    val Menu: ImageVector get() = LucideVectors.Menu
    val MoreVert: ImageVector get() = LucideVectors.EllipsisVertical
    val OpenInNew: ImageVector get() = LucideVectors.ExternalLink
    val Fullscreen: ImageVector get() = LucideVectors.Maximize2

    // --- Common Actions ---
    val Add: ImageVector get() = LucideVectors.Plus
    val Close: ImageVector get() = LucideVectors.X
    val Check: ImageVector get() = LucideVectors.Check
    val Copy: ImageVector get() = LucideVectors.Copy
    val Edit: ImageVector get() = LucideVectors.Pencil
    val Delete: ImageVector get() = LucideVectors.Trash2
    val CleanSweep: ImageVector get() = LucideVectors.BrushCleaning
    val Refresh: ImageVector get() = LucideVectors.RefreshCw
    val Reset: ImageVector get() = LucideVectors.RotateCcw
    val Search: ImageVector get() = LucideVectors.Search
    val Share: ImageVector get() = LucideVectors.Share2
    val Download: ImageVector get() = LucideVectors.Download
    val CloudDownload: ImageVector get() = LucideVectors.CloudDownload
    val Upload: ImageVector get() = LucideVectors.Upload
    val BackupRestore: ImageVector get() = LucideVectors.ArrowUpDown
    val Send: ImageVector get() = LucideVectors.SendHorizontal
    val Stop: ImageVector get() = LucideVectors.Square
    val Play: ImageVector get() = LucideVectors.Play
    val Pause: ImageVector get() = LucideVectors.Pause
    val NewChat: ImageVector get() = LucideVectors.SquarePen
    val Visibility: ImageVector get() = LucideVectors.Eye
    val VisibilityOff: ImageVector get() = LucideVectors.EyeOff

    // --- Status & Time ---
    val Success: ImageVector get() = LucideVectors.CircleCheck
    val Error: ImageVector get() = LucideVectors.CircleAlert
    val Warning: ImageVector get() = LucideVectors.TriangleAlert
    val Info: ImageVector get() = LucideVectors.Info
    val Help: ImageVector get() = LucideVectors.CircleQuestionMark
    val History: ImageVector get() = LucideVectors.History
    val Schedule: ImageVector get() = LucideVectors.Clock
    val Reminder: ImageVector get() = LucideVectors.Bell

    // --- AI, Agent & Tools (1-to-1 concept mapping) ---
    /** Dedicated icon for rho agent identity and memory compaction. */
    val Agent: ImageVector get() = LucideVectors.Sparkles
    /** Management & parameter controls (rho agent hub, quota/pricing tuning). */
    val Tune: ImageVector get() = LucideVectors.SlidersHorizontal
    /** Reasoning effort & thinking process. */
    val Thinking: ImageVector get() = LucideVectors.Brain
    /** Tools & capabilities entry and generic tool fallback. */
    val Tools: ImageVector get() = LucideVectors.Wrench
    /** LLM Providers & Models (distinct from MCP). */
    val Providers: ImageVector get() = LucideVectors.Cpu
    /** MCP remote server protocol (distinct from Providers & Connectors). */
    val Mcp: ImageVector get() = LucideVectors.Waypoints
    /** External service connectors. */
    val Connectors: ImageVector get() = LucideVectors.Plug
    /** Local Android device capability connector. */
    val Device: ImageVector get() = LucideVectors.Smartphone
    /** Web search, web fetch, and web network access. */
    val Web: ImageVector get() = LucideVectors.Globe
    /** HTTP / xh CLI requests. */
    val Terminal: ImageVector get() = LucideVectors.Terminal
    /** QuickJS scripting and source code views. */
    val Code: ImageVector get() = LucideVectors.CodeXml
    /** Inline interactive widget visualization. */
    val Widget: ImageVector get() = LucideVectors.LayoutGrid
    /** LaTeX / math formula rendering. */
    val Formula: ImageVector get() = LucideVectors.Sigma
    /** System prompt & structured instruction text. */
    val SystemPrompt: ImageVector get() = LucideVectors.ScrollText
    val WrapText: ImageVector get() = LucideVectors.WrapText
    val Notes: ImageVector get() = LucideVectors.NotebookText

    // --- Files & Media ---
    val Workspace: ImageVector get() = LucideVectors.Folder
    val FolderOpen: ImageVector get() = LucideVectors.FolderOpen
    val File: ImageVector get() = LucideVectors.File
    val FileText: ImageVector get() = LucideVectors.FileText
    val FileAudio: ImageVector get() = LucideVectors.FileAudio
    val FileArchive: ImageVector get() = LucideVectors.FileArchive
    val Attach: ImageVector get() = LucideVectors.Paperclip
    val Camera: ImageVector get() = LucideVectors.Camera
    val Gallery: ImageVector get() = LucideVectors.Images
    val Image: ImageVector get() = LucideVectors.Image
    val ImageSearch: ImageVector get() = LucideVectors.ScanSearch
    val BrokenImage: ImageVector get() = LucideVectors.ImageOff
    val Video: ImageVector get() = LucideVectors.Video
    val Link: ImageVector get() = LucideVectors.Link

    // --- Settings, Account & Security ---
    val Settings: ImageVector get() = LucideVectors.Settings
    val Theme: ImageVector get() = LucideVectors.Contrast
    val LightMode: ImageVector get() = LucideVectors.Sun
    val DarkMode: ImageVector get() = LucideVectors.Moon
    val Storage: ImageVector get() = LucideVectors.HardDrive
    val UsageStats: ImageVector get() = LucideVectors.ChartColumn
    val Currency: ImageVector get() = LucideVectors.Coins
    val Security: ImageVector get() = LucideVectors.ShieldCheck
    val Lock: ImageVector get() = LucideVectors.Lock
    val Key: ImageVector get() = LucideVectors.KeyRound
    val Login: ImageVector get() = LucideVectors.LogIn
    val Logout: ImageVector get() = LucideVectors.LogOut
    val User: ImageVector get() = LucideVectors.User
    val Phone: ImageVector get() = LucideVectors.Smartphone
    val Sms: ImageVector get() = LucideVectors.MessageSquare
    val QrCode: ImageVector get() = LucideVectors.QrCode
}
