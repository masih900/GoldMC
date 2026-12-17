package com.goldmc.launcher

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MinecraftLaunchArgumentsTest {
    private val parser = MinecraftLaunchArguments()

    @Test
    fun expandsSimpleJvmAndGameArgumentsInOrder() {
        val metadata = JSONObject().put("arguments", JSONObject()
            .put("jvm", JSONArray().put("-Duser=${'$'}{auth_player_name}"))
            .put("game", JSONArray().put("--username").put("${'$'}{auth_player_name}")))
        val result = parser.expand(metadata, mapOf("auth_player_name" to "Alex"))
        assertEquals(listOf("-Duser=Alex", "--username", "Alex"), result.arguments)
        assertTrue(result.unresolvedPlaceholders.isEmpty())
    }

    @Test
    fun appliesLastMatchingRuleAndRejectsOtherPlatform() {
        val entries = JSONArray()
            .put(JSONObject().put("rules", JSONArray().put(JSONObject()
                .put("action", "allow").put("os", JSONObject().put("name", "linux"))))
                .put("value", "-Dplatform=linux"))
            .put(JSONObject().put("rules", JSONArray().put(JSONObject()
                .put("action", "disallow").put("os", JSONObject().put("name", "windows"))))
                .put("value", "-Dwindows-only"))
        val result = parser.expand(JSONObject().put("arguments", JSONObject().put("jvm", entries)), emptyMap())
        assertEquals(listOf("-Dplatform=linux"), result.arguments)
        assertEquals(1, result.rejectedByRules.size)
    }

    @Test
    fun reportsUnresolvedPlaceholdersInsteadOfSilentlyDroppingThem() {
        val result = parser.expand(
            JSONObject().put("arguments", JSONObject().put("game", JSONArray().put("${'$'}{missing_value}"))),
            emptyMap()
        )
        assertEquals(listOf("${'$'}{missing_value}"), result.arguments)
        assertEquals(listOf("missing_value"), result.unresolvedPlaceholders)
    }

    @Test
    fun expandsArrayValuedRuleEntries() {
        val entry = JSONObject().put("rules", JSONArray().put(JSONObject().put("action", "allow")))
            .put("value", JSONArray().put("--width").put("1280"))
        val result = parser.expand(JSONObject().put("arguments", JSONObject()
            .put("game", JSONArray().put(entry))), emptyMap())
        assertEquals(listOf("--width", "1280"), result.arguments)
    }

    @Test
    fun tokenizesLegacyArgumentsWithQuotedSpacesAndEscapes() {
        val metadata = JSONObject().put("minecraftArguments", "--username \"Alex Player\" --demo escaped\\ value")
        val result = parser.legacyGameArguments(metadata, emptyMap())
        assertEquals(listOf("--username", "Alex Player", "--demo", "escaped value"), result.arguments)
        assertTrue(result.unresolvedPlaceholders.isEmpty())
    }

    @Test
    fun lastMatchingRuleWinsWithinOneEntry() {
        val rules = JSONArray()
            .put(JSONObject().put("action", "allow").put("os", JSONObject().put("name", "linux")))
            .put(JSONObject().put("action", "disallow").put("os", JSONObject().put("name", "linux")))
            .put(JSONObject().put("action", "allow").put("os", JSONObject().put("name", "windows")))
        val entry = JSONObject().put("rules", rules).put("value", "-Dmust-not-appear")
        val result = parser.expand(JSONObject().put("arguments", JSONObject()
            .put("jvm", JSONArray().put(entry))), emptyMap())
        assertTrue(result.arguments.isEmpty())
        assertEquals(1, result.rejectedByRules.size)
    }

    @Test
    fun evaluatesFeatureRulesAgainstExplicitEnvironment() {
        val entry = JSONObject().put("rules", JSONArray().put(JSONObject()
            .put("action", "allow").put("features", JSONObject().put("has_custom_resolution", true))))
            .put("value", "--custom-resolution")
        val metadata = JSONObject().put("arguments", JSONObject().put("game", JSONArray().put(entry)))
        val disabled = parser.expand(metadata, emptyMap(), MinecraftLaunchArguments.Environment(
            features = mapOf("has_custom_resolution" to false)))
        val enabled = parser.expand(metadata, emptyMap(), MinecraftLaunchArguments.Environment(
            features = mapOf("has_custom_resolution" to true)))
        assertTrue(disabled.arguments.isEmpty())
        assertEquals(listOf("--custom-resolution"), enabled.arguments)
    }

    @Test
    fun preservesTrailingBackslashInLegacyArguments() {
        val result = parser.legacyGameArguments(JSONObject()
            .put("minecraftArguments", "--path ending\\"), emptyMap())
        assertEquals(listOf("--path", "ending\\"), result.arguments)
    }

    @Test
    fun reportsMissingLegacyArguments() {
        val result = parser.legacyGameArguments(JSONObject(), emptyMap())
        assertTrue(result.arguments.isEmpty())
        assertEquals(1, result.rejectedByRules.size)
    }
}
