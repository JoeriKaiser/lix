package com.lix.app.architecture

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Mechanical architecture and documentation-staleness fitness tests.
 * Runs in milliseconds inside testDebugUnitTest so structural rules do not depend on prose compliance.
 */
class RepoInvariantsTest {

    private val repoRoot: File by lazy {
        var dir = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (!File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile ?: break
        }
        check(File(dir, "settings.gradle.kts").exists()) {
            "Could not locate repo root containing settings.gradle.kts from ${System.getProperty("user.dir")}"
        }
        dir
    }

    @Test
    fun `domain pedagogy and phonetics packages remain pure Kotlin`() {
        val purePackages = listOf(
            "app/src/main/java/com/lix/app/domain",
            "app/src/main/java/com/lix/app/pedagogy",
            "app/src/main/java/com/lix/app/phonetics",
        )
        val forbiddenImport = Regex("^import\\s+(android\\.|androidx\\.|okhttp3\\.)")
        val violations = mutableListOf<String>()

        for (relDir in purePackages) {
            val dir = File(repoRoot, relDir)
            assertTrue("Missing expected pure package directory: $relDir", dir.isDirectory)
            dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
                file.readLines().forEachIndexed { idx, rawLine ->
                    val line = rawLine.trim()
                    if (forbiddenImport.containsMatchIn(line)) {
                        val rel = file.relativeTo(repoRoot).path
                        violations.add("$rel:${idx + 1} -> $line")
                    }
                }
            }
        }

        assertTrue(
            "Forbidden Android/Compose/OkHttp imports in pure-Kotlin packages:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `every Suppress annotation in main source documents its justification`() {
        val mainSrc = File(repoRoot, "app/src/main/java")
        val suppressRegex = Regex("@Suppress(?:Lint)?\\s*\\(")
        val violations = mutableListOf<String>()

        mainSrc.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val lines = file.readLines()
            lines.forEachIndexed { idx, line ->
                if (suppressRegex.containsMatchIn(line)) {
                    val hasInlineReason = line.contains("//")
                    val prevLine = lines.getOrNull(idx - 1)?.trim().orEmpty()
                    val hasPrecedingReason = prevLine.startsWith("//") || prevLine.endsWith("*/")
                    if (!hasInlineReason && !hasPrecedingReason) {
                        val rel = file.relativeTo(repoRoot).path
                        violations.add("$rel:${idx + 1} -> ${line.trim()}")
                    }
                }
            }
        }

        assertTrue(
            "Every @Suppress / @SuppressLint requires an inline or preceding-line justification comment:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun `source and test files never contain hardcoded Google API keys`() {
        val apiKeyPattern = Regex("AIza[0-9A-Za-z_-]{35}")
        val srcRoot = File(repoRoot, "app/src")
        val violations = mutableListOf<String>()

        srcRoot.walkTopDown()
            .filter { it.isFile && it.extension in setOf("kt", "java", "xml", "json", "tsv", "txt") }
            .forEach { file ->
                if (apiKeyPattern.containsMatchIn(file.readText())) {
                    violations.add(file.relativeTo(repoRoot).path)
                }
            }

        assertTrue(
            "Detected hardcoded API key literal in:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `AGENTS md links and make targets resolve to real files and Makefile targets`() {
        val agentsMd = File(repoRoot, "AGENTS.md")
        val makefile = File(repoRoot, "Makefile")
        assertTrue("AGENTS.md must exist", agentsMd.isFile)
        assertTrue("Makefile must exist", makefile.isFile)

        val text = agentsMd.readText()
        val missingPaths = mutableListOf<String>()

        // Check Markdown links [label](relative/path) excluding URLs and anchors.
        val linkRegex = Regex("\\[[^\\]]+]\\(([^)#\\s]+)(?:#[^)]*)?\\)")
        for (match in linkRegex.findAll(text)) {
            val target = match.groupValues[1]
            if (target.startsWith("http://") || target.startsWith("https://") || target.startsWith("mailto:")) continue
            if (!File(repoRoot, target).exists()) {
                missingPaths.add("Broken AGENTS.md link: $target")
            }
        }

        // Check every `make <target>` command mentioned in AGENTS.md against Makefile targets.
        val declaredTargets = Regex("^([a-zA-Z0-9_-]+):", RegexOption.MULTILINE)
            .findAll(makefile.readText())
            .map { it.groupValues[1] }
            .toSet()
        val makeCmdRegex = Regex("`make\\s+([a-zA-Z0-9_-]+)(?:\\s[^`]*)?`")
        for (match in makeCmdRegex.findAll(text)) {
            val target = match.groupValues[1]
            if (target !in declaredTargets) {
                missingPaths.add("Unknown Make target in AGENTS.md: `make $target` (declared: $declaredTargets)")
            }
        }

        assertTrue(
            "Stale references in AGENTS.md:\n${missingPaths.joinToString("\n")}",
            missingPaths.isEmpty(),
        )
    }
}
