package io.github.titandrive.otterdo

import java.net.HttpURLConnection
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/** OpenAI's Chat Completions API, with the instructions Claude gets. */
class ChatGpt(key: String) : Assistant(key) {
    override val maker get() = Maker.CHATGPT
    override val root get() = "https://api.openai.com/v1"
    override val model get() = MODEL
    override val path get() = "/chat/completions"

    override fun sign(c: HttpURLConnection) = c.setRequestProperty("Authorization", "Bearer $key")

    /** A key limited to some of the API may be kept from looking a model up and still be good for questions: the test that follows tells. */
    override fun check() = try {
        super.check()
    } catch (e: AssistantException) {
        if (e.status != LIMITED) throw e else Unit
    }

    override fun ask(words: String, today: LocalDate, now: String, projects: List<Named>, labels: List<String>, choose: Boolean) = request(words, today, now, projects, labels, choose)
    override fun read(answer: JSONObject) = changes(answer)
    override fun wrong(status: Int, error: JSONObject?): AssistantException {
        val code = error?.str("code")
        val message = error?.str("message")
        return AssistantException(problem(status, code, error?.str("type"), message), when {
            spent(code, error?.str("type")) -> NO_CREDIT
            limited(status, message) -> LIMITED
            else -> status
        })
    }

    companion object {
        /** The quickest one, as with Claude. */
        const val MODEL = "gpt-6-luna"

        /** OpenAI answers 429 both for too many questions, which passes, and for no credit, which does not: told apart by this. */
        const val NO_CREDIT = 402
        /** The key is known, but not allowed this. */
        const val LIMITED = 403

        private fun spent(code: String?, type: String?) = type == "insufficient_quota" || code == "insufficient_quota" || code == "credit_balance_exhausted" || code?.endsWith("_limit_exceeded") == true && code != "rate_limit_exceeded"
        private fun limited(status: Int, message: String?) = (status == 401 || status == 403) && message != null && (message.contains("permission", true) || message.contains("scope", true))

        fun refused(key: String): String = when {
            key.startsWith("sk-ant-") -> "That is an Anthropic key. Choose Claude above to use it."
            !key.startsWith("sk-") -> "That isn\u2019t an OpenAI API key. They start with sk-. Did a password manager fill in your password?"
            key.startsWith("sk-admin") -> "That is an admin key. Yapper needs a normal API key."
            else -> "OpenAI doesn\u2019t know this key. It may be incomplete, disabled or deleted. Copy it again or create a new one."
        }

        fun problem(status: Int, code: String?, type: String?, message: String?): String = when {
            spent(code, type) -> "Your OpenAI account is out of credit or at its spending limit. A ChatGPT subscription doesn\u2019t cover this."
            limited(status, message) -> "This OpenAI key isn\u2019t allowed to do this. Create one with all permissions."
            status == 401 -> "OpenAI refused the API key. Check it in the widget\u2019s settings."
            status == 404 || code == "model_not_found" -> "This OpenAI key can\u2019t use $MODEL."
            status == 429 -> "Too many requests to ChatGPT just now. Try again in a minute."
            status >= 500 -> "ChatGPT is not available right now. Try again in a minute."
            else -> "ChatGPT refused the request (HTTP $status)" + (message?.let { ": ${it.take(200)}" } ?: ".")
        }

        fun request(words: String, today: LocalDate, now: String, projects: List<Named>, labels: List<String>, choose: Boolean = false): JSONObject {
            fun says(role: String, text: String) = JSONObject().put("role", role).put("content", text)
            return JSONObject()
                .put("model", MODEL)
                .put("max_completion_tokens", 16_000)
                // Without a think ahead of the answer, and nothing kept at OpenAI for later.
                .put("reasoning_effort", "none")
                .put("store", false)
                // Ahead of the queue, for twice the price of very little: these answers are waited for.
                .put("service_tier", "fast")
                .put("response_format", JSONObject().put("type", "json_object"))
                // What stays the same comes first: the API keeps that ready by itself.
                .put("messages", JSONArray().put(says("developer", Claude.steady(today, projects, labels, choose))).put(says("developer", "It is $now now.")).put(says("user", words)))
        }

        /** The changes in an [answer] of the Chat Completions API. */
        fun changes(answer: JSONObject): JSONArray {
            val choice = answer.optJSONArray("choices")?.optJSONObject(0)
            val message = choice?.optJSONObject("message")
            when {
                message?.str("refusal") != null || choice?.str("finish_reason") == "content_filter" -> throw AssistantException("ChatGPT declined to read this.")
                choice?.str("finish_reason") == "length" -> throw AssistantException("That was too much at once. Try it in two parts.")
                choice?.str("finish_reason") != "stop" -> throw AssistantException("ChatGPT did not finish its answer. Try again.")
            }
            return Claude.listed(message?.str("content").orEmpty()) ?: throw AssistantException("ChatGPT\u2019s answer could not be read.")
        }
    }
}
