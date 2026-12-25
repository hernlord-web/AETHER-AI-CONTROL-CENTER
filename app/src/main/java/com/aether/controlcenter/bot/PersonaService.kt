package com.aether.controlcenter.bot

import com.aether.controlcenter.ai.AIModelEngine
import com.aether.controlcenter.ai.InferenceConfig
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.data.db.PersonaEntity
import com.aether.controlcenter.knowledge.KnowledgeEngine
import com.aether.controlcenter.security.Permission
import com.aether.controlcenter.security.ZeroTrust
import java.util.UUID

class PersonaService(
    private val db: AetherDatabase,
    private val aiEngine: AIModelEngine,
    private val knowledgeEngine: KnowledgeEngine,
    private val zeroTrust: ZeroTrust
) {
    suspend fun save(p: PersonaEntity): Result<PersonaEntity> = runCatching {
        zeroTrust.authorize(Permission.MANAGE_BOTS, "save persona")
        require(p.name.isNotBlank()) { "Persona name is required" }
        require(p.systemPrompt.isNotBlank()) { "System prompt is required" }
        db.personaDao().upsert(p)
        p
    }

    suspend fun createDefaultIfEmpty() {
        if (db.personaDao().listAll().isEmpty()) {
            val default = PersonaEntity(
                id = UUID.randomUUID().toString(),
                name = "Aether Assistant",
                description = "Balanced technical assistant for messaging and research.",
                systemPrompt = "You are Aether, a concise, accurate and helpful AI assistant. Answer directly and cite retrieved sources when provided.",
                traits = "Helpful, rigorous, calm",
                tone = "Clear and friendly",
                language = "English",
                responseStyle = "Concise and structured",
                isActive = true
            )
            db.personaDao().upsert(default)
        }
    }

    suspend fun activate(id: String) {
        zeroTrust.authorize(Permission.MANAGE_BOTS, "activate persona")
        db.personaDao().clearActive(id)
        db.personaDao().getById(id)?.let { db.personaDao().upsert(it.copy(isActive = true)) }
    }

    suspend fun duplicate(p: PersonaEntity): PersonaEntity {
        zeroTrust.authorize(Permission.MANAGE_BOTS, "duplicate persona")
        val copy = p.copy(id = UUID.randomUUID().toString(), name = "${p.name} (Copy)", isActive = false, createdAt = System.currentTimeMillis())
        db.personaDao().upsert(copy)
        return copy
    }

    suspend fun delete(p: PersonaEntity) {
        zeroTrust.authorize(Permission.MANAGE_BOTS, "delete persona")
        db.personaDao().delete(p)
    }

    suspend fun assignToBot(personaId: String, botId: String) {
        zeroTrust.authorize(Permission.MANAGE_BOTS, "assign persona to bot")
        val bot = db.botDao().getById(botId) ?: throw IllegalArgumentException("Bot not found")
        db.botDao().upsert(bot.copy(personaId = personaId))
    }

    suspend fun preview(persona: PersonaEntity, sampleUserMessage: String, onToken: suspend (String) -> Unit = {}): Result<String> {
        zeroTrust.authorize(Permission.RUN_AI, "preview persona")
        if (!aiEngine.state.value.isModelLoaded) return Result.failure(IllegalStateException("Load a GGUF model in AI Studio before previewing a persona"))
        return runCatching {
            val chunks = if (persona.allowKnowledge) knowledgeEngine.retrieve(sampleUserMessage, 3, persona = persona, forAdmin = false) else emptyList()
            val sys = buildString {
                append(persona.systemPrompt)
                append("\nTone: ${persona.tone}\nLanguage: ${persona.language}\nStyle: ${persona.responseStyle}")
                if (persona.traits.isNotBlank()) append("\nTraits: ${persona.traits}")
                if (persona.behaviorRules.isNotBlank()) append("\nBehavior rules: ${persona.behaviorRules}")
                val rag = knowledgeEngine.formatRagContext(chunks)
                if (rag.isNotBlank()) append("\n\n").append(rag)
            }
            val out = StringBuilder()
            aiEngine.generate(sampleUserMessage, sys, InferenceConfig(maxTokens = 256)).collect {
                out.append(it)
                onToken(it)
            }
            out.toString()
        }
    }
}
