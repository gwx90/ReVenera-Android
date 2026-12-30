package com.github.gwx90.revenera.feature.sources

import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.feature.sources.ui.SourcesViewModel
import com.github.gwx90.revenera.feature.sources.ui.readSourceScript
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.CharacterCodingException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val LIMIT = 4 * 1024 * 1024

class SourceFileImportTest {
    @Test
    fun preservesScriptAndAcceptsExactUtf8Limit() {
        val script = "class Example extends ComicSource { name = '漫画' }\n"
        assertEquals(script, readSourceScript(script.byteInputStream()))
        val exact = "a".repeat(LIMIT - 3) + "源"
        assertEquals(exact, readSourceScript(exact.byteInputStream()))
    }

    @Test
    fun rejectsExtraUtf8ByteWithoutReadingTheRest() {
        val bytes = ("a".repeat(LIMIT - 2) + "源").encodeToByteArray()
        val error = assertThrows(IllegalArgumentException::class.java) { readSourceScript(bytes.inputStream()) }
        assertTrue(error.message.orEmpty().contains("4 MiB"))
        val large = object : ByteArrayInputStream(bytes.copyOf(LIMIT + 8192)) {
            override fun available() = 0
            fun consumed() = pos
        }
        assertThrows(IllegalArgumentException::class.java) { readSourceScript(large) }
        assertEquals(LIMIT + 1, large.consumed())
    }

    @Test
    fun rejectsMissingBlankAndMalformedInput() {
        assertThrows(IllegalStateException::class.java) { readSourceScript(null) }
        assertThrows(IllegalArgumentException::class.java) { readSourceScript("  ".byteInputStream()) }
        assertThrows(CharacterCodingException::class.java) { readSourceScript(byteArrayOf(-1).inputStream()) }
    }

    @Test
    fun propagatesCancellationAndClosesStream() {
        val stream = object : InputStream() {
            var closed = false
            override fun read(): Int = throw CancellationException()
            override fun close() { closed = true }
        }
        assertThrows(CancellationException::class.java) { readSourceScript(stream) }
        assertTrue(stream.closed)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class PickerSourceFileImportTest {
    @Test
    fun reportsOversizeThenInstallsValidScript() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val resolver = app.contentResolver
        val uri = Uri.parse("content://documents/script")
        SourcesTestEnvironment(app).use { env ->
            Dispatchers.setMain(Dispatchers.Unconfined)
            val model = SourcesViewModel(env.repository)
            try {
                suspend fun importFile(input: InputStream) = withTimeout(10_000) {
                    shadowOf(resolver).registerInputStream(uri, input)
                    model.importScript(resolver, uri)
                    model.state.first { !it.busy && it.message != null }
                }
                val rejected = importFile(ByteArray(LIMIT + 1).inputStream())
                assertTrue(rejected.message.orEmpty().contains("4 MiB"))
                assertTrue(rejected.sources.isEmpty())
                model.consumeMessage()
                val script = "class Demo extends ComicSource {key='sample'; name='漫画'; version='1.0.0'}"
                val installed = importFile(script.byteInputStream())
                assertEquals("sample", installed.sources.single().key)
                assertEquals("已安装 漫画", installed.message)
            } finally {
                model.viewModelScope.cancel()
                Dispatchers.resetMain()
            }
        }
    }
}
