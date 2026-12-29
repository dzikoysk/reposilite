---
id: npm
title: npm
---

Host scoped and unscoped packages in a local npm registry. Add a repository to the `npm` section of the shared configuration. Choose a unique repository id.

```json
{
  "npm": {
    "repositories": [
      { "id": "npm", "visibility": "PRIVATE", "storageProvider": { "type": "fs" } }
    ]
  }
}
```

### Publishing and installing

For a project under the `@team` scope, add these lines to the project's `.npmrc`. Other scopes and unscoped dependencies continue to use your usual registry.

```ini
@team:registry=https://repo.example.com/npm/
//repo.example.com/npm/:_auth=${REPOSILITE_AUTH}
```

Set `REPOSILITE_AUTH` to the Base64 encoding of a Reposilite token name and secret, separated by a colon. Keep the secret out of source control. Grant write access to `/npm/@team/` for publishing and read access for installing from a private repository.

```bash
export REPOSILITE_AUTH="$(printf '%s:%s' "$TOKEN_NAME" "$TOKEN_SECRET" | base64 | tr -d '\n')"
npm publish
npm view @team/example versions
npm install @team/example
```

Visibility applies to the whole repository. Publishing with `--access restricted` requires a `PRIVATE` repository.

For unscoped packages, use `registry=https://repo.example.com/npm/` in place of the scope setting. If a reverse proxy terminates TLS, preserve the public Host header and set `X-Forwarded-Proto` to `https` so tarball URLs use the public address.

Each publish adds one immutable version and sets its distribution tag (`latest` by default, or use `npm publish --tag next`). The JSON request, including the Base64 tarball, must fit in 16 MiB. Publishing buffers the request and decoded archive in memory. Metadata requests load the manifests of all published versions. Allow extra JVM heap for large package histories or concurrent publishes, especially if you run with `-Xmx32M`. Upstream proxying, interactive login, unpublishing, and audit endpoints are outside this implementation.

### Storage and backups

Reposilite stores npm packages, versions and distribution tags in its database. The repository storage provider holds the tarballs. Keep the repository id stable and back up the database and storage together.

For a single instance, the default SQLite database and local storage are sufficient. For multiple instances, configure every instance with the same MariaDB database and the same shared filesystem or S3 storage. Any instance can handle publishing and installation. On a shared filesystem, run all instances with the same user ID or configure `filePermissions` so they can read each other’s files.

Before moving a repository, pause writes and copy its tarballs to the new storage. Changing the storage settings alone leaves the database pointing at files that only exist in the old location.

An interrupted publish can leave an unreferenced tarball in storage. Clients can only download versions committed to the database.
