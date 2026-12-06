---
id: selinux
title: SELinux
---

On hosts with SELinux enabled, such as Fedora Server or RHEL, the reverse proxy and container runtime may need two additional rules.

### Allow the reverse proxy to use the Reposilite port

If Reposilite listens on TCP port `8080`, label that port for HTTP traffic:

```bash
sudo semanage port -a -t http_port_t -p tcp 8080
```

Replace `8080` with the port configured in your reverse proxy. If the port is already labeled, use `-m` instead of `-a`:

```bash
sudo semanage port -m -t http_port_t -p tcp 8080
```

This rule also applies when running the JAR directly behind a reverse proxy. Keep Reposilite itself bound to a private interface where possible.

### Label a container volume

Add `:Z` to the Reposilite data volume mount so the container runtime relabels its content for SELinux:

```yaml
services:
  reposilite:
    volumes:
      - reposilite-data:/app/data:Z
```

Add the same suffix to an existing bind mount, for example `./reposilite-data:/app/data:Z`. The `Z` option gives the volume a private SELinux label; do not use it for content shared with other containers unless you intentionally need a shared label.
