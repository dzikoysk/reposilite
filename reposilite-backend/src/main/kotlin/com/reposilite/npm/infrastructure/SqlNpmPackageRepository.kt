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

package com.reposilite.npm.infrastructure

import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.readValue
import com.reposilite.ReposiliteObjectMapper.DEFAULT_OBJECT_MAPPER
import com.reposilite.npm.NpmMetadata
import com.reposilite.npm.NpmPublication
import com.reposilite.storage.api.Location
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestamp
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Instant
import java.util.UUID

// Repository names, versions and tags must stay case-sensitive under any database collation.
private fun Table.exactString(name: String, bytes: Int): Column<String> =
    binary(name, bytes).transform({ it.decodeToString() }, { it.toByteArray() })

private object Packages : Table("npm_packages") {
    val id = javaUUID("id")
    val repository = exactString("repository", 1024)
    val name = varchar("name", 214)
    val createdAt = timestamp("created_at")
    val modifiedAt = timestamp("modified_at")

    override val primaryKey = PrimaryKey(id)
}

private object Versions : Table("npm_versions") {
    val packageId = reference("package_id", Packages.id)
    val version = exactString("version", 255)
    val manifest = largeText("manifest")
    val archive = varchar("archive", 512)
    val publishedAt = timestamp("published_at")

    override val primaryKey = PrimaryKey(packageId, version)
}

private object Tags : Table("npm_tags") {
    val packageId = javaUUID("package_id")
    val name = exactString("name", 1024)
    val version = exactString("version", 255)

    override val primaryKey = PrimaryKey(packageId, name)

    init {
        foreignKey(packageId, version, target = Versions.primaryKey)
    }
}

internal class SqlNpmPackageRepository(private val database: Database) {

    init {
        transaction(database) {
            SchemaUtils.create(Packages, Versions, Tags)
        }
    }

    fun publish(repository: String, name: Location, publication: NpmPublication, archive: Location): Boolean =
        transaction(database) {
            val now = Instant.now()
            val packageId = packageId(repository, name)
            Packages.upsert(onUpdate = { it[Packages.modifiedAt] = now }) {
                it[Packages.id] = packageId
                it[Packages.repository] = repository
                it[Packages.name] = name.toString()
                it[Packages.createdAt] = now
                it[Packages.modifiedAt] = now
            }

            val version = publication.version
            val existing = Versions
                .select(Versions.archive)
                .where { (Versions.packageId eq packageId) and (Versions.version eq version) }
                .singleOrNull()

            if (existing != null) {
                rollback()
                // A transaction retry after a lost commit response can find its own archive.
                return@transaction existing[Versions.archive] == archive.toString()
            }

            Versions.insert {
                it[Versions.packageId] = packageId
                it[Versions.version] = version
                it[manifest] = publication.manifest.toString()
                it[Versions.archive] = archive.toString()
                it[publishedAt] = now
            }
            Tags.upsert {
                it[Tags.packageId] = packageId
                it[Tags.name] = publication.tag
                it[Tags.version] = version
            }
            true
        }

    fun hasPackage(repository: String, name: Location): Boolean =
        transaction(database) {
            !Packages.select(Packages.id).where { Packages.id eq packageId(repository, name) }.empty()
        }

    fun findMetadata(repository: String, name: Location): NpmMetadata? =
        transaction(database) {
            val versions = linkedMapOf<String, ObjectNode>()
            val tags = linkedMapOf<String, String>()
            Versions
                .leftJoin(Tags, { Versions.packageId }, { Tags.packageId }, { Versions.version eq Tags.version })
                .select(Versions.version, Versions.manifest, Tags.name)
                .where { Versions.packageId eq packageId(repository, name) }
                .forEach { row ->
                    val manifest = DEFAULT_OBJECT_MAPPER.readValue<ObjectNode>(row[Versions.manifest])
                    val version = row[Versions.version]
                    versions[version] = manifest
                    row.getOrNull(Tags.name)?.let { tags[it] = version }
                }

            if (versions.isEmpty()) null else NpmMetadata(name.toString(), versions, tags)
        }

    fun findArchive(repository: String, name: Location, version: String): Location? =
        transaction(database) {
            Versions
                .select(Versions.archive)
                .where { (Versions.packageId eq packageId(repository, name)) and (Versions.version eq version) }
                .singleOrNull()
                ?.let { Location.of(it[Versions.archive]) }
        }

    private fun packageId(repository: String, name: Location): UUID =
        UUID.nameUUIDFromBytes("/$repository/$name".encodeToByteArray())

}
