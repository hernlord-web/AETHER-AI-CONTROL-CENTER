package com.aether.controlcenter.monitor

import com.aether.controlcenter.data.db.MonitorTargetEntity
import com.aether.controlcenter.util.appJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.w3c.dom.Node
import org.w3c.dom.NodeList
import java.io.StringWriter
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import javax.xml.xpath.XPathConstants
import javax.xml.xpath.XPathFactory

@Serializable
data class ConditionRule(
    val op: String, // EQUALS, CONTAINS, NOT_CONTAINS, GREATER_THAN, LESS_THAN, INCREASED, DECREASED, ADDED, REMOVED, REGEX, DECREASED_PERCENT
    val value: String = "",
    val caseSensitive: Boolean = false
)

@Serializable
data class ConditionGroup(
    val operator: String = "OR", // AND or OR
    val rules: List<ConditionRule> = emptyList()
) {
    fun isEmpty(): Boolean = rules.isEmpty()

    fun evaluate(prev: String, new: String): Pair<Boolean, List<String>> {
        if (rules.isEmpty()) return true to emptyList()
        val matched = rules.map { r -> r to matches(r, prev, new) }
        val result = if (operator.equals("AND", ignoreCase = true)) matched.all { it.second }
        else matched.any { it.second }
        return result to matched.filter { it.second }.map { describe(it.first) }
    }

    private fun num(s: String): Double? {
        val m = Regex("[-+]?\\d[\\d,]*(?:\\.\\d+)?").find(s.replace(Regex("\\s"), "")) ?: return null
        return m.value.replace(",", "").toDoubleOrNull()
    }

    private fun matches(r: ConditionRule, prev: String, new: String): Boolean {
        val a = if (r.caseSensitive) new else new.lowercase()
        val b = if (r.caseSensitive) r.value else r.value.lowercase()
        val prevNum = num(prev)
        val newNum = num(new)
        return when (r.op.uppercase()) {
            "EQUALS" -> a.trim() == b.trim()
            "CONTAINS" -> a.contains(b)
            "NOT_CONTAINS" -> !a.contains(b)
            "GREATER_THAN" -> newNum != null && b.toDoubleOrNull()?.let { newNum > it } == true
            "LESS_THAN" -> newNum != null && b.toDoubleOrNull()?.let { newNum < it } == true
            "INCREASED" -> prevNum != null && newNum != null && newNum > prevNum
            "DECREASED" -> prevNum != null && newNum != null && newNum < prevNum
            "DECREASED_PERCENT" -> {
                if (prevNum != null && newNum != null && prevNum > 0) {
                    ((prevNum - newNum) / prevNum) * 100.0 >= (b.toDoubleOrNull() ?: Double.MAX_VALUE)
                } else false
            }
            "ADDED" -> prev.isBlank() && new.isNotBlank() || (r.value.isNotBlank() && !prev.contains(b) && a.contains(b))
            "REMOVED" -> (r.value.isNotBlank() && prev.contains(b) && !a.contains(b)) || (prev.isNotBlank() && new.isBlank())
            "REGEX" -> runCatching {
                val opts = if (r.caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
                Regex(r.value, opts).containsMatchIn(new)
            }.getOrDefault(false)
            else -> false
        }
    }

    private fun describe(r: ConditionRule): String = "${r.op}${if (r.value.isNotBlank()) " ${r.value}" else ""}"
}

@Serializable
data class DiffEntry(
    val type: String, // ADDED, REMOVED, MODIFIED, UNCHANGED
    val oldValue: String = "",
    val newValue: String = ""
)

@Serializable
data class DiffResult(
    val added: Int = 0,
    val removed: Int = 0,
    val modified: Int = 0,
    val entries: List<DiffEntry> = emptyList()
) {
    fun summaryLine(): String = "+$added added • -$removed removed • ~$modified modified"
}

object DiffEngine {
    fun compare(oldText: String, newText: String): DiffResult {
        val oldLines = oldText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val newLines = newText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        // For single-line text use word-level diff so inline price changes are clear
        val useWords = oldLines.size <= 1 && newLines.size <= 1 && (oldLines.firstOrNull()?.length ?: 0) < 1200
        val a = if (useWords) oldLines.firstOrNull().orEmpty().split(Regex("\\s+")).filter { it.isNotBlank() } else oldLines
        val b = if (useWords) newLines.firstOrNull().orEmpty().split(Regex("\\s+")).filter { it.isNotBlank() } else newLines
        val sep = if (useWords) " " else "\n"
        if (a.size > 800 || b.size > 800) return fallbackCompare(oldText, newText)

        // LCS backtrack to op sequence
        val m = a.size
        val n = b.size
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        data class Op(val type: String, val text: String)
        val ops = mutableListOf<Op>()
        var i = 0; var j = 0
        while (i < m || j < n) {
            when {
                i < m && j < n && a[i] == b[j] -> { ops.add(Op("UNCHANGED", a[i])); i++; j++ }
                i < m && j < n && dp[i + 1][j] >= dp[i][j + 1] -> { ops.add(Op("DEL", a[i])); i++ }
                j < n -> { ops.add(Op("ADD", b[j])); j++ }
                i < m -> { ops.add(Op("DEL", a[i])); i++ }
            }
        }
        val entries = mutableListOf<DiffEntry>()
        var k = 0
        val groupedEntries = mutableListOf<DiffEntry>()
        var added = 0; var removed = 0; var modified = 0
        while (k < ops.size) {
            when (ops[k].type) {
                "UNCHANGED" -> {
                    val t = ops[k].text
                    if (groupedEntries.isEmpty() || groupedEntries.last().type != "UNCHANGED") groupedEntries.add(DiffEntry("UNCHANGED", t, t))
                    else {
                        val last = groupedEntries.removeAt(groupedEntries.lastIndex)
                        groupedEntries.add(last.copy(oldValue = last.oldValue + sep + t, newValue = last.newValue + sep + t))
                    }
                    k++
                }
                else -> {
                    val dels = mutableListOf<String>()
                    val adds = mutableListOf<String>()
                    while (k < ops.size && ops[k].type != "UNCHANGED") {
                        if (ops[k].type == "DEL") dels.add(ops[k].text) else adds.add(ops[k].text)
                        k++
                    }
                    when {
                        dels.isNotEmpty() && adds.isNotEmpty() -> {
                            val oldV = dels.joinToString(sep); val newV = adds.joinToString(sep)
                            groupedEntries.add(DiffEntry("MODIFIED", oldV, newV))
                            modified++
                        }
                        dels.isNotEmpty() -> { groupedEntries.add(DiffEntry("REMOVED", dels.joinToString(sep), "")); removed += dels.size }
                        else -> { groupedEntries.add(DiffEntry("ADDED", "", adds.joinToString(sep))); added += adds.size }
                    }
                }
            }
        }
        return DiffResult(added, removed, modified, groupedEntries.take(120))
    }

    private fun fallbackCompare(oldText: String, newText: String): DiffResult =
        DiffResult(if (newText != oldText) 1 else 0, if (oldText != newText) 1 else 0, 1, listOf(DiffEntry("MODIFIED", oldText.take(500), newText.take(500))))

    fun toJson(diff: DiffResult): String = appJson.encodeToString(DiffResult.serializer(), diff)
    fun fromJson(json: String): DiffResult = runCatching { appJson.decodeFromString(DiffResult.serializer(), json) }.getOrDefault(DiffResult())

    fun renderVisualDiffHtml(oldText: String, newText: String, title: String): String {
        val diff = compare(oldText, newText)
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br/>")
        val rows = diff.entries.joinToString("") { e ->
            when (e.type) {
                "ADDED" -> "<div style='background:#123c2d;border-left:4px solid #38C98B;padding:10px;margin:4px 0'><b>+ ADDED</b><br/>${esc(e.newValue)}</div>"
                "REMOVED" -> "<div style='background:#3e1b22;border-left:4px solid #E46C75;padding:10px;margin:4px 0'><b>- REMOVED</b><br/><s>${esc(e.oldValue)}</s></div>"
                "MODIFIED" -> "<div style='background:#202a38;border-left:4px solid #5599FF;padding:10px;margin:4px 0'><b>~ MODIFIED</b><div style='color:#E46C75'>Before: ${esc(e.oldValue)}</div><div style='color:#38C98B'>After: ${esc(e.newValue)}</div></div>"
                else -> "<div style='color:#8b949e;padding:6px;margin:2px 0;font-size:12px'>${esc(e.newValue.take(300))}</div>"
            }
        }
        return "<html><body style='background:#101216;color:#F1F3F5;font-family:sans-serif;padding:12px'><h3>${esc(title)}</h3><p>${diff.summaryLine()}</p>$rows</body></html>"
    }
}

data class LocatedElement(
    val found: Boolean,
    val value: String = "",
    val html: String = "",
    val tagName: String = "",
    val confidence: Float = 0f,
    val matchedVia: String = "NONE",
    val candidateCount: Int = 0,
    val message: String = ""
)

object ElementLocator {
    private val ignoredClasses = setOf("active", "selected", "hover", "focus", "animated", "show", "open", "hidden")

    fun locate(html: String, target: MonitorTargetEntity): LocatedElement {
        val doc = Jsoup.parse(html, "")
        val nonExcluded = doc.select("body").firstOrNull() ?: doc

        // 1. Exact CSS selector
        if (target.cssSelector.isNotBlank()) {
            runCatching { doc.select(target.cssSelector) }.getOrNull()?.let { matches ->
                if (matches.isNotEmpty()) {
                    val chosen = chooseBest(matches, target)
                    return toLocated(chosen, target, if (matches.size == 1) 1.0f else 0.96f, "css", matches.size)
                }
            }
        }

        // 2. Element ID fallback
        if (!target.elementId.isNullOrBlank()) {
            val byId = doc.getElementById(target.elementId)
            if (byId != null && tagCompatible(byId, target)) {
                return toLocated(byId, target, 0.92f, "element-id", 1)
            }
        }

        // 3. Tag + stable classes
        if (target.classes.isNotBlank() || target.tagName.isNotBlank()) {
            val tag = target.tagName.ifBlank { "*" }
            val classes = target.classes.split(Regex("\\s+")).filter { it.isNotBlank() && it.lowercase() !in ignoredClasses }.take(3)
            val css = tag + classes.joinToString("") { ".$it" }
            val candidates = runCatching { nonExcluded.select(css) }.getOrNull().orEmpty().take(80)
            if (candidates.isNotEmpty()) {
                val best = chooseBest(candidates, target)
                val score = structuralScore(best, target)
                if (score >= 0.55) return toLocated(best, target, (0.60 + 0.27 * score).toFloat().coerceAtMost(0.88f), "class-tag", candidates.size)
            }
        }

        // 4. XPath fallback using W3C DOM bridge
        if (target.xpath.isNotBlank()) {
            runCatching {
                val w3c = org.jsoup.helper.W3CDom().fromJsoup(doc)
                val expr = XPathFactory.newInstance().newXPath().compile(target.xpath)
                val node = expr.evaluate(w3c, XPathConstants.NODE) as? Node
                if (node != null) {
                    val htmlNode = serializeNode(node)
                    val jsoupEl = Jsoup.parseBodyFragment(htmlNode).body().children().firstOrNull()
                    if (jsoupEl != null) return toLocated(jsoupEl, target, 0.74f, "xpath", 1)
                }
            }
        }

        // 5. Structural DOM path (CSS nth-of-type chain)
        if (target.domPath.isNotBlank()) {
            runCatching { nonExcluded.select(target.domPath).firstOrNull() }.getOrNull()?.let { el ->
                return toLocated(el, target, 0.66f, "dom-path", 1)
            }
        }

        // 6. Last-resort text fingerprint relocation (only when tag matches and similarity is strong)
        if (target.textFingerprint.isNotBlank() && target.textFingerprint.length >= 4) {
            val pool = runCatching { nonExcluded.select(target.tagName.ifBlank { "div, span, p, li, td, h1, h2, h3" }) }.getOrNull().orEmpty().take(2000)
            val scored = pool.map { el -> el to textSimilarity(el.text(), target.textFingerprint) }.maxByOrNull { it.second }
            if (scored != null && scored.second >= 0.72) {
                return toLocated(scored.first, target, (0.40 + 0.15 * scored.second).toFloat(), "text-fingerprint", pool.size)
            }
        }

        return LocatedElement(found = false, message = "Target Not Found (all selectors, XPath, DOM path and fingerprint relocation failed)")
    }

    private fun tagCompatible(el: Element, target: MonitorTargetEntity): Boolean =
        target.tagName.isBlank() || el.tagName().equals(target.tagName, ignoreCase = true)

    private fun toLocated(el: Element, target: MonitorTargetEntity, confidence: Float, via: String, count: Int): LocatedElement {
        val tagPenalty = if (!tagCompatible(el, target)) 0.2f else 0f
        val value = extractValue(el, target)
        return LocatedElement(
            found = true,
            value = value,
            html = el.outerHtml().take(50_000),
            tagName = el.tagName(),
            confidence = (confidence - tagPenalty).coerceIn(0.05f, 1f),
            matchedVia = via,
            candidateCount = count
        )
    }

    fun extractValue(el: Element, target: MonitorTargetEntity): String = when (target.kind) {
        "HTML" -> el.outerHtml()
        "IMAGE" -> el.attr("abs:src").ifBlank { el.attr("src") }.ifBlank { el.attr("srcset") }
        "ATTR" -> el.attr(target.attrName ?: "href")
        else -> el.text()
    }

    private fun chooseBest(candidates: List<Element>, target: MonitorTargetEntity): Element =
        candidates.maxByOrNull { structuralScore(it, target) } ?: candidates.first()

    private fun structuralScore(el: Element, target: MonitorTargetEntity): Float {
        var score = 0f
        if (tagCompatible(el, target)) score += 0.35f
        if (target.parentTag.isNotBlank() && el.parent()?.tagName() == target.parentTag) score += 0.2f
        val targetClasses = target.classes.split(Regex("\\s+")).filter { it.isNotBlank() && it.lowercase() !in ignoredClasses }.toSet()
        val elClasses = el.classNames().filter { it.lowercase() !in ignoredClasses }.toSet()
        if (targetClasses.isNotEmpty()) {
            val overlap = targetClasses.intersect(elClasses).size.toFloat() / targetClasses.size
            score += 0.3f * overlap
        } else score += 0.3f
        if (target.childCount > 0) {
            val ratio = (1f - kotlin.math.abs(el.childrenSize() - target.childCount).toFloat() / maxOf(4, target.childCount)).coerceIn(0f, 1f)
            score += 0.15f * ratio
        } else score += 0.1f
        return score
    }

    private fun textSimilarity(a: String, b: String): Float {
        val x = a.trim().take(120)
        val y = b.trim().take(120)
        if (x.isEmpty() || y.isEmpty()) return 0f
        if (x == y) return 1f
        // Normalized Levenshtein with 2-row memory
        val prev = IntArray(y.length + 1) { it }
        val cur = IntArray(y.length + 1)
        for (i in 1..x.length) {
            cur[0] = i
            for (j in 1..y.length) {
                val cost = if (x[i - 1].equals(y[j - 1], ignoreCase = true)) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            System.arraycopy(cur, 0, prev, 0, prev.size)
        }
        return 1f - prev[y.length].toFloat() / maxOf(x.length, y.length)
    }

    private fun serializeNode(node: Node): String {
        val sw = StringWriter()
        TransformerFactory.newInstance().newTransformer().transform(DOMSource(node), StreamResult(sw))
        return sw.toString().replace(Regex("^<\\?xml[^>]*>"), "")
    }
}
