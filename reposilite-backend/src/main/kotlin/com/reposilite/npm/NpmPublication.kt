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

package com.reposilite.npm

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.reposilite.ReposiliteObjectMapper.DEFAULT_OBJECT_MAPPER
import com.reposilite.repository.api.RepositoryVisibility
import com.reposilite.repository.api.RepositoryVisibility.PRIVATE
import com.reposilite.shared.ErrorResponse
import com.reposilite.shared.badRequestError
import com.reposilite.shared.stream.BoundedInputStream
import com.reposilite.shared.stream.BoundedInputStreamLimitExceededException
import com.reposilite.shared.toErrorResult
import com.reposilite.storage.api.Location
import io.javalin.http.HttpStatus.CONTENT_TOO_LARGE
import org.apache.commons.codec.digest.DigestUtils
import panda.std.Result
import panda.std.asSuccess
import java.io.InputStream
import java.util.Base64

internal class NpmPublication(
    val version: String,
    val tag: String,
    val manifest: ObjectNode,
    val tarball: ByteArray,
)

private const val MAX_PUBLISH_MIB = 16L
private const val NUMBER = "(?:0|[1-9][0-9]*)"
private const val IDENTIFIER = "(?:$NUMBER|[0-9]*[a-zA-Z-][a-zA-Z0-9-]*)"
private val versionPattern = Regex("""$NUMBER\.$NUMBER\.$NUMBER(?:-$IDENTIFIER(?:\.$IDENTIFIER)*)?""")
private val reader = DEFAULT_OBJECT_MAPPER.reader().with(FAIL_ON_TRAILING_TOKENS)

internal fun Location.tarballName(version: String): String =
    "${getSimpleName()}-$version.tgz"

internal fun Location.isValidVersion(version: String): Boolean =
    tarballName(version).length <= 255 && versionPattern.matches(version)

internal fun readPublication(name: Location, visibility: RepositoryVisibility, body: InputStream): Result<NpmPublication, ErrorResponse> =
    readDocument(body)
        .flatMap { it.toPublication(name, visibility) }
        .flatMap { it.verifyAndSetChecksums() }

private fun readDocument(body: InputStream): Result<JsonNode, ErrorResponse> =
    try {
        reader.readTree(BoundedInputStream(body, MAX_PUBLISH_MIB * 1024 * 1024)).asSuccess()
    } catch (_: BoundedInputStreamLimitExceededException) {
        CONTENT_TOO_LARGE.toErrorResult("Publish request exceeds $MAX_PUBLISH_MIB MiB")
    } catch (_: JsonProcessingException) {
        badRequestError("Invalid publish request")
    }

private fun JsonNode.singleEntry(field: String) =
    path(field).properties().singleOrNull()

private fun JsonNode.toPublication(name: Location, visibility: RepositoryVisibility): Result<NpmPublication, ErrorResponse> {
    val (version, manifest) = singleEntry("versions") ?: return badRequestError("Expected one package version")
    val (tag, taggedVersion) = singleEntry("dist-tags") ?: return badRequestError("Expected one distribution tag")
    val packageName = path("name").textValue()
    val filename = name.tarballName(version)

    return when {
        path("access").textValue() == "restricted" && visibility != PRIVATE -> badRequestError("Restricted packages require a private repository")
        packageName != name.toString() -> badRequestError("Package name does not match the request")
        manifest !is ObjectNode || manifest.path("name").textValue() != packageName -> badRequestError("Invalid package manifest")
        !name.isValidVersion(version) -> badRequestError("Invalid package version")
        manifest.path("version").textValue() != version -> badRequestError("Version does not match the manifest")
        tag.isBlank() || tag.length > 255 || tag.any { it.isISOControl() } -> badRequestError("Invalid distribution tag")
        taggedVersion.textValue() != version -> badRequestError("Version does not match the distribution tag")
        else -> readTarball(filename, "$name-$version.tgz").map { NpmPublication(version, tag, manifest, it) }
    }
}

private fun JsonNode.readTarball(unscopedName: String, scopedName: String): Result<ByteArray, ErrorResponse> {
    val (filename, attachment) = singleEntry("_attachments") ?: return badRequestError("Expected one tarball")
    if (filename != unscopedName && filename != scopedName) {
        return badRequestError("Unexpected tarball name")
    }

    val data = attachment.path("data").textValue()
    if (data.isNullOrEmpty()) {
        return badRequestError("Missing tarball data")
    }

    return try {
        Base64.getDecoder().decode(data).asSuccess()
    } catch (_: IllegalArgumentException) {
        badRequestError("Invalid tarball encoding")
    }
}

private fun NpmPublication.verifyAndSetChecksums(): Result<NpmPublication, ErrorResponse> {
    val shasum = DigestUtils.sha1Hex(tarball)
    val integrity = "sha512-" + Base64.getEncoder().encodeToString(DigestUtils.sha512(tarball))
    val dist = manifest.path("dist")
    if (dist.path("shasum").asText(shasum) != shasum || dist.path("integrity").asText(integrity) != integrity) {
        return badRequestError("Invalid tarball checksum")
    }

    manifest.putObject("dist")
        .put("shasum", shasum)
        .put("integrity", integrity)
    return asSuccess()
}
