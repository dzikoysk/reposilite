---
id: selinux
title: SELinux
---

On systems with SELinux enabled, such as Fedora Server or RHEL, two small changes are usually needed for Reposilite.

If a reverse proxy listens on a custom port such as `8080`, allow that port to be used by HTTP services:

```bash
sudo semanage port -a -t http_port_t -p tcp 8080
```

Replace `8080` with the port your proxy uses. This command also applies when Reposilite is started directly from the JAR and listens on that port.

When using Docker, Docker Compose, or Podman Compose with a named volume, add `:Z` to the volume mount so the container can read and write the data directory:

```yaml
volumes:
  - reposilite-data:/app/data:Z
```

The same `:Z` suffix applies to bind mounts, for example `./data:/app/data:Z`.
