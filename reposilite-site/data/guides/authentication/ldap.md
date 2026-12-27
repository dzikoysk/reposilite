---
id: ldap
title: LDAP
---

LDAP support in Reposilite is quite limited. 
It's stale and oldish tool with a very specific approach to domain configuration.
If you feel that current implementation could be improved or slightly changed, let us know.

First of all, you have to enable LDAP authenticator in [shared settings](). 
Then, you can configure configuration to your LDAP server.

|      Property      |              Example value               |                                         Description                                          |
|:------------------:|:----------------------------------------:|:--------------------------------------------------------------------------------------------:|
|       baseDn       |            dc=company,dc=com             |                                      Base DN with users                                      | 
|    searchUserDn    | cn=reposilite,ou=admins,dc=domain,dc=com | User used to perform searches in LDAP server (requires permissions to read all LDAP entries) |
| searchUserPassword |         reposilite-admin-secret          |                                    Search user's password                                    |
|   typeAttribute    |                  person                  |                       Attribute in LDAP that object type (objectClass)                       |
|   userAttribute    |                    cn                    |        Attribute in LDAP that represents unique username used to create access token         |
|     userFilter     | (&(objectClass=person)(ou=Maven Users))  |                                       LDAP user filter                                       |
|      userType      |         TEMPORARY or PERSISTENT          |                                     Type of mapped token                                     |

### Upgrading from 3.6.9 or earlier

Earlier versions used the first LDAP password as the local secret for automatically created tokens.
Changing the password or deleting the account in LDAP does not invalidate that local secret.
Temporary tokens disappear on restart. Older persistent tokens do not record their origin, so review them against your LDAP provisioning records.

After upgrading all instances, use **Regenerate secret** in the Tokens dashboard for each persistent token created by LDAP.
For names without spaces, you can also run `token-regenerate <name> --silent` in the Reposilite console.
This replaces the local secret and preserves routes and permissions. Revoke tokens for former users.
Review any clients using these tokens before rotating them. Restart other instances sharing the database to clear cached credentials.

Reposilite caches successful logins for up to 10 minutes. After a password change, account removal or group membership change in LDAP, cached credentials may still work from the same IP address until the entry expires. Repeated requests do not extend that window.
Independently issued local credentials remain valid until rotated, revoked or expired.

`Tip` If you're not familiar with LDAP, 
you may also try to find some detailed docs about LDAP integration in other open source tools such as e.g. [GitLab Docs / LDAP](https://docs.gitlab.com/ee/administration/auth/ldap/). 
LDAP integration in Reposilite was highly inspired by existing implementations, 
so you should find a lot of similarities :)