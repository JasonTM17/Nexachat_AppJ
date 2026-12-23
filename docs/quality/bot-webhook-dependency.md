# Bot webhook HTTP dependency disposition

Scope: `org.apache.httpcomponents.client5:httpclient5` used by the secure pinned
webhook transport (plan 03-08, BF-06/BF-09). This is an advisory/compatibility
disposition, not a malware certification, compliance statement or runtime
throughput claim.

## Selected coordinated versions

| Artifact | Selected | Source of truth |
|---|---:|---|
| `org.apache.httpcomponents.client5:httpclient5` | **5.6.6** | Apache HttpClient 5.6.x release stream |
| `org.apache.httpcomponents.core5:httpcore5` | **5.4.4** | `httpclient5-parent:5.6.6` POM property `httpcore.version=5.4.4` |
| `org.apache.httpcomponents.core5:httpcore5-h2` | **5.4.4** | Same parent-managed `httpcore.version` |

`server/pom.xml` adds the direct `httpclient5` dependency and overrides the
Spring Boot BOM properties `httpclient5.version=5.6.6` and
`httpcore5.version=5.4.4` (Boot 3.5.16 manages 5.5.2 / 5.3.6). Spring Boot itself
is not upgraded. The client5 5.6.6 parent POM was also inspected locally after
Maven resolution and declares `httpcore.version=5.4.4`, confirming the
coordinated patch set.

## Advisory disposition (read 2026-12-22, read-only)

| Older / Boot-managed version | Advisory | Fixed in | Selected version check |
|---|---|---|---|
| `httpclient5` 5.5.2 | `CVE-2026-64607` — classic connection leak | 5.6.3 | 5.6.6 includes fix |
| `httpclient5` 5.5.2 | `CVE-2026-71290` — async hostname verification | 5.6.4 | 5.6.6 includes fix |
| `httpcore5` 5.3.6 | `CVE-2026-54399` — header parser denial of service | 5.4.3 | 5.4.4 includes fix |

Official `rel/v5.6.6` client release notes and `rel/v5.4.4` core release notes
were retrieved during research; OSV package/version queries for client 5.6.6,
core 5.4.4 and core-h2 5.4.4 returned `{}` at that read time. An empty OSV
response is only "no advisory returned as of read time" — not proof of absence
or malware freedom. The Apache archived advisory thread retrieval timed out and
is not claimed as successful evidence; the tagged release notes, Central POMs
and OSV responses are the recorded sources.

## Package legitimacy caveat (retained, not hidden)

The planning-time slopcheck audit flagged `httpclient5` as `SUS
GHOST_TOWN/NO_REPO` with metric **45**. The Maven adapter reports the artifact's
version count as "downloads" and `repo_url=None`; 45 is a version count, not a
verified download count or a missing upstream project. The official Apache
HttpComponents site, Apache GitHub sources and Maven Central artifacts
(`httpclient5` 5.5.2/5.6.4/5.6.6, `httpcore5` 5.4.3/5.4.4) validate the
artifact producer. The warning is retained here rather than suppressed; no
alternative package was substituted and no install script was executed.

## Execution-time resolution gate (2026-12-23)

From `D:/@University/Nexachat_AppJ`, exact command:

```bash
mvn -B -f server/pom.xml \
  '-Dincludes=org.apache.httpcomponents.client5:httpclient5,org.apache.httpcomponents.core5:*' \
  dependency:tree
```

Result: **exit 0, BUILD SUCCESS**. The filtered tree resolved consistently:

```
\- org.apache.httpcomponents.client5:httpclient5:jar:5.6.6:compile
   +- org.apache.httpcomponents.core5:httpcore5:jar:5.4.4:compile
   \- org.apache.httpcomponents.core5:httpcore5-h2:jar:5.4.4:compile
```

Raw command log, exit code and filtered tree output are preserved under
`%TEMP%/nexachat-botfather-03-08-01a29cc3/` (`task1-dependency-tree-attempt1.log`,
`task1-dependency-tree-attempt1-exit.txt`). The plan's fixed version choice is
therefore resolved, not deferred; synthetic transport/runtime proof belongs to
the 03-08 Task 2 gate and durable worker integration to 03-10.
