package com.redemption.screenview.adb

/**
 * What the app does with the TV over ADB: screenshots, the on-screen layout (to find the
 * focused item), taps, keys and typing.
 */
class TvScreen(private val adb: AdbConnection) {

    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val centerX get() = (left + right) / 2
        val centerY get() = (top + bottom) / 2
        val width get() = right - left
        val height get() = bottom - top
    }

    /** One element of the screen layout. */
    data class Node(
        val box: Box, val text: String, val description: String, val className: String,
        val focused: Boolean, val clickable: Boolean, val focusable: Boolean, val editable: Boolean,
    ) {
        /** Best human label: its text, else its content description. */
        val label get() = text.ifBlank { description }
    }

    /** A PNG of the TV's screen (protected video, e.g. Netflix playback, comes out black). */
    fun screenshot(timeoutMs: Long = 15_000): ByteArray = adb.exec("screencap -p", timeoutMs = timeoutMs)

    /** The current screen layout, or null if the TV couldn't produce it (e.g. mid-animation). */
    fun layout(timeoutMs: Long = 15_000): List<Node>? {
        val xml = adb.shell(
            "uiautomator dump $DUMP_FILE >/dev/null 2>&1; cat $DUMP_FILE; rm -f $DUMP_FILE",
            timeoutMs = timeoutMs,
        )
        return parseLayout(xml)
    }

    fun tap(x: Int, y: Int) { adb.shell("input tap $x $y") }
    fun key(code: Int) { adb.shell("input keyevent $code") }

    /** Types [text] into the focused field (spaces and shell characters escaped). */
    fun type(text: String) {
        if (text.isEmpty()) return
        adb.shell("input text " + escapeForInputText(text))
    }

    fun deviceName(): String =
        adb.shell("getprop ro.product.model").trim().ifEmpty { "Android TV" }

    companion object {
        private const val DUMP_FILE = "/data/local/tmp/screenview_ui.xml"

        private val NODE = Regex("<node\\b([^>]*?)/?>")
        private val ATTR = Regex("([\\w-]+)=\"([^\"]*)\"")
        private val BOUNDS = Regex("\\[(-?\\d+),(-?\\d+)]\\[(-?\\d+),(-?\\d+)]")

        /** Parses `uiautomator dump` XML into nodes; null if it isn't a layout dump. */
        fun parseLayout(xml: String): List<Node>? {
            if (!xml.contains("<hierarchy")) return null
            return NODE.findAll(xml).mapNotNull { m ->
                val a = ATTR.findAll(m.groupValues[1]).associate { it.groupValues[1] to unescape(it.groupValues[2]) }
                val b = BOUNDS.find(a["bounds"] ?: return@mapNotNull null) ?: return@mapNotNull null
                val (l, t, r, btm) = b.destructured
                Node(
                    box = Box(l.toInt(), t.toInt(), r.toInt(), btm.toInt()),
                    text = a["text"].orEmpty(),
                    description = a["content-desc"].orEmpty(),
                    className = a["class"].orEmpty(),
                    focused = a["focused"] == "true",
                    clickable = a["clickable"] == "true",
                    focusable = a["focusable"] == "true",
                    editable = a["class"].orEmpty().contains("EditText"),
                )
            }.toList()
        }

        /**
         * The item the remote's focus is on: the smallest focused node (TV layouts often mark a
         * container and its child both as focused; the child is what's highlighted).
         */
        fun focused(nodes: List<Node>): Node? =
            nodes.filter { it.focused && it.box.width > 0 && it.box.height > 0 }
                .minByOrNull { it.box.width.toLong() * it.box.height }

        /** The node a tap at (x, y) would hit: the smallest clickable/focusable one under it. */
        fun nodeAt(nodes: List<Node>, x: Int, y: Int): Node? =
            nodes.filter { (it.clickable || it.focusable) && x in it.box.left until it.box.right && y in it.box.top until it.box.bottom }
                .minByOrNull { it.box.width.toLong() * it.box.height }

        private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&apos;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&#10;", "\n").replace("&amp;", "&")

        /** `input text` wants spaces as %s; everything goes in single quotes for the shell. */
        fun escapeForInputText(text: String): String {
            val t = text.replace("%", "\\%").replace(" ", "%s").replace("'", "")
            return "'$t'"
        }
    }
}
