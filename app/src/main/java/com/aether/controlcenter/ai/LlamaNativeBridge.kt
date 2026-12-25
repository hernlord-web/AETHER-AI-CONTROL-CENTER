package com.aether.controlcenter.ai

object LlamaNativeBridge {
    @Volatile private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (!loaded) {
                System.loadLibrary("aether-llama")
                loaded = true
            }
        }
    }

    private external fun nativeInit(nativeLibDir: String)
    private external fun nativeLoad(modelPath: String): Int
    private external fun nativePrepare(nCtx: Int, nThreads: Int): Int
    private external fun nativeSetSampling(temp: Float, topP: Float, topK: Int, penaltyRepeat: Float)
    private external fun nativeSystemInfo(): String
    private external fun nativeProcessSystemPrompt(systemPrompt: String): Int
    private external fun nativeProcessUserPrompt(userPrompt: String, predictLength: Int): Int
    private external fun nativeGenerateNextToken(): String?
    private external fun nativeScoreChoices(systemPrompt: String, userPrompt: String, choices: Array<String>, biases: FloatArray?): FloatArray?
    private external fun nativeResetConversation()
    private external fun nativeUnload()
    private external fun nativeShutdown()

    fun initNative(nativeLibDir: String) { ensureLoaded(); nativeInit(nativeLibDir) }
    fun loadNative(path: String): Int { ensureLoaded(); return nativeLoad(path) }
    fun prepareNative(ctx: Int, threads: Int): Int { ensureLoaded(); return nativePrepare(ctx, threads) }
    fun setSamplingNative(temp: Float, topP: Float, topK: Int, penaltyRepeat: Float) { ensureLoaded(); nativeSetSampling(temp, topP, topK, penaltyRepeat) }
    fun systemInfoNative(): String { ensureLoaded(); return nativeSystemInfo() }
    fun processSystemPromptNative(prompt: String): Int { ensureLoaded(); return nativeProcessSystemPrompt(prompt) }
    fun processUserPromptNative(prompt: String, predict: Int): Int { ensureLoaded(); return nativeProcessUserPrompt(prompt, predict) }
    fun nextTokenNative(): String? { ensureLoaded(); return nativeGenerateNextToken() }
    fun scoreChoicesNative(systemPrompt: String, userPrompt: String, choices: Array<String>, biases: FloatArray?): FloatArray? { ensureLoaded(); return nativeScoreChoices(systemPrompt, userPrompt, choices, biases) }
    fun resetConversationNative() { ensureLoaded(); nativeResetConversation() }
    fun unloadNative() { ensureLoaded(); nativeUnload() }
    fun shutdownNative() { ensureLoaded(); nativeShutdown() }
}
