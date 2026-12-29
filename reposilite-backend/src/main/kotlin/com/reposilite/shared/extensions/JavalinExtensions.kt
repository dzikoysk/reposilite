/*
 * Copyright (c) 2020-2026 dzikoysk
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.reposilite.shared.extensions

import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.databind.SerializerProvider
import com.fasterxml.jackson.databind.ser.std.StdSerializer
import com.reposilite.shared.ErrorResponse
import com.reposilite.shared.stream.contentLength
import com.reposilite.storage.api.encodePathSegment
import io.javalin.http.ContentType
import io.javalin.http.Context
import io.javalin.http.HandlerType.HEAD
import io.javalin.http.HandlerType.OPTIONS
import io.javalin.http.Header.CACHE_CONTROL
import io.javalin.http.Header.CONTENT_SECURITY_POLICY
import io.javalin.http.Header.LAST_MODIFIED
import io.javalin.http.HttpStatus
import java.io.Closeable
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.Charset
import kotlin.time.Duration.Companion.hours
import org.eclipse.jetty.ee10.servlet.HttpOutput
import org.eclipse.jetty.ee10.servlet.ServletContextRequest
import panda.std.Result
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal class ContentTypeSerializer : StdSerializer<ContentType> {

    constructor() : this(null)
    constructor(type: Class<ContentType>?) : super(type)

    override fun serialize(value: ContentType, gen: JsonGenerator, provider: SerializerProvider) {
        gen.writeString(value.mimeType)
    }

}

object EmptyBody

data class HtmlResponse(val content: String)

fun Context.response(result: Any): Context =
    also {
        when (result) {
            is EmptyBody, Unit -> return@also
            is Context -> return@also
            is Result<*, *> -> {
                result.consume(
                    { value -> response(value) },
                    { error -> response(error) }
                )
                return@also
            }
        }

        if (!acceptsBody() || !outputStream().isProbablyOpen()) {
            if (result is InputStream) {
                result.silentClose()
            }

            return@also
        }

        clearContentLength()

        when (result) {
            is ErrorResponse -> error(result)
            is HtmlResponse -> html(result.content)
            is InputStream -> result(result)
            is String -> result(result)
            else -> json(result)
        }
    }

internal val maxAge = System.getProperty("reposilite.maven.maxAge", 1.hours.inWholeSeconds.toString()).toLong()

internal fun Context.resultAttachment(
    name: String,
    contentType: ContentType,
    lastTimeModified: Instant?,
    compressionStrategy: String,
    cache: Boolean,
    data: InputStream
) {
    attachmentHeaders(
        name = name,
        contentType = contentType,
        contentLength = data.contentLength,
        lastTimeModified = lastTimeModified,
        compressionStrategy = compressionStrategy,
        cache = cache,
    )

    when {
        acceptsBody() -> result(data)
        else -> data.silentClose()
    }
}

internal fun Context.attachmentHeaders(
    name: String,
    contentType: ContentType,
    contentLength: Long,
    lastTimeModified: Instant?,
    compressionStrategy: String,
    cache: Boolean,
) {
    header(CONTENT_SECURITY_POLICY, "sandbox")

    if (!contentType.isHumanReadable) {
        contentDisposition("""attachment; filename="$name"; filename*=utf-8''${encodePathSegment(name)}""")
    }

    if (compressionStrategy == "none" && contentLength > 0) {
        contentLength(contentLength) // Using this with GZIP ends up with "Premature end of Content-Length delimited message body".
    }

    if (lastTimeModified != null) {
        lastModified(lastTimeModified)
    }

    when {
        cache -> header(CACHE_CONTROL, "public, max-age=$maxAge")
        else -> header(CACHE_CONTROL, "no-cache, no-store, max-age=0")
    }

    contentType(contentType)
}

internal fun Context.abortCommittedResponseOnReadFailure(source: InputStream): InputStream =
    object : FilterInputStream(source) {
        override fun read(): Int = readOrAbort { super.read() }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
            readOrAbort { super.read(bytes, offset, length) }

        private fun readOrAbort(read: () -> Int): Int =
            try {
                read()
            } catch (failure: IOException) {
                if (res().isCommitted) {
                    // A regular close can send a successful end-of-body for a chunked response.
                    runCatching { ServletContextRequest.getServletContextRequest(req())?.servletChannel?.abort(failure) }
                        .onFailure { if (it !== failure) failure.addSuppressed(it) }
                }
                throw failure
            }
    }

fun Context.acceptsBody(): Boolean =
    method() != HEAD && method() != OPTIONS

fun Context.clearContentLength(): Context =
    also { contentLength(-1) }

fun Context.contentLength(length: Long): Context =
    also { res().setContentLengthLong(length) }

fun Context.encoding(encoding: Charset): Context =
    encoding(encoding.name())

fun Context.encoding(encoding: String): Context =
    also { res().characterEncoding = encoding }

fun Context.contentDisposition(disposition: String): Context =
    header("Content-Disposition", disposition)

private val gmtZone = ZoneId.of("GMT")

fun Context.lastModified(time: Instant): Context =
    header(LAST_MODIFIED, DateTimeFormatter.RFC_1123_DATE_TIME.format(time.atZone(gmtZone)))

fun Context.uri(): String =
    path()

fun Context.error(error: ErrorResponse): Context =
    error(error.status, error)

fun Context.error(status: HttpStatus, error: Any): Context =
    error(status.code, error)

fun Context.error(status: Int, error: Any): Context =
    status(status).json(error)

fun OutputStream.isProbablyOpen(): Boolean =
    when (this) {
        is HttpOutput -> !isClosed
        else -> true
    }

fun Closeable?.silentClose() =
    runCatching {
        this?.close()
    }
