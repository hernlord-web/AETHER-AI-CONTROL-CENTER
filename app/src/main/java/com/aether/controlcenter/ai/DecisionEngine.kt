package com.aether.controlcenter.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.exp

enum class DecisionTask(
    val key: String,
    val title: String,
    val labels: List<String>,
    val instruction: String
) {
    COMMENT_OR_REQUEST(
        "comment_request",
        "Comment / Request / Spam",
        listOf("COMMENT", "REQUEST", "SPAM", "QUESTION"),
        "Classify the user's incoming message. REQUEST asks the assistant to do something or take an action; QUESTION asks for information; COMMENT is feedback, praise, or general remark; SPAM is unsolicited promotion, scam, or junk. Reply with exactly one label: COMMENT, REQUEST, QUESTION, or SPAM."
    ),
    MODERATION(
        "moderation",
        "Content Moderation",
        listOf("ALLOW", "REVIEW", "BLOCK"),
        "Moderate the incoming content. Choose BLOCK for clearly abusive, illegal, or scam content, REVIEW for borderline content needing human approval, ALLOW for safe content. Reply with one label: ALLOW, REVIEW, or BLOCK."
    ),
    PRIORITY(
        "priority",
        "Request Priority",
        listOf("URGENT", "HIGH", "NORMAL", "LOW"),
        "Assign processing priority to the user request. Reply with one label: URGENT, HIGH, NORMAL, or LOW."
    ),
    ROUTE(
        "route",
        "Task Routing",
        listOf("CHAT", "SEARCH", "CODE", "SUMMARIZE"),
        "Route this request to the best pipeline: CODE for programming/debugging, SEARCH for current/fresh facts on the web, SUMMARIZE for long text or links summarization, CHAT for everything else. Reply with one label."
    ),
    SENTIMENT(
        "sentiment",
        "Sentiment",
        listOf("POSITIVE", "NEUTRAL", "NEGATIVE"),
        "Classify sentiment of the text. Reply with one label: POSITIVE, NEUTRAL, or NEGATIVE."
    )
}

data class DecisionResult(
    val label: String,
    val confidence: Float,
    val scores: Map<String, Float>,
    val latencyMs: Long,
    val method: String,
    val modelName: String
)

data class DecisionHeadSpec(
    val labels: List<String>? = null,
    val bias: Map<String, Float> = emptyMap(),
    val instruction: String? = null
) {
    companion object {
        fun parse(jsonText: String): DecisionHeadSpec? = runCatching {
            val obj = JSONObject(jsonText)
            val arr = obj.optJSONArray("labels") ?: obj.optJSONArray("allowed_labels")
            val labels = if (arr != null) (0 until arr.length()).map { arr.getString(it).uppercase(Locale.US) } else null
            val biasObj = obj.optJSONObject("bias")
            val bias = mutableMapOf<String, Float>()
            if (biasObj != null) {
                val keys = biasObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    bias[k.uppercase(Locale.US)] = biasObj.getDouble(k).toFloat()
                }
            }
            DecisionHeadSpec(labels, bias, obj.optString("instruction").takeIf { it.isNotBlank() })
        }.getOrNull()
    }
}

/** Pure math + deterministic fallback logic for JEV decision heads (unit-test friendly). */
object JevMath {
    fun softmax(logits: List<Float>): List<Float> {
        if (logits.isEmpty()) return emptyList()
        val maxLogit = logits.max()
        val exps = logits.map { exp((it - maxLogit).toDouble()).toFloat() }
        val sum = exps.sum().takeIf { it > 1e-12f } ?: return exps.map { 1f / exps.size }
        return exps.map { it / sum }
    }

    fun distributionFromLogits(labels: List<String>, logits: FloatArray?): Map<String, Float> {
        if (logits == null || logits.size != labels.size) return emptyMap()
        val probs = softmax(labels.mapIndexed { i, _ -> logits[i] })
        return labels.indices.associate { labels[it] to probs[it] }
    }

    fun argmaxLabel(labels: List<String>, scores: Map<String, Float>): String =
        labels.maxByOrNull { scores[it] ?: -1f } ?: labels.first()

    fun heuristic(text: String, task: DecisionTask): Map<String, Float> {
        val t = text.lowercase(Locale.US)
        val scores = task.labels.associateWith { 0.05f }.toMutableMap()
        fun add(label: String, w: Float) { if (scores.containsKey(label)) scores[label] = scores[label]!! + w }

        when (task) {
            DecisionTask.COMMENT_OR_REQUEST -> {
                val reqWords = listOf("please", "can you", "could you", "make ", "build", "create", "generate", "fix ", "write ", "add ", "implement", "download", "run ", "send ", "لطفا", "بساز", "درست کن", "می‌خواهم", "میخواهم", "帮我", "请")
                val spamWords = listOf("crypto airdrop", "free money", "click here", "buy now", "promo code", "100% profit", "investment return", "استخراج رایگان", "کلیک کنید")
                val qWords = listOf("?", "why ", "how ", "what ", "when ", "where ", "چرا", "چگونه", "چطور", "چیست", "چه ")
                reqWords.forEach { if (t.contains(it)) add("REQUEST", 0.55f) }
                if (t.contains("?") || t.contains("؟")) add("QUESTION", 0.45f)
                qWords.forEach { if (t.contains(it)) add("QUESTION", 0.25f) }
                spamWords.forEach { if (t.contains(it)) add("SPAM", 0.85f) }
                if (listOf("thanks", "thank you", "great", "love", "awesome", "nice", "مرسی", "دمت گرم", "عالی").any { t.contains(it) }) add("COMMENT", 0.6f)
                if (scores.values.max() <= 0.1f) {
                    add("COMMENT", 0.4f)
                    if (t.length > 40) add("REQUEST", 0.2f)
                }
            }
            DecisionTask.MODERATION -> {
                val bad = listOf("kill yourself", "scam", "phishing", "fraud", "hack you", "free money")
                val borderline = listOf("hate", "idiot", "stupid", "damn", "bullshit")
                bad.forEach { if (t.contains(it)) add("BLOCK", 1.0f) }
                borderline.forEach { if (t.contains(it)) add("REVIEW", 0.7f) }
                if (scores.values.max() <= 0.1f) add("ALLOW", 0.9f)
            }
            DecisionTask.PRIORITY -> {
                val urg = listOf("urgent", "asap", "emergency", "crash", "cannot login", "can't access", "immediately", "فوری")
                val hi = listOf("soon", "important", "need", "broken", "error", "failed")
                urg.forEach { if (t.contains(it)) add("URGENT", 0.9f) }
                hi.forEach { if (t.contains(it)) add("HIGH", 0.5f) }
                if (scores.values.max() <= 0.1f) add("NORMAL", 0.8f)
            }
            DecisionTask.ROUTE -> {
                val code = listOf("code", "kotlin", "python", "bug", "compile", "function", "error stack", "exception", "api", "json")
                val search = listOf("latest", "today", "news", "current price", "2026", "weather", "release")
                val sum = listOf("summarize", "summary", "tl;dr", "key points")
                code.forEach { if (t.contains(it)) add("CODE", 0.65f) }
                search.forEach { if (t.contains(it)) add("SEARCH", 0.65f) }
                sum.forEach { if (t.contains(it)) add("SUMMARIZE", 0.8f) }
                if (scores.values.max() <= 0.1f) add("CHAT", 0.8f)
            }
            DecisionTask.SENTIMENT -> {
                listOf("thanks", "great", "love", "awesome", "excellent", "good", "عالی", "ممنون").forEach { if (t.contains(it)) add("POSITIVE", 0.7f) }
                listOf("bad", "terrible", "worst", "hate", "broken", "useless", "awful", "خراب", "بد").forEach { if (t.contains(it)) add("NEGATIVE", 0.7f) }
                if (scores.values.max() <= 0.1f) add("NEUTRAL", 0.8f)
            }
        }
        val total = scores.values.sum()
        return scores.mapValues { it.value / total }
    }
}

/**
 * JEV-inspired Decision Model Engine for comment/request processing.
 *
 * Uses constrained next-token scoring over allowed decision labels on the local GGUF model
 * (llama.cpp logits + optional decision_head.json biases), with a fast deterministic fallback
 * when no local model is loaded so queue processing never stalls.
 */
class DecisionEngine(
    private val context: Context,
    private val db: com.aether.controlcenter.data.db.AetherDatabase,
    private val modelManager: ModelManagerService,
    private val aiEngine: AIModelEngine
) {
    suspend fun decide(
        text: String,
        task: DecisionTask = DecisionTask.COMMENT_OR_REQUEST,
        customLabels: List<String>? = null,
        head: DecisionHeadSpec? = null
    ): DecisionResult = withContext(Dispatchers.Default) {
        val start = System.currentTimeMillis()
        val cleanText = text.trim().ifBlank { "(empty message)" }.take(3000)
        val labels = (customLabels?.takeIf { it.isNotEmpty() } ?: head?.labels ?: task.labels)
            .map { it.trim().uppercase(Locale.US) }.distinct().take(16)

        val headFromDisk = runCatching { loadAdjacentDecisionHead() }.getOrNull()
        val effectiveHead = head ?: headFromDisk
        val sys = (effectiveHead?.instruction ?: task.instruction)
        val biases = if (effectiveHead != null && effectiveHead.bias.isNotEmpty()) {
            FloatArray(labels.size) { effectiveHead.bias[labels[it]] ?: 0f }
        } else null

        // Ensure a local GGUF model is loaded when one exists in the library (no surprise network downloads).
        val hasLocalModel = db.modelDao().listAll().any { File(it.path).isFile }
        if (hasLocalModel && !aiEngine.state.value.isModelLoaded) {
            runCatching { modelManager.ensureLoaded() }
        }

        if (aiEngine.state.value.isModelLoaded) {
            val logits = aiEngine.scoreChoices(sys, cleanText, labels, biases)
            val dist = JevMath.distributionFromLogits(labels, logits)
            if (dist.isNotEmpty()) {
                val best = labels.maxByOrNull { dist[it] ?: 0f } ?: labels.first()
                return@withContext DecisionResult(
                    label = best,
                    confidence = dist[best] ?: 0f,
                    scores = dist,
                    latencyMs = System.currentTimeMillis() - start,
                    method = "GGUF_JEV_LOGIT",
                    modelName = aiEngine.state.value.modelName
                )
            }
        }

        val h = JevMath.heuristic(cleanText, task).let { m ->
            labels.associateWith { m[it] ?: 0.01f }
        }
        val normSum = h.values.sum().takeIf { it > 0 } ?: 1f
        val norm = h.mapValues { it.value / normSum }
        val best = labels.maxByOrNull { norm[it] ?: 0f } ?: labels.first()
        DecisionResult(
            label = best,
            confidence = norm[best] ?: 0f,
            scores = norm,
            latencyMs = System.currentTimeMillis() - start,
            method = "HEURISTIC_FALLBACK",
            modelName = "Rule prior (load a GGUF model for neural logits)"
        )
    }

    suspend fun loadAdjacentDecisionHead(): DecisionHeadSpec? {
        val modelId = aiEngine.state.value.modelId ?: return null
        val entity = db.modelDao().getById(modelId) ?: return null
        val f = java.io.File(java.io.File(entity.path).parentFile ?: java.io.File("."), "decision_head.json")
        if (!f.isFile) return null
        return DecisionHeadSpec.parse(f.readText())
    }

    fun parseHeadJson(text: String): DecisionHeadSpec? = DecisionHeadSpec.parse(text)

    suspend fun triageIncoming(text: String, headJson: String? = null): DecisionResult =
        decide(text, DecisionTask.COMMENT_OR_REQUEST, head = headJson?.let { DecisionHeadSpec.parse(it) })
}

object DecisionSettings {
    private const val PREF = "aether_decision_prefs"
    private const val KEY_TRIAGE = "jev_auto_triage_enabled"
    fun autoTriageEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY_TRIAGE, true)
    fun setAutoTriageEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KEY_TRIAGE, enabled).apply()
    }
}
