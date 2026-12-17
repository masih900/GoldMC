package com.goldmc.launcher

import org.json.JSONArray
import org.json.JSONObject

/**
 * Expands the argument structures used by modern Minecraft version manifests.
 * Rules are evaluated for Android/Linux; unresolved placeholders are reported rather
 * than silently passed to Java.
 */
class MinecraftLaunchArguments {
    data class Environment(
        val osName: String = "linux",
        val osVersion: String = "Android",
        val architecture: String = System.getProperty("os.arch") ?: "aarch64",
        val features: Map<String, Boolean> = emptyMap(),
    )

    data class Expansion(
        val arguments: List<String>,
        val unresolvedPlaceholders: List<String>,
        val rejectedByRules: List<String>,
    )

    fun expand(
        metadata: JSONObject,
        placeholders: Map<String, String>,
        environment: Environment = Environment(),
    ): Expansion {
        val args = metadata.optJSONObject("arguments") ?: return Expansion(
            emptyList(), emptyList(), listOf("Legacy Minecraft arguments require the legacy argument parser.")
        )
        val unresolved = linkedSetOf<String>()
        val rejected = mutableListOf<String>()
        val result = mutableListOf<String>()
        val game = args.optJSONArray("game")
        val jvm = args.optJSONArray("jvm")
        listOfNotNull(jvm, game).forEach { array ->
            for (index in 0 until array.length()) {
                val item = array.get(index)
                when (item) {
                    is String -> result += substitute(item, placeholders, unresolved)
                    is JSONObject -> {
                        if (isAllowed(item.optJSONArray("rules"), environment)) {
                            val value = item.opt("value")
                            when (value) {
                                is String -> result += substitute(value, placeholders, unresolved)
                                is JSONArray -> for (i in 0 until value.length()) {
                                    value.optString(i).takeIf { it.isNotBlank() }?.let {
                                        result += substitute(it, placeholders, unresolved)
                                    }
                                }
                            }
                        } else {
                            rejected += "Argument entry $index was excluded by platform rules."
                        }
                    }
                }
            }
        }
        return Expansion(result, unresolved.toList(), rejected)
    }

    fun legacyGameArguments(
        metadata: JSONObject,
        placeholders: Map<String, String>,
    ): Expansion {
        val unresolved = linkedSetOf<String>()
        val raw = metadata.optString("minecraftArguments")
        if (raw.isBlank()) return Expansion(emptyList(), emptyList(), listOf("No legacy minecraftArguments field."))
        val tokens = tokenizeLegacy(raw)
        return Expansion(tokens.map { substitute(it, placeholders, unresolved) }, unresolved.toList(), emptyList())
    }

    private fun isAllowed(rules: JSONArray?, env: Environment): Boolean {
        if (rules == null || rules.length() == 0) return true
        var allowed = false
        for (index in 0 until rules.length()) {
            val rule = rules.optJSONObject(index) ?: continue
            val os = rule.optJSONObject("os")
            val osMatches = os == null ||
                (os.optString("name").takeIf { it.isNotBlank() }?.equals(env.osName, true) != false &&
                 os.optString("arch").takeIf { it.isNotBlank() }?.let { env.architecture.contains(it, true) } != false)
            val features = rule.optJSONObject("features")
            val featureMatches = features == null || features.keys().asSequence().all { key ->
                features.optBoolean(key) == (env.features[key] == true)
            }
            if (osMatches && featureMatches) allowed = rule.optString("action") == "allow"
        }
        return allowed
    }

    private fun substitute(
        input: String,
        values: Map<String, String>,
        unresolved: MutableSet<String>,
    ): String {
        val pattern = Regex("\\$\\{([^}]+)}")
        return pattern.replace(input) { match ->
            values[match.groupValues[1]] ?: run {
                unresolved += match.groupValues[1]
                match.value
            }
        }
    }

    private fun tokenizeLegacy(value: String): List<String> {
        val result = mutableListOf<String>()
        val token = StringBuilder()
        var quote: Char? = null
        var escaped = false
        for (char in value) {
            when {
                escaped -> { token.append(char); escaped = false }
                char.code == 92 -> escaped = true
                quote != null && char == quote -> quote = null
                quote != null -> token.append(char)
                char == '"' || char.code == 39 -> quote = char
                char.isWhitespace() -> if (token.isNotEmpty()) {
                    result += token.toString()
                    token.clear()
                }
                else -> token.append(char)
            }
        }
        if (escaped) token.append('\\')
        if (token.isNotEmpty()) result += token.toString()
        return result
    }
}
