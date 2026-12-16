package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.scan.SiteImportQrCode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language test vectors (netbox-plugin/tests/vectors): the package written by the NetBox
 * plugin's Python code opens here, and the one written here opens in the plugin's tests. Both hold
 * the records of records.json. Fictitious data and a test-only key.
 */
class SitePackageVectorsTest {
    private val dir = File(System.getProperty("user.dir")).resolve("../netbox-plugin/tests/vectors").canonicalFile
    private val spec = Json.parseToJsonElement(dir.resolve("records.json").readText()).jsonObject
    private val key = Base64.getUrlDecoder().decode(spec.getValue("key").jsonPrimitive.content)
    private val headerSpec = spec.getValue("header").jsonObject

    private fun header() = SitePackageHeader(
        instanceUrl = headerSpec.getValue("instance").jsonObject.getValue("url").jsonPrimitive.content,
        instanceId = headerSpec.getValue("instance").jsonObject.getValue("id").jsonPrimitive.content,
        siteId = headerSpec.getValue("site").jsonObject.getValue("id").jsonPrimitive.long,
        siteName = headerSpec.getValue("site").jsonObject.getValue("name").jsonPrimitive.content,
        exportedAtMillis = SitePackageFormat.parseTime(headerSpec.getValue("exported_at").jsonPrimitive.content)!!,
        expiresAtMillis = SitePackageFormat.parseTime(headerSpec.getValue("expires_at").jsonPrimitive.content)!!,
        exportedBy = headerSpec.getValue("exported_by").jsonPrimitive.content,
    )

    private fun checkVector(name: String) {
        val bytes = dir.resolve("$name.rtsite").readBytes()
        val code = SiteImportQrCode.parse(dir.resolve("$name.uri").readText()) as SiteImportQrCode.Valid
        assertArrayEquals(key, code.key())
        assertEquals(SitePackageFormat.fingerprint(bytes.inputStream(), Long.MAX_VALUE).first, code.fingerprint)
        SitePackageReader(bytes.inputStream(), code.key()).use { reader ->
            assertEquals(header(), reader.header)
            for (expected in spec.getValue("records").jsonArray.map { it.jsonObject }) {
                when (val record = reader.next()) {
                    is SitePackageRecord.Object -> {
                        assertEquals(expected.getValue("type").jsonPrimitive.content, record.type)
                        assertEquals(expected.getValue("object"), record.obj)
                    }
                    is SitePackageRecord.Background -> {
                        assertEquals("background", expected.getValue("type").jsonPrimitive.content)
                        assertEquals(expected.getValue("floorplan").jsonPrimitive.int.toLong(), record.floorPlanId)
                        assertEquals(expected.getValue("content_type").jsonPrimitive.content, record.contentType)
                        assertArrayEquals(Base64.getDecoder().decode(expected.getValue("data").jsonPrimitive.content), record.bytes)
                    }
                    null -> throw AssertionError("The package ended early")
                }
            }
            assertNull(reader.next())
        }
    }

    @Test fun thePluginsPackageOpensInTheApp() = checkVector("python-v1")

    @Test fun theAppsPackageOpens() = checkVector("kotlin-v1")

    /** RACKTRAIL_WRITE_VECTORS=1 ./gradlew :netbox:test --tests '*SitePackageVectorsTest*' rewrites kotlin-v1. */
    @Test fun writeTheAppsVector() {
        assumeTrue(System.getenv("RACKTRAIL_WRITE_VECTORS") == "1")
        val out = ByteArrayOutputStream()
        val writer = SitePackageWriter(out, key, header())
        for (record in spec.getValue("records").jsonArray.map { it.jsonObject }) {
            val type = record.getValue("type").jsonPrimitive.content
            if (type == "background") {
                writer.background(
                    record.getValue("floorplan").jsonPrimitive.long,
                    record.getValue("content_type").jsonPrimitive.content,
                    Base64.getDecoder().decode(record.getValue("data").jsonPrimitive.content),
                )
            } else {
                writer.record(type, record.getValue("object") as JsonObject)
            }
        }
        writer.finish()
        val bytes = out.toByteArray()
        dir.resolve("kotlin-v1.rtsite").writeBytes(bytes)
        val fingerprint = SitePackageFormat.fingerprint(bytes.inputStream(), Long.MAX_VALUE).first
        dir.resolve("kotlin-v1.uri").writeText(SiteImportQrCode.encode(key, fingerprint) + "\n")
    }
}
