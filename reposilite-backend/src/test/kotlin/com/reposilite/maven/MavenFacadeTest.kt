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

package com.reposilite.maven

import com.reposilite.maven.api.Checksum
import com.reposilite.maven.api.DeleteRequest
import com.reposilite.maven.api.DeployRequest
import com.reposilite.maven.api.GeneratePomRequest
import com.reposilite.maven.api.LookupRequest
import com.reposilite.maven.api.METADATA_FILE
import com.reposilite.maven.api.PomDetails
import com.reposilite.maven.api.VersionLookupRequest
import com.reposilite.maven.application.MirroredRepositorySettings
import com.reposilite.maven.application.RepositorySettings
import com.reposilite.maven.specification.MavenSpecification
import com.reposilite.repository.api.RepositoryVisibility
import com.reposilite.repository.api.RepositoryVisibility.HIDDEN
import com.reposilite.repository.api.RepositoryVisibility.PRIVATE
import com.reposilite.repository.api.RepositoryVisibility.PUBLIC
import com.reposilite.storage.api.DirectoryInfo
import com.reposilite.storage.api.FileType.FILE
import com.reposilite.storage.api.toLocation
import com.reposilite.token.RoutePermission.READ
import com.reposilite.token.RoutePermission.WRITE
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import panda.std.ResultAssertions.assertError
import panda.std.ResultAssertions.assertOk
import panda.std.component1
import panda.std.component2
import panda.std.component3
import panda.std.component4

internal class MavenFacadeTest : MavenSpecification() {

    override fun repositories() = listOf(
        RepositorySettings(PRIVATE.name, visibility = PRIVATE),
        RepositorySettings(HIDDEN.name, visibility = HIDDEN),
        RepositorySettings(PUBLIC.name, visibility = PUBLIC),
        RepositorySettings("PROXIED", visibility = PUBLIC, proxied = mutableListOf(
            MirroredRepositorySettings(reference = REMOTE_REPOSITORY, store = true, authorization = REMOTE_AUTH),
            MirroredRepositorySettings(reference = REMOTE_REPOSITORY_WITH_WHITELIST, allowedGroups = listOf("do.allow"))
        )),
        RepositorySettings("PROXIED-LOOPBACK", visibility = PUBLIC, proxied = mutableListOf(
            MirroredRepositorySettings(reference = "PROXIED")
        )),
        RepositorySettings("PROXIED-LOOPBACK-STORED", visibility = PUBLIC, proxied = mutableListOf(
            MirroredRepositorySettings(reference = "PROXIED", store = true)
        )),
        RepositorySettings("PROXIED-PULL-AUTHED", visibility = HIDDEN, proxied = mutableListOf(
            MirroredRepositorySettings(reference = REMOTE_REPOSITORY, store = true, authorization = REMOTE_AUTH, authenticatedFetchingOnly = true),
        )),
        RepositorySettings("PROXIED-DEFAULT-EXTENSIONS", visibility = HIDDEN, proxied = mutableListOf(
            MirroredRepositorySettings(reference = REMOTE_REPOSITORY, store = true, authorization = REMOTE_AUTH)
        )),
        RepositorySettings("PROXIED-ALL-EXTENSIONS", visibility = HIDDEN, proxied = mutableListOf(
            MirroredRepositorySettings(reference = REMOTE_REPOSITORY, store = true, authorization = REMOTE_AUTH, allowedExtensions = emptyList())
        )),
        RepositorySettings("PROXIED-BLANK-EXTENSIONS", visibility = HIDDEN, proxied = mutableListOf(
            MirroredRepositorySettings(reference = REMOTE_REPOSITORY, store = true, authorization = REMOTE_AUTH, allowedExtensions = listOf(""))
        )),
        RepositorySettings("PROXIED-BLOCKED-GROUPS", visibility = HIDDEN, proxied = mutableListOf(
            MirroredRepositorySettings(reference = REMOTE_REPOSITORY, store = true, authorization = REMOTE_AUTH, blockedGroups = listOf("com.blocked"))
        )),
        RepositorySettings("PROXIED-ALLOW-AND-BLOCK", visibility = HIDDEN, proxied = mutableListOf(
            MirroredRepositorySettings(reference = REMOTE_REPOSITORY, store = true, authorization = REMOTE_AUTH, allowedGroups = listOf("com.both"), blockedGroups = listOf("com.both"))
        )),
        RepositorySettings("PROXIED-BLANK-BLOCKED-GROUPS", visibility = HIDDEN, proxied = mutableListOf(
            MirroredRepositorySettings(reference = REMOTE_REPOSITORY, store = true, authorization = REMOTE_AUTH, blockedGroups = listOf("", "com.blocked"))
        )),
        RepositorySettings("PROXIED-PADDED-BLOCKED-GROUPS", visibility = HIDDEN, proxied = mutableListOf(
            MirroredRepositorySettings(reference = REMOTE_REPOSITORY, store = true, authorization = REMOTE_AUTH, blockedGroups = listOf(" com.blocked "))
        ))
    )

    @Nested
    inner class Access {

        @Test
        fun `should list available repositories`() {
            // when: repositories are requested without any credentials
            var availableRepositories = findRepositories(UNAUTHORIZED)

            // then: response contains only public repositories
            assertThat(availableRepositories).isEqualTo(listOf(PUBLIC.name, "PROXIED", "PROXIED-LOOPBACK", "PROXIED-LOOPBACK-STORED"))

            // given: a token with access to private repository
            val accessToken = createAccessToken("name", "secret", PRIVATE.name, "gav", WRITE)

            // when: repositories are requested with valid credentials
            availableRepositories = findRepositories(accessToken)

            // then: response contains authorized repositories
            assertThat(availableRepositories).isEqualTo(listOf(PRIVATE.name, PUBLIC.name, "PROXIED", "PROXIED-LOOPBACK", "PROXIED-LOOPBACK-STORED"))
        }

        @ParameterizedTest
        @EnumSource(value = RepositoryVisibility::class, names = [ "PUBLIC", "HIDDEN" ])
        fun `should find requested details without credentials in public and hidden repositories`(visibility: RepositoryVisibility) {
            // given: a repository with a file
            val fileSpec = addFileToRepository(FileSpec(visibility.name, "/gav/file.pom", "content"))

            // when: the given file is requested
            val detailsResult = mavenFacade.findDetails(fileSpec.toLookupRequest(UNAUTHORIZED))

            // then: result is a proper file
            val fileDetails = assertOk(detailsResult)
            assertThat(fileDetails.name).isEqualTo("file.pom")
            assertThat(fileDetails.type).isEqualTo(FILE)
        }

        @Test
        fun `should require authentication to access file in private repository`() {
            // given: a repository with file and request without credentials
            val repository = PRIVATE.name
            val fileSpec = addFileToRepository(FileSpec(repository, "/gav/file.pom", "content"))
            var authentication = UNAUTHORIZED

            // when: the given file is requested
            val errorResponse = mavenFacade.findDetails(fileSpec.toLookupRequest(authentication))

            // then: the response contains error
            assertError(errorResponse)

            // given: access token with access to the repository
            authentication = createAccessToken("name", "secret", repository, "", READ)

            // when: the given file is requested with valid credentials
            val fileDetails = mavenFacade.findDetails(fileSpec.toLookupRequest(authentication))

            // then: response contains file details
            assertOk(fileDetails)
        }

        @Test
        fun `should return 404 if authenticated user tries to access non-existing artifact`() {
            // given: an empty private repository
            val repository = PRIVATE.name

            // when: the non-existing file is requested by unauthenticated user
            val errorResponse = mavenFacade.findDetails(LookupRequest(UNAUTHORIZED, repository, "gav/artifact.jar".toLocation()))

            // then: the response contains unauthorized error
            assertError(errorResponse)
            assertThat(errorResponse.error.status).isEqualTo(401)

            // given: access token with access to the repository
            val authentication = createAccessToken("name", "secret", repository, "gav", READ)

            // when: the non-existing file is requested with valid credentials
            val fileDetails = mavenFacade.findDetails(LookupRequest(authentication, repository, "gav/artifact.jar".toLocation()))

            // then: response still contains error, but with 404 status
            assertError(fileDetails)
            assertThat(fileDetails.error.status).isEqualTo(404)
        }

        @ParameterizedTest
        @EnumSource(value = RepositoryVisibility::class, names = [ "HIDDEN", "PRIVATE" ])
        fun `should restrict directory indexing in hidden and private repositories `(visibility: RepositoryVisibility) {
            // given: a repository with a file
            val fileSpec = addFileToRepository(FileSpec(visibility.name, "/gav/file.pom", "content"))

            // when: the given directory is requested
            val directoryInfo = mavenFacade.findDetails(LookupRequest(UNAUTHORIZED, fileSpec.repository, "gav".toLocation()))

            // then: response contains error
            assertError(directoryInfo)
        }

    }

    @Nested
    inner class Modifications {

        @ParameterizedTest
        @EnumSource(RepositoryVisibility::class)
        fun `should deploy file under the given path`(visibility: RepositoryVisibility) {
            // given: an uri and file to store
            val fileSpec = FileSpec(visibility.name, "/com/reposilite/3.0.0/reposilite-3.0.0.jar", "content")
            val by = "dzikoysk@127.0.0.1"

            // when: the following file is deployed
            val deployResult = mavenFacade.deployFile(DeployRequest(fileSpec.repository(), fileSpec.gav(), by, fileSpec.content.byteInputStream(), false))

            // then: file has been successfully stored
            assertOk(deployResult)

            // when: the deployed file is requested
            val accessToken = createAccessToken("name", "secret", fileSpec.repository, "/", READ)
            val deployedFileResult = mavenFacade.findDetails(LookupRequest(accessToken, fileSpec.repository, fileSpec.gav()))

            // then: the result file matches deployed file
            val deployedFile = assertOk(deployedFileResult)
            assertThat(deployedFile.type).isEqualTo(FILE)
            assertThat(deployedFile.name).isEqualTo("reposilite-3.0.0.jar")
        }

        @Test
        fun `should deploy file and generate checksums`() {
            // given: an uri and file to store
            val fileSpec = FileSpec(PUBLIC.name, "/com/reposilite/3.0.0/reposilite-3.0.0.jar", "content")
            val by = "dzikoysk@127.0.0.1"

            // when: the following file is deployed with requested checksums
            val deployResult = mavenFacade.deployFile(
                DeployRequest(
                    repository = fileSpec.repository(),
                    gav = fileSpec.gav(),
                    by = by,
                    content = fileSpec.content.byteInputStream(),
                    generateChecksums = true
                )
            )

            // then: file has been successfully stored
            assertOk(deployResult)

            // when: the deployed file checksum is requested
            val accessToken = createAccessToken("name", "secret", fileSpec.repository, "/", READ)
            val checksums = Checksum.entries.associateWith { algorithm ->
                val checksumResult = mavenFacade.findFile(LookupRequest(accessToken, fileSpec.repository, fileSpec.gav().resolveSibling("reposilite-3.0.0.jar.${algorithm.extension}")))
                assertOk(checksumResult)
            }

            // then: the result checksum matches file content
            assertThat(checksums).hasSize(Checksum.entries.size)
            checksums.forEach { (algorithm, checksum) ->
                assertThat(checksum.content.use { it.readBytes().decodeToString() }).isEqualTo(algorithm.generate(fileSpec.content.byteInputStream()))
            }
        }

        @Test
        fun `should delete file` () {
            // given: a repository with a file
            val fileSpec = addFileToRepository(FileSpec(PUBLIC.name, "/gav/file.pom", "content"))
            var authentication = createAccessToken("invalid", "invalid", "invalid", "invalid", WRITE)

            // when: the given file is deleted with invalid credentials
            val errorResponse = mavenFacade.deleteFile(DeleteRequest(authentication, fileSpec.repository(), fileSpec.gav(), "test@test"))

            // then: response contains error
            assertError(errorResponse)

            // given: a valid credentials
            authentication = createAccessToken("name", "secret", PUBLIC.name, "gav", WRITE)

            // when: the given file is deleted with valid credentials
            val response = mavenFacade.deleteFile(DeleteRequest(authentication, fileSpec.repository(), fileSpec.gav(), "test@test"))

            // then: file has been deleted
            assertOk(response)
        }

    }

    @Nested
    inner class Mirrors {

        @Test
        fun `should serve proxied file from remote host and store it in local repository` () {
            // given: a file available in remote repository
            val fileSpec = FileSpec("PROXIED", "/gav/file.pom", REMOTE_CONTENT)

            // when: a remote file is requested through proxied repository
            val response = mavenFacade.findFile(fileSpec.toLookupRequest(UNAUTHORIZED))

            // then: the file has been properly proxied
            val (_, data) = assertOk(response)
            assertThat(data.readBytes().decodeToString()).isEqualTo(REMOTE_CONTENT)
        }

        @Test
        fun `should not find an artifact that is not allowed` () {
            // given: an artifact that is available, but not allowed
            val file = FileSpec("PROXIED", "/dont/allow", REMOTE_CONTENT)

            // when: the file is requested
            val response = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED))

            // then: no file is found
            assertError(response)
        }

        @Test
        fun `should find allowed artifact in remote repository` () {
            // given: an artifact that is  both available and allowed
            val file = FileSpec("PROXIED", "/do/allow.jar", REMOTE_CONTENT)

            // when: the file is requested
            val response = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED))

            // then: the file is found
            val (_, data) = assertOk(response)
            assertThat(data.readBytes().decodeToString()).isEqualTo(REMOTE_CONTENT)
        }

        @Test
        fun `should not proxy artifact whose extension is missing from the default whitelist` () {
            // given: a .wsdl artifact available upstream but not covered by the default allowedExtensions whitelist (GH-2518)
            val file = FileSpec("PROXIED-DEFAULT-EXTENSIONS", "/com/example/service.wsdl", REMOTE_CONTENT)

            // when: the file is requested
            val response = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED))

            // then: it is rejected by the extension filter
            assertError(response)
        }

        @Test
        fun `should not request a blocked group from the mirror`() {
            // given: an artifact the upstream would happily serve, in a blocked group
            val file = FileSpec("PROXIED-BLOCKED-GROUPS", "/com/blocked/artifact.jar", REMOTE_CONTENT)

            // when: the file is requested
            val response = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED))

            // then: it is not found and no upstream request is issued
            assertError(response)
            assertThat(remoteRequestsByUri["$REMOTE_REPOSITORY/com/blocked/artifact.jar"]).isNull()
        }

        @Test
        fun `should serve a locally stored artifact from a blocked group`() {
            // given: an artifact in a blocked group already present in local storage
            val file = addFileToRepository(FileSpec("PROXIED-BLOCKED-GROUPS", "/com/blocked/local.jar", "local-content"))

            // when: the file is requested
            val response = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED))

            // then: it resolves from local storage without contacting the mirror
            val (_, data) = assertOk(response)
            assertThat(data.readBytes().decodeToString()).isEqualTo("local-content")
            assertThat(remoteRequestsByUri["$REMOTE_REPOSITORY/com/blocked/local.jar"]).isNull()
        }

        @Test
        fun `should block a group present in both allowed and blocked lists`() {
            // given: a group named in allowedGroups and blockedGroups alike
            val file = FileSpec("PROXIED-ALLOW-AND-BLOCK", "/com/both/artifact.jar", REMOTE_CONTENT)

            // when: the file is requested
            val response = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED))

            // then: block wins
            assertError(response)
            assertThat(remoteRequestsByUri["$REMOTE_REPOSITORY/com/both/artifact.jar"]).isNull()
        }

        @Test
        fun `should ignore blank entries in blocked groups`() {
            // given: a blockedGroups list containing a blank alongside a real entry
            val file = FileSpec("PROXIED-BLANK-BLOCKED-GROUPS", "/com/unrelated/artifact.jar", REMOTE_CONTENT)

            // when: an unrelated group is requested
            val response = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED))

            // then: the blank entry does not block it
            val (_, data) = assertOk(response)
            assertThat(data.readBytes().decodeToString()).isEqualTo(REMOTE_CONTENT)
        }

        @Test
        fun `should still block real entries alongside a blank entry`() {
            // given: the same list, now requesting the genuinely blocked group
            val file = FileSpec("PROXIED-BLANK-BLOCKED-GROUPS", "/com/blocked/artifact.jar", REMOTE_CONTENT)

            // when: the file is requested
            val response = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED))

            // then: it is blocked and no request is issued
            assertError(response)
            assertThat(remoteRequestsByUri["$REMOTE_REPOSITORY/com/blocked/artifact.jar"]).isNull()
        }

        @Test
        fun `should block a group sharing a raw prefix with a blocked group`() {
            // given: blockedGroups contains 'com.blocked' and the request is for 'com.blockedcorp'
            val file = FileSpec("PROXIED-BLOCKED-GROUPS", "/com/blockedcorp/artifact.jar", REMOTE_CONTENT)

            // when: the file is requested
            val response = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED))

            // then: it is blocked too
            assertError(response)
            assertThat(remoteRequestsByUri["$REMOTE_REPOSITORY/com/blockedcorp/artifact.jar"]).isNull()
        }

        @Test
        fun `should block a whitespace padded group entry`() {
            // given: a blockedGroups entry padded with whitespace, as the settings UI easily produces
            val file = FileSpec("PROXIED-PADDED-BLOCKED-GROUPS", "/com/blocked/artifact.jar", REMOTE_CONTENT)

            // when: the file is requested
            val response = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED))

            // then: the padding is ignored and the group is still blocked
            assertError(response)
            assertThat(remoteRequestsByUri["$REMOTE_REPOSITORY/com/blocked/artifact.jar"]).isNull()
        }

        @Test
        fun `should proxy artifact with any extension when allowedExtensions is empty` () {
            // given: a mirror configured with an empty allowedExtensions list, which permits every extension
            val file = FileSpec("PROXIED-ALL-EXTENSIONS", "/com/example/service.wsdl", REMOTE_CONTENT)

            // when: the file is requested
            val response = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED))

            // then: the .wsdl file is served
            val (_, data) = assertOk(response)
            assertThat(data.readBytes().decodeToString()).isEqualTo(REMOTE_CONTENT)
        }

        @Test
        fun `should treat a blank allowedExtensions entry as allow-all` () {
            // given: a mirror whose allowedExtensions holds only a blank string, as the settings UI produces when the list is cleared (GH-2518)
            val file = FileSpec("PROXIED-BLANK-EXTENSIONS", "/com/example/service.wsdl", REMOTE_CONTENT)

            // when: the file is requested
            val response = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED))

            // then: the blank entry does not act as a filter and the file is served
            val (_, data) = assertOk(response)
            assertThat(data.readBytes().decodeToString()).isEqualTo(REMOTE_CONTENT)
        }

        @Test
        fun `should find mirrored file in local loopback repository` () {
            // given: a file available in remote repository
            val fileSpec = FileSpec("PROXIED", "/gav/file.pom", REMOTE_CONTENT)

            // when: a remote file is requested through proxied repository
            val response = mavenFacade.findFile(
                fileSpec
                    .toLookupRequest(UNAUTHORIZED)
                    .copy(repository = "PROXIED-LOOPBACK")
            )

            // then: the file has been properly proxied
            val (_, data) = assertOk(response)
            assertThat(data.readBytes().decodeToString()).isEqualTo(REMOTE_CONTENT)
        }

        @Test
        fun `should not browse directory from local loopback repository`() {
            // given: a directory available only in the source repository
            addFileToRepository(FileSpec("PROXIED", "/loopback/file.pom", "local content"))

            // when: the directory is requested through a non-storing local mirror
            val response = mavenFacade.findDetails(
                LookupRequest(UNAUTHORIZED, "PROXIED-LOOPBACK", "loopback".toLocation())
            )

            // then: the source directory is not exposed
            assertError(response)
            assertThat(response.error.status).isEqualTo(404)
        }

        @Test
        fun `should browse only cached directory from stored local loopback repository`() {
            // given: a directory available only in the source repository
            addFileToRepository(FileSpec("PROXIED", "/stored-loopback/file.pom", "local content"))
            val directoryRequest = LookupRequest(UNAUTHORIZED, "PROXIED-LOOPBACK-STORED", "stored-loopback".toLocation())
            val fileRequest = directoryRequest.copy(gav = "stored-loopback/file.pom".toLocation())

            // when: the directory is requested before its file is cached
            val uncachedDirectory = mavenFacade.findDetails(directoryRequest)

            // then: the source directory is not exposed
            assertError(uncachedDirectory)
            assertThat(uncachedDirectory.error.status).isEqualTo(404)

            // when: the exact file is requested and then its directory is browsed
            val (_, content) = assertOk(mavenFacade.findFile(fileRequest))
            val cachedDirectory = assertOk(mavenFacade.findDetails(directoryRequest))

            // then: the file is stored locally and becomes browsable
            assertThat(content.use { it.readBytes().decodeToString() }).isEqualTo("local content")
            assertThat(cachedDirectory).isInstanceOf(DirectoryInfo::class.java)
            assertThat((cachedDirectory as DirectoryInfo).files.map { it.name }).containsExactly("file.pom")
        }

        @Test
        fun `should preserve an artifact name in a loopback lookup`() {
            // given: a stored artifact with URL-sensitive characters
            val file = addFileToRepository(FileSpec("PROXIED", "/gav/release #1+100%.jar", "local content"))

            // when: a local mirror reads the document
            val result = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED).copy(repository = "PROXIED-LOOPBACK"))

            // then: the mirror returns the stored name and content
            val (details, stream) = assertOk(result)
            assertThat(details.name).isEqualTo("release #1+100%.jar")
            assertThat(stream.use { it.readBytes().decodeToString() }).isEqualTo("local content")
        }

        @Test
        fun `should not find remote file when repo is pull authenticated and no auth exists` () {
            // given: an artifact that is  both available and allowed
            val file = FileSpec("PROXIED-PULL-AUTHED", "/do/allow.jar", REMOTE_CONTENT)

            // when: the file is requested with no auth
            val response = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED))

            // then: the file is not found
            assertError(response)
        }

        @Test
        fun `should find cached remote file when repo is pull authenticated and no auth exists` () {
            // given: an artifact that is  both available and allowed
            val file = FileSpec("PROXIED-PULL-AUTHED", "/do/allow.jar", REMOTE_CONTENT)

            // when: the file is requested with auth
            val token = createAccessToken("invalid", "invalid", "invalid", "invalid", READ)
            val response_authed = mavenFacade.findFile(file.toLookupRequest(token))

            // then: the file is cached and downloaded
            val (_, data_authed) = assertOk(response_authed)
            assertThat(data_authed.readBytes().decodeToString()).isEqualTo(REMOTE_CONTENT)

            // when: the file is then requested with no auth
            val response_unauthed = mavenFacade.findFile(file.toLookupRequest(UNAUTHORIZED))

            // then: the cached file is found
            val (_, data_unauthed) = assertOk(response_unauthed)
            assertThat(data_unauthed.readBytes().decodeToString()).isEqualTo(REMOTE_CONTENT)
        }

        @Test
        fun `should find and cache remote file when repo is pull authenticated and auth exists` () {
            // given: an artifact that is  both available and allowed
            val file = FileSpec("PROXIED-PULL-AUTHED", "/do/allow.jar", REMOTE_CONTENT)

            // when: the file is requested with no auth
            val token = createAccessToken("invalid", "invalid", "invalid", "invalid", READ)
            val response = mavenFacade.findFile(file.toLookupRequest(token))

            // then: the file has been properly proxied
            val (_, data) = assertOk(response)
            assertThat(data.readBytes().decodeToString()).isEqualTo(REMOTE_CONTENT)
        }

    }

    @Nested
    inner class Metadata {

        @Test
        fun `should find latest version with the given filter`() {
            // given: an artifact with metadata file
            val (repository, artifact, _, filter) = useMetadata(PUBLIC.name, "/gav", listOf("2.0.1", "1.0.1", "1.0.2", "1.0.0", "2.0.0", "1.1.0"), "1.0.")

            // when: latest version that starts with "1.0." is requested
            val response = mavenFacade.findLatestVersion(VersionLookupRequest(UNAUTHORIZED, repository, artifact, filter))

            // then: should return the latest version that starts with "1.0."
            assertOk("1.0.2", response.map { it.version })
        }

        @Test
        fun `should find all versions with the given prefix of the given filter`() {
            // given: an artifact with metadata file
            val (repository, artifact, _, filter) = useMetadata(PUBLIC.name, "/gav", listOf("2.0.1", "1.0.1", "1.0.2", "1.0.0", "2.0.0", "1.1.0"), "1.0.")

            // when: versions that start with "1.0." of the artifact are requested
            val response = mavenFacade.findVersions(VersionLookupRequest(UNAUTHORIZED, repository, artifact, filter))

            // then: should return all versions that start with "1.0." of the artifact
            assertOk(listOf("1.0.0", "1.0.1", "1.0.2"), response.map { it.versions })
        }

        @Test
        fun `should preserve raw metadata order when sorted is false`() {
            // given: an artifact with metadata file containing versions in specific order
            val rawOrder = listOf("1.21-20240613.152323", "1.21.2-20241022.151510", "1.20.6-20240627.102356")
            val (repository, artifact) = useMetadata(PUBLIC.name, "/unsorted", rawOrder)

            // when: versions are requested with sorted=false
            val response = mavenFacade.findVersions(VersionLookupRequest(UNAUTHORIZED, repository, artifact, filter = null, sorted = false))

            // then: should preserve the original order from maven-metadata.xml
            assertOk(rawOrder, response.map { it.versions })
        }

        @Test
        fun `should preserve raw metadata order for latest version when sorted is false`() {
            // given: an artifact with metadata file containing versions in specific order
            val rawOrder = listOf("1.21-20240613.152323", "1.21.2-20241022.151510", "1.20.6-20240627.102356")
            val (repository, artifact) = useMetadata(PUBLIC.name, "/unsorted", rawOrder)

            // when: latest version is requested with sorted=false
            val response = mavenFacade.findLatestVersion(VersionLookupRequest(UNAUTHORIZED, repository, artifact, filter = null, sorted = false))

            // then: should preserve the original order from maven-metadata.xml
            assertOk(rawOrder.last(), response.map { it.version })
        }

        @Test
        fun `should sort versions by default`() {
            // given: an artifact with metadata file containing unordered versions
            val versions = listOf("2.0.0", "1.0.0", "1.1.0")
            val (repository, artifact) = useMetadata(PUBLIC.name, "/sorted", versions)

            // when: versions are requested with default sorted=true
            val response = mavenFacade.findVersions(VersionLookupRequest(UNAUTHORIZED, repository, artifact, filter = null))

            // then: should return versions in sorted order
            assertOk(listOf("1.0.0", "1.1.0", "2.0.0"), response.map { it.versions })
        }

        @Test
        fun `should generate pom and update metadata file`() {
            // given: an artifact with metadata file
            val (repository, gav) = useMetadata(PUBLIC.name, "/com/dzikoysk/reposilite", listOf("3.0.0"))
            val token = createAccessToken("dzikoysk", "secret", PUBLIC.name, "/com/dzikoysk/reposilite", WRITE)
            val pom = gav.resolve("3.0.1/reposilite-3.0.1.pom")

            // when: pom generation is requested
            assertOk(
                mavenFacade.generatePom(
                    GeneratePomRequest(
                        accessToken = token,
                        repository = repository,
                        gav = pom,
                        pomDetails = PomDetails(
                            groupId = "com.dzikoysk",
                            artifactId = "reposilite",
                            version = "3.0.1"
                        )
                    )
                )
            )

            // then: valid pom xml has been generated and metadata file has been updated
            val pomBody = assertOk(mavenFacade.findFile(LookupRequest(token, repository.name, pom)))
                .content
                .use { it.readAllBytes().decodeToString() }

            assertThat(pomBody).isEqualTo(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd"
                    xmlns="http://maven.apache.org/POM/4.0.0"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.dzikoysk</groupId>
                  <artifactId>reposilite</artifactId>
                  <version>3.0.1</version>
                  <description>POM was generated by Reposilite</description>
                </project>
                """.trimIndent()
            )

            val metadataBody = assertOk(mavenFacade.findFile(LookupRequest(token, repository.name, gav.resolve(METADATA_FILE))))
                .content
                .use { it.readAllBytes().decodeToString() }

            assertThat(metadataBody).contains("<groupId>com.dzikoysk</groupId>")
            assertThat(metadataBody).contains("<artifactId>reposilite</artifactId>")
            assertThat(metadataBody).contains("<release>3.0.1</release>")
            assertThat(metadataBody).contains("<latest>3.0.1</latest>")
            assertThat(metadataBody).contains("<version>3.0.0</version>")
            assertThat(metadataBody).contains("<version>3.0.1</version>")
            assertThat(metadataBody).contains("<lastUpdated>" + ZonedDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMM")))
        }

    }

    @Nested
    inner class Caching {

        @ParameterizedTest
        @EnumSource(value = RepositoryVisibility::class, names = [ "PUBLIC", "HIDDEN" ])
        fun `should allow shared caching of artifacts in anonymously readable repositories`(visibility: RepositoryVisibility) {
            val repository = mavenFacade.getRepository(visibility.name)!!

            assertThat(repository.acceptsCachingOf("gav/artifact.jar".toLocation())).isTrue()
            assertThat(repository.acceptsCachingOf("gav/$METADATA_FILE".toLocation())).isFalse()
        }

    }

}
