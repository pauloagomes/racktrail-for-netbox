package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.model.PhoneIds
import br.com.fieldcompanion.data.model.PhoneKey
import br.com.fieldcompanion.data.model.SiteImportError
import br.com.fieldcompanion.data.model.SitePackageFile
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKey
import com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingParameters
import com.google.crypto.tink.subtle.AesGcmHkdfStreaming
import com.google.crypto.tink.util.SecretBytes
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import java.time.Instant
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/*
 * Site packages, format version 1 (issue #16; docs/site-package-format.md). A package is:
 *
 *   "RTSITE\0" + version byte (1)          8 bytes of plaintext
 *   length (u16, big-endian) + JSON          the recipient phones, each with the package key
 *                                            wrapped by its public key (RSA-OAEP SHA-256)
 *   Tink streaming AEAD AES256_GCM_HKDF_1MB  over the body, with a random 256-bit key per export;
 *                                            everything before it is the associated data
 *
 * The body is gzip-compressed UTF-8 NDJSON: a header, the data records in a fixed order of types,
 * then an end record with the count of each type. Data records carry the NetBox REST representation
 * of each object, with the same field sets as a download, so the app maps them with the download's
 * own code. The NetBox plugin writes packages with the Python twin of this file
 * (netbox-plugin/racktrail_package/format.py); shared test vectors keep the two in step.
 */
internal object SitePackageFormat {
    const val FORMAT = "racktrail-site-package"
    const val VERSION = 1
    private val MAGIC_PREFIX = byteArrayOf('R'.code.toByte(), 'T'.code.toByte(), 'S'.code.toByte(), 'I'.code.toByte(), 'T'.code.toByte(), 'E'.code.toByte(), 0)
    val MAGIC: ByteArray = MAGIC_PREFIX + VERSION.toByte()
    const val KEY_BYTES = 32
    const val SEGMENT_BYTES = 1 shl 20

    /** Longest validity (expires_at − exported_at) accepted; the plugin caps exports the same way. */
    const val MAX_VALIDITY_MILLIS = 30L * 24 * 60 * 60 * 1000

    /** Data record types, in the only order they may appear (each one contiguous, possibly empty). */
    val RECORD_TYPES = listOf(
        "site", "location", "rack", "device_type", "device", "interface", "front_port", "rear_port",
        "cable", "ip_address", "floorplan", "floorplan_tile", "background",
    )

    fun streamingAead(key: ByteArray): StreamingAead {
        require(key.size == KEY_BYTES) { "The key must be $KEY_BYTES bytes" }
        val parameters = AesGcmHkdfStreamingParameters.builder()
            .setKeySizeBytes(KEY_BYTES)
            .setDerivedAesGcmKeySizeBytes(KEY_BYTES)
            .setHkdfHashType(AesGcmHkdfStreamingParameters.HashType.SHA256)
            .setCiphertextSegmentSizeBytes(SEGMENT_BYTES)
            .build()
        return AesGcmHkdfStreaming.create(
            AesGcmHkdfStreamingKey.create(parameters, SecretBytes.copyFrom(key, InsecureSecretKeyAccess.get())),
        )
    }

    /** Whether [head] starts like a site package of any version (to tell "not a package" from "newer"). */
    fun looksLikePackage(head: ByteArray) = head.size == MAGIC.size && head.copyOf(MAGIC_PREFIX.size).contentEquals(MAGIC_PREFIX)

    /** `2026-12-16T15:00:00Z`: UTC, whole seconds. */
    fun formatTime(millis: Long): String = Instant.ofEpochMilli(millis).truncatedTo(ChronoUnit.SECONDS).toString()

    fun parseTime(text: String): Long? = try {
        Instant.parse(text).toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    } catch (_: ArithmeticException) {
        null
    }

    /** The size of a whole package file; stops past [maxBytes]. */
    fun size(input: InputStream, maxBytes: Long): Long {
        val buffer = ByteArray(64 * 1024)
        var size = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return size
            size += n
            if (size > maxBytes) throw SitePackageException(SiteImportError.TOO_LARGE)
        }
    }

    /** Longest recipient block, and most recipients in it. */
    const val MAX_RECIPIENT_BYTES = 16 * 1024
    const val MAX_RECIPIENTS = 64
    const val MIN_RSA_BITS = 3072
    const val MAX_RSA_BITS = 4096

    /** RSA-OAEP with SHA-256 and MGF1 with SHA-1: what the Android Keystore supports from Android 6. */
    val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    const val OAEP_TRANSFORMATION = "RSA/ECB/OAEPPadding"

    /** Wraps a package key for one phone ([publicKey]: DER SubjectPublicKeyInfo of an RSA key). */
    fun wrap(publicKey: ByteArray, key: ByteArray): ByteArray {
        val rsa = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(publicKey)) as RSAPublicKey
        require(rsa.modulus.bitLength() in MIN_RSA_BITS..MAX_RSA_BITS) { "Phone keys are RSA $MIN_RSA_BITS to $MAX_RSA_BITS bits" }
        return Cipher.getInstance(OAEP_TRANSFORMATION).run {
            init(Cipher.ENCRYPT_MODE, rsa, OAEP)
            doFinal(key)
        }
    }

    /** The recipient block: each phone's id with the package key wrapped for it. */
    fun recipientBlock(phones: List<ByteArray>, key: ByteArray): ByteArray {
        require(phones.size in 1..MAX_RECIPIENTS) { "1 to $MAX_RECIPIENTS phones" }
        val ids = phones.map(PhoneIds::idOf)
        require(ids.toSet().size == ids.size) { "A phone is listed twice" }
        val block = buildJsonObject {
            put(
                "recipients",
                JsonArray(
                    phones.zip(ids).map { (phone, id) ->
                        buildJsonObject {
                            put("phone", id)
                            put("key", Base64.getEncoder().encodeToString(wrap(phone, key)))
                        }
                    },
                ),
            )
        }.toString().toByteArray(StandardCharsets.UTF_8)
        require(block.size <= MAX_RECIPIENT_BYTES) { "Too many phones" }
        return block
    }

    /** The bytes before the encrypted body: magic, block length and block (the associated data). */
    fun preamble(block: ByteArray): ByteArray =
        MAGIC + byteArrayOf((block.size ushr 8).toByte(), block.size.toByte()) + block

    internal val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
}

/** A package that can't be imported, and why. Not an IOException, so no stream can swallow it. */
internal class SitePackageException(val error: SiteImportError) : RuntimeException(error.name)

/** Size limits of one package (the app's equivalent of a download's [FetchLimits]). */
data class SitePackageLimits(
    /** The file as stored. */
    val maxFileBytes: Long = 512L * 1024 * 1024,
    /** The decompressed body: about the JSON budget of a download plus every plan background. */
    val maxBodyBytes: Long = 1024L * 1024 * 1024,
    /** Data records (objects), as a download's item budget. */
    val maxRecords: Int = FetchLimits.DOWNLOAD.maxItems,
    /** One line: a background of the largest accepted size, base64-encoded, fits. */
    val maxLineBytes: Int = 16 * 1024 * 1024,
)

/** The authenticated header of a package (the first line of the body). */
internal data class SitePackageHeader(
    val instanceUrl: String,
    val instanceId: String,
    val siteId: Long,
    val siteName: String,
    val exportedAtMillis: Long,
    val expiresAtMillis: Long,
    val exportedBy: String,
)

@Serializable
private data class HeaderDto(
    val type: String,
    val format: String,
    val version: Int,
    val instance: InstanceDto,
    val site: HeaderSiteDto,
    @SerialName("exported_at") val exportedAt: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("exported_by") val exportedBy: String,
)

@Serializable
private data class InstanceDto(val url: String, val id: String)

@Serializable
private data class HeaderSiteDto(val id: Long, val name: String)

/** One data record, in package order. */
internal sealed interface SitePackageRecord {
    /** A NetBox object of [type] ([SitePackageFormat.RECORD_TYPES]), as the REST API represents it. */
    data class Object(val type: String, val obj: JsonObject) : SitePackageRecord

    /** The background image of one floor plan. */
    class Background(val floorPlanId: Long, val contentType: String, val bytes: ByteArray) : SitePackageRecord
}

/**
 * Reads one package as a stream: [header] first, then [next] until null. Null comes only after the
 * end record matched the counts and the last encrypted segment authenticated, so a caller commits
 * nothing before [next] returned null. Any problem throws [SitePackageException].
 */
internal class SitePackageReader(
    file: InputStream,
    phoneKey: PhoneKey,
    private val limits: SitePackageLimits = SitePackageLimits(),
) : Closeable {
    private val source = file
    private val input: InputStream = Bounded(file, limits.maxFileBytes)
    private val decrypting: InputStream
    private val body: InputStream
    val header: SitePackageHeader
    private val counts = IntArray(SitePackageFormat.RECORD_TYPES.size)
    private var position = 0
    private var records = 0
    private var finished = false

    init {
        val head = ByteArray(SitePackageFormat.MAGIC.size)
        try {
            DataInputStream(input).readFully(head)
        } catch (_: EOFException) {
            throw SitePackageException(SiteImportError.NOT_A_PACKAGE)
        } catch (_: IOException) {
            throw SitePackageException(SiteImportError.READ_FAILED)
        }
        if (!head.contentEquals(SitePackageFormat.MAGIC)) {
            throw SitePackageException(
                if (SitePackageFormat.looksLikePackage(head)) SiteImportError.UNSUPPORTED_VERSION else SiteImportError.NOT_A_PACKAGE,
            )
        }
        val block = readRecipientBlock(input)
        val wrapped = recipientsOf(block)[phoneKey.phoneId] ?: throw SitePackageException(SiteImportError.NOT_FOR_THIS_PHONE)
        val key = try {
            phoneKey.unwrap(wrapped)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            throw SitePackageException(SiteImportError.UNREADABLE)
        }
        if (key.size != SitePackageFormat.KEY_BYTES) throw SitePackageException(SiteImportError.UNREADABLE)
        val associated = SitePackageFormat.preamble(block)
        decrypting = Authenticated(
            try {
                SitePackageFormat.streamingAead(key).newDecryptingStream(input, associated).also { key.fill(0) }
            } catch (_: Exception) {
                throw SitePackageException(SiteImportError.UNREADABLE)
            },
        )
        body = Bounded(
            try {
                GZIPInputStream(decrypting, 64 * 1024)
            } catch (e: SitePackageException) {
                throw e
            } catch (_: IOException) {
                throw SitePackageException(SiteImportError.INVALID_DATA)
            },
            limits.maxBodyBytes,
        )
        header = parseHeader(readLine() ?: throw SitePackageException(SiteImportError.INVALID_DATA))
    }

    private fun readRecipientBlock(input: InputStream): ByteArray = try {
        val data = DataInputStream(input)
        val size = data.readUnsignedShort()
        if (size == 0 || size > SitePackageFormat.MAX_RECIPIENT_BYTES) throw SitePackageException(SiteImportError.UNREADABLE)
        ByteArray(size).also { data.readFully(it) }
    } catch (_: EOFException) {
        throw SitePackageException(SiteImportError.UNREADABLE)
    } catch (e: SitePackageException) {
        throw e
    } catch (_: IOException) {
        throw SitePackageException(SiteImportError.READ_FAILED)
    }

    /** Phone id to wrapped key. The block is not authenticated yet: anything odd is UNREADABLE. */
    private fun recipientsOf(block: ByteArray): Map<String, ByteArray> {
        fun unreadable(): Nothing = throw SitePackageException(SiteImportError.UNREADABLE)
        val text = try {
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(block)).toString()
        } catch (_: CharacterCodingException) {
            unreadable()
        }
        val list = try {
            (SitePackageFormat.json.parseToJsonElement(text) as? JsonObject)?.get("recipients") as? JsonArray
        } catch (_: SerializationException) {
            null
        } ?: unreadable()
        if (list.size !in 1..SitePackageFormat.MAX_RECIPIENTS) unreadable()
        val recipients = LinkedHashMap<String, ByteArray>()
        for (entry in list) {
            val obj = entry as? JsonObject ?: unreadable()
            val phone = obj.string("phone")?.takeIf(PhoneIds::isId) ?: unreadable()
            val wrapped = try {
                Base64.getDecoder().decode(obj.string("key") ?: unreadable())
            } catch (_: IllegalArgumentException) {
                unreadable()
            }
            if (recipients.put(phone, wrapped) != null) unreadable()
        }
        return recipients
    }

    /** The next data record, or null after a complete, authenticated package. */
    fun next(): SitePackageRecord? {
        if (finished) return null
        val line = readLine() ?: run {
            // The body ended without an end record. Cut short, the decrypting stream fails here
            // (gzip may have hidden it); complete, the package is malformed.
            readByte(decrypting)
            invalid()
        }
        val record = parseObject(line)
        val type = record.string("type")
        if (type == "end") {
            finish(record)
            return null
        }
        val index = SitePackageFormat.RECORD_TYPES.indexOf(type)
        if (index < 0 || index < position) invalid()
        position = index
        counts[index]++
        if (++records > limits.maxRecords) throw SitePackageException(SiteImportError.TOO_LARGE)
        return if (type == "background") {
            val planId = record["floorplan"]?.let { it as? JsonPrimitive }?.longOrNull ?: invalid()
            val contentType = record.string("content_type") ?: invalid()
            val data = record.string("data") ?: invalid()
            val bytes = try {
                Base64.getDecoder().decode(data)
            } catch (_: IllegalArgumentException) {
                invalid()
            }
            SitePackageRecord.Background(planId, contentType, bytes)
        } else {
            val obj = record["object"] as? JsonObject ?: invalid()
            (obj["id"] as? JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull && !it.isString }?.longOrNull ?: invalid()
            SitePackageRecord.Object(type!!, obj)
        }
    }

    private fun finish(end: JsonObject) {
        val declared = end["counts"] as? JsonObject ?: invalid()
        val expected = SitePackageFormat.RECORD_TYPES.mapIndexed { i, type -> type to counts[i].toLong() }.toMap()
        val actual = declared.mapValues { (_, v) -> (v as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: invalid() }
        if (actual != expected) invalid()
        // Nothing may follow the end record, and the last encrypted segment must authenticate:
        // GZIPInputStream stops at the end of its member and may hide an error of the stream below.
        if (readByte(body) != -1) invalid()
        if (readByte(decrypting) != -1) invalid()
        finished = true
    }

    private fun readByte(stream: InputStream): Int = try {
        stream.read()
    } catch (e: SitePackageException) {
        throw e
    } catch (_: IOException) {
        throw SitePackageException(SiteImportError.INVALID_DATA)
    }

    private fun parseHeader(line: String): SitePackageHeader {
        val dto = try {
            SitePackageFormat.json.decodeFromString(HeaderDto.serializer(), line)
        } catch (_: SerializationException) {
            invalid()
        } catch (_: IllegalArgumentException) {
            invalid()
        }
        if (dto.type != "header" || dto.format != SitePackageFormat.FORMAT) invalid()
        if (dto.version != SitePackageFormat.VERSION) throw SitePackageException(SiteImportError.UNSUPPORTED_VERSION)
        val exportedAt = SitePackageFormat.parseTime(dto.exportedAt) ?: invalid()
        val expiresAt = SitePackageFormat.parseTime(dto.expiresAt) ?: invalid()
        if (expiresAt <= exportedAt || expiresAt - exportedAt > SitePackageFormat.MAX_VALIDITY_MILLIS) invalid()
        if (dto.site.id <= 0) invalid()
        return SitePackageHeader(
            instanceUrl = dto.instance.url,
            instanceId = dto.instance.id,
            siteId = dto.site.id,
            siteName = NetBoxFieldRepository.clip(dto.site.name),
            exportedAtMillis = exportedAt,
            expiresAtMillis = expiresAt,
            exportedBy = NetBoxFieldRepository.clip(dto.exportedBy),
        )
    }

    private fun parseObject(line: String): JsonObject = try {
        SitePackageFormat.json.parseToJsonElement(line) as? JsonObject ?: invalid()
    } catch (_: SerializationException) {
        invalid()
    }

    private fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    /** One UTF-8 line without its newline; null at the end of the body. */
    private fun readLine(): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = try {
                body.read()
            } catch (e: SitePackageException) {
                throw e
            } catch (_: IOException) {
                throw SitePackageException(SiteImportError.INVALID_DATA) // gzip format: authenticated, but malformed
            }
            if (b < 0) {
                if (out.size() == 0) return null
                invalid() // every line ends with a newline
            }
            if (b == '\n'.code) break
            if (out.size() >= limits.maxLineBytes) throw SitePackageException(SiteImportError.TOO_LARGE)
            out.write(b)
        }
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(out.toByteArray()))
                .toString()
        } catch (_: CharacterCodingException) {
            invalid()
        }
    }

    override fun close() {
        runCatching { source.close() }
    }

    private fun invalid(): Nothing = throw SitePackageException(SiteImportError.INVALID_DATA)

    /** Turns any failure of the decrypting stream (authentication, truncation) into UNREADABLE. */
    private class Authenticated(input: InputStream) : FilterInputStream(input) {
        override fun read(): Int = guard { super.read() }
        override fun read(b: ByteArray, off: Int, len: Int): Int = guard { super.read(b, off, len) }
        override fun skip(n: Long): Long = guard { super.skip(n) }

        private inline fun <T> guard(block: () -> T): T = try {
            block()
        } catch (_: IOException) {
            throw SitePackageException(SiteImportError.UNREADABLE)
        } catch (_: java.security.GeneralSecurityException) {
            throw SitePackageException(SiteImportError.UNREADABLE)
        }
    }

    /** Stops reading past [max] decompressed bytes (a small file can inflate a lot). */
    private class Bounded(input: InputStream, private val max: Long) : FilterInputStream(input) {
        private var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) add(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) add(it.toLong()) }
        private fun add(n: Long) {
            count += n
            if (count > max) throw SitePackageException(SiteImportError.TOO_LARGE)
        }
    }
}

/**
 * Writes a package (tests, test vectors, and any exporter written in Kotlin). Records must come in
 * [SitePackageFormat.RECORD_TYPES] order. [finish] writes the end record and the final segment,
 * and closes [output]; without it the file never authenticates as complete.
 */
internal class SitePackageWriter(
    output: OutputStream,
    /** The phones the package is for: their public keys, DER SubjectPublicKeyInfo. */
    phones: List<ByteArray>,
    header: SitePackageHeader,
    key: ByteArray = ByteArray(SitePackageFormat.KEY_BYTES).also { SecureRandom().nextBytes(it) },
) {
    private val encrypting: OutputStream
    private val gzip: GZIPOutputStream
    private val counts = IntArray(SitePackageFormat.RECORD_TYPES.size)
    private var position = 0

    init {
        val preamble = SitePackageFormat.preamble(SitePackageFormat.recipientBlock(phones, key))
        output.write(preamble)
        encrypting = SitePackageFormat.streamingAead(key).newEncryptingStream(output, preamble)
        gzip = GZIPOutputStream(encrypting, 64 * 1024)
        line(
            buildJsonObject {
                put("type", "header")
                put("format", SitePackageFormat.FORMAT)
                put("version", SitePackageFormat.VERSION)
                put("instance", buildJsonObject { put("url", header.instanceUrl); put("id", header.instanceId) })
                put("site", buildJsonObject { put("id", header.siteId); put("name", header.siteName) })
                put("exported_at", SitePackageFormat.formatTime(header.exportedAtMillis))
                put("expires_at", SitePackageFormat.formatTime(header.expiresAtMillis))
                put("exported_by", header.exportedBy)
            },
        )
    }

    fun record(type: String, obj: JsonObject) {
        require(type != "background")
        advance(type)
        line(buildJsonObject { put("type", type); put("object", obj) })
    }

    fun background(floorPlanId: Long, contentType: String, bytes: ByteArray) {
        advance("background")
        line(
            buildJsonObject {
                put("type", "background")
                put("floorplan", floorPlanId)
                put("content_type", contentType)
                put("data", Base64.getEncoder().encodeToString(bytes))
            },
        )
    }

    fun finish() {
        line(
            buildJsonObject {
                put("type", "end")
                put("counts", buildJsonObject { SitePackageFormat.RECORD_TYPES.forEachIndexed { i, t -> put(t, counts[i]) } })
            },
        )
        gzip.close()
    }

    private fun advance(type: String) {
        val index = SitePackageFormat.RECORD_TYPES.indexOf(type)
        require(index >= position) { "$type out of order" }
        position = index
        counts[index]++
    }

    private fun line(obj: JsonObject) {
        gzip.write((obj.toString() + "\n").toByteArray(StandardCharsets.UTF_8))
    }
}

/** For callers that only need the value of a primitive (`"site": {"id": 1}` style ids). */
internal fun JsonObject.longValue(name: String): Long? = (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.jsonPrimitive?.longOrNull

/** What a package says about itself, read before packages-only mode opens for its NetBox instance. */
sealed interface SitePackagePeek {
    data class Ready(val instanceUrl: String, val siteName: String, val expiresAtMillis: Long) : SitePackagePeek
    data class Refused(val reason: SiteImportError) : SitePackagePeek
}

/**
 * Reads only the header of [file] (issue #16): enough to check that the package is for this phone,
 * decrypts, is not expired at [nowMillis] and names a NetBox instance. Packages-only mode opens for
 * that instance, then imports the file the usual way, with every check.
 */
suspend fun peekSitePackage(
    file: SitePackageFile,
    phoneKey: PhoneKey?,
    nowMillis: Long,
    limits: SitePackageLimits = SitePackageLimits(),
): SitePackagePeek = withContext(Dispatchers.IO) {
    try {
        val key = phoneKey ?: throw SitePackageException(SiteImportError.PHONE_NOT_SET_UP)
        val input = try {
            file.open()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw SitePackageException(SiteImportError.READ_FAILED)
        }
        val header = input.use { SitePackageReader(it, key, limits).use { reader -> reader.header } }
        val instance = runCatching { NetBoxClient.normalizeUrl(header.instanceUrl) }.getOrNull()
            ?: throw SitePackageException(SiteImportError.INVALID_DATA)
        if (nowMillis >= header.expiresAtMillis) throw SitePackageException(SiteImportError.EXPIRED)
        SitePackagePeek.Ready(instance, header.siteName, header.expiresAtMillis)
    } catch (e: SitePackageException) {
        SitePackagePeek.Refused(e.error)
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        SitePackagePeek.Refused(SiteImportError.READ_FAILED)
    }
}
