package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.model.MAX_PHOTO_UPLOAD_BYTES
import br.com.fieldcompanion.data.model.PhotoAttachmentText
import br.com.fieldcompanion.data.model.PhotoObject
import br.com.fieldcompanion.data.model.PhotoTarget
import br.com.fieldcompanion.data.model.PhotoUpload
import br.com.fieldcompanion.data.local.InMemoryPendingTokenRevocations
import br.com.fieldcompanion.data.local.NetBoxCredentials
import br.com.fieldcompanion.data.local.PendingRevocation
import br.com.fieldcompanion.data.local.RevocationUnconfirmed
import br.com.fieldcompanion.data.local.PendingTokenRevocations
import br.com.fieldcompanion.data.local.TokenRevocations
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import br.com.fieldcompanion.data.local.PlanImageType
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Callback
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import br.com.fieldcompanion.data.model.PingOutcome
import br.com.fieldcompanion.data.model.PingResult
import okio.Buffer
import okio.BufferedSink
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

data class NetBoxStatus(val version: String, val hasMapPlugin: Boolean, val hasPingPlugin: Boolean = false)

class NetBoxClient internal constructor(
    baseUrl: String,
    token: String,
    transport: OkHttpClient,
    private val trust: CertificateTrust? = null,
    private val certificateSha256: String? = null,
    private val ownedTokenId: Long? = null,
    /** Only for [signIn]: a client with no token, which can call nothing but the token endpoint. */
    private val anonymous: Boolean = false,
    /** Timeout of one on-demand ping (the plugin pings inside the request). Tests pass less. */
    private val pingTimeoutMillis: Long = PING_TIMEOUT_MILLIS,
    /** Write and read timeout of a photo upload; the whole call may take twice as long. Tests pass less. */
    private val uploadTimeoutMillis: Long = UPLOAD_TIMEOUT_MILLIS,
    /** How reads wait out a 429/503 (throttling proxy). Tests pass a fast sleeper. */
    internal val retryPolicy: RetryPolicy = RetryPolicy(),
    /** Packages-only mode ([packagesOnly]): no token, and no request ever leaves the phone. */
    private val noNetwork: Boolean = false,
) {
    constructor(credentials: NetBoxCredentials) : this(
        credentials.url,
        credentials.token,
        defaultTransport,
        CertificateTrust(CertificateTrust.systemTrustManager(), credentials.certificateSha256),
        credentials.certificateSha256,
        credentials.ownedTokenId,
    )

    val serverUrl = normalizeUrl(baseUrl)

    /** True for the client of packages-only mode, which sends nothing ([packagesOnly]). */
    val packagesOnly: Boolean get() = noNetwork
    private val tokenValue = token.trim()
    private val authorization: String? = if (anonymous) null else authorizationFor(tokenValue)
    private val transport = transport.newBuilder().followRedirects(false).followSslRedirects(false)
        .also { trust?.applyTo(it) }
        .build()

    /**
     * The ping waits for count × timeout on the server (plus SSH to a jump host), so it has its own
     * longer timeouts. Derived from [transport]: same pinned trust, host check and no redirects.
     */
    private val pingTransport = this.transport.newBuilder()
        .readTimeout(pingTimeoutMillis, TimeUnit.MILLISECONDS)
        .callTimeout(pingTimeoutMillis, TimeUnit.MILLISECONDS)
        .build()

    /** A 5 MiB photo on a weak mobile link needs longer than inventory reads. Same trust, no retry. */
    private val uploadTransport = this.transport.newBuilder()
        .retryOnConnectionFailure(false)
        .writeTimeout(uploadTimeoutMillis, TimeUnit.MILLISECONDS)
        .readTimeout(uploadTimeoutMillis, TimeUnit.MILLISECONDS)
        .callTimeout(uploadTimeoutMillis * 2, TimeUnit.MILLISECONDS)
        .build()

    private val apiBase = (serverUrl + "api/").toHttpUrl()

    /**
     * Every request passes here (FR-9): the app reads NetBox and sends only the approved writes.
     * - The sign-in client (no token, [anonymous]) may only POST `users/tokens/provision/`.
     * - A signed-in client may GET anything, POST netbox-ping's `ping-now` or one device/rack photo, and DELETE
     *   `users/tokens/<id>/` only for the token this app created itself ([ownedTokenId]).
     * Paths are compared whole, with no query; any other method or route is refused before it leaves.
     */
    internal fun isAllowed(
        method: String,
        url: HttpUrl,
        photoType: String? = null,
        photoId: Long? = null,
    ): Boolean {
        if (noNetwork) return false
        if (anonymous) return method == "POST" && url == apiBase.resolve(TOKEN_PROVISION_PATH)
        return when (method) {
            "GET" -> true
            "POST" -> url == apiBase.resolve(PING_NOW_PATH) ||
                (url == apiBase.resolve(PHOTOS_PATH) && photoId != null && photoId > 0 &&
                    PhotoObject.entries.any { it.netBoxType == photoType })
            "DELETE" -> ownedTokenId != null && ownedTokenId > 0 && url == apiBase.resolve("users/tokens/$ownedTokenId/")
            else -> false
        }
    }

    internal suspend fun uploadPhoto(target: PhotoTarget, jpeg: ByteArray, text: PhotoAttachmentText): PhotoUpload {
        if (target.id <= 0) return PhotoUpload.FAILED
        if (jpeg.size > MAX_PHOTO_UPLOAD_BYTES) return PhotoUpload.TOO_LARGE
        if (!PlanImageType.JPEG.matches(jpeg)) return PhotoUpload.FAILED

        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("object_type", target.type.netBoxType)
            .addFormDataPart("object_id", target.id.toString())
            .addFormDataPart("name", text.name)
            .apply { if (text.description.isNotEmpty()) addFormDataPart("description", text.description) }
            .addFormDataPart("image", "photo.jpg", jpeg.toRequestBody("image/jpeg".toMediaType()))
            .build()
        val body = PhotoRequestBody(target, multipart)
        return try {
            call(apiBase.resolve(PHOTOS_PATH)!!, "POST", body, via = uploadTransport, readErrors = true) {
                when (it.code) {
                    201 -> PhotoUpload.SENT
                    403 -> PhotoUpload.NO_PERMISSION
                    413 -> PhotoUpload.TOO_LARGE
                    408 -> PhotoUpload.RETRYABLE
                    // A gateway timeout comes after NetBox got the body; it may have stored the photo.
                    504 -> PhotoUpload.MAYBE_SENT
                    else -> PhotoUpload.FAILED
                }
            }
        } catch (_: FieldError.Offline) {
            // Body fully written and then no answer (timeout, cut connection): NetBox may have it.
            if (body.sent) PhotoUpload.MAYBE_SENT else PhotoUpload.RETRYABLE
        } catch (_: FieldError) {
            PhotoUpload.FAILED
        }
    }

    /** The allowlist sees the same target used to build the multipart. Never replay a write. */
    private class PhotoRequestBody(val target: PhotoTarget, private val multipart: MultipartBody) : RequestBody() {
        @Volatile var sent = false
            private set

        override fun contentType() = multipart.contentType()
        override fun contentLength() = multipart.contentLength()
        override fun writeTo(sink: BufferedSink) {
            multipart.writeTo(sink)
            sink.flush()
            sent = true
        }
        override fun isOneShot() = true
    }

    /**
     * Pings one IP from the NetBox server or its jump host (netbox-ping `ping-now`) and maps the
     * answer. One attempt; the body is `{"ip_address": <id>}`. Errors never carry the token.
     */
    suspend fun pingNow(ipAddressId: Long): PingOutcome {
        // A controlled failure, never an exception on the caller's (UI) coroutine.
        if (ipAddressId <= 0) return PingOutcome.Failed(FieldError.NotFound)
        val url = apiBase.resolve(PING_NOW_PATH)!!
        val body = """{"ip_address":$ipAddressId}""".toRequestBody(JSON_MEDIA)
        return try {
            call(url, method = "POST", body = body, via = pingTransport, readErrors = true) { response -> pingOutcome(response) }
        } catch (error: FieldError) {
            PingOutcome.Failed(error)
        }
    }

    private fun pingOutcome(response: Response): PingOutcome = when (response.code) {
        200 -> PingOutcome.Done(decode<PingResultDto>(response).toResult())
        401 -> PingOutcome.Failed(FieldError.Unauthorized)
        403 -> PingOutcome.NoPermission
        // The plugin answers {"ip_address": "IP address N not found."}; any other 404 means the
        // route itself is missing (no netbox-ping, or a version without ping-now).
        404 -> if (isIpNotFound(response)) PingOutcome.IpNotFound else PingOutcome.NotSupported
        // A netbox-ping without ping-now routes the path to the detail view, which has no POST.
        405 -> PingOutcome.NotSupported
        503 -> PingOutcome.PingerUnavailable
        else -> PingOutcome.Failed(FieldError.Server(response.code))
    }

    /**
     * Reads the whole body first: a cut or too large body, or a timeout, is a failure (IOException
     * → Offline, limit → Server), not a missing route. Only a fully read body that isn't the
     * plugin's JSON (HTML, other JSON, invalid JSON) counts as a missing route.
     */
    private fun isIpNotFound(response: Response): Boolean {
        val text = readBody(response, MAX_RESPONSE_BYTES)
        return try {
            val element = json.parseToJsonElement(text)
            element is kotlinx.serialization.json.JsonObject && "ip_address" in element
        } catch (_: SerializationException) {
            false // HTML or invalid JSON: not the plugin's answer
        }
    }

    suspend fun status(): NetBoxStatus = status(reportCertificate = false)

    private suspend fun status(reportCertificate: Boolean): NetBoxStatus = get("status/", reportCertificate) { response ->
        val status = decode<StatusResponse>(response)
        if (!versionFormat.matches(status.version) || status.version == tokenValue) throw FieldError.Server()
        NetBoxStatus(
            status.version,
            hasMapPlugin = "netbox_map" in status.plugins || "netbox-map" in status.plugins,
            hasPingPlugin = "netbox_ping" in status.plugins || "netbox-ping" in status.plugins,
        )
    }

    class VerifiedConnection internal constructor(
        val credentials: NetBoxCredentials,
        val status: NetBoxStatus,
        val authenticatedUsername: String?,
    )

    /**
     * The status endpoint can be public. This check verifies authentication for NetBox 4.5+
     * without asserting access to inventory. The username is available in memory for optional photo stamps.
     * https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/netbox/urls.py#L49-L50
     *
     * A certificate the system does not trust throws [UntrustedCertificate] (other calls report it
     * as [FieldError.Offline]). The verified credentials keep this client's pinned certificate.
     */
    suspend fun verifyConnection(): VerifiedConnection {
        trust?.takeRefused()
        val status = status(reportCertificate = true)
        val username = authenticatedUsername(reportCertificate = true)
        return VerifiedConnection(
            NetBoxCredentials(serverUrl, tokenValue, certificateSha256 = certificateSha256, ownedTokenId = ownedTokenId),
            status,
            username,
        )
    }

    /** Reads the current authenticated identity without treating public status as proof of identity. */
    suspend fun authenticatedUsername(): String? = authenticatedUsername(reportCertificate = false)

    private suspend fun authenticatedUsername(reportCertificate: Boolean): String? =
        get("authentication-check/", reportCertificate = reportCertificate) { response ->
            if (response.code != 200) throw FieldError.Server(response.code)
            val user = decode<AuthenticatedUser>(response)
            if (user.id <= 0 || user.username.isBlank()) throw FieldError.Server()
            user.username.takeUnless { tokenValue in it }
        }

    /**
     * Creates this device's token from a NetBox user name and password (`POST users/tokens/provision/`).
     * A certificate the system does not trust throws [UntrustedCertificate] before anything is sent,
     * so the password never goes to a server the user has not accepted. The password is used for this
     * one request and kept nowhere. A wrong user name or password is [FieldError.Unauthorized].
     */
    private suspend fun provisionToken(username: String, password: String, description: String): ProvisionedToken {
        trust?.takeRefused()
        val body = buildJsonObject {
            put("username", username)
            put("password", password)
            put("description", description)
            // Writes are still limited by what the user may do in NetBox. The token needs this to delete itself.
            put("write_enabled", true)
            put("expires", JsonPrimitive(Instant.now().plus(TOKEN_LIFETIME).truncatedTo(ChronoUnit.SECONDS).toString()))
        }.toString().toRequestBody(jsonMediaType)
        val url = apiBase.resolve(TOKEN_PROVISION_PATH)!!
        return call(url, method = "POST", body = body, reportCertificate = true) { response ->
            val created = decode<ProvisionResponse>(response)
            // NetBox 4.5+ (version 2): the full token is nbt_<key>.<token>. Before that the key is the token.
            val full = if (created.version == 2) "nbt_${created.key}.${created.token ?: throw FieldError.Server()}" else created.key
            if (created.id <= 0 || !tokenFormat.matches(full)) throw FieldError.Server()
            ProvisionedToken(created.id, full)
        }
    }

    /**
     * Deletes the token this client authenticates with, for a token this app created (it has an
     * [ownedTokenId]). Does nothing for a token the user pasted. The caller retains failed
     * revocations for another attempt.
     */
    suspend fun revokeOwnToken() {
        val id = ownedTokenId ?: return
        call((serverUrl + "api/users/tokens/$id/").toHttpUrl(), method = "DELETE", readErrors = true) { response ->
            when {
                response.isSuccessful -> Unit
                // NetBox's own JSON 404 for this exact token: it no longer exists, so it counts as revoked.
                // Any other 404 (a proxy or HTML page, a cut body) is not proof and stays for the next try.
                response.code == 404 && isNetBoxNotFound(response) -> Unit
                else -> throw httpError(response.code)
            }
        }
    }

    /** A complete JSON body `{"detail": "..."}`, as NetBox's REST API answers a missing object. */
    private fun isNetBoxNotFound(response: Response): Boolean {
        if (response.body?.contentType()?.subtype != "json") return false
        val text = readBody(response, MAX_RESPONSE_BYTES)
        val detail = try {
            (json.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject)?.get("detail") as? JsonPrimitive
        } catch (_: SerializationException) {
            null
        }
        return detail?.isString == true
    }

    private class ProvisionedToken(val id: Long, val token: String)

    /**
     * Read-only GET of an API path relative to `/api/` (for example `dcim/devices/`), with query
     * [params] encoded by OkHttp. Returns the parsed JSON. Errors are [FieldError]s with fixed
     * texts: the token, headers and response body never reach a message or a log.
     */
    internal suspend fun getJson(path: String, params: List<Pair<String, String>> = emptyList()): JsonElement {
        require(!path.startsWith("/") && "?" !in path && ".." !in path) { "Relative API path expected" }
        val url = (serverUrl + "api/" + path).toHttpUrl().newBuilder().apply {
            params.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build()
        val budget = currentCoroutineContext()[FetchBudget]
        var attempt = 0
        while (true) {
            budget?.beforeRequest() // every attempt counts as a request
            val answer = call(url, method = "GET", budget = budget, readErrors = true) { response ->
                if (response.code == 429 || response.code == 503) {
                    return@call JsonAnswer.RetryLater(response.code, retryAfterMillis(response.header("Retry-After")))
                }
                if (!response.isSuccessful) throw httpError(response.code)
                // The page limit, and never more than what is left of the operation's budget.
                val limit = minOf(MAX_LIST_RESPONSE_BYTES, budget?.remainingBytes() ?: Long.MAX_VALUE)
                val raw = readBytes(response, limit)
                budget?.addBytes(raw.size.toLong())
                val text = raw.decodeToString()
                try {
                    JsonAnswer.Ok(json.parseToJsonElement(text))
                } catch (_: SerializationException) {
                    throw FieldError.Server()
                }
            }
            when (answer) {
                is JsonAnswer.Ok -> return answer.json
                is JsonAnswer.RetryLater -> {
                    // A proxy or WAF in front of NetBox is throttling: wait as asked (capped), a few
                    // times only, and never past the operation's deadline.
                    val wait = retryPolicy.delayFor(attempt, answer.afterMillis)
                    if (budget?.retryThrottled != true || attempt >= retryPolicy.maxRetries || wait == null) {
                        throw FieldError.Server(answer.code)
                    }
                    if (budget != null && wait >= budget.remainingMillis()) throw FieldError.Server(answer.code)
                    attempt++
                    retryPolicy.sleep(wait)
                }
            }
        }
    }

    private sealed interface JsonAnswer {
        class Ok(val json: JsonElement) : JsonAnswer
        class RetryLater(val code: Int, val afterMillis: Long?) : JsonAnswer
    }

    /** `Retry-After`: seconds, or an HTTP date; null when absent or unreadable. */
    private fun retryAfterMillis(value: String?): Long? {
        val v = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (v.length > 18 && v.all(Char::isDigit)) return Long.MAX_VALUE // past Long: "never", not a negative wait
        // Seconds beyond a day are as good as "never" (and a huge value can't overflow into a negative delay).
        v.toLongOrNull()?.let { return if (it < 0) null else if (it > MAX_RETRY_AFTER_SECONDS) Long.MAX_VALUE else it * 1000 }
        return runCatching {
            java.time.ZonedDateTime.parse(v, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() -
                System.currentTimeMillis()
        }.getOrNull()?.coerceAtLeast(0)
    }

    private suspend fun <T> get(endpoint: String, reportCertificate: Boolean = false, read: (Response) -> T): T =
        get((serverUrl + "api/" + endpoint).toHttpUrl(), reportCertificate = reportCertificate, read = read)

    private suspend fun <T> get(
        url: HttpUrl,
        accept: String = "application/json",
        budget: FetchBudget? = null,
        reportCertificate: Boolean = false,
        read: (Response) -> T,
    ): T = call(url, method = "GET", accept = accept, budget = budget, reportCertificate = reportCertificate, read = read)

    internal suspend fun getAttachmentImage(url: String, maxBytes: Long): ImageFetch {
        if (url.isBlank()) return ImageFetch.Rejected(ImageRejection.NOT_SAME_HOST)
        val absolute = serverUrl.toHttpUrl().resolve(url)
            ?: return ImageFetch.Rejected(ImageRejection.NOT_SAME_HOST)
        return getImage(absolute.toString(), maxBytes)
    }

    /** Why a plan background was not kept. The download goes on without it. */
    internal enum class ImageRejection { NOT_SAME_HOST, WRONG_TYPE, TOO_LARGE }

    internal sealed interface ImageFetch {
        class Image(val type: PlanImageType, val bytes: ByteArray) : ImageFetch
        data class Rejected(val reason: ImageRejection) : ImageFetch
    }

    /**
     * Downloads a floor-plan background with the token, only from this NetBox: HTTPS on the same
     * canonical host and port, no redirects. Accepts PNG, JPEG or WebP when both the Content-Type
     * and the file signature agree, up to [maxBytes]. A URL elsewhere is rejected before any request,
     * so the token never goes to another host. HTTP errors throw [FieldError] as usual.
     */
    internal suspend fun getImage(url: String, maxBytes: Long): ImageFetch {
        val base = serverUrl.toHttpUrl()
        val target = url.toHttpUrlOrNull()
        if (target == null || !target.isHttps || target.host != base.host || target.port != base.port ||
            target.username.isNotEmpty() || target.password.isNotEmpty()
        ) return ImageFetch.Rejected(ImageRejection.NOT_SAME_HOST)
        // Images count against the same operation budget as the JSON pages: requests, time and
        // bytes. One image over [maxBytes] is skipped; images that together pass the budget fail
        // the download (the saved copy stays).
        val budget = currentCoroutineContext()[FetchBudget]
        budget?.beforeRequest()
        return get(target, accept = PlanImageType.entries.joinToString(", ") { it.mimeType }, budget = budget) { response ->
            val type = PlanImageType.fromMimeType(response.header("Content-Type"))
                ?: return@get ImageFetch.Rejected(ImageRejection.WRONG_TYPE)
            val body = response.body ?: throw FieldError.Server()
            val left = budget?.remainingBytes() ?: Long.MAX_VALUE
            val length = body.contentLength()
            if (length > maxBytes) return@get ImageFetch.Rejected(ImageRejection.TOO_LARGE) // nothing read
            if (length > left) throw BudgetExceeded()
            // Stop at the smaller of the image limit and what is left of the budget, and debit every
            // byte read, also when the image is then refused.
            val cap = minOf(maxBytes, left)
            val source = body.source()
            val buffer = Buffer()
            var total = 0L
            try {
                while (total <= cap) {
                    val n = source.read(buffer, minOf(READ_CHUNK, cap + 1 - total))
                    if (n == -1L) break
                    total += n
                }
            } finally {
                budget?.addConsumed(total)
            }
            budget?.check()
            if (total > maxBytes) return@get ImageFetch.Rejected(ImageRejection.TOO_LARGE)
            val bytes = buffer.readByteArray()
            if (!type.matches(bytes)) ImageFetch.Rejected(ImageRejection.WRONG_TYPE) else ImageFetch.Image(type, bytes)
        }
    }

    private suspend fun <T> call(
        url: HttpUrl,
        method: String,
        body: RequestBody? = null,
        accept: String = "application/json",
        budget: FetchBudget? = null,
        reportCertificate: Boolean = false,
        via: OkHttpClient = transport,
        /** Passes non-2xx responses to [read] instead of mapping them to a [FieldError]. */
        readErrors: Boolean = false,
        read: (Response) -> T,
    ): T {
        // Packages-only mode has no NetBox to reach: every read fails as if NetBox were unreachable.
        if (noNetwork) throw FieldError.Offline
        val request = Request.Builder().url(url)
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("Accept", accept)
            .apply { authorization?.let { header("Authorization", it) } }
            .method(method, body)
            .build()
        val target = (body as? PhotoRequestBody)?.target
        check(isAllowed(request.method, request.url, target?.type?.netBoxType, target?.id)) {
            "Write requests are not allowed"
        }
        val transport = via
        return suspendCancellableCoroutine { continuation ->
            val call = transport.newCall(request)
            // The operation's deadline also bounds this call, body included.
            var cappedByBudget = false
            budget?.remainingMillis()?.let { left ->
                if (left <= 0) {
                    continuation.resumeWithException(BudgetExceeded())
                    return@suspendCancellableCoroutine
                }
                val own = transport.callTimeoutMillis.toLong()
                if (own == 0L || left < own) {
                    call.timeout().timeout(left, TimeUnit.MILLISECONDS)
                    cappedByBudget = true
                }
            }
            fun ioError(): Throwable = if (cappedByBudget && budget!!.remainingMillis() <= 0) BudgetExceeded() else FieldError.Offline
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    val refused = if (reportCertificate) trust?.takeRefused() else null
                    val untrusted = refused?.let { runCatching { UntrustedCertificate(CertificateDetails.of(it, url.host)) }.getOrNull() }
                    continuation.resumeWithException(untrusted ?: ioError())
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use {
                            if (!it.isSuccessful && !readErrors) throw httpError(it.code)
                            read(it)
                        }
                    } catch (_: IOException) {
                        continuation.resumeWithException(ioError())
                        return
                    } catch (error: FieldError) {
                        continuation.resumeWithException(error)
                        return
                    } catch (error: BudgetExceeded) {
                        continuation.resumeWithException(error)
                        return
                    } catch (_: RuntimeException) {
                        continuation.resumeWithException(FieldError.Server()) // never leave the caller waiting
                        return
                    }
                    continuation.resume(result)
                }
            })
        }
    }

    private fun httpError(code: Int): FieldError = when (code) {
        401, 403 -> FieldError.Unauthorized
        404 -> FieldError.NotFound
        else -> FieldError.Server(code)
    }

    private fun readBody(response: Response, maxBytes: Long): String = readBytes(response, maxBytes).decodeToString()

    /** Reads at most [maxBytes]; a longer body fails before it is kept. */
    private fun readBytes(response: Response, maxBytes: Long): ByteArray {
        val body = response.body ?: throw FieldError.Server()
        if (body.contentLength() > maxBytes) throw FieldError.Server()
        val source = body.source()
        if (source.request(maxBytes + 1)) throw FieldError.Server()
        return source.readByteArray()
    }

    private inline fun <reified T> decode(response: Response): T {
        val text = readBody(response, MAX_RESPONSE_BYTES)
        return try {
            json.decodeFromString<T>(text)
        } catch (_: SerializationException) {
            throw FieldError.Server()
        }
    }

    @Serializable
    private data class ProvisionResponse(val id: Long, val key: String, val token: String? = null, val version: Int = 1)

    @Serializable
    private data class AuthenticatedUser(val id: Long, val username: String)

    @Serializable
    private data class PingResultDto(
        @SerialName("is_reachable") val reachable: Boolean,
        @SerialName("response_time_ms") val responseTimeMs: Double? = null,
        @SerialName("last_checked") val lastChecked: String? = null,
    ) {
        fun toResult() = PingResult(
            answered = reachable,
            responseTimeMs = responseTimeMs?.takeIf { reachable && it >= 0 },
            checkedAtMillis = lastChecked?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() },
        )
    }

    @Serializable
    private data class StatusResponse(
        @SerialName("netbox-version") val version: String,
        val plugins: Map<String, String?>,
    )

    companion object {
        private const val MAX_RESPONSE_BYTES = 256 * 1024L
        internal const val PHOTOS_PATH = "extras/image-attachments/"
        /** netbox-ping on-demand ping, relative to `/api/`. */
        internal const val PING_NOW_PATH = "plugins/netbox-ping/ping-results/ping-now/"
        /** Token for this device from a user name and password (sign-in); relative to `/api/`. */
        internal const val TOKEN_PROVISION_PATH = "users/tokens/provision/"
        /** One ping can take count × timeout on the server, plus SSH to a jump host. */
        const val PING_TIMEOUT_MILLIS = 60_000L
        const val UPLOAD_TIMEOUT_MILLIS = 60_000L
        private val JSON_MEDIA = "application/json".toMediaType()
        private const val READ_CHUNK = 8192L
        /** How long a token created at sign-in lives; after that the app asks for the password again. */
        private val TOKEN_LIFETIME = Duration.ofDays(90)
        private val jsonMediaType = "application/json".toMediaType()
        private val tokenFormat = Regex("""[!-~]{1,256}""")
        /** One page of inventory (the repository asks for at most 100 objects per page). */
        private const val MAX_LIST_RESPONSE_BYTES = 8 * 1024 * 1024L
        private const val MAX_RETRY_AFTER_SECONDS = 86_400L
        private val versionFormat = Regex("""[0-9]+\.[0-9]+\.[0-9]+(?:[A-Za-z0-9.+-]+)?""")
        private val json = Json { ignoreUnknownKeys = true }
        // A page of 100 devices can take a while on a weak mobile link; a stalled read still fails.
        private val defaultTransport = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .build()

        /**
         * Signs in with a NetBox user name and password: asks NetBox for a token for [deviceName],
         * then verifies it like any other token. The returned credentials hold the token and its id
         * (so sign-out can delete it) and the accepted certificate, never the password.
         * [UntrustedCertificate] is thrown before the password is sent.
         */
        suspend fun signIn(
            inputUrl: String,
            username: String,
            password: String,
            deviceName: String,
            certificateSha256: String? = null,
            pending: PendingTokenRevocations,
        ): VerifiedConnection = signIn(inputUrl, username, password, deviceName, certificateSha256, defaultTransport, pending)

        internal suspend fun signIn(
            inputUrl: String,
            username: String,
            password: String,
            deviceName: String,
            certificateSha256: String?,
            transport: OkHttpClient,
            pending: PendingTokenRevocations = InMemoryPendingTokenRevocations(),
            revokeTimeoutMillis: Long = REVOKE_TIMEOUT_MILLIS,
        ): VerifiedConnection {
            val destination = normalizeUrl(inputUrl)
            ensure(username.isNotBlank() && '\u0000' !in username, InvalidSettings.Reason.INVALID_USER)
            ensure(password.isNotEmpty(), InvalidSettings.Reason.INVALID_PASSWORD)
            val trust = { CertificateTrust(CertificateTrust.systemTrustManager(), certificateSha256) }
            val description = tokenDescription(deviceName)
            val caller = currentCoroutineContext()
            caller.ensureActive()
            val revocations = TokenRevocations(pending, { it.revokeWith(transport) }, revokeTimeoutMillis)
            val record = withContext(NonCancellable) {
                // Let an already-sent POST return its token even if the screen closes. OkHttp
                // bounds the call and does not resend the provisioning request.
                val provisionTransport = transport.newBuilder()
                    .retryOnConnectionFailure(false)
                    .callTimeout(PROVISION_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                    .build()
                val created = NetBoxClient(destination, "", provisionTransport, trust(), certificateSha256, anonymous = true)
                    .provisionToken(username.trim(), password, description)
                val entry = PendingRevocation(destination, created.token, created.id, certificateSha256, System.currentTimeMillis())
                if (!runCatching { pending.add(entry) }.isSuccess) {
                    // Not recorded: delete it now, else keep trying to record it while the encrypted
                    // list may be writable, and say plainly that NetBox still has the token.
                    if (revocations.tryNow(entry)) throw FieldError.Server()
                    throw RevocationUnconfirmed(retained = runCatching { pending.add(entry) }.isSuccess)
                }
                entry
            }
            return try {
                caller.ensureActive()
                NetBoxClient(destination, record.token, transport, trust(), certificateSha256, record.tokenId)
                    .verifyConnection()
            } catch (error: Exception) {
                revocations.tryNow(record)
                throw error
            }
        }

        /** The description NetBox shows for the token created on [deviceName]. */
        fun tokenDescription(deviceName: String): String =
            "Field Companion - " + deviceName.filter { it.code in 32..126 }.trim().take(100).ifEmpty { "Android" }

        /** How long one token revocation may take (sign-in cleanup, sign-out, start-up retry). */
        const val REVOKE_TIMEOUT_MILLIS = 10_000L
        private const val PROVISION_TIMEOUT_MILLIS = 30_000L

        /** Revokes a pending token with the pinned trust it was created under. */
        suspend fun revoke(revocation: PendingRevocation) = revocation.revokeWith(defaultTransport)

        /**
         * The client of packages-only mode (issue #16): it names the NetBox instance that site
         * packages must come from, has no token and refuses every request before it is built, so
         * the phone never contacts that NetBox.
         */
        fun packagesOnly(instanceUrl: String): NetBoxClient =
            NetBoxClient(instanceUrl, "", defaultTransport, anonymous = true, noNetwork = true)

        internal suspend fun revokeWithTransportForTest(revocation: PendingRevocation, transport: OkHttpClient) =
            revocation.revokeWith(transport)

        private suspend fun PendingRevocation.revokeWith(transport: OkHttpClient) {
            val c = credentials()
            NetBoxClient(c.url, c.token, transport, CertificateTrust(CertificateTrust.systemTrustManager(), c.certificateSha256), c.certificateSha256, c.ownedTokenId)
                .revokeOwnToken()
        }

        /** Resolves form input before any request can be constructed. */
        fun credentialsForSettings(
            inputUrl: String,
            enteredToken: String,
            saved: NetBoxCredentials?,
        ): NetBoxCredentials {
            val destination = normalizeUrl(inputUrl)
            val token = enteredToken.trim()
            if (saved == null) {
                authorizationFor(token)
                return NetBoxCredentials(destination, token)
            }
            if (destination == normalizeUrl(saved.url)) {
                // Same NetBox: a certificate accepted for it stays accepted.
                // Another token typed in is not the one this app created, so it is not ours to delete.
                val kept = token.isEmpty() || token == saved.token.trim()
                return NetBoxCredentials(
                    destination, token.ifEmpty { saved.token },
                    certificateSha256 = saved.certificateSha256,
                    ownedTokenId = saved.ownedTokenId.takeIf { kept },
                )
            }
            ensure(token.isNotEmpty() && token != saved.token.trim(), InvalidSettings.Reason.NEW_TOKEN_REQUIRED)
            authorizationFor(token)
            return NetBoxCredentials(destination, token)
        }

        fun normalizeUrl(input: String): String {
            val value = input.trim()
            val uri = try {
                URI(value)
            } catch (_: URISyntaxException) {
                throw InvalidSettings(InvalidSettings.Reason.INVALID_URL)
            }
            val url = value.toHttpUrlOrNull()
            ensure(url != null && url.isHttps && !uri.rawAuthority.isNullOrBlank(), InvalidSettings.Reason.INVALID_URL)
            ensure('@' !in uri.rawAuthority && url!!.query == null && url.fragment == null, InvalidSettings.Reason.URL_EXTRAS)
            val path = url.encodedPath.trimEnd('/').removeSuffix("/api").trimEnd('/')
            ensure(!path.endsWith("/api"), InvalidSettings.Reason.NOT_BASE_URL)
            return url.newBuilder().encodedPath("$path/").build().toString()
        }

        /**
         * NetBox 4.5 uses Token for v1 and Bearer for v2 (nbt_<key>.<token>).
         * https://netboxlabs.com/docs/netbox/integrations/rest-api/#authenticating-to-the-api
         */
        private fun authorizationFor(token: String): String {
            ensure(token.isNotEmpty() && token.all { it in '!'..'~' }, InvalidSettings.Reason.INVALID_TOKEN)
            if (!token.startsWith("nbt_")) return "Token $token"
            val keyAndToken = token.removePrefix("nbt_").split('.', limit = 3)
            ensure(keyAndToken.size == 2 && keyAndToken.none { it.isEmpty() }, InvalidSettings.Reason.INVALID_TOKEN)
            return "Bearer $token"
        }
    }
}

/**
 * Settings the app refuses before any request. [reason] lets the screen show its own text; the
 * message is a fixed English fallback and never contains the URL or the token.
 */
class InvalidSettings(val reason: Reason) : IllegalArgumentException(reason.message) {
    enum class Reason(val message: String) {
        INVALID_URL("Enter a valid HTTPS NetBox URL."),
        URL_EXTRAS("Enter a NetBox URL without credentials, a query or a fragment."),
        NOT_BASE_URL("Enter the NetBox base URL."),
        INVALID_TOKEN("Enter a valid API token."),
        NEW_TOKEN_REQUIRED("Enter a new API token for this NetBox URL."),
        INVALID_USER("Enter your NetBox user name."),
        INVALID_PASSWORD("Enter your NetBox password."),
    }
}

@OptIn(kotlin.contracts.ExperimentalContracts::class)
private fun ensure(condition: Boolean, reason: InvalidSettings.Reason) {
    kotlin.contracts.contract { returns() implies condition }
    if (!condition) throw InvalidSettings(reason)
}

/**
 * Waits for a throttled read (HTTP 429 or 503). [Retry-After][delayFor] is honoured up to
 * [maxDelayMillis]; without it the wait doubles from [baseDelayMillis]. A longer Retry-After
 * than the cap gives up (null) instead of hammering the server sooner than asked.
 */
class RetryPolicy(
    val maxRetries: Int = 4,
    private val baseDelayMillis: Long = 1_000,
    private val maxDelayMillis: Long = 60_000,
    internal val sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) {
    init {
        require(maxRetries >= 0 && baseDelayMillis >= 0 && maxDelayMillis >= baseDelayMillis)
    }

    fun delayFor(attempt: Int, retryAfterMillis: Long?): Long? {
        if (retryAfterMillis != null) return retryAfterMillis.takeIf { it <= maxDelayMillis }
        return (baseDelayMillis shl attempt.coerceAtMost(16)).coerceAtMost(maxDelayMillis)
    }
}
