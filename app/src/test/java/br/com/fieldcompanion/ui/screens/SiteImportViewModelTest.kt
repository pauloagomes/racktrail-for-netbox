package br.com.fieldcompanion.ui.screens

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.SiteImportError
import br.com.fieldcompanion.data.model.SiteImportResult
import br.com.fieldcompanion.data.model.SitePackageFile
import br.com.fieldcompanion.data.scan.SiteImportQrCode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The import dialog's model (issue #16): it needs a file and a valid import code, hands both to the
 * repository, asks again only to replace a newer copy, and forgets the code when the session
 * changes. Fictitious values only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SiteImportViewModelTest {
    private val resolver get() = ApplicationProvider.getApplicationContext<Application>().contentResolver
    private val model = SiteImportViewModel()
    private val file = Uri.parse("content://br.com.fieldcompanion.test/hq.rtsite")
    private val code = SiteImportQrCode.encode(ByteArray(32) { it.toByte() }, "0".repeat(64))

    @After fun clear() = model.reset()

    private class Repository(var answer: SiteImportResult) : FieldRepository by FakeFieldRepository(seedSampleData = false) {
        val calls = mutableListOf<Pair<String, Boolean>>()

        override suspend fun importSitePackage(
            file: SitePackageFile,
            code: SiteImportQrCode.Valid,
            replaceNewerCopy: Boolean,
        ): SiteImportResult {
            calls += code.fingerprint to replaceNewerCopy
            return answer
        }
    }

    /** Runs the main looper until [done] (the model reads the document's details off the main thread). */
    private fun waitFor(done: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!done()) {
            check(System.currentTimeMillis() < until) { "timed out; state: ${model.state}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun choosing() = model.state as SiteImportState.Choosing

    private fun ready(repository: Repository) {
        model.bind(repository)
        model.picked(resolver, file)
        waitFor { choosing().file != null }
        model.scanned(code)
    }

    @Test fun anInvalidCodeIsReportedAndNotKept() {
        model.bind(Repository(SiteImportResult.Refused(SiteImportError.EXPIRED)))
        model.scanned("nfc-login:v1?url=x")
        assertEquals(SiteImportQrCode.Error.INVALID_FORMAT, choosing().codeError)
        assertFalse(choosing().hasCode)
        model.scanned("racktrail-import:v2?k=x")
        assertEquals(SiteImportQrCode.Error.UNSUPPORTED_VERSION, choosing().codeError)
        model.scanned(code)
        assertTrue(choosing().hasCode)
        assertNull(choosing().codeError)
    }

    @Test fun theImportNeedsAFileAndACode() {
        val repository = Repository(SiteImportResult.Imported(1, "Fictitious HQ", 1_000, "field.admin"))
        model.bind(repository)
        model.scanned(code)
        model.import(resolver) // no file yet
        assertTrue(repository.calls.isEmpty())

        model.picked(resolver, file)
        waitFor { choosing().file != null }
        assertEquals(file, choosing().file!!.uri)
        assertFalse(choosing().file!!.deletable) // the provider can't say: no delete button
        model.import(resolver)
        waitFor { model.state is SiteImportState.Finished }
        assertEquals(listOf("0".repeat(64) to false), repository.calls)
        assertEquals(repository.answer, (model.state as SiteImportState.Finished).result)
    }

    @Test fun aNewerCopyIsReplacedOnlyAfterConfirmation() {
        val repository = Repository(SiteImportResult.OlderThanCopy(1, "Fictitious HQ", 1_000, 2_000))
        ready(repository)
        model.import(resolver)
        waitFor { model.state is SiteImportState.Finished }
        repository.answer = SiteImportResult.Imported(1, "Fictitious HQ", 1_000, "field.admin")
        model.import(resolver, replaceNewerCopy = true)
        waitFor { (model.state as? SiteImportState.Finished)?.result is SiteImportResult.Imported }
        assertEquals(listOf(false, true), repository.calls.map { it.second })
    }

    @Test fun aRefusalGoesBackToTheFileAndCode() {
        val repository = Repository(SiteImportResult.Refused(SiteImportError.WRONG_FILE))
        ready(repository)
        model.import(resolver)
        waitFor { model.state is SiteImportState.Finished }
        model.tryAgain()
        assertTrue(choosing().hasCode)
        assertEquals(file, choosing().file!!.uri)
    }

    @Test fun anotherSessionStartsFromScratch() {
        ready(Repository(SiteImportResult.Refused(SiteImportError.EXPIRED)))
        val next = Repository(SiteImportResult.Refused(SiteImportError.EXPIRED))
        model.bind(next)
        assertEquals(SiteImportState.Choosing(), model.state)
        model.import(resolver)
        assertTrue(next.calls.isEmpty())
    }
}
