package dev.flipdex.desk

internal object KeyboardNodes {
    private val path = Regex("""^\d+: (/dev/input/event\d+)\s""")
    private val external = Regex("""(?m)^\s*bus:\s+000[35]\s""")
    private val required = setOf("KEY_A", "KEY_Q", "KEY_Z", "KEY_SPACE", "KEY_ENTER", "KEY_LEFTSHIFT")
    fun external(info: String): List<String> = info.split("add device ").drop(1).mapNotNull { block ->
        if (!external.containsMatchIn(block) || "REL_X" in block || "ABS_MT_" in block) return@mapNotNull null
        if (!block.split(Regex("\\s+")).containsAll(required)) return@mapNotNull null
        path.find(block)?.groupValues?.get(1)
    }
}
