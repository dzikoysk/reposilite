---
id: general
title: General
---

Reposilite supports multiple use cases and environments. By default we support 3 of them:

* [Standalone](/guide/jar) - run regular JAR file as standalone Java application
* [Docker](/guide/docker) - launch Reposilite within Docker container
* [Kubernetes](/guide/kubernetes) - manage multiple Reposilite instances using Kubernetes

That's why there're different ways to configure your instance. We divided it into 3 configuration layers:

* [Parameters](#parameters) - Startup configuration
* [Configuration - Local configuration](#local-configuration) - Immutable file-based configuration of the given Reposilite instance
* [Settings - Shared configuration](#shared-configuration) - Stores mutable state of Reposilite in database, it's shared between all Reposilite instances and supports hot-reloading of properties

You don't have to create configuration files manually,
Reposilite will generate it during the first startup,
but make sure that process is able to write to the disk.

## Parameters

Parameters are configuration properties passed to Reposilite through program arguments:

```bash
$ java -jar reposilite.jar --parameter=value
```

List of available parameters:

| Parameter                                                         | Description                                                                                                                                                                                    |                     Default value                      |
|:------------------------------------------------------------------|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:------------------------------------------------------:|
| `--help`                                                          | Displays help message with all parameters                                                                                                                                                      |                           -                            |
| `--version`                                                       | Display current version of Reposilite                                                                                                                                                          |                           -                            |
| `--working-directory` <br/> `-wd`                                 | Sets custom working directory for this instance, so the location where Reposilite keeps local data                                                                                             |                          `./`                          |
| `--plugin-directory` <br/> `-pd`                                  | Sets custom directory for plugins                                                                                                                                                              |                      `./plugins`                       |
| `--generate-configuration` <br/> `-gc`                            | Generate default template of the requested file. Supported templates: `configuration.cdn` for local configuration and `configuration.shared.json` for shared configuration                     |                           -                            |
| `--local-configuration`<br/>`--local-config`<br/>`-lc`            | Sets custom location of local configuration file in CDN format. By default it's relative to working directory path, but you can also use absolute path.                                        |                  `configuration.cdn`                   |
| `--local-configuration-mode`<br/>`--local-config-mode`<br/>`-lcm` | Configuration modes description: [Configuration modes](#configuration-modes)                                                                                                                   |                         `auto`                         |
| `--shared-configuration`<br/>`--shared-config`<br/>`-sc`          | Replaces database oriented storage of shared configuration with manually linked JSON file with all defined properties                                                                          |               `configuration.shared.cdn`               |
| `--hostname`<br/>`-h`                                             | Overrides hostname from local configuration                                                                                                                                                    | Value from [local configuration](#local-configuration) |
| `--port`<br/>`-p`                                                 | Overrides port from local configuration                                                                                                                                                        | Value from [local configuration](#local-configuration) |
| `--database`                                                      | Overrides database from local configuration                                                                                                                                                    | Value from [local configuration](#local-configuration) |
| `--token`<br/>`-t`                                                | Create temporary token with the given credentials in `name:secret` format                                                                                                                      |                         Empty                          |
| `--channel`<br/>`-c`                                              | Sets channel of Reposilite updates. Supported channels: `fatal`, `error`, `warn`, `info`, `debug`, `trace`                                                                                     |                         `info`                         |
| `--enable-migrations`                                             | Runs set of optional migrations. Currently available migrations: <br/> 1. 001 Change `repository` identifier size from 32 to 64. This migration is required to support longer repository names |                           -                            |
| `--test-env`<br/>`--debug`<br/>`-d`                               | Enables debug mode                                                                                                                                                                             |                           -                            |

> Note: Reposilite checks `maven.reposilite.com` for dashboard update information. Offline installations can disable this request with `-Dreposilite.status.remote-version-check=false`.

#### Configuration modes

Configuration mode describes how the given configuration should be processed by Reposilite.
Because Reposilite still evolves, 
there are introduced new properties over and over.
To simplify migration & update process, 
Reposilite supports automatic config migrations through [CDN](https://github.com/dzikoysk/cdn) library.
Sometimes you want to keep your configuration file immutable,
and to give a possibility to control this process, 
configuration modes where introduced. Supported configuration modes:

|  Mode  |                                                                  Description                                                                  |
|:------:|:---------------------------------------------------------------------------------------------------------------------------------------------:|
| `auto` |                              Processes and updates configuration file automatically if there are missing entries                              |
| `none` | Disables automatic updates of configuration file, user has update such files manually in case of new properties introduced in further updates |

## Local configuration

Local configuration describes configuration of current Reposilite instance.
It mostly refers to infrastructure setup, such as hostname, port or database connection.

Example local configuration file in CDN format from [test workspace](https://github.com/dzikoysk/reposilite/tree/main/reposilite-backend/src/test/workspace):

<Spoiler title="configuration.cdn">

```yaml
# ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~ #
#       Reposilite :: Local       #
# ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~ #

# Local configuration contains init params for current Reposilite instance.
# For more options, shared between instances, login to the dashboard with management token and visit 'Configuration' tab.

# Hostname
# The hostname can be used to limit which connections are accepted.
# Use 0.0.0.0 to accept connections from anywhere.
# 127.0.0.1 will only allow connections from localhost.
hostname: 0.0.0.0
# Port to bind
port: 8080
# Database configuration. Supported storage providers:
# - mysql localhost:3306 database user password
# - sqlite reposilite.db
# - sqlite --temporary
# Experimental providers (not covered with tests):
# - postgresql localhost:5432 database user password
# - h2 reposilite
database: sqlite reposilite.db

# Support encrypted connections
sslEnabled: true
# SSL port to bind
sslPort: 443
# Key file to use.
# You can specify absolute path to the given file or use ${WORKING_DIRECTORY} variable.
# If you want to use .pem certificate you need to specify its path next to the key path.
# Example .pem paths setup:
# keyPath: ${WORKING_DIRECTORY}/cert.pem ${WORKING_DIRECTORY}/key.pem
# Example .jks path setup:
# keyPath: ${WORKING_DIRECTORY}/keystore.jks
keyPath: ${WORKING_DIRECTORY}/cert.pem ${WORKING_DIRECTORY}/key.pem
# Key password to use
keyPassword: reposilite
# Redirect http traffic to https
enforceSsl: false

# Maximum number of threads used to handle HTTP requests (min: 4, or 6 with SSL).
webThreadPool: 12
# Maximum number of threads used for background IO operations.
ioThreadPool: 4
# Maximum number of database connections. Embedded databases always use one connection.
databaseThreadPool: 1
# Select compression strategy used by this instance.
# Using 'none' reduces usage of CPU & memory, but ends up with higher transfer usage.
# GZIP is better option if you're not limiting resources that much to increase overall request times.
# Available strategies: none, gzip
compressionStrategy: none
# Default idle timeout used by Jetty
idleTimeout: 30000

# Adds cache bypass headers to each request from /api/* scope served by this instance.
# Helps to avoid various random issues caused by proxy provides (e.g. Cloudflare) and browsers.
bypassExternalCache: true
# Amount of messages stored in cached logger.
cachedLogSize: 50
# Enable default frontend with dashboard
defaultFrontend: true
# Set custom base path for Reposilite instance.
# It's not recommended to mount Reposilite under custom base path
# and you should always prioritize subdomain over this option.
basePath: /
# Enable temporarily to diagnose routing, response times, compression and caching.
# Debug logs include request paths. Review them before sharing and delete diagnostic copies when done.
debugEnabled: false
```

</Spoiler>

You can also updated those properties using system properties or environment variables in following format:

|         Mode          |       Prefix        |               Example                |
|:---------------------:|:-------------------:|:------------------------------------:|
|   System properties   | `reposilite.local.` | `-Dreposilite.local.sslEnabled=true` |
| Environment variables | `REPOSILITE_LOCAL_` |  `REPOSILITE_LOCAL_SSLENABLED=true`  |

## Shared configuration

Settings (shared configuration) describes content of all your Reposilite instances, such as repositories or frontend customization. 
This configuration supports hot-reloading of properties and should be shared between all your Reposilite instances
to make sure that every instance behaves and offers the same content.

`Note` By default, 
Reposilite uses database to store shared configuration and synchronizes its state every 10 seconds.
Configuration synchronization is based on top of an interval, 
due to the lack of 3rd party service that could broadcast data between instances.

Shared configuration can be modified by access token with management permission through web interface in _Settings_ tab:

![Dashboard / Configuration](/images/guides/web-interface-configuration.png)

#### Filesystem quotas

Leave `storageProvider.quota` unset or set it to `100%` to disable quota tracking.
To enforce a limit, use a fixed size such as `10GB` or a percentage of total disk capacity such as `90%`.

Reposilite tracks usage in memory and saves the count under `.local/usage` on graceful shutdown or configuration reload.
At startup it reads and removes the saved count. Without a valid count, the first quota check scans the repository.
Use one writer per repository. Changes made outside Reposilite, even while it is stopped, can leave the count out of date.

#### Shared configuration as file

Most users should use default configuration with shared configuration in database that offers support for hot-reloading and automatic updates, 
but for some of them it's not really what they want/can use. Some use cases where database based shared configuration may not be the best solution:

* Boot temporary Reposilite instance without preserved database file
* Specific environments with external configuration supervisors that don't want to share state between shared database

That's why Reposilite allows you to export shared configuration into JSON file and link it manually using `--shared-configuration` parameter. 
You can generate default template with `--generate-configuration=configuration.shared.json` parameter or just configure your instance through web dashboard and download configuration as JSON file.
Example output:

<Spoiler title="configuration.shared.json">

```json
{
  "authentication": {
    "ldap": {
      "enabled": false,
      "hostname": "ldap.domain.com",
      "port": 389,
      "baseDn": "dc=company,dc=com",
      "searchUserDn": "cn=reposilite,ou=admins,dc=domain,dc=com",
      "searchUserPassword": "reposilite-admin-secret",
      "typeAttribute": "person",
      "userAttribute": "cn",
      "userFilter": "(&(objectClass=person)(ou=Maven Users))",
      "userType": "PERSISTENT"
    }
  },
  "statistics": {
    "enabled": true,
    "resolvedRequestsInterval": "MONTHLY"
  },
  "frontend": {
    "id": "reposilite-repository",
    "title": "Reposilite Repository",
    "description": "Public Maven repository hosted through the Reposilite",
    "organizationWebsite": "https://reposilite.com",
    "organizationLogo": "logo.png",
    "icpLicense": ""
  },
  "web": {
    "forwardedIp": ""
  },
  "maven": {
    "repositories": [
      {
        "id": "releases",
        "visibility": "PUBLIC",
        "storageProvider": {
          "type": "fs",
          "mount": ""
        },
        "redeployment": false,
        "preserveSnapshots": false,
        "proxied": []
      },
      {
        "id": "snapshots",
        "visibility": "PUBLIC",
        "storageProvider": {
          "type": "fs",
          "mount": ""
        },
        "redeployment": false,
        "preserveSnapshots": false,
        "proxied": []
      },
      {
        "id": "private",
        "visibility": "PRIVATE",
        "storageProvider": {
          "type": "fs",
          "mount": ""
        },
        "redeployment": false,
        "preserveSnapshots": false,
        "proxied": []
      }
    ]
  }
}
```

</Spoiler>

For direct access, leave `web.forwardedIp` empty. When upgrading a direct installation, clear any saved value such as the previous default, `X-Forwarded-For`.
Only set a header name when the backend is reachable exclusively through a reverse proxy that overwrites the header with a single client IP.
