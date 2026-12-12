package dev.flipdex.desktop.core

import java.text.Normalizer

enum class SearchResultKind {
    CALCULATOR,
    OPEN_WINDOW,
    COMMAND,
    APP,
}

data class SearchableApp(
    val packageName: String,
    val label: String,
)

data class SearchableCommand(
    val id: String,
    val title: String,
    val subtitle: String,
    val keywords: List<String> = emptyList(),
)

data class SpotlightResult(
    val id: String,
    val kind: SearchResultKind,
    val title: String,
    val subtitle: String,
    val score: Int,
    val packageName: String? = null,
    val taskId: Int? = null,
    val commandId: String? = null,
)

/**
 * Spotlight / Windows Search ranking engine with Vietnamese accent-folding,
 * open window prioritization, desktop commands, and live arithmetic evaluation.
 */
object SpotlightSearchEngine {
    val builtInCommands: List<SearchableCommand> = listOf(
        SearchableCommand("mode_macos", "Chuyển sang giao diện macOS", "Menu bar + Dock nổi + Spotlight", listOf("macos", "mac", "apple", "dock", "theme")),
        SearchableCommand("mode_win11", "Chuyển sang giao diện Windows 11", "Taskbar căn giữa + Start Menu + Snap", listOf("windows", "win11", "win", "taskbar", "theme")),
        SearchableCommand("snap_left", "Ghép cửa sổ sang trái", "Win+← • 50% bên trái", listOf("snap", "left", "trai", "chia doi", "tile")),
        SearchableCommand("snap_right", "Ghép cửa sổ sang phải", "Win+→ • 50% bên phải", listOf("snap", "right", "phai", "chia doi", "tile")),
        SearchableCommand("snap_max", "Phóng to cửa sổ hiện tại", "Win+↑ • Lấp đầy vùng làm việc", listOf("maximize", "fullscreen", "phong to", "toan man")),
        SearchableCommand("snap_center", "Căn giữa cửa sổ hiện tại", "Đặt cửa sổ ở chính giữa", listOf("center", "giua", "can giua")),
        SearchableCommand("tile_all", "Tự động xếp tất cả cửa sổ", "Chia đều các cửa sổ đang mở", listOf("tile", "all", "xep cua so", "chia deu")),
        SearchableCommand("cascade_all", "Xếp tầng tất cả cửa sổ", "Cascade các cửa sổ gọn gàng", listOf("cascade", "xep tang")),
        SearchableCommand("show_desktop", "Hiện Desktop (Thu nhỏ tất cả)", "Win+D • Ẩn/hiện toàn bộ cửa sổ", listOf("desktop", "minimize all", "win d", "man hinh chinh")),
        SearchableCommand("mission_control", "Mission Control / Task View", "Xem toàn bộ cửa sổ đang chạy", listOf("mission", "task view", "recents", "da nhiem", "expose")),
        SearchableCommand("snap_layouts", "Mở Snap Layouts", "Win+Z • Chọn bố cục cửa sổ", listOf("snap layouts", "win z", "bo cuc")),
        SearchableCommand("quick_settings", "Control Center / Quick Settings", "Âm lượng, Wi-Fi, chế độ giao diện", listOf("control center", "quick settings", "cai dat nhanh", "volume", "wifi")),
    )

    fun normalize(input: String): String {
        val replaced = input
            .replace('đ', 'd')
            .replace('Đ', 'D')
        val decomposed = Normalizer.normalize(replaced, Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .lowercase()
            .trim()
    }

    fun search(
        query: String,
        apps: List<SearchableApp>,
        openTasks: List<DesktopTaskItem>,
        commands: List<SearchableCommand> = builtInCommands,
        maxResults: Int = 24,
    ): List<SpotlightResult> {
        val raw = query.trim()
        if (raw.isEmpty()) {
            val taskResults = openTasks.mapIndexed { idx, task ->
                SpotlightResult(
                    id = "task:${task.taskId}",
                    kind = SearchResultKind.OPEN_WINDOW,
                    title = task.label,
                    subtitle = if (task.minimized) "Cửa sổ đang thu nhỏ" else "Cửa sổ đang mở",
                    score = 900 - idx,
                    packageName = task.pkg,
                    taskId = task.taskId,
                )
            }
            val appResults = apps.take(maxResults).mapIndexed { idx, app ->
                SpotlightResult(
                    id = "app:${app.packageName}",
                    kind = SearchResultKind.APP,
                    title = app.label,
                    subtitle = app.packageName,
                    score = 500 - idx,
                    packageName = app.packageName,
                )
            }
            return (taskResults + appResults).take(maxResults)
        }

        val q = normalize(raw)
        val out = mutableListOf<SpotlightResult>()

        // 1. Live Calculator (e.g., "1920/2", "(12+8)*5")
        evaluateMathExpression(raw)?.let { value ->
            val formatted = if (value == value.toLong().toDouble()) {
                value.toLong().toString()
            } else {
                String.format(java.util.Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
            }
            out += SpotlightResult(
                id = "calc:$raw",
                kind = SearchResultKind.CALCULATOR,
                title = "= $formatted",
                subtitle = "Máy tính nhanh: $raw",
                score = 1200,
            )
        }

        // 2. Open windows
        for (task in openTasks) {
            val score = scoreMatch(q, normalize(task.label), normalize(task.pkg))
            if (score > 0) {
                out += SpotlightResult(
                    id = "task:${task.taskId}",
                    kind = SearchResultKind.OPEN_WINDOW,
                    title = task.label,
                    subtitle = if (task.minimized) "Khôi phục cửa sổ" else "Chuyển tới cửa sổ đang mở",
                    score = score + 140,
                    packageName = task.pkg,
                    taskId = task.taskId,
                )
            }
        }

        // 3. Desktop commands
        for (cmd in commands) {
            val best = listOf(cmd.title, cmd.subtitle, *cmd.keywords.toTypedArray())
                .maxOf { scoreMatch(q, normalize(it)) }
            if (best > 0) {
                out += SpotlightResult(
                    id = "cmd:${cmd.id}",
                    kind = SearchResultKind.COMMAND,
                    title = cmd.title,
                    subtitle = cmd.subtitle,
                    score = best + 60,
                    commandId = cmd.id,
                )
            }
        }

        // 4. Installed apps
        for (app in apps) {
            val score = scoreMatch(q, normalize(app.label), normalize(app.packageName))
            if (score > 0) {
                out += SpotlightResult(
                    id = "app:${app.packageName}",
                    kind = SearchResultKind.APP,
                    title = app.label,
                    subtitle = "Ứng dụng",
                    score = score,
                    packageName = app.packageName,
                )
            }
        }

        return out
            .sortedWith(compareByDescending<SpotlightResult> { it.score }.thenBy { normalize(it.title) }.thenBy { it.id })
            .take(maxResults)
    }

    private fun scoreMatch(query: String, primary: String, secondary: String = ""): Int {
        if (query.isEmpty()) return 0
        return when {
            primary == query -> 1000
            primary.startsWith(query) -> 850 - (primary.length - query.length).coerceAtMost(100)
            primary.split(' ', '-', '_', '.').any { it.startsWith(query) } -> 740
            primary.contains(query) -> 620 - primary.indexOf(query).coerceAtMost(80)
            isSubsequence(query, primary) -> 460
            secondary.isNotEmpty() && secondary.contains(query) -> 380
            else -> 0
        }
    }

    private fun isSubsequence(needle: String, haystack: String): Boolean {
        if (needle.length < 2) return false
        var i = 0
        for (c in haystack) {
            if (c == needle[i]) {
                i++
                if (i == needle.length) return true
            }
        }
        return false
    }

    /**
     * Safe recursive-descent arithmetic evaluator supporting +, -, *, /, parentheses.
     * Requires at least one operator so plain numbers like "11" don't trigger calculator noise.
     */
    fun evaluateMathExpression(raw: String): Double? {
        val s = raw.replace(" ", "")
        if (s.length < 3) return null
        if (!s.any { it == '+' || it == '-' || it == '*' || it == '/' }) return null
        if (!s.all { it.isDigit() || it in "+-*/()." }) return null
        return MathParser(s).parse()
    }

    private class MathParser(private val s: String) {
        private var pos = 0
        private var depth = 0

        fun parse(): Double? {
            if (s.length > 128) return null
            val result = parseExpr() ?: return null
            if (pos != s.length || result.isNaN() || result.isInfinite()) return null
            return result
        }

        private fun peek(): Char? = if (pos < s.length) s[pos] else null

        private fun parseExpr(): Double? {
            if (++depth > MAX_DEPTH) return null
            var left = parseTerm() ?: return null
            while (peek() == '+' || peek() == '-') {
                val op = s[pos++]
                val right = parseTerm() ?: return null
                left = if (op == '+') left + right else left - right
            }
            depth--
            return left
        }

        private fun parseTerm(): Double? {
            var left = parseFactor() ?: return null
            while (peek() == '*' || peek() == '/') {
                val op = s[pos++]
                val right = parseFactor() ?: return null
                if (op == '/' && right == 0.0) return null
                left = if (op == '*') left * right else left / right
            }
            return left
        }

        private fun parseFactor(): Double? {
            if (++depth > MAX_DEPTH) return null
            val value = when (peek()) {
                '+' -> { pos++; parseFactor() }
                '-' -> { pos++; parseFactor()?.let { -it } }
                '(' -> {
                    pos++
                    val v = parseExpr()
                    if (v == null || peek() != ')') null
                    else { pos++; v }
                }
                else -> {
                    val start = pos
                    var hasDot = false
                    while (peek() != null && (peek()!!.isDigit() || peek() == '.')) {
                        if (peek() == '.') {
                            if (hasDot) return null
                            hasDot = true
                        }
                        pos++
                    }
                    if (pos == start) null else s.substring(start, pos).toDoubleOrNull()
                }
            }
            depth--
            return value
        }

        companion object {
            private const val MAX_DEPTH = 32
        }
    }
}
