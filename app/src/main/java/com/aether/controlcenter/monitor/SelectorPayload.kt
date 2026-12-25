package com.aether.controlcenter.monitor

import com.aether.controlcenter.util.appJson
import kotlinx.serialization.json.*

/** Pure JVM parser for selector_bridge.js selection payloads (CHOOSE_THIS, EXPAND_SELECTION, INCLUDE_SIMILAR, bridge click). */
fun parseSelectorPayload(json: String): List<Pair<TargetDescriptor, Boolean>> {
    return runCatching {
        val root = appJson.parseToJsonElement(json).jsonObject
        val arr = root["selected"]?.jsonArray ?: return emptyList()
        arr.mapNotNull { el ->
            val obj = el.jsonObject
            val exclude = obj["exclude"]?.jsonPrimitive?.booleanOrNull ?: false
            val d = obj["descriptor"]?.jsonObject ?: return@mapNotNull null
            fun str(k: String) = d[k]?.jsonPrimitive?.contentOrNull ?: ""
            val css = str("cssSelector").ifBlank { obj["css"]?.jsonPrimitive?.contentOrNull ?: "" }
            if (css.isBlank()) return@mapNotNull null
            Pair(
                TargetDescriptor(
                    cssSelector = css,
                    xpath = str("xpath"),
                    domPath = str("domPath"),
                    elementId = str("elementId"),
                    classes = str("classes"),
                    attributesJson = str("attributesJson").ifBlank { "{}" },
                    textFingerprint = str("textFingerprint"),
                    tagName = str("tagName"),
                    parentTag = str("parentTag"),
                    childCount = d["childCount"]?.jsonPrimitive?.intOrNull ?: 0,
                    previewText = str("previewText")
                ),
                exclude
            )
        }
    }.getOrDefault(emptyList())
}

