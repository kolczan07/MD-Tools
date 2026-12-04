package pl.mdinstal.narzedzia

internal data class DraftParts(val body: String, val signature: String, val quote: String)

/** Rozkłada tekst szkicu na treść, podpis (po „-- ”) i cytat, tak jak składa je okno pisania. */
internal fun splitDraft(plain: String): DraftParts {
    val lines = plain.replace("\r", "").trimEnd().lines()
    var q = lines.indexOfFirst { it.startsWith(">") }
    if (q > 0 && lines[q - 1].trimEnd().endsWith(":")) q -= 1
    val head = if (q >= 0) lines.subList(0, q) else lines
    val s = head.indexOfLast { it.trimEnd() == "--" }
    val body = (if (s >= 0) head.subList(0, s) else head).joinToString("\n").trimEnd()
    val signature = if (s >= 0) head.subList(s + 1, head.size).joinToString("\n").trim() else ""
    val quote = if (q >= 0) lines.subList(q, lines.size).joinToString("\n") else ""
    return DraftParts(body, signature, quote)
}
