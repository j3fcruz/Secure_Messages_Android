package com.patronhubdevs.securemessages.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Architectural guard: :core must stay free of Android, UI and network code.
 * Gradle runs tests with the module directory as the working directory.
 */
class CoreIsolationTest {

    private val sources: List<File> by lazy {
        File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    private val forbidden = listOf(
        "import android.",
        "import androidx.",
        "import java.net.",
        "import javax.net.",
        "import okhttp3.",
        "import java.net.http.",
        "HttpURLConnection",
        "android.util.Log",
    )

    @Test
    fun `core sources are discovered so the guard is not vacuous`() {
        assertTrue(sources.size >= 10, "expected core sources under src/main/kotlin, found ${sources.size}")
    }

    @Test
    fun `core has no android ui or network references`() {
        val violations = sources.flatMap { file ->
            val text = file.readText()
            forbidden.filter { text.contains(it) }.map { "${file.name}: $it" }
        }
        assertTrue(violations.isEmpty(), "forbidden references in :core -> $violations")
    }
}
