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

package com.reposilite.storage.s3

import com.reposilite.journalist.Journalist
import com.reposilite.journalist.Logger
import com.reposilite.shared.ErrorResponse
import com.reposilite.shared.badRequestError
import com.reposilite.shared.internalServerError
import com.reposilite.shared.notFoundError
import com.reposilite.shared.stream.SizedInputStream
import com.reposilite.status.FailureFacade
import com.reposilite.storage.StorageProvider
import com.reposilite.storage.api.DirectoryInfo
import com.reposilite.storage.api.DocumentInfo
import com.reposilite.storage.api.FileDetails
import com.reposilite.storage.api.Location
import com.reposilite.storage.api.SimpleDirectoryInfo
import com.reposilite.storage.api.UNKNOWN_LENGTH
import io.javalin.http.ContentType
import io.javalin.http.ContentType.APPLICATION_OCTET_STREAM
import io.javalin.http.ContentType.Companion.OCTET_STREAM
import io.javalin.http.HttpStatus.NOT_FOUND
import panda.std.Result
import panda.std.Result.error
import panda.std.Result.ok
import panda.std.asSuccess
import panda.std.letIf
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException
import software.amazon.awssdk.services.s3.model.CommonPrefix
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadBucketRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectResponse
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.NoSuchBucketException
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.model.S3Object
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.attribute.FileTime
import java.time.Instant

private val skipBucketCreation = System.getProperty("reposilite.s3.skip-bucket-creation", "false") == "true"

class S3StorageProvider(
    private val failureFacade: FailureFacade,
    private val s3: S3Client,
    private val bucket: String,
    private val keyPrefix: String = "",
) : StorageProvider, Journalist {

    init {
        if (!skipBucketCreation) {
            createBucketIfNotExists()
        }
    }

    private fun createBucketIfNotExists() {
        try {
            val headBucketRequest = HeadBucketRequest.builder()
                .bucket(bucket)
                .build()

            s3.headBucket(headBucketRequest)
        } catch (noSuchBucket: NoSuchBucketException) {
            try {
                s3.createBucket { it.bucket(bucket) }
            } catch (bucketExists: BucketAlreadyExistsException) {
                // ignored
            } catch (buckedOwned: BucketAlreadyOwnedByYouException) {
                // ignored
            }
        }
    }

    override fun shutdown() {
        s3.close()
    }

    override fun putFile(location: Location, inputStream: InputStream): Result<Unit, ErrorResponse> =
        inputStream.use { data ->
            // So... S3 API is disabled and requires content-length of every inserted object.
            // It means we're pretty doomed if we'd like to re-stream large artifacts that size is unknown.
            // To avoid 'Out of Memory' scenario of in-memory rewrite by S3 client, it's just safer to redistribute content from temp file.
            // Few unresolved issues addressing this case:
            // ~ https://github.com/aws/aws-sdk-java/issues/474
            // ~ https://github.com/aws/aws-sdk-java-v2/issues/37
            val temporary = File.createTempFile("reposilite-", "-s3-put")

            try {
                // Source stream failures belong to the caller, as in FileSystemStorageProvider
                temporary.outputStream().use { destination ->
                    data.copyTo(destination)
                }
                upload(location, temporary)
            } finally {
                temporary.delete()
            }
        }

    private fun upload(location: Location, file: File): Result<Unit, ErrorResponse> =
        try {
            val builder = PutObjectRequest.builder()
            builder.bucket(bucket)
            builder.key(location.toBucketKey())
            builder.contentType(ContentType.mimeTypeByExtension(location.getExtension()) ?: OCTET_STREAM)
            builder.contentLength(file.length())
            s3.putObject(builder.build(), RequestBody.fromFile(file))
            ok(Unit)
        } catch (exception: SdkException) {
            storageFailure("PUT object", exception)
        } catch (ioException: IOException) {
            failureFacade.throwException("S3 Storage Provider failed with IO Exception", ioException)
            internalServerError("Failed to write $location")
        }

    override fun getFile(location: Location): Result<InputStream, ErrorResponse> =
        try {
            val request = GetObjectRequest.builder()
            request.bucket(bucket)
            request.key(location.toBucketKey())
            val body = s3.getObject(request.build())
            val length = body.response().contentLength()
            when (length) {
                null -> body
                else -> SizedInputStream(body, length)
            }.asSuccess()
        } catch (_: NoSuchKeyException) {
            notFoundError("File not found: $location")
        } catch (exception: S3Exception) {
            when (exception.statusCode()) {
                NOT_FOUND.code -> notFoundError("File not found: $location")
                else -> storageFailure("GET object", exception)
            }
        } catch (exception: Exception) {
            storageFailure("GET object", exception)
        }

    override fun getFileDetails(location: Location): Result<FileDetails, ErrorResponse> =
        when (location) {
            Location.empty() -> listDirectoryDetails(location)
            else -> head(location)
                .map { toDocumentInfo(location, it) }
                .flatMapErr { headError ->
                    when (headError.status) {
                        NOT_FOUND.code -> listDirectoryDetails(location)
                        else -> error(headError)
                    }
                }
        }

    private fun listDirectoryDetails(location: Location): Result<FileDetails, ErrorResponse> =
        listDirectory(
            location = location,
            onDirectory = {
                Location.ofRequest(it.prefix().withoutKeyPrefix())
                    .orNull()
                    ?.let { prefix -> SimpleDirectoryInfo(name = prefix.getSimpleName()) }
            },
            onFile = {
                Location.ofRequest(it.key().withoutKeyPrefix())
                    .orNull()
                    ?.toDocumentInfo(
                        contentLength = it.size(),
                        lastModifiedTime = it.lastModified(),
                    )
            },
        ).map {
            location.toDirectoryInfo(files = it)
        }

    private fun Location.toDirectoryPrefix(): String =
        toString().replace('\\', '/')
            .let { "$it/" }
            .letIf({ it == "/" }, { "" })

    private fun Location.toBucketKey(): String =
        keyPrefix + toString().replace('\\', '/')

    private fun Location.toBucketDirectoryPrefix(): String =
        keyPrefix + toDirectoryPrefix()

    private fun String.withoutKeyPrefix(): String =
        removePrefix(keyPrefix)

    private fun toDocumentInfo(location: Location, head: HeadObjectResponse): FileDetails =
        location.toDocumentInfo(
            contentLength = head.contentLength(),
            lastModifiedTime = head.lastModified(),
        )

    private fun Location.toDocumentInfo(contentLength: Long?, lastModifiedTime: Instant?): DocumentInfo =
        DocumentInfo(
            name = getSimpleName(),
            contentType = ContentType.contentTypeByExtension(getExtension()) ?: APPLICATION_OCTET_STREAM,
            contentLength = contentLength ?: UNKNOWN_LENGTH,
            lastModifiedTime = lastModifiedTime,
        )

    private fun Location.toDirectoryInfo(files: List<FileDetails>): FileDetails =
        DirectoryInfo(
            name = getSimpleName(),
            files = files,
        )

    override fun removeFile(location: Location): Result<Unit, ErrorResponse> {
        val prefix = location.toString().replace('\\', '/')
        // Inputs that collapse to "" or "." would prefix-match the entire bucket and wipe every repository
        // sharing it; mirrors the FileSystemStorageProvider guard against DELETE on the repository root.
        if (prefix.isBlank() || prefix == ".") {
            return badRequestError("Cannot remove repository root")
        }

        return try {
            s3.deleteObject(createDeleteRequest(keyPrefix + prefix))

            val request = ListObjectsV2Request.builder()
                .bucket(bucket)
                .prefix("$keyPrefix$prefix/")
                .build()

            s3.listObjectsV2Paginator(request)
                .contents()
                .forEach { s3.deleteObject(createDeleteRequest(it.key())) }

            ok(Unit)
        } catch (exception: Exception) {
            internalServerError(exception.message ?: exception::class.toString())
        }
    }

    private fun createDeleteRequest(key: String): DeleteObjectRequest =
        DeleteObjectRequest.builder()
            .bucket(bucket)
            .key(key)
            .build()

    override fun getFiles(location: Location): Result<List<Location>, ErrorResponse> =
        listDirectory(
            location = location,
            onDirectory = { Location.ofRequest(it.prefix().withoutKeyPrefix()).orNull() },
            onFile = { Location.ofRequest(it.key().withoutKeyPrefix()).orNull() },
        )

    private fun <T> listDirectory(
        location: Location,
        onDirectory: (CommonPrefix) -> T?,
        onFile: (S3Object) -> T?,
    ): Result<List<T>, ErrorResponse> =
        try {
            val directoryPrefix = location.toBucketDirectoryPrefix()
            val request =
                ListObjectsV2Request
                    .builder()
                    .bucket(bucket)
                    .prefix(directoryPrefix)
                    .delimiter("/")
                    .build()

            val pages = s3.listObjectsV2Paginator(request).toList()
            val directories = pages.flatMap { it.commonPrefixes() }.mapNotNull(onDirectory)
            val contents = pages.flatMap { it.contents() }
            val hasDirectoryMarker = contents.any { it.key() == directoryPrefix }
            val files = contents
                .filterNot { it.key() == directoryPrefix }
                .mapNotNull(onFile)
            val entries = directories + files

            when {
                entries.isEmpty() && location != Location.empty() && !hasDirectoryMarker -> notFoundError("Directory not found")
                else -> entries.asSuccess()
            }
        } catch (exception: Exception) {
            storageFailure("LIST objects", exception)
        }

    override fun getLastModifiedTime(location: Location): Result<FileTime, ErrorResponse> =
        head(location)
            .map { FileTime.from(it.lastModified()) }

    override fun getFileSize(location: Location): Result<Long, ErrorResponse> =
        head(location)
            .map { it.contentLength() }

    private fun head(location: Location): Result<HeadObjectResponse, ErrorResponse> =
        try {
            val request = HeadObjectRequest.builder()
            request.bucket(bucket)
            request.key(location.toBucketKey())
            s3.headObject(request.build()).asSuccess()
        } catch (ignored: NoSuchKeyException) {
            notFoundError(ignored.message ?: "File not found")
        } catch (exception: S3Exception) {
            // HEAD has no error body, so a missing key may come back as a bare 404
            when (exception.statusCode()) {
                NOT_FOUND.code -> notFoundError(exception.message ?: "File not found")
                else -> storageFailure("HEAD object", exception)
            }
        } catch (exception: Exception) {
            storageFailure("HEAD object", exception)
        }

    private fun <T> storageFailure(operation: String, exception: Exception): Result<T, ErrorResponse> {
        failureFacade.throwException("S3 Storage Provider failed to $operation", exception)
        return internalServerError("S3 storage operation failed")
    }

    override fun exists(location: Location): Boolean =
        head(location)
            .fold(
                { true },
                { getFiles(location).isOk }
            )

    override fun usage(): Result<Long, ErrorResponse> =
        ok(-1)

    override fun canHold(contentLength: Long): Result<Long, ErrorResponse> =
        ok(Long.MAX_VALUE)

    override fun getLogger(): Logger =
        failureFacade.logger

}
