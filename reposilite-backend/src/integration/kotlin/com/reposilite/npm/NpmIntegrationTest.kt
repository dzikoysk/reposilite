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

import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.readValue
import com.reposilite.RecommendedLocalSpecificationJunitExtension
import com.reposilite.RecommendedRemoteSpecificationJunitExtension
import com.reposilite.ReposiliteObjectMapper.DEFAULT_OBJECT_MAPPER
import com.reposilite.ReposiliteSpecification
import com.reposilite.configuration.shared.SharedConfigurationFacade
import com.reposilite.npm.application.NpmRepositorySettings
import com.reposilite.npm.application.NpmSettings
import com.reposilite.repository.api.RepositoryVisibility.PRIVATE
import com.reposilite.storage.filesystem.FileSystemStorageProviderSettings
import com.reposilite.token.RoutePermission.READ
import com.reposilite.token.RoutePermission.WRITE
import io.javalin.http.HttpStatus.OK
import kong.unirest.core.Unirest.get
import kong.unirest.core.Unirest.head
import kong.unirest.core.Unirest.put
import org.apache.commons.codec.digest.DigestUtils
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.Base64
import java.util.concurrent.CompletableFuture.supplyAsync

@ExtendWith(RecommendedLocalSpecificationJunitExtension::class)
internal class LocalNpmIntegrationTest : NpmIntegrationTest() {

    @Test
    fun `should leave the package unpublished when the tarball exceeds the quota`() {
        // given: a repository too small for the tarball
        useFacade<SharedConfigurationFacade>().getDomainSettings<NpmSettings>().update {
            NpmSettings(listOf(NpmRepositorySettings("small", storageProvider = FileSystemStorageProviderSettings(quota = "1"))))
        }
        val address = "$base/small/example"

        // when: publication runs out of space
        val status = publish(address, publication("example", "1.0.0", "latest"))

        // then: neither metadata nor a tarball is available
        assertThat(status).isEqualTo(507)
        assertThat(get(address).asEmpty().status).isEqualTo(404)
        assertThat(get("$address/-/example-1.0.0.tgz").asEmpty().status).isEqualTo(404)
    }

}

@ExtendWith(RecommendedRemoteSpecificationJunitExtension::class)
internal class RemoteNpmIntegrationTest : NpmIntegrationTest()

internal abstract class NpmIntegrationTest : ReposiliteSpecification() {

    override fun overrideSharedConfiguration(sharedConfigurationFacade: SharedConfigurationFacade) {
        sharedConfigurationFacade.getDomainSettings<NpmSettings>().update {
            NpmSettings(
                listOf(
                    NpmRepositorySettings("npm", storageProvider = useTargetStorageSettings()),
                    NpmRepositorySettings("private-npm", PRIVATE, useTargetStorageSettings()),
                )
            )
        }
    }

    @Test
    fun `should preserve packages while skipping invalid and duplicate repositories on reload`() {
        // given: an existing release
        val address = "$base/npm/example"
        val release = publication("example", "1.0.0", "latest")
        assertThat(publish(address, release)).isEqualTo(201)
        val settings = useFacade<SharedConfigurationFacade>().getDomainSettings<NpmSettings>()

        // when: a reload introduces invalid and duplicate names alongside a valid repository
        settings.update {
            it.copy(repositories = listOf(
                NpmRepositorySettings(id = " invalid", storageProvider = useTargetStorageSettings()),
                NpmRepositorySettings(id = "duplicate", storageProvider = useTargetStorageSettings()),
                NpmRepositorySettings(id = "duplicate", storageProvider = useTargetStorageSettings()),
                NpmRepositorySettings(id = "npm", storageProvider = useTargetStorageSettings()),
            ))
        }

        // then: the original package remains available and immutable
        assertThat(useFacade<NpmFacade>().getRepositories().map { it.name }).containsExactly("npm")
        assertThat(get("$address/-/example-1.0.0.tgz").asString().body).isEqualTo("tarball")
        assertThat(publish(address, release)).isEqualTo(409)
    }

    @ParameterizedTest
    @ValueSource(strings = ["example", "@team/example", "@_team/_example", "@team/-"])
    fun `should publish and install multiple versions without overwriting a release`(name: String) {
        // given: an npm client uses an encoded slash for scoped package metadata
        val address = "$base/npm/${name.replace("/", "%2f")}"
        val release = publication(name, "1.0.0", "latest")
        val beta = publication(name, "2.0.0-beta.1", "next")

        // when: two versions are published with different tags
        assertThat(publish(address, release)).isEqualTo(201)
        assertThat(publish(address, beta)).isEqualTo(201)
        assertThat(publish(address, release)).isEqualTo(409)

        // then: metadata contains both versions and local tarball URLs
        val metadata = assertSuccessResponse(OK, get(address).asJacksonObject(ObjectNode::class))
        assertThat(head(address).asEmpty().status).isEqualTo(200)
        assertThat(metadata.has("_attachments")).isFalse()
        assertThat(metadata["dist-tags"]["latest"].asText()).isEqualTo("1.0.0")
        assertThat(metadata["dist-tags"]["next"].asText()).isEqualTo("2.0.0-beta.1")
        val version = metadata["versions"]["1.0.0"]
        assertThat(version["dependencies"]["other"].asText()).isEqualTo("^1.0.0")
        val dist = version["dist"]
        assertThat(dist["shasum"].asText()).isEqualTo("e10f6e70661d167ef514ab6e6d98607438c6a8c6")
        assertThat(dist["integrity"].asText())
            .isEqualTo("sha512-WBQM9fuLkpBn60cFcU9GUnOBEyhwVxbOpyle0gD/abK/W01QtcFtEsDGj3RZYWrpP2UxasHjQ2plCE6FrzLYdg==")
        val archive = dist["tarball"].asText()
        assertThat(archive).isEqualTo("$base/npm/$name/-/${name.substringAfterLast('/')}-1.0.0.tgz")
        val forwarded = get(address).header("X-Forwarded-Proto", "https").asString()
        assertThat(forwarded.body).contains(archive.replace("http:", "https:"))
        assertThat(get(archive).asString().body).isEqualTo("tarball")
        assertThat(head(archive).asEmpty().headers.getFirst("Content-Length")).isEqualTo("7")
        assertThat(get("$base/npm/$name/-/metadata.json").asEmpty().status).isEqualTo(404)
    }

    @Test
    fun `should keep the same package version separate across repositories and scopes`() {
        // given: a private release
        val address = "$base/npm/@team%2fexample"
        val release = publication("@team/example", "1.0.0", "latest")
        assertThat(publish("$base/private-npm/@team%2fexample", release)).isEqualTo(201)

        // when: another scope publishes a package with the same name
        assertThat(publish("$base/npm/@other%2fexample", publication("@other/example", "1.0.0", "latest"))).isEqualTo(201)

        // then: neither release occupies the public package name
        assertThat(head(address).asEmpty().status).isEqualTo(404)
        assertThat(get(address).asEmpty().status).isEqualTo(404)
        assertThat(publish(address, release)).isEqualTo(201)
    }

    @Test
    fun `should distinguish prereleases and tags that differ only in case`() {
        // given: two prereleases with different tarballs
        val address = "$base/npm/example"
        val first = publication("example", "1.0.0-beta", "next")
        val second = publication("example", "1.0.0-BETA", "NEXT", "other")

        // when: both are published
        assertThat(publish(address, first)).isEqualTo(201)
        assertThat(publish(address, second)).isEqualTo(201)

        // then: each tag and tarball still identifies the original version
        val metadata = assertSuccessResponse(OK, get(address).asJacksonObject(ObjectNode::class))
        assertThat(metadata["dist-tags"]["next"].asText()).isEqualTo("1.0.0-beta")
        assertThat(metadata["dist-tags"]["NEXT"].asText()).isEqualTo("1.0.0-BETA")
        assertThat(get("$address/-/example-1.0.0-beta.tgz").asString().body).isEqualTo("tarball")
        assertThat(get("$address/-/example-1.0.0-BETA.tgz").asString().body).isEqualTo("other")
    }

    @Test
    fun `should move a tag without replacing the previous version`() {
        // given: a package with a newer release
        val address = "$base/npm/example"
        val first = publication("example", "1.0.0", "latest")
        assertThat(publish(address, first)).isEqualTo(201)
        assertThat(publish(address, publication("example", "1.1.0", "latest"))).isEqualTo(201)

        // when: a client retries the old publication with different content
        val status = publish(address, publication("example", "1.0.0", "latest", "other"))

        // then: both the original tarball and the new tag survive
        assertThat(status).isEqualTo(409)
        val metadata = assertSuccessResponse(OK, get(address).asJacksonObject(ObjectNode::class))
        assertThat(metadata["dist-tags"]["latest"].asText()).isEqualTo("1.1.0")
        assertThat(metadata["versions"].size()).isEqualTo(2)
        assertThat(get("$address/-/example-1.0.0.tgz").asString().body).isEqualTo("tarball")
    }

    @Test
    fun `should accept each version once when clients publish concurrently`() {
        // given: two clients publish the same version while another publishes a prerelease
        val address = "$base/npm/example"
        val release = publication("example", "1.0.0", "latest")
        val duplicate = publication("example", "1.0.0", "latest", "other")
        val beta = publication("example", "1.1.0-beta", "next")

        // when: the package is created
        val requests = listOf(release, duplicate, beta).map { supplyAsync { publish(address, it) } }

        // then: only the duplicate fails and both tags resolve
        val statuses = requests.map { it.join() }
        assertThat(statuses.take(2)).containsExactlyInAnyOrder(201, 409)
        assertThat(statuses.last()).isEqualTo(201)
        val metadata = assertSuccessResponse(OK, get(address).asJacksonObject(ObjectNode::class))
        assertThat(metadata["dist-tags"]["latest"].asText()).isEqualTo("1.0.0")
        assertThat(metadata["dist-tags"]["next"].asText()).isEqualTo("1.1.0-beta")
        val archive = get("$address/-/example-1.0.0.tgz").asString().body
        assertThat(archive).isEqualTo(if (statuses.first() == 201) "tarball" else "other")
        assertThat(metadata["versions"]["1.0.0"]["dist"]["shasum"].asText()).isEqualTo(DigestUtils.sha1Hex(archive))
    }

    @Test
    fun `should enforce package permissions for scoped names and tarballs`() {
        // given: separate read and write tokens
        val (writer, password) = useAuth("writer", "secret", routes = mapOf("/private-npm/@team/" to WRITE))
        val (reader, key) = useAuth("reader", "secret", routes = mapOf("/private-npm/@team/" to READ))
        val address = "$base/private-npm/@team%2fexample"
        val body = DEFAULT_OBJECT_MAPPER.readValue<ObjectNode>(publication("@team/example", "1.0.0", "latest"))
            .put("access", "restricted")
            .toString()

        // when: only a writer can publish to a private repository
        assertThat(publish("$base/npm/@team%2fexample", body)).isEqualTo(400)
        assertThat(put(address).body(body).asEmpty().status).isEqualTo(401)
        assertThat(put(address).basicAuth(reader, key).body(body).asEmpty().status).isEqualTo(403)
        assertThat(put(address).basicAuth(writer, password).body(body).asEmpty().status).isEqualTo(201)

        // then: the package and its tarball require read access
        listOf(address, "$base/private-npm/@team/example/-/example-1.0.0.tgz").forEach {
            assertThat(get(it).asEmpty().status).isEqualTo(401)
            assertThat(head(it).asEmpty().status).isEqualTo(401)
            assertThat(get(it).basicAuth(reader, key).asEmpty().status).isEqualTo(200)
        }
    }

    @Test
    fun `should reject invalid publications without making the package available`() {
        // given: a valid package
        val address = "$base/npm/example"
        val body = publication("example", "1.0.0", "latest")
        fun modified(change: ObjectNode.() -> Unit): String =
            DEFAULT_OBJECT_MAPPER.readValue<ObjectNode>(body).apply(change).toString()

        // when: a client sends invalid JSON, names, versions, attachments or checksums
        listOf(
            "{",
            "null",
            body + "{}",
            modified { put("name", "other") },
            modified { withObject("/versions/1.0.0").put("name", "other") },
            modified { withObject("/versions").putObject("2.0.0") },
            modified { withObject("/dist-tags").put("latest", "2.0.0") },
            publication("example", "1.0.0", ""),
            publication("example", "1.0.0", "a".repeat(256)),
            publication("example", "../bad", "latest"),
            publication("example", "01.0.0", "latest"),
            publication("example", "1.0.0-" + "a.".repeat(2048) + "b", "latest"),
            modified { remove("_attachments") },
            body.replace("example-1.0.0.tgz", "../metadata.json"),
            body.replace("dGFyYmFsbA==", "!"),
            body.replace("dGFyYmFsbA==", ""),
            modified { withObject("/versions/1.0.0/dist").put("shasum", "invalid") },
            modified { withObject("/versions/1.0.0/dist").put("integrity", "invalid") },
        ).forEach {
            assertThat(publish(address, it)).describedAs(it).isEqualTo(400)
        }

        // then: no metadata or tarball was stored
        assertThat(head(address).asEmpty().status).isEqualTo(404)
        assertThat(get(address).asEmpty().status).isEqualTo(404)
        assertThat(get("$address/-/example-1.0.0.tgz").asEmpty().status).isEqualTo(404)
    }

    protected fun publish(address: String, body: String): Int {
        val (user, secret) = useDefaultManagementToken()
        return put(address).basicAuth(user, secret).body(body).asEmpty().status
    }

    protected fun publication(name: String, version: String, tag: String, content: String = "tarball"): String =
        """
        {
          "name": "$name",
          "dist-tags": {"$tag": "$version"},
          "versions": {
            "$version": {
              "name": "$name", "version": "$version", "dependencies": {"other": "^1.0.0"},
              "dist": {"tarball": "https://example.invalid/archive.tgz"}
            }
          },
          "_attachments": {"$name-$version.tgz": {"data": "${Base64.getEncoder().encodeToString(content.toByteArray())}"}}
        }
        """.trimIndent()

}
