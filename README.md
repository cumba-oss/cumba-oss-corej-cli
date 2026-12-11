# cumba-oss-corej-cli

The **headless command-line client** for the
[coreJ](https://github.com/cumba-oss/cumba-oss-corej) CDISC conformance engine: point it at a
study, name the rule packages to run, and it writes a JSON or XLSX conformance report.

Part of the [cumba-oss](https://github.com/cumba-oss) set. The engine itself lives in
[cumba-oss-corej](https://github.com/cumba-oss/cumba-oss-corej), the rule corpus in
[cumba-oss-corej-rules](https://github.com/cumba-oss/cumba-oss-corej-rules), and the REST API
over the same engine in
[cumba-oss-corej-rest](https://github.com/cumba-oss/cumba-oss-corej-rest).

This repository is a **single Maven module** — the root pom *is* the artifact
(`net.cumba:cumba-oss-corej-cli`, `packaging=jar`). There is no `clients/` directory and no
`dist/` module.

## ⛔ Nothing here is published to Maven Central

This is an **application, not a library** — there is no coordinate to depend on. The artifact is
excluded from Central via `excludeArtifacts` in the pom's `deploy-central` profile.

⚠ That exclusion is **plugin configuration, deliberately not a property**: a property is a Maven
*user* property, which a release job's `-D` silently overrides per module. That precedence is
exactly how `net.cumba:coverage:0.0.4` became public and immutable.

The libraries this client consumes *are* on Central, released separately on their own cadence:

| Library | Version pinned by |
|---|---|
| `cumba-oss-commons` | `dependency.cumba-oss-commons.version` |
| `cumba-oss-datatable` | `dependency.cumba-oss-datatable.version` |
| `cumba-oss-corej` | `dependency.cumba-oss-corej.version` |

(properties in `pom.xml`; on `main` each names the sibling's current `-SNAPSHOT`, on a tag a
release).

## Releases

Tagging `vX.Y.Z` builds, signs and attaches **four** files to the release, on both the GitHub and
the Gitea mirror:

```
cumba-oss-corej-cli-<version>.zip        ← the runnable distribution
cumba-oss-corej-cli-<version>.zip.asc
cumba-oss-corej-cli-<version>.jar        ← the plain artifact, also on Nexus
cumba-oss-corej-cli-<version>.jar.asc
```

⭐ **The zip is what you run** (§ Running). The jar is kept for consumers who assemble their own
classpath; on its own it is not runnable.

The two releases are cut independently from the same tag by
`.github/workflows/ci.yml` and `.gitea/workflows/main.yml`; the Gitea run additionally deploys to
the internal Nexus. Nothing reaches Maven Central.

⚠ `GPG_PRIVATE_KEY` and `GPG_PASSPHRASE` are **organisation-level** secrets on `cumba-oss`, so
they are inherited here rather than set per repository. The signing path has run for every tag cut
so far: each GitHub release carries a `.asc` beside its zip and its jar. The release job fails by
name on an empty key rather than publishing unsigned assets.

### Verifying a release asset

**Every asset is signed** — the zip as well as the jar — with the same GPG key as the project's
Maven Central artifacts, one trust root rather than two. Nothing here reaches Central, so the
release asset is the **only** delivery, and a release asset **can be replaced in place** by anyone
with write access: unlike an immutable Central artifact, the signature is the only thing standing
between you and a swapped file.

⚠ Verify the asset you actually intend to run. For most people that is the **zip**:

```bash
curl -sLO <asset-url> && curl -sLO <asset-url>.asc
gpg --verify cumba-oss-corej-cli-<version>.zip.asc cumba-oss-corej-cli-<version>.zip
# and the same two lines with .jar, if you are consuming the jar
```

Key fingerprint: `AE5AA7685BED3FC5DF4AE8DD7727EF25F931AF6B`

⚠ **Release assets are mutable**, unlike Central artifacts. The signature proves an asset is
authentic; **your pinned hash proves *which* authentic asset you adopted.** Record both, and
don't assume re-downloading a tag returns the same bytes.

## Build

Java 25, Maven 3.10.0+.

```bash
mvn -B clean install -Drevision=0.4.0-SNAPSHOT
```

The pom's `<revision>` (`0.4.0-SNAPSHOT` at the time of writing) is also its fallback value, so
`-Drevision=…` may be omitted locally; CI always passes it explicitly.

### ⚠ A plain `mvn verify` is not the CI gate

Three of the four gate flags default to **permissive** so that day-to-day builds are not blocked
by a style finding, and `spotless` in its default mode *reformats your sources* instead of
failing on them:

| Property | Default here | CI |
|---|---|---|
| `maven.compiler.failOnWarning` | `true` | `true` |
| `pmd.failOnViolation` | `false` | `true` |
| `spotbugs.failOnError` | `false` | `true` |
| `spotless.check` | `false` (applies) | `true` (checks) |

To run what CI runs — the `MAVEN_CI_GATES` value from both workflow files:

```bash
mvn -B spotless:check -Drevision=0.4.0-SNAPSHOT
mvn -B clean install -Drevision=0.4.0-SNAPSHOT \
    -Dmaven.compiler.failOnWarning=true -Dspotless.check=true \
    -Dpmd.failOnViolation=true -Dspotbugs.failOnError=true
```

CI then runs — on Gitea only — Sonar, the Nexus deploy and the release on top. The Pitest
mutation pass (`-P Pitest`) runs in no CI; it is a manual run.

## Building `main`

On `main` the version is a `-SNAPSHOT`, and so is every sibling `cumba-oss-*`
artifact it depends on. Each sibling publishes its snapshot to the Central
Portal snapshot repository on every push to its `main`. The poms deliberately
name no snapshot repository, so a clone that has not built the siblings itself
needs a settings file that adds it (the same one CI writes):

```xml
<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0"
          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
          xsi:schemaLocation="http://maven.apache.org/SETTINGS/1.2.0 https://maven.apache.org/xsd/settings-1.2.0.xsd">
  <profiles>
    <profile>
      <id>central-portal-snapshots</id>
      <repositories>
        <repository>
          <id>central-portal-snapshots</id>
          <url>https://central.sonatype.com/repository/maven-snapshots/</url>
          <releases><enabled>false</enabled></releases>
          <snapshots><enabled>true</enabled></snapshots>
        </repository>
      </repositories>
    </profile>
  </profiles>
  <activeProfiles>
    <activeProfile>central-portal-snapshots</activeProfile>
  </activeProfiles>
</settings>
```

```bash
mvn -gs central-snapshots.xml clean install
```

`-gs` replaces only the Maven installation's global settings; your
`~/.m2/settings.xml` still applies. Alternatively install the siblings locally,
in order: commons → formats → datatable → swingx-msp → corej. A release build
(a tag) never needs this: it depends on released versions from Maven Central
only. Central deletes snapshots after 90 days.

## Running

### From a release — the distribution zip

Every release carries **`cumba-oss-corej-cli-<version>.zip`**, a self-contained runnable
bundle. Download it (and its `.asc`, see *Verifying a release asset*), unzip, run:

```bash
unzip cumba-oss-corej-cli-<version>.zip
cd cumba-oss-corej-cli-<version>
./run.sh --help            # run.bat on Windows
```

```
cumba-oss-corej-cli-<version>/
├── cumba-oss-corej-cli.jar     the cumba-oss-bootstrap launcher
├── cumba-oss-corej-cli.conf    its configuration — edit freely, no rebuild
├── run.sh   run.bat
├── rules/                      the pinned rule corpus (32 packages)
├── rules-define/               the pinned Define-XML corpus (4 packages)
├── dictionaries/               empty; ./run.sh installs into it
├── THIRD-PARTY.txt             the third-party licence list (license:add-third-party)
├── third-party/                the dependencies' NOTICE / LICENSE texts, per <groupId>/<artifactId>/<version>
└── lib/                        the application jar and every dependency
```

The third-party list is regenerated by every build from the resolved dependencies' POMs
(`license:add-third-party` with `force`). The texts sit
under `third-party/<groupId as a path>/<artifactId>/<version>/`: whatever NOTICE / LICENSE files a
jar's `META-INF` carries (every case spelling), and — for the jars that carry none — the licence
texts this repository keeps in `src/license/third-party/` (BSD, MIT, EPL/EDL …; its `SOURCES.txt`
names each text's origin), plus one copy of the Apache License 2.0 (`third-party/LICENSE-Apache-2.0.txt`)
for the Apache-licensed jars that ship no text. The `verify-third-party-staged` enforcer execution
asserts the exploded bundle: Apache POI's transitive set listed, POI's NOTICE and the Apache copy
staged, and a text for every listed artifact under a licence other than Apache's — a version bump
of such a jar turns the build red until its text is checked and moved to the new version's
directory.
POI logs through `log4j-api`; the bundle's
`log4j-to-jul` bridge is its provider, so the *"Log4j API could not find a logging provider"* line
never prints.

The bundle is **relocatable** — move it anywhere, invoke `run.sh` by any path, from any working
directory. `JAVA_OPTS` is passed through to the JVM (`JAVA_OPTS=-Xmx8g ./run.sh …`).

`cumba-oss-corej-cli.jar` is not the application: it is
[`cumba-oss-bootstrap`](https://github.com/cumba-oss/cumba-oss-commons), a dependency-free
launcher that reads the sidecar `.conf` beside it, applies its `[properties]` as system
properties, assembles the `lib/` classpath and invokes `net.cumba.corej.cli.CdiscValidate`.
⚠ **The jar and the `.conf` must keep the same basename** — the lookup is "strip `.jar`, append
`.conf`, look beside me". Rename one, rename both, or pass `-Dbootstrap.config=<path>`.

Everything an operator normally needs to change lives in that `.conf`: where the rule corpus,
the Define-XML corpus and the dictionary store are (defaulted to the bundle's own directories,
with the `COREJ_*` environment variables still winning), and any extra system properties.

### From a checkout

`mvn package` also produces the plain application jar with a `Main-Class`
(`net.cumba.corej.cli.CdiscValidate`) and stages its dependencies into `target/libs/`, which the
manifest's `Class-Path` references with a `libs/` prefix:

```bash
java -jar target/cumba-oss-corej-cli-0.4.0-SNAPSHOT.jar --help
```

⚠ **That works only while `libs/` sits beside the jar.** A manifest `Class-Path` resolves
relative to the jar's own location, not the working directory — so the jar keeps working wherever
you invoke it from, as long as `libs/` travels with it. The jar **copied out of `target/` on its
own** does not: a missing
`Class-Path` entry is ignored rather than reported, so it starts and then dies on the first class
it cannot load. This is why the release asset is the zip
— it was previously the jar alone, and a `--help` run hid the problem because picocli prints its
banner before the engine is touched. `mvn package` builds the zip too, at
`target/cumba-oss-corej-cli-<version>.zip`, and the same tree exploded at
`target/cumba-oss-corej-cli-<version>/cumba-oss-corej-cli-<version>/` for `src/test/smoke.sh`.

⚠ **Two levels, not one.** The assembly's `dir` format nests its `<baseDirectory>` inside the
execution's `<finalName>`, so the bundle root is the doubled path above — pointing the smoke
script at the outer directory reports `bundle is missing run.sh` on a perfectly good build.

The jar is still published to Nexus and still attached to the release, for consumers who put it
on a classpath they manage themselves.

### Selecting rules

Rules are chosen by **naming rule packages**, never by standard and version:

```bash
java -jar target/cumba-oss-corej-cli-0.4.0-SNAPSHOT.jar \
    -rp cdisc-sdtmig-3-4 \
    -d ./datasets \
    -o CORE-Report.json
```

A package short name is its file name without the invariant `rules-` prefix and `.json` suffix,
so `rules-cdisc-sdtmig-3-4.json` is `cdisc-sdtmig-3-4`. `-rp` accepts a comma-separated list and
may be repeated, and the usage banner lists it under **Required**.

`-mp` / `--metadata-products` selects CDISC Library **metadata only** — it never selects rules.
It is not mandatory, because each rule package declares the standards it runs against and those
supply the products. ⚠ Since `-s` / `-v` were removed there is no implied default: a package that
declares nothing *and* no `-mp` is refused by the engine, not defaulted.

Other options worth knowing (`--help` prints the full banner):

| Option | Meaning |
|---|---|
| `-d`, `--data` | data library: a directory, a single file (`.sas7bdat`, `.xpt`, `.xlsx`, `.json`, `.dsjc`, `.parquet`, …) or a URI |
| `-dxp`, `--define-xml-path` | define.xml — metadata enrichment with `-d`, or the data library itself without it |
| `-o`, `--output` | output file (default `CORE-Report-<ts>.json`) |
| `-of`, `--output-format` | repeatable/comma-separated; the accepted names are enumerated at runtime from the report writers on the classpath (`json`, `json-2`, `xlsx`) |
| `-vx`, `--validate-xml` | also run Define-XML conformance on `-dxp`; **requires `--define-family`** (one or more families from the define corpus's `packages.json`; the shipped corpus has CDISC and PMDA; matched ignoring case, an unknown name is refused naming what the corpus publishes). Its `Requires: ct` / `Requires: library` rules read the metadata store like every other check; with no store they SKIP, named on the `CT basis:` / `Library basis:` stderr lines. An engine fault during the check (a parser that cannot be hardened, an unreadable vendored schema, a custom check that cannot be instantiated) prints one `Error: Define-XML check failed: …` line and exits **1**: no `report.define.json`, and the dataset run does not start |
| `-ct`, `--controlled-terminology-package` | CT package id, repeatable; governs the dataset run **and** `-vx` (an explicit list replaces the define's own declaration or, for the dataset run, failing that, the Trial Summary's). ⚠ A named package the store does not hold **aborts the whole invocation**: exit 2, no report of either kind |
| `-t`, `--threads` | rule worker threads per dataset (default 1) |
| `-sl`, `--severity-level` | weakest level evaluated: Reject, Error, Warning (default) or Info |
| `-h`, `--help` | usage |

A usage error exits **2** and prints the banner to stderr.

### Remote mode

`--remote <baseUrl>` runs the check on a
[cumba-oss-corej-rest](https://github.com/cumba-oss/cumba-oss-corej-rest) service instead of
in-process: the local data, define.xml and rule files are uploaded, the run executes server-side,
and the report is written to `-o` as usual. `--remote-user` / `--remote-password` /
`--remote-token` carry the credentials (`--remote-token` wins when both are set); each has a
`-Dcorej.remote.*` system-property equivalent.

### Dataset naming (`--dataset-domain`)

A rule selects its datasets by CDISC domain (`Scope.Domains`), and `--` in a rule stands for the
dataset's domain code. A run reads a dataset's domain from its row-0 `DOMAIN` cell, else from the
Define-XML's declaration of it, else from its name. A CDASH collection export usually has no
`DOMAIN` column, so **name each dataset by its domain code** (`ae.csv`, not `ae_export.csv`), or
pass **`--dataset-domain NAME=DOMAIN`** (repeatable; `NAME` is the member name, case-blind, with or
without its file extension): `--dataset-domain AE_EXPORT=AE` makes `AE_EXPORT` an AE dataset for
every rule, including `--TERM` and the library reads. A row-0 `DOMAIN` cell and a Define-XML
declaration win over it; a supplemental or relationship dataset (`SUPP…`, `SQ…`, an `RDOMAIN`
column) is never aliased. An alias that names no member is a warning. Forwarded with `--remote`
(the server must list it in `/api/info` capabilities): the declarations travel as given in the
request's `datasetDomains`, see [Remote mode and the declarations](#remote-mode-and-the-declarations).

### CDASHIG scenarios (`--cdash-scenario`)

Some CDASHIG domains come as several scenarios, each with its own field table (EG *Central
Reading*, *Local Reading*, *Central Reading with Investigator Assessment*; LB *Central Processing*,
*Local Processing*; …), and a rule may be scoped to one of them (`Scope.Scenarios`). A run places a
dataset in a scenario from its columns when it carries every field that tells that scenario apart;
otherwise such a rule is SKIPPED with *scenario not inferable*, naming the missing fields. Pass
**`--cdash-scenario NAME=DOMAIN:SCENARIO`** (repeatable; `NAME` is the member name, case-blind,
with or without its file extension) to declare it:

```bash
run.sh ... --cdash-scenario LB=LB:"Central Processing" --cdash-scenario EG=EG:"Local Reading"
```

The value splits at the **first** `:` (a scenario name may contain one), and the scenario is the
metadata store's exact, case-sensitive name. A declaration wins over the columns. The run aborts
(exit 2) when it binds no CDASHIG, when the dataset's domain is not `DOMAIN`, or when the bound
CDASHIG version has no such scenario (the message lists the domain's scenarios); a value without
`:`, a blank part, or one dataset declared into two scenarios is a usage error (exit 2). A
declaration that names no member is a warning. Forwarded with `--remote` (the server must list it
in `/api/info` capabilities): the declarations travel as given in the request's `cdashScenarios`.

### Collected dates (`--date-unknown-token`, `--date-month-names`, `--date-layout`)

A CDASH rule reads a collected date through the keyword `format=` — `date(AESTDAT,
format="DD-MON-YYYY")`, `is_complete_date(MBDAT, format="DD-MON-YYYY")` — and an unknown part of
such a date is written with a sponsor's token (`UN-JAN-2020`). CDASHIG states no such token, so the
tokens are a house convention with lenient defaults: day `UN`, `UNK`; month `UN`, `UNK`; year
`UNK`, `UNKN`, all read case-insensitively. Pass **`--date-unknown-token PART=TOKEN[,TOKEN…]`**
(`PART` is `day`, `month` or `year`; repeatable) to state the study's own convention: each part
named replaces that part's defaults (`--date-unknown-token day=UN` reads `UNK-JAN-2020` as
unreadable), the parts not named keep theirs, and an empty value (`day=`) leaves a part without an
unknown token. A token is a word without `-`, a space or `:`; anything else is a usage error
(exit 2). Forwarded with `--remote` (the server must list it in `/api/info` capabilities), as the
request's `collectedDates.unknownTokens` (only the parts named, merged per part).

CDASHIG also admits a month in the local language and another unambiguous layout, but names
neither, so the study **declares** them (G-511); undeclared, the reader is the house convention
above. **`--date-month-names NAME,…`** (repeatable, one table each) gives the study's twelve month
names, January first (`--date-month-names ENE,FEB,MAR,ABR,MAY,JUN,JUL,AGO,SEP,OCT,NOV,DIC`): they
are read beside `JAN`…`DEC`, in any letter case, by `format=` and by `date_from_parts`.
**`--date-layout LAYOUT`** (repeatable) declares a collected layout — `DD`, `MM` or `MON`, and
`YYYY`, each once in any order between two separators of `-`, `/` or `.` (`DD.MM.YYYY`,
`YYYY/MM/DD`, `MON/DD/YYYY`) — read beside `DD-MON-YYYY`. A value two of the run's layouts read as
two different dates (`06/08/2020` under `DD/MM/YYYY` and `MM/DD/YYYY`) is unreadable: the reader
never guesses. A table not of twelve names, a name naming two months (also against an English
abbreviation), a layout outside that vocabulary, or a token holding a declared layout's separator
is a usage error (exit 2). Forwarded with `--remote` (the server must list it in `/api/info`
capabilities), as the request's `collectedDates.monthNames` (one table per occurrence) and
`collectedDates.layouts`.

#### Remote mode and the declarations

A `--remote` run that declares any of `--dataset-domain`, `--cdash-scenario`,
`--date-unknown-token`, `--date-month-names` or `--date-layout` first asks the server
`GET /api/info` (with the same credentials as every other request) and needs each flag's
capability in its `capabilities` list: `datasetDomains`, `cdashScenarios`,
`collectedDates.unknownTokens`, `collectedDates.monthNames`, `collectedDates.layouts`. A server
that lacks one — or lists none, as a server released before the list does, since it would run the
check without the declaration — is refused before anything is uploaded (exit 2), naming its
version and every flag it lacks:

```text
Error: the server at https://corej.example (corej-cdisc-rest 0.5.7) does not take --date-layout (collectedDates.layouts); run locally or upgrade the server.
```

A server that does not answer `GET /api/info` with 200, or answers it with a body that is not the
info object, is refused alike. A 401 or 403 there is a credentials problem, not an old server: the
refusal names `--remote-token` (or `--remote-user` and `--remote-password`) and the answer's
`detail`; a 407 names the proxy's own credentials. A run that declares none of the five makes no such request, and its
check request carries none of the keys. A malformed declaration is a usage error before any
request, as in local mode.

A remote run the server refuses for its input or options exits 2, as locally; a run that breaks
exits 1. The server says which in the run status's `failureKind` (`INPUT` or `EXECUTION`); a
cancelled run, and a server released before `failureKind`, exit 1.

### Remote mode: the request bounds

Every request of a `--remote` run is bounded, so a server that accepts and never answers ends the
run (exit 2, `Error: remote validation failed: …`) instead of holding it for ever:

| what | bound | system property (whole seconds) |
|---|---|---|
| opening a connection | 10 s | `corej.remote.connectTimeoutSeconds` |
| the answer's head of every request | 60 s | `corej.remote.requestTimeoutSeconds` |
| the status long poll | the request bound + the poll's 30 s wait | — |
| an upload | the request bound + the body's time at 64 KiB/s | — |
| one read of an answer's body (a report can be large) | 60 s without a byte | `corej.remote.bodyStallSeconds` |

The body bound is per read: a report that keeps arriving is never cut, however long it takes. The
check itself is not bounded — the poll repeats until the run ends. An expired bound names the URL,
the bound in milliseconds and the property to raise; for the three POSTs (create the session,
upload a file, start the check) it adds *"the server may still complete this request"* — the CLI
stopped waiting, nothing told the server. A request whose own bound is shorter than the connect
bound and runs out while the connection is still being opened names that shorter bound and its
property. A property that is not a positive whole number is a usage
error (exit 2) of a remote run; a local run never reads these properties.

## ⭐ The rule corpus is bundled

**`rules/` and `rules-define/` ship FULL**, so a freshly unzipped bundle validates out of the box.
Until 2026-09-11 both shipped empty with a README telling the operator to unzip a release asset in
by hand, which was the one store in this product that worked that way.

`download-corej-rules` in `pom.xml` fetches two assets of one pinned
[cumba-oss-corej-rules](https://github.com/cumba-oss/cumba-oss-corej-rules) release at
`generate-resources` — `cumba-oss-corej-rules-<version>.zip` (data rule packages) and
`cumba-oss-corej-rules-define-<version>.zip` (Define-XML packages) — verifies each against its own
`sha256`, and `src/assembly/dist.xml` stages them into the bundle. The mechanism is
`cumba-databrowser-launch`'s, copied deliberately: the data browser, the REST service and this CLI
then acquire the **same corpus the same way**, and answer identically for the same study.

⚠ The bundled corpus has **no CORE rule family** (externally sourced, not redistributable as a set)
and therefore **no TIG coverage** — `rules-draft-tig-1-0` is the only TIG package outside CORE, and
it is a DRAFT. The pinned release `v0.5.0` ships no `rules-draft-*` package: the DRAFT family is
generated and tested in the corpus repo but not released. See `src/main/dist/rules/README.md`.

⚠⚠ **Bumping the corpus is a five-repo change** — this repo, `cumba-oss-corej-rest`, their two
internal twins and `cumba-databrowser` all pin `dependency.corej-rules.tag` and the two hashes,
and `databrowser-meta/check_versions.sh` asserts they agree. Bump the tag, the version and **both**
hashes together, and re-measure `corej.rules.draft-packages`.

⚠ The operator is never locked to the bundled version: `COREJ_RULES_DIR` /
`COREJ_DEFINE_RULES_DIR` point the engine anywhere, outranking the bundle.

### Engine and corpus compatibility

The engine and the corpus each carry a **rule-language level** — `RuleLanguage.LEVEL` in
`cumba-oss-corej-core`, `rules-src/LANGUAGE-LEVEL` in the corpus (equal on `main`); the corpus's
build fails when its level differs from the engine it is built against. ⚠ The engine does **not**
read the level at run time, so a corpus of another level is not refused when it loads — it is
simply unsupported. A release of this bundle pins the corpus release built against its engine
(`v0.3.0`: engine `0.6.0`, corpus `v0.5.0`); if you point the engine at another corpus, use one
built against the same engine version. The levels first ship with the next releases: engine 0.7.x
needs corpus 0.6.x or later.

⚠ **Define-XML rule families are read from the corpus's `packages.json`, not from a list in the
engine** (engine 0.7.x): a corpus release that **adds** a Define-XML rule family may be pointed at
only by a client that carries this change — earlier releases bind the family to a closed set
(`CDISC`, `PMDA`) and fail every `-vx` run against such a corpus at manifest load, loudly.

### The guard

`verify-corej-rules-staged` (antrun, `prepare-package`) counts what was unpacked and fails by name:
`packages.json` present in each corpus, ≥ 28 `rules-*.json`, ≥ 4 `rules-define-*.json`, and
**exactly** `corej.rules.draft-packages` DRAFT packages. `src/test/smoke.sh` makes the matching
assertion against the *assembled bundle*. The two are deliberately different subjects — the
download and the zip — because the fileSets that join them point **through a version-bearing
directory** (`cumba-oss-corej-rules-<version>/rules/`), and a wrong path there stages nothing at
all, silently, with every gate green.

⚠ The draft assertion is an **exact equality**, and since the pin moved to the DRAFT-free `v0.4.0`
the number is 0. `build_distribution.sh`'s `MAX_DRAFT_PKGS=0` is a different subject — the data
browser's staged platform archives. Equality here means a tag bump that changes the release scope
turns this build red and forces the number to be re-measured in the same edit, rather than passing
silently.

### Pointing the engine somewhere else

| What | Flag | Falls back to |
|---|---|---|
| Data rule packages | `--rules-dir <dir>` | `COREJ_RULES_DIR`, then `-Dcorej.rules.dir`, then `./rules` |
| Define-XML packages (for `-vx`) | `--define-rules-dir <dir>` | `COREJ_DEFINE_RULES_DIR`, then `-Dcorej.define.rules.dir`, then `./rules-define` |
| External dictionaries | `--dictionaries-dir <dir>` | `COREJ_DICTIONARIES_DIR`, then `-Dcorej.dictionariesDir`, then `./dictionaries` |

⭐ **In the distribution zip all three are already pointed at the bundle**, so the last column's
CWD-relative default never applies. `cumba-oss-corej-cli.conf` sets each system property to
`${env:COREJ_…:-${sys:<property>:-${bootstrap.dir}/<dir>}}`, giving

    COREJ_* environment  >  -D system property  >  the bundle's own directory

— the table's precedence, but resolving against the bundle rather than against wherever you
happened to be standing. ⚠ The `${sys:…}` level is not cosmetic: the launcher applies
`[properties]` with an unconditional `System.setProperty`, so a two-level form would *overwrite*
a `-D` the operator passed and silently fall back to the bundle's own directory.

To run against a **different** corpus version, either point `COREJ_RULES_DIR` at it — nothing is
copied — or replace the bundle's contents in place:

```bash
unzip cumba-oss-corej-rules-<version>.zip
rm -f cumba-oss-corej-cli-<version>/rules/rules-*.json \
      cumba-oss-corej-cli-<version>/rules/packages.json
mv cumba-oss-corej-rules-<version>/rules/* cumba-oss-corej-cli-<version>/rules/
```

⚠ Move the **contents**. The corpus archive has its own top-level directory, so unzipping it
*into* the bundle's `rules/` buries the JSON two levels too deep and the engine finds nothing.

⚠ Delete the shipped `rules-*.json` first, as above: the engine reads whatever packages are
present, so leftovers from the bundled corpus stay selectable and silently mix two versions.

### CDISC Library access

A run reads its CDISC metadata from the **unified metadata store**, a single zip file resolved as
`-ca` / `--cache` &gt; `CDISC_METADATA_STORE` &gt; `-Dcdisc.metadata.store` &gt;
`~/.cumbaDataBrowser/metadata-cache.zip`. With no store, every rule needing CDISC Library metadata
SKIPs — loudly, by name. Three seeding modes build it, each running standalone and exiting:

- `--seed-cache [<repoUri>]` seeds from the Python engine's published pickle metadata. It **needs
  no API key**.
- `--seed-cache-from-dir <dir>` seeds from an existing pickle directory you already have.
- `--seed-cache-from-api` seeds from the live CDISC Library API, and does need `CDISC_API_KEY`.

`--seed-overwrite` re-acquires everything instead of carrying forward what the store already
holds; `--seed-dry-run` reports what a run would change without touching it.

A seed that would drop products the store holds — products the source does not offer and the
store's own cannot carry (corrected under another errata register, ignored by `--seed-overwrite`,
or their fetch failed) — is refused with exit code 1, naming them and `--seed-force`, and the store
keeps its bytes. With `--seed-force` it is published: a `dropped: <key>` line names each product
the new store no longer holds, and the loss itself leaves the exit code at 0. `--seed-dry-run`
refuses or lists the same way and touches nothing. A seed that yields no metadata is never
published, `--seed-force` or not, and the force does not override the refusal of a newer build's
store (that stays `--seed-overwrite`). A store another program published while the seed ran (the
data browser, a second CLI run) is detected before the move and not overwritten: the seed exits 1
saying so; seed again. (A write in the microseconds between that check and the move, or a network
file system that caches file attributes, can still escape it.)

⚠ **Store format 5 (2026-10-03).** Format 5 adds the errata register (corrections of CDISC Library
content, each citing its printed source) and text normalisation; format 4 (2026-09-28) added the
CDASH fields' codelist C-codes. A store seeded before it (format 4, 3, or 2 from a release
before 2026-09-26) is refused — every run on it exits 2 naming the file and `--seed-cache` — never
read without the corrections; re-seed once
with a plain `--seed-cache`. A store written by a NEWER build than this tool is refused the other way
round (*"upgrade this tool"*): `--seed-cache` leaves it alone unless `--seed-overwrite` is passed.

#### The CDISC codetables (`--codetables-dir`)

Rules that check a result against a CDISC codetable (e.g. a test code's paired response terms) read
the store's **codetables part**, which a seed run fills from a folder of the **CDISC codetable
mapping files you download yourself** (`<ID>_Codetable_Mapping_<yyyy-MM-dd>.xlsx`; nothing derived
from them ships with this tool). Name the folder on any of the three seed modes:

```bash
run.sh --seed-cache --codetables-dir /path/to/codetables
```

- Precedence: `--codetables-dir` > `COREJ_CODETABLES_DIR` > `-Dcorej.codetablesDir`, the
  `--dictionaries-dir` order. Outside a seed run the option is ignored (and said so).
- **Without a folder** the existing store's codetables are carried forward; `--seed-overwrite`
  ignores the existing store whole and so drops them. Either way the seed prints `codetables: …`
  lines saying what the part now holds (editions read, files ignored, or *not seeded*).
- A run whose store holds no codetables, or codetables read by an older build, SKIPs the codetable
  rules and says how to re-seed. Keep earlier codetable editions in the folder: only editions dated
  on or before the bound CT package apply.

To add or replace the codetables of a store you already seeded — without seeding it again — run the
**codetables-only update**:

```bash
run.sh --seed-codetables --codetables-dir /path/to/codetables
```

It reads the folder (by the same precedence; a folder is required) into the existing store's
codetables part and changes nothing else: no source is fetched, no product or CT package is
touched. `--seed-dry-run` applies; `--seed-overwrite` and `--remote` are usage errors (a server's
store is updated on the server). With no store, or one holding no metadata, it exits 1: seed one
first with a `--seed-cache*` mode. A folder holding no readable mapping file over a store that
holds codetables is refused (exit 1) and the store's codetables are kept; so is a store another
program published while the update ran, as for a seed.

`--seed-cache-from-api` reads the live CDISC Library with the key of `CDISC_API_KEY` /
`-Dcdisc.library.api.key` and sends every request to the Library: **no response cache** is read or
written, so a re-seed picks up new CT packages and revised products. `CDISC_API_CACHE` is no longer
read by any seed. The base URL (`CDISC_API_URL` / `-Dcdisc.library.api.url`) must be `https`;
another one is refused before the key is sent, with exit code 1 like every other seed failure. No
validation run calls the Library — `-vx` reads its CT and Library metadata from the store like
every other check.

`--install-dictionaries` converts each raw distribution into the store's house format and exits:
with no inputs it downloads the credential-free MED-RT, UNII, neoplasm and HGNC sets; `--meddra <dir>`,
`--whodrug <dir>`, `--loinc <dir>`, `--medrt <dir>`, `--unii <dir>`, `--snomed <dir>`,
`--neoplasm <dir>` and `--hgnc <dir>` convert a local distribution. HGNC (gene symbols, CC0) is
genenames.org's `hgnc_complete_set.txt`; only approved symbols are installed, its version is the
newest `date_modified` (`--hgnc-version <yyyy-MM-dd>` binds one), and `-Dcorej.dictionaries.hgncUrl`
overrides the download URL. The code lives in the shared module
`cumba-oss-datatable-dictionary` (package `net.cumba.datatable.dictionary.convert`).

- **It writes house format 3**, one format for every type — format 2's `decodes` section gives
  MedDRA and WHODrug code levels their names (MedDRA's code↔term pair rules read `decodes.PTCD`),
  format 3 adds MedDRA's `LLT` / `LLTCD` hierarchy levels. Findings therefore depend on a MedDRA
  file's format: below format 2 the code↔term pair rules SKIP, below format 3 the hierarchy rules
  reading `--LLT` / `--LLTCD` SKIP with *"its house file was installed before house format 3 —
  re-install the MedDRA dictionary"*. Re-install that MedDRA version **without** `--skip-installed`
  (a skip of such a file says so: *"house format 2: no LLT checks; re-install without
  --skip-installed"*).
- ⚠ **A house-format-1 MedDRA / WHODrug file in the store prints one WARNING** per file
  (`meddra 27.0 is house format 1 — re-install it (--meddra <dir>) …`). Re-run the install with that
  version's distribution to rewrite it; an unreadable file is reported and the rest still listed.
- **`--set-default` is an explicit rebind**: it moves `selected-versions.json` to the version being
  installed, also to one already in the store. Without it a re-install, or the install of a second
  version, leaves the selection alone.
- `--skip-installed` leaves a type/version already in the store untouched (container entrypoints);
  `--dry-run` writes nothing.
- A local distribution's `SOURCES.md` section records the SHA-256 of every file the converter read;
  each house file is written to a temporary name and moved into place atomically.

It is a local maintenance mode and is rejected in combination with `--remote`. The format's
specification is `cumba-oss-corej` `lib/cumba-oss-corej-core/dictionaries/README.md`.

## Containers

`Dockerfile`, `docker-compose.yml` and `docker-entrypoint.sh` build and run the CLI as a one-shot
container, from this repository alone:

```sh
docker compose build
docker compose run --rm cli --help
docker compose run --rm cli -rp cdisc-sdtmig-3-4 -d /data/datasets -o /data/CORE-Report.json
```

The build stage runs one `mvn -B -DskipTests package` and unpacks the dist zip; the runtime stage
is a JRE over that bundle, running as uid 1000. Compose bind-mounts `./corej-data` at `/data`, so
the study, its report, the dictionary store, the seeded metadata store and the CDISC Library API
cache all stay on the host — `mkdir -p corej-data && sudo chown -R 1000:1000 corej-data` once,
first.

⚠ **The image bakes no metadata store either**, and the engine's default
`~/.cumbaDataBrowser/metadata-cache.zip` is an image-layer path there (the image user's home is
`/app`). Both the Dockerfile and the entrypoint therefore point `CDISC_METADATA_STORE` at a
mountable path, and the entrypoint says so once, up front, when no store is present. Seed it once:

```sh
docker compose run --rm cli --seed-cache
```

⚠ The store lives in a **subdirectory** of the mount (`/data/metadata/metadata-cache.zip`), never
at `/data` itself: `-d <dir>` stages every regular file it lists with no extension filter, so a
loose store file at the mount root would be uploaded as a study dataset.

⭐ **The image bakes the pinned rule corpus**, and the entrypoint seeds it into
`corej-data/rules` and `corej-data/rules-define` on first start, so the stack validates with no
manual step. ⚠ Seeding is **skipped once a directory holds its own `packages.json`** — put another
corpus version's contents there and it wins permanently. If a run still reports no packages, the
entrypoint says so before the run starts and names the directory it searched.

## What is deliberately not here

- **The rule editor.** It has repositories of its own:
  [`cumba-oss-corej-rule-editor-web`](https://github.com/cumba-oss/cumba-oss-corej-rule-editor-web)
  and [`cumba-oss-corej-rule-editor-rest`](https://github.com/cumba-oss/cumba-oss-corej-rule-editor-rest).

## Test data

`testdata/` holds two checked-in study fixtures — see [`testdata/README.md`](testdata/README.md).

## Licence

AGPL-3.0-only — see [LICENSE](LICENSE).
