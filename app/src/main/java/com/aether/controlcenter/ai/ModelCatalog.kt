package com.aether.controlcenter.ai

/**
 * Built-in GGUF model catalog.
 * Default = SmolLM2-135M-Instruct Q4_K_M (~100.5 MB), the smallest instruction-tuned GGUF
 * that loads fast on Android CPUs and supports chat templates for both chat and Jev-style decisions.
 * Users can always import their own .gguf (including Unsloth/Qwen multi-shard GGUFs), add a local path,
 * or download from any direct URL.
 */
data class ModelPreset(
    val id: String,
    val title: String,
    val subtitle: String,
    val fileName: String,
    val url: String,
    val approxSizeBytes: Long,
    val contextSize: Int = 4096,
    val isDefault: Boolean = false
)

object ModelCatalog {
    val presets = listOf(
        ModelPreset(
            id = "smollm2-135m",
            title = "SmolLM2 135M Instruct",
            subtitle = "Default tiny model • Q4_K_M • Fastest on any phone",
            fileName = "SmolLM2-135M-Instruct-Q4_K_M.gguf",
            url = "https://huggingface.co/bartowski/SmolLM2-135M-Instruct-GGUF/resolve/main/SmolLM2-135M-Instruct-Q4_K_M.gguf",
            approxSizeBytes = 105_454_432L,
            contextSize = 2048,
            isDefault = true
        ),
        ModelPreset(
            id = "smollm2-360m",
            title = "SmolLM2 360M Instruct",
            subtitle = "Small upgrade • Q4_K_M • Better reasoning",
            fileName = "SmolLM2-360M-Instruct-Q4_K_M.gguf",
            url = "https://huggingface.co/bartowski/SmolLM2-360M-Instruct-GGUF/resolve/main/SmolLM2-360M-Instruct-Q4_K_M.gguf",
            approxSizeBytes = 230_000_000L,
            contextSize = 4096
        ),
        ModelPreset(
            id = "qwen25-05b",
            title = "Qwen2.5 0.5B Instruct",
            subtitle = "Alibaba Qwen • Multilingual • Q4_K_M",
            fileName = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
            url = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
            approxSizeBytes = 491_400_032L,
            contextSize = 4096
        ),
        ModelPreset(
            id = "qwen25-15b",
            title = "Qwen2.5 1.5B Instruct",
            subtitle = "Higher quality Qwen • Needs ~2.5 GB free RAM",
            fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            url = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
            approxSizeBytes = 986_000_000L,
            contextSize = 4096
        )
    )

    val defaultPreset: ModelPreset = presets.first { it.isDefault }

    /** Returns mirror URLs to try if primary URL fails (useful where huggingface.co is blocked). */
    fun downloadMirrors(url: String): List<String> {
        val list = mutableListOf(url)
        if (url.contains("https://huggingface.co/")) {
            list.add(url.replace("https://huggingface.co/", "https://hf-mirror.com/"))
        }
        return list
    }

    fun fileNameFromUrl(url: String, fallback: String): String {
        val last = url.substringAfterLast('/').substringBefore('?').substringBefore('#')
        return if (last.endsWith(".gguf", ignoreCase = true) && last.isNotBlank()) last else fallback
    }
}
