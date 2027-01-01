package app.sally.core

import org.json.JSONObject

/**
 * Gemini's own form of a chat. Google also has an address in the common form,
 * but its newer keys, which start with "AQ.", are reported to fail there.
 */
internal class Google {
    private var calls = 0
    private var said = false

    /** One piece of an answer, in the common form that the rest of Sally reads. */
    fun common(part: JSONObject): JSONObject {
        if (part.has("error")) return part
        val first = part.optJSONArray("candidates")?.optJSONObject(0)
        val pieces = first?.optJSONObject("content")?.optJSONArray("parts")?.objects().orEmpty().filter { !it.optBoolean("thought") }
        val text = pieces.mapNotNull { it.text("text") }.joinToString("")
        val uses = pieces.filter { it.has("functionCall") }.map {
            val call = it.getJSONObject("functionCall")
            val at = calls++
            json(
                "index" to at, "id" to "google-$at",
                // The whole piece goes back as it came, because Gemini signs it.
                "extra_content" to json("google" to json("part" to it)),
                "function" to json("name" to call.text("name"), "arguments" to (call.optJSONObject("args") ?: JSONObject()).toString()),
            )
        }
        if (text.isNotEmpty() || uses.isNotEmpty()) said = true
        val end = first?.text("finishReason")
        val blocked = part.optJSONObject("promptFeedback")?.text("blockReason") != null
        if (blocked || (!said && end in REFUSED)) throw ModelTrouble("$NAME won't answer that message, by its own safety rules.")

        val delta = json("content" to text)
        if (uses.isNotEmpty()) delta.put("tool_calls", list(uses))
        val whole = json("choices" to list(listOf(json("delta" to delta, "finish_reason" to end))))
        part.optJSONObject("usageMetadata")?.let {
            whole.put(
                "usage",
                json(
                    "prompt_tokens" to it.optInt("promptTokenCount"),
                    "completion_tokens" to it.optInt("candidatesTokenCount") + it.optInt("thoughtsTokenCount"),
                    "total_tokens" to it.optInt("totalTokenCount"),
                    "prompt_tokens_details" to json("cached_tokens" to it.optInt("cachedContentTokenCount")),
                ),
            )
        }
        return whole
    }

    companion object {
        const val NAME = "Google Gemini"
        private const val HOST = "generativelanguage.googleapis.com"
        // As in Mika's GeminiModel.kt, Apache-2.0: see phone/licences/mika.txt.
        private const val UNSIGNED = "skip_thought_signature_validator"
        private val OTHER = Regex("-(tts|image|banana|embedding|live|transcribe|robotics|omni|audio|decision)|lyria|genie|veo-|aqa")
        private val REFUSED = setOf("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "RECITATION", "SPII")

        /** Its own address, when [address] is Google's. */
        fun address(address: String): String? = when {
            address.endsWith("/v1beta/openai") -> address.removeSuffix("/openai")
            Model.host(address) == HOST -> "https://$HOST/v1beta"
            else -> null
        }

        /** The models that can chat. */
        fun names(answer: JSONObject) = answer.optJSONArray("models")?.objects().orEmpty()
            .filter { "generateContent" in it.optJSONArray("supportedGenerationMethods")?.toString().orEmpty() }
            .mapNotNull { it.text("name") }
            // Google lists its voice, picture and music makers here too.
            .filterNot { OTHER.containsMatchIn(it) }

        /** [messages] and [tools] are in the common form. */
        fun body(messages: List<JSONObject>, tools: List<JSONObject>, quick: Boolean = false): JSONObject {
            val rules = mutableListOf<JSONObject>()
            val contents = mutableListOf<JSONObject>()
            val calls = mutableMapOf<String, JSONObject>()
            // Several messages in a row from one side become one.
            fun add(role: String, part: JSONObject) {
                if (contents.lastOrNull()?.text("role") != role) contents += json("role" to role, "parts" to list(emptyList()))
                contents.last().getJSONArray("parts").put(part)
            }

            for (message in messages) {
                val text = message.text("content").orEmpty()
                when (message.text("role")) {
                    "system" -> rules += json("text" to text)
                    "assistant" -> {
                        if (text.isNotEmpty()) add("model", json("text" to text))
                        for ((at, use) in message.optJSONArray("tool_calls")?.objects().orEmpty().withIndex()) {
                            val function = use.getJSONObject("function")
                            val part = use.optJSONObject("extra_content")?.optJSONObject("google")?.optJSONObject("part")
                                // Another provider made this call, so Google's own sign for "not signed by me" stands in.
                                ?: json(
                                    "functionCall" to json("name" to function.text("name"), "args" to JSONObject(function.getString("arguments"))),
                                    "thoughtSignature" to UNSIGNED.takeIf { at == 0 },
                                )
                            calls[use.getString("id")] = part.getJSONObject("functionCall")
                            add("model", part)
                        }
                    }
                    "tool" -> {
                        val call = calls[message.text("tool_call_id")] ?: continue
                        val answer = json("name" to call.text("name"), "response" to json("result" to text))
                        call.text("id")?.let { answer.put("id", it) }
                        add("user", json("functionResponse" to answer))
                    }
                    else -> {
                        val parts = message.optJSONArray("content")
                        if (parts == null) add("user", json("text" to text))
                        else for (part in parts.objects()) {
                            val picture = part.optJSONObject("image_url")?.text("url")
                            if (picture == null) add("user", json("text" to part.text("text").orEmpty()))
                            else add("user", json("inlineData" to json("mimeType" to "image/jpeg", "data" to picture.substringAfter("base64,"))))
                        }
                    }
                }
            }
            if (contents.firstOrNull()?.text("role") == "model") {
                contents.add(0, json("role" to "user", "parts" to list(listOf(json("text" to "[The start of this chat is left out.]")))))
            }

            val body = json("contents" to list(contents))
            if (quick) body.put("generationConfig", json("thinkingConfig" to json("thinkingLevel" to "low")))
            if (rules.isNotEmpty()) body.put("systemInstruction", json("parts" to list(rules)))
            if (tools.isNotEmpty()) {
                val known = tools.map { it.getJSONObject("function") }.map {
                    json("name" to it.text("name"), "description" to it.text("description"), "parametersJsonSchema" to it.get("parameters"))
                }
                body.put("tools", list(listOf(json("functionDeclarations" to list(known)))))
            }
            return body
        }
    }
}
