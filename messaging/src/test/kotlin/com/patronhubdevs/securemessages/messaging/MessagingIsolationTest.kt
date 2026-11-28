package com.patronhubdevs.securemessages.messaging

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** :messaging must stay pure JVM: no Android, UI, network or third-party crypto, and no logging of secrets. */
class MessagingIsolationTest {
    private val sources: List<File> by lazy {
        File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    private val forbidden = listOf(
        "import android.", "import androidx.", "import java.net.", "import javax.net.", "import okhttp3.", "HttpURLConnection",
        "android.util.Log", "println(", "org.bouncycastle", "Math.random", "java.util.Random",
    )

    @Test
    fun `sources are discovered so the guard is not vacuous`() {
        assertTrue(sources.size >= 6, "found ${sources.size}")
    }

    @Test
    fun `no forbidden references`() {
        val violations = sources.flatMap { f -> val t = f.readText(); forbidden.filter { t.contains(it) }.map { "${f.name}: $it" } }
        assertTrue(violations.isEmpty(), "$violations")
    }
}
