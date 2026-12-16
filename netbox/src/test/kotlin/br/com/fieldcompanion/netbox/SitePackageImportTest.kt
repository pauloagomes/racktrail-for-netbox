package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.nextPackageExpiry
import br.com.fieldcompanion.data.removeExpiredPackages
import br.com.fieldcompanion.data.local.AesGcmPlanImageCipher
import br.com.fieldcompanion.data.local.DirectoryPlanImages
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.local.LocalStore
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.PlanBackground
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.model.SiteImportError
import br.com.fieldcompanion.data.model.SiteImportOrigin
import br.com.fieldcompanion.data.model.SiteImportResult
import br.com.fieldcompanion.data.model.PhoneKey
import br.com.fieldcompanion.data.model.SitePackageFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.zip.GZIPOutputStream
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Site packages (issue #16): a package written from [FakeNetBox45] with the download's own field
 * sets imports into the same copy a download makes, and every refused package leaves the previous
 * copy as it was. Fictitious data only.
 */
class SitePackageImportTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var https: HttpsTestServer
    private val netbox = FakeNetBox45()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val online = MutableStateFlow(true)
    private var now = EXPORTED_AT
    private val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val phone = TestPhoneKey.first
    private var phoneKey: PhoneKey? = phone

    @Before fun start() {
        https = HttpsTestServer(temp.newFolder("tls"))
        https.server.dispatcher = netbox
    }

    @After fun stop() {
        scope.cancel()
        https.shutdown()
    }

    private suspend fun repo(
        store: LocalStore = InMemoryLocalStore(),
        images: DirectoryPlanImages? = null,
        limits: SitePackageLimits = SitePackageLimits(),
    ) = NetBoxFieldRepository(
        https.client(TOKEN), store, scope, connection = online, clock = { now },
        downloadPagePauseMillis = 0, planImages = images, packageLimits = limits,
        phoneKey = { phoneKey },
    ).also { it.awaitReady() }

    private suspend fun NetBoxFieldRepository.download(siteId: Long): DownloadEvent {
        val event = scope.async(start = CoroutineStart.UNDISPATCHED) { downloadEvents.first { it.siteId == siteId } }
        runCatching { runDownload(siteId) }
        return withTimeout(10_000) { event.await() }
    }

    private fun header(
        url: String = https.baseUrl,
        exportedAt: Long = EXPORTED_AT,
        expiresAt: Long = exportedAt + 7L * 24 * 3600 * 1000,
    ) = SitePackageHeader(url, "instance-test", 1, "Fictitious HQ", exportedAt, expiresAt, "field.tech")

    /** The plugin's export, done here with the app's own field sets against the fake NetBox. */
    private suspend fun export(
        header: SitePackageHeader = header(),
        background: Boolean = false,
        phones: List<PhoneKey> = listOf(phone),
    ): ByteArray {
        val client = https.client(TOKEN)
        suspend fun list(path: String, params: List<Pair<String, String>>): List<JsonObject> =
            client.getJson(path, params + ("limit" to "1000")).jsonObject.getValue("results").jsonArray.map { it.jsonObject }
        fun fields(names: String) = listOf("fields" to names)
        val bySite = listOf("site_id" to header.siteId.toString())
        val out = ByteArrayOutputStream()
        val writer = SitePackageWriter(out, phones.map { it.publicKey }, header, key)
        writer.record("site", client.getJson("dcim/sites/${header.siteId}/").jsonObject)
        list("dcim/locations/", bySite + fields(NetBoxFieldRepository.LOCATION_FIELDS)).forEach { writer.record("location", it) }
        list("dcim/racks/", bySite + fields(NetBoxFieldRepository.RACK_FIELDS)).forEach { writer.record("rack", it) }
        val devices = list("dcim/devices/", bySite + fields(NetBoxFieldRepository.DEVICE_FIELDS))
        val types = devices.mapNotNull { it["device_type"]?.jsonObject?.get("id")?.jsonPrimitive?.long }.distinct()
        if (types.isNotEmpty()) list("dcim/device-types/", types.map { "id" to it.toString() }).forEach { writer.record("device_type", it) }
        devices.forEach { writer.record("device", it) }
        for ((type, kind) in listOf("interface" to PortKind.INTERFACE, "front_port" to PortKind.FRONT_PORT, "rear_port" to PortKind.REAR_PORT)) {
            list("dcim/${kind.apiPath}/", bySite + fields(NetBoxFieldRepository.portFields(kind))).forEach { writer.record(type, it) }
        }
        list("dcim/cables/", bySite + fields(NetBoxFieldRepository.CABLE_FIELDS)).forEach { writer.record("cable", it) }
        val deviceIds = devices.map { it.getValue("id").jsonPrimitive.long }
        list("ipam/ip-addresses/", deviceIds.map { "device_id" to it.toString() } + fields(NetBoxFieldRepository.IP_FIELDS))
            .forEach { writer.record("ip_address", it) }
        val plans = list("plugins/map/floorplans/", bySite)
        plans.forEach { writer.record("floorplan", it) }
        val planIds = plans.map { it.getValue("id").jsonPrimitive.long }
        if (planIds.isNotEmpty()) list("plugins/map/floorplan-tiles/", planIds.map { "floorplan_id" to it.toString() }).forEach { writer.record("floorplan_tile", it) }
        if (background) planIds.forEach { writer.background(it, "image/png", FakeNetBox45.PNG) }
        writer.finish()
        return out.toByteArray()
    }

    private fun fileOf(bytes: ByteArray) = SitePackageFile { ByteArrayInputStream(bytes) }

    private suspend fun NetBoxFieldRepository.import(bytes: ByteArray, replace: Boolean = false) =
        importSitePackage(fileOf(bytes), replace)

    /** A package whose body is exactly [lines] (each gets its newline), to test the reader's checks. */
    private fun raw(lines: List<String>, magic: ByteArray = SitePackageFormat.MAGIC): ByteArray {
        val out = ByteArrayOutputStream()
        val preamble = SitePackageFormat.preamble(SitePackageFormat.recipientBlock(listOf(phone.publicKey), key))
        magic.copyInto(preamble)
        out.write(preamble)
        val aead = SitePackageFormat.streamingAead(key)
        aead.newEncryptingStream(out, preamble).use { enc ->
            GZIPOutputStream(enc).use { gz -> lines.forEach { gz.write((it + "\n").toByteArray()) } }
        }
        return out.toByteArray()
    }

    private fun headerLine(version: Int = 1, url: String = https.baseUrl, expires: String = "2026-12-23T12:00:00Z") =
        """{"type":"header","format":"racktrail-site-package","version":$version,"instance":{"url":"$url","id":"i"},""" +
            """"site":{"id":1,"name":"Fictitious HQ"},"exported_at":"2026-12-16T12:00:00Z","expires_at":"$expires","exported_by":"field.tech"}"""

    private fun endLine(vararg counts: Pair<String, Int>) = buildJsonObject {
        put("type", "end")
        put("counts", buildJsonObject { SitePackageFormat.RECORD_TYPES.forEach { t -> put(t, counts.toMap()[t] ?: 0) } })
    }.toString()

    private val siteLine = """{"type":"site","object":{"id":1,"name":"Fictitious HQ"}}"""

    /** A downloaded copy (synced at [EXPORTED_AT] − 1 h) to check that refusals keep it. */
    private suspend fun withCopy(store: InMemoryLocalStore = InMemoryLocalStore()): Pair<NetBoxFieldRepository, InMemoryLocalStore> {
        now = EXPORTED_AT - 3_600_000
        val r = repo(store)
        assertTrue(r.download(1) is DownloadEvent.Completed)
        now = EXPORTED_AT + 60_000
        return r to store
    }

    private suspend fun assertKept(r: NetBoxFieldRepository, store: InMemoryLocalStore) {
        assertEquals(EXPORTED_AT - 3_600_000, store.site(1)!!.syncedAtMillis)
        assertEquals(EXPORTED_AT - 3_600_000, r.downloads.value.getValue(1).syncedAtMillis)
        assertEquals(listOf("Gi0/0"), store.devicePorts(1, 100).map { it.name })
    }

    private suspend fun assertRefused(error: SiteImportError, bytes: ByteArray) {
        val (r, store) = withCopy()
        assertEquals(SiteImportResult.Refused(error), r.import(bytes))
        assertKept(r, store)
    }

    @Test fun anImportedPackageMakesTheSameCopyAsADownload() = runBlocking {
        val downloaded = InMemoryLocalStore()
        assertEquals(DownloadEvent.Completed(1, EXPORTED_AT), repo(downloaded).download(1))
        val bytes = export()

        online.value = false // the import needs no network
        val imported = InMemoryLocalStore()
        val r = repo(imported)
        val sent = netbox.requests.size
        assertEquals(SiteImportResult.Imported(1, "Fictitious HQ", EXPORTED_AT, "field.tech"), r.import(bytes))
        assertEquals(sent, netbox.requests.size)

        // The same copy, except that the imported one says where it came from.
        val origin = SiteImportOrigin(EXPORTED_AT, "field.tech", EXPIRES_AT)
        assertEquals(origin, imported.site(1)!!.importOrigin)
        assertEquals(downloaded.site(1), imported.site(1)!!.copy(importOrigin = null))
        for (device in listOf(100L, 101L, 102L)) {
            assertEquals(downloaded.devicePorts(1, device), imported.devicePorts(1, device))
            assertEquals(downloaded.deviceAddresses(1, device), imported.deviceAddresses(1, device))
        }
        for (cable in listOf(500L, 501L)) assertEquals(downloaded.terminations(1, cable), imported.terminations(1, cable))
        assertEquals(downloaded.mappingsOfFront(1, 3000), imported.mappingsOfFront(1, 3000))
        assertEquals(downloaded.downloadedSites().map { it.copy(importOrigin = origin) }, imported.downloadedSites())
        assertEquals(EXPORTED_AT, r.downloads.value.getValue(1).syncedAtMillis)

        // Offline, the imported copy traces like NetBox does.
        assertEquals(
            listOf("RT-01 Gi0/0", "Cable C-500", "PP-01 Port 1 → Rear 1", "Cable C-501", "SW-01 Gi1/0/1"),
            r.trace(1000, PortKind.INTERFACE).map {
                if (it is br.com.fieldcompanion.data.model.TraceStep.Endpoint) "${it.device.name} ${it.port}" else (it as br.com.fieldcompanion.data.model.TraceStep.Cable).label
            },
        )
    }

    /** A package the NetBox plugin exported from a real NetBox 4.7 (netbox-plugin/tests/test_vectors.py). */
    @Test fun aPackageFromTheNetBoxPluginImports() = runBlocking {
        val vectors = File(System.getProperty("user.dir")).resolve("../netbox-plugin/tests/vectors").canonicalFile
        val bytes = vectors.resolve("netbox-v1.rtsite").readBytes()
        // The vectors' test-only phone key (never a real phone's).
        val testPhone = TestPhoneKey.fromPem(vectors.resolve("phone-test-key.pem").readText())
        online.value = false
        val store = InMemoryLocalStore()
        val client = NetBoxClient("https://netbox.example.test/", TOKEN, okhttp3.OkHttpClient())
        val r = NetBoxFieldRepository(
            client, store, scope, connection = online, clock = { EXPORTED_AT }, downloadPagePauseMillis = 0,
            phoneKey = { testPhone },
        ).also { it.awaitReady() }
        assertEquals(
            SiteImportResult.Imported(1, "Fictitious HQ", EXPORTED_AT, "field.admin"),
            r.importSitePackage(fileOf(bytes), false),
        )
        val copy = store.site(1)!!
        assertEquals(listOf("R01", "R02"), copy.racks.map { it.name }.sorted())
        assertEquals(listOf("pp-01", "sw-01", "sw-02"), copy.devices.map { it.name }.sorted())
        assertEquals(listOf("192.0.2.10/24"), store.deviceAddresses(1, 1).map { it.address })
        // sw-01 ge-0/0/1, cabled to the panel's front port F1, which maps to the uncabled R1.
        assertEquals(
            listOf("sw-01 ge-0/0/1", "Cable C-0001", "pp-01 F1 → R1"),
            r.trace(1, PortKind.INTERFACE).map {
                if (it is br.com.fieldcompanion.data.model.TraceStep.Endpoint) "${it.device.name} ${it.port}" else (it as br.com.fieldcompanion.data.model.TraceStep.Cable).label
            },
        )
        assertEquals(listOf("Ground floor"), store.floorPlans().map { it.name })
    }

    @Test fun planBackgroundsComeWithThePackage() = runBlocking {
        val bytes = export(background = true)
        val dir = File(temp.root, "plan-backgrounds")
        val aes = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val images = DirectoryPlanImages(dir, AesGcmPlanImageCipher { aes })
        val store = InMemoryLocalStore()
        online.value = false
        assertTrue(repo(store, images).import(bytes) is SiteImportResult.Imported)
        val plan = store.site(1)!!.floorPlans.single()
        val saved = (plan.background as PlanBackground.Image).source
        assertArrayEquals(FakeNetBox45.PNG, images.read(1, saved))
        assertEquals(setOf(saved), store.backgroundFiles())
    }

    @Test fun aNewerCopyOnThePhoneIsOnlyReplacedWhenAsked() = runBlocking {
        val store = InMemoryLocalStore()
        now = EXPORTED_AT + 3_600_000
        val r = repo(store)
        r.download(1)
        val bytes = export()
        assertEquals(SiteImportResult.OlderThanCopy(1, "Fictitious HQ", EXPORTED_AT, EXPORTED_AT + 3_600_000), r.import(bytes))
        assertEquals(EXPORTED_AT + 3_600_000, store.site(1)!!.syncedAtMillis)
        now = EXPORTED_AT + 7_200_000
        assertTrue(r.import(bytes, replace = true) is SiteImportResult.Imported)
        assertEquals(EXPORTED_AT, store.site(1)!!.syncedAtMillis)
        assertEquals(SiteImportOrigin(EXPORTED_AT + 7_200_000, "field.tech", EXPIRES_AT), store.downloadedSites().single().importOrigin)

        // A download replaces the imported copy and its label.
        online.value = true
        r.download(1)
        assertEquals(null, store.downloadedSites().single().importOrigin)
    }

    @Test fun aPackageForAnotherPhoneIsRefused() = runBlocking {
        val forOther = export(phones = listOf(TestPhoneKey.second))
        val (r, store) = withCopy()
        assertEquals(SiteImportResult.Refused(SiteImportError.NOT_FOR_THIS_PHONE), r.import(forOther))
        assertKept(r, store)
    }

    @Test fun aPackageForSeveralPhonesOpensOnEach() = runBlocking {
        val bytes = export(phones = listOf(TestPhoneKey.second, phone))
        assertTrue(repo().import(bytes) is SiteImportResult.Imported)
        phoneKey = TestPhoneKey.second
        assertTrue(repo().import(bytes) is SiteImportResult.Imported)
    }

    @Test fun aPhoneWithoutAKeyCanNotImport() = runBlocking {
        val bytes = export()
        val (r, store) = withCopy()
        phoneKey = null
        assertEquals(SiteImportResult.Refused(SiteImportError.PHONE_NOT_SET_UP), r.import(bytes))
        assertKept(r, store)
    }

    @Test fun aChangedRecipientListIsRefused() = runBlocking {
        val bytes = export()
        val blockStart = SitePackageFormat.MAGIC.size + 2
        val length = ((bytes[blockStart - 2].toInt() and 0xff) shl 8) or (bytes[blockStart - 1].toInt() and 0xff)
        val block = bytes.copyOfRange(blockStart, blockStart + length).decodeToString()
        // Another phone's entry, added after export: the block is authenticated with the data.
        val other = TestPhoneKey.second
        val extra = SitePackageFormat.recipientBlock(listOf(other.publicKey), ByteArray(32)).decodeToString()
            .substringAfter("[").substringBeforeLast("]")
        val added = block.replace("]}", ",$extra]}").encodeToByteArray()
        val tampered = SitePackageFormat.preamble(added) + bytes.copyOfRange(blockStart + length, bytes.size)
        assertRefused(SiteImportError.UNREADABLE, tampered)
        // A length that runs past the end, or none at all.
        assertRefused(SiteImportError.UNREADABLE, bytes.copyOf(blockStart + 10))
        val zero = bytes.copyOf().also { it[blockStart - 2] = 0; it[blockStart - 1] = 0 }
        assertRefused(SiteImportError.UNREADABLE, zero)
    }

    @Test fun aRefusedFileIsClosed() = runBlocking {
        val bytes = export()
        val (r, _) = withCopy()
        var opened = 0
        var closed = 0
        val file = SitePackageFile {
            opened++
            object : java.io.FilterInputStream(ByteArrayInputStream(bytes)) {
                override fun close() { closed++; super.close() }
            }
        }
        phoneKey = TestPhoneKey.second
        assertEquals(SiteImportResult.Refused(SiteImportError.NOT_FOR_THIS_PHONE), r.importSitePackage(file, false))
        assertEquals(2, opened)
        assertTrue(closed >= opened)
    }

    @Test fun aChangedOrCutFileIsRefused() = runBlocking {
        val bytes = export()
        for (at in listOf(SitePackageFormat.MAGIC.size + 3, bytes.size / 2, bytes.size - 1)) {
            val tampered = bytes.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
            assertRefused(SiteImportError.UNREADABLE, tampered)
        }
        for (cut in listOf(1, 17, bytes.size / 2)) assertRefused(SiteImportError.UNREADABLE, bytes.copyOf(bytes.size - cut))
    }

    @Test fun aCutAtASegmentBoundaryIsRefused() = runBlocking {
        // Several segments of 1 MiB: random text doesn't compress.
        val noise = ByteArray(1_500_000).also { SecureRandom().nextBytes(it) }
        val big = java.util.Base64.getEncoder().encodeToString(noise)
        val bytes = raw(listOf(headerLine(), siteLine, """{"type":"location","object":{"id":7,"name":"$big","site":{"id":1}}}""", endLine("site" to 1, "location" to 1)))
        val (r, store) = withCopy()
        assertTrue(r.import(bytes) is SiteImportResult.Imported) // the whole file is fine
        val (r2, store2) = withCopy(InMemoryLocalStore())
        // Tink's ciphertext segments are 1 MiB, its own header included: this cut drops whole segments.
        val preamble = SitePackageFormat.MAGIC.size + 2 +
            (((bytes[SitePackageFormat.MAGIC.size].toInt() and 0xff) shl 8) or (bytes[SitePackageFormat.MAGIC.size + 1].toInt() and 0xff))
        val cut = bytes.copyOf(preamble + (1 shl 20))
        assertEquals(SiteImportResult.Refused(SiteImportError.UNREADABLE), r2.import(cut))
        assertKept(r2, store2)
        assertNotNull(store.site(1))
    }

    @Test fun notAPackageOrANewerFormatIsRefused() = runBlocking {
        assertRefused(SiteImportError.NOT_A_PACKAGE, "not a package at all".toByteArray())
        assertRefused(SiteImportError.NOT_A_PACKAGE, ByteArray(3))
        val v2 = SitePackageFormat.MAGIC.copyOf().also { it[7] = 2 }
        assertRefused(SiteImportError.UNSUPPORTED_VERSION, v2 + ByteArray(100))
        assertRefused(SiteImportError.UNSUPPORTED_VERSION, raw(listOf(headerLine(version = 2), siteLine, endLine("site" to 1))))
    }

    @Test fun anExpiredPackageIsRefused() = runBlocking {
        val bytes = export(header(expiresAt = EXPORTED_AT + 30_000))
        assertRefused(SiteImportError.EXPIRED, bytes) // the phone's clock is 60 s past the export
    }

    @Test fun aPackageOfAnotherNetBoxIsRefused() = runBlocking {
        assertRefused(SiteImportError.OTHER_INSTANCE, export(header(url = "https://netbox.other.example.test/")))
        assertRefused(SiteImportError.OTHER_INSTANCE, export(header(url = "not a url")))
    }

    @Test fun malformedDataIsRefused() = runBlocking {
        val cases = listOf(
            // Missing end record (the stream ends cleanly but early).
            listOf(headerLine(), siteLine),
            // Counts that don't match.
            listOf(headerLine(), siteLine, endLine("site" to 2)),
            // Types out of order.
            listOf(headerLine(), siteLine, """{"type":"rack","object":{"id":3,"name":"R1","site":{"id":1},"u_height":42}}""",
                """{"type":"location","object":{"id":7,"name":"L","site":{"id":1}}}""", endLine("site" to 1, "rack" to 1, "location" to 1)),
            // Unknown type.
            listOf(headerLine(), siteLine, """{"type":"secret","object":{"id":1}}""", endLine("site" to 1)),
            // Not JSON.
            listOf(headerLine(), "{not json", endLine()),
            // Something after the end record.
            listOf(headerLine(), siteLine, endLine("site" to 1), siteLine),
            // No site, or another site than the header's.
            listOf(headerLine(), endLine()),
            listOf(headerLine(), """{"type":"site","object":{"id":2,"name":"Other"}}""", endLine("site" to 1)),
            // A value the app refuses (Geometry): a 1000 U rack.
            listOf(headerLine(), siteLine, """{"type":"rack","object":{"id":3,"name":"R1","site":{"id":1},"u_height":1000}}""", endLine("site" to 1, "rack" to 1)),
            // An object without its id, a bad background.
            listOf(headerLine(), siteLine, """{"type":"location","object":{"name":"L"}}""", endLine("site" to 1, "location" to 1)),
            listOf(headerLine(), siteLine, """{"type":"background","floorplan":50,"content_type":"image/png","data":"%%%"}""", endLine("site" to 1, "background" to 1)),
            // A background for a plan the package doesn't have.
            listOf(headerLine(), siteLine, """{"type":"background","floorplan":50,"content_type":"image/png","data":"AAAA"}""", endLine("site" to 1, "background" to 1)),
            // A validity longer than 30 days.
            listOf(headerLine(expires = "2027-02-16T12:00:00Z"), siteLine, endLine("site" to 1)),
        )
        for (lines in cases) assertRefused(SiteImportError.INVALID_DATA, raw(lines))
    }

    @Test fun limitsAreKept() = runBlocking {
        val bytes = export()
        val (r0, store0) = withCopy()
        val small = repo(store0, limits = SitePackageLimits(maxFileBytes = 64))
        assertEquals(SiteImportResult.Refused(SiteImportError.TOO_LARGE), small.import(bytes))
        assertEquals(SiteImportResult.Refused(SiteImportError.TOO_LARGE), repo(store0, limits = SitePackageLimits(maxRecords = 3)).import(bytes))
        assertEquals(SiteImportResult.Refused(SiteImportError.TOO_LARGE), repo(store0, limits = SitePackageLimits(maxLineBytes = 100)).import(bytes))
        // A small file that inflates a lot (a zip bomb) stops at the body limit.
        val bomb = raw(listOf(headerLine(), """{"type":"site","object":{"id":1,"name":"${"x".repeat(2_000_000)}"}}""", endLine("site" to 1)))
        assertTrue(bomb.size < 100_000)
        assertEquals(SiteImportResult.Refused(SiteImportError.TOO_LARGE), repo(store0, limits = SitePackageLimits(maxBodyBytes = 1_000_000)).import(bomb))
        assertKept(r0, store0)
    }

    @Test fun notEnoughSpaceLeavesTheCopy() = runBlocking {
        val bytes = export()
        val (_, inner) = withCopy()
        val full = object : LocalStore by inner {
            override suspend fun freeBytes(): Long = 1_000
        }
        val r = repo(full)
        assertTrue(r.import(bytes) is SiteImportResult.NotEnoughSpace)
        assertEquals(EXPORTED_AT - 3_600_000, inner.site(1)!!.syncedAtMillis)
    }

    @Test fun aFileThatCanNotBeReadIsReported() = runBlocking {
        val bytes = export()
        val (r, store) = withCopy()
        val broken = SitePackageFile { throw IOException("gone") }
        assertEquals(SiteImportResult.Refused(SiteImportError.READ_FAILED), r.importSitePackage(broken, false))
        assertKept(r, store)
    }

    @Test fun aFailedCommitKeepsThePreviousCopy() = runBlocking {
        val bytes = export()
        val (_, inner) = withCopy()
        val failing = inner.onCommit { _, _ -> throw br.com.fieldcompanion.data.local.InconsistentSiteCopy("test") }
        val r = repo(failing)
        assertEquals(SiteImportResult.Refused(SiteImportError.INVALID_DATA), r.import(bytes))
        assertEquals(EXPORTED_AT - 3_600_000, inner.site(1)!!.syncedAtMillis)
    }

    /* ---------- packages-only mode (no NetBox account, no network) ---------- */

    private suspend fun packagesOnlyRepo(store: LocalStore, instance: String = https.baseUrl, expiry: () -> Long = { now }) =
        NetBoxFieldRepository(
            NetBoxClient.packagesOnly(instance), store, scope, connection = MutableStateFlow(false), clock = { now },
            phoneKey = { phoneKey }, expiryClock = expiry,
        ).also { it.awaitReady() }

    @Test fun packagesOnlyModeImportsWithoutAnyRequest() = runBlocking {
        val bytes = export()
        val sent = netbox.requests.size
        val store = InMemoryLocalStore()
        val r = packagesOnlyRepo(store)
        assertTrue(r.packagesOnly)
        assertEquals(SiteImportResult.Imported(1, "Fictitious HQ", EXPORTED_AT, "field.tech"), r.import(bytes))
        assertEquals("HQ Test", r.downloadedSites().single().site.name)
        // Nothing reaches NetBox: a catalog read fails as offline before any request is built.
        assertEquals(FieldError.Offline, runCatching { r.sitesCatalog("", null, 10, 0) }.exceptionOrNull())
        assertEquals(sent, netbox.requests.size)
        assertEquals(false, https.client(TOKEN).packagesOnly)
    }

    @Test fun packagesOnlyModeRefusesAnotherInstance() = runBlocking {
        val bytes = export()
        val r = packagesOnlyRepo(InMemoryLocalStore(), instance = "https://other-netbox.example.test/")
        assertEquals(SiteImportResult.Refused(SiteImportError.OTHER_INSTANCE), r.import(bytes))
    }

    @Test fun expiryGoesByTheExpiryClock() = runBlocking {
        val bytes = export()
        // The wall clock was set back, but the phone has already seen a time past the expiry.
        val r = packagesOnlyRepo(InMemoryLocalStore(), expiry = { EXPIRES_AT })
        assertEquals(SiteImportResult.Refused(SiteImportError.EXPIRED), r.import(bytes))
    }

    @Test fun expiredCopiesAreRemovedAndDownloadsKept() = runBlocking {
        val store = InMemoryLocalStore()
        val r = packagesOnlyRepo(store)
        assertTrue(r.import(export()) is SiteImportResult.Imported)
        assertEquals(EXPIRES_AT, r.nextPackageExpiry())
        assertEquals(0, r.removeExpiredPackages(EXPIRES_AT - 1))
        assertEquals(1, r.downloadedSites().size)
        assertEquals(1, r.removeExpiredPackages(EXPIRES_AT))
        assertEquals(emptyList<Any>(), r.downloadedSites())
        assertEquals(null, store.site(1))
        assertEquals(null, r.nextPackageExpiry())

        // A downloaded copy has no expiry and stays.
        val signedIn = repo(store)
        signedIn.download(1)
        assertEquals(0, signedIn.removeExpiredPackages(Long.MAX_VALUE))
        assertEquals(1, signedIn.downloadedSites().size)
    }

    @Test fun peekReadsTheInstanceBeforeTheModeOpens() = runBlocking {
        val bytes = export()
        assertEquals(
            SitePackagePeek.Ready(NetBoxClient.normalizeUrl(https.baseUrl), "Fictitious HQ", EXPIRES_AT),
            peekSitePackage(fileOf(bytes), phone, now),
        )
        assertEquals(SitePackagePeek.Refused(SiteImportError.EXPIRED), peekSitePackage(fileOf(bytes), phone, EXPIRES_AT))
        assertEquals(SitePackagePeek.Refused(SiteImportError.NOT_FOR_THIS_PHONE), peekSitePackage(fileOf(bytes), TestPhoneKey.second, now))
        assertEquals(SitePackagePeek.Refused(SiteImportError.PHONE_NOT_SET_UP), peekSitePackage(fileOf(bytes), null, now))
        assertEquals(SitePackagePeek.Refused(SiteImportError.NOT_A_PACKAGE), peekSitePackage(fileOf(ByteArray(64)), phone, now))
        val unreadable = SitePackageFile { throw IOException("gone") }
        assertEquals(SitePackagePeek.Refused(SiteImportError.READ_FAILED), peekSitePackage(unreadable, phone, now))
    }

    companion object {
        const val TOKEN = "0a1b2c3d4e5f60718293a4b5c6d7e8f901234567" // fictitious v1 token
        /** 2026-12-16T12:00:00Z: packages carry whole seconds. */
        const val EXPORTED_AT = 1_797_422_400_000L
        const val EXPIRES_AT = EXPORTED_AT + 7L * 24 * 3600 * 1000
    }
}
