# Plugin Migration Guide

This guide covers the changes required in external XNAT plugin projects to build against the monorepo-published artifacts (1.10.0+).

> Verified against: `dicom-query-retrieve` and `container-service`.

---

## Quick Diagnosis

Run these four commands in sequence to find all issues before fixing anything:

```bash
# 1. Dependency resolution — finds null versions and missing modules
./gradlew dependencies --configuration compileClasspath 2>&1 | grep -E "null|FAILED"

# 2. Main compile — finds missing packages/symbols
./gradlew compileJava 2>&1 | grep "package.*does not exist\|cannot find symbol" | sort | uniq

# 3. Test compile
./gradlew compileTestJava 2>&1 | grep "package.*does not exist"

# 4. Test runtime — finds compileOnly deps missing at runtime
./gradlew test --info 2>&1 | grep "ClassNotFoundException"
```

---

## 1. Remove All `importedProperties` Usage

The old Maven `parent` POM had a `<properties>` block; external plugins read version strings from it via the Spring Dependency Management plugin:

```groovy
def vActiveMQ = dependencyManagement.importedProperties["activemq.version"]
```

A Gradle `java-platform` BOM has no `<properties>` block. Every `importedProperties` call returns `null`, causing errors like `Could not find org.apache.activemq:activemq-all:null`.

**Fix:** delete the variable and remove the version string from the dependency declaration — the BOM manages it.

```groovy
// Before
def vActiveMQ = dependencyManagement.importedProperties["activemq.version"]
implementation "org.apache.activemq:activemq-all:${vActiveMQ}"

// After
implementation "org.apache.activemq:activemq-all"
```

Common `importedProperties` keys and their replacements:

| Old key | Replacement |
|---------|-------------|
| `activemq.version` | Remove version — BOM has `org.apache.activemq:activemq-all` |
| `jackson.version` | Remove version — BOM has `com.fasterxml.jackson.*` |
| `gson.version` | Remove version — BOM has `com.google.code.gson:gson` |
| `spring-security.version` | Remove version — BOM has `org.springframework.security:*` |
| `dcm4che.version` | Remove variable if unused |
| `commons-cli.version` | Remove version — BOM has `commons-cli:commons-cli` |
| `lombok.version` / `lombok.checksum` | See section 2 below |

---

## 2. Replace the Lombok Plugin with Plain Dependencies

The `io.franzbecker.gradle-lombok` plugin downloads Lombok independently and does not read
the BOM — its `lombok { version / sha256 }` values must be spelled out, so every Lombok
upgrade means touching every plugin. Drop the plugin and declare Lombok as ordinary
dependencies instead; the BOM supplies the version (the Spring Dependency Management
plugin applies managed versions to all configurations, including `annotationProcessor`):

**Remove** the plugin line and the whole `lombok {}` block — in either of the forms it
may appear in (the `importedProperties` variant resolves to `null` and fails; the
hardcoded variant works but couples every plugin to the Lombok version):

```groovy
// Remove:
plugins {
    id "io.franzbecker.gradle-lombok" version "5.0.0"   // ← delete
}
lombok {                                                // ← delete the whole block,
    version = "1.18.34"                                 //   whether hardcoded like this
    sha256 = "1ea5ad..."                                //   or reading importedProperties
}
```

**Add** four plain dependencies instead — no version, no checksum:

```groovy
dependencies {
    compileOnly "org.projectlombok:lombok"
    annotationProcessor "org.projectlombok:lombok"
    testCompileOnly "org.projectlombok:lombok"
    testAnnotationProcessor "org.projectlombok:lombok"
}
```

The BOM pins Lombok (currently 1.18.34), so future upgrades are a single version-catalog
change in the monorepo and plugins follow automatically. This is the same pattern the
monorepo's own modules use (`buildlogic.java-common-conventions`).

---

## 3. Remove Merged-Module Dependencies

Five satellite modules were merged into `org.nrg.xnat:web` and are no longer published separately. Declaring them causes `FAILED` resolution errors.

| Remove this dependency | Classes are now in |
|------------------------|-------------------|
| `org.nrg.xnat:xnat-data-models` | `org.nrg.xnat:web` |
| `org.nrg:session-builders` | `org.nrg.xnat:web` |
| `org.nrg:ecat4xnat` | `org.nrg.xnat:web` |
| `org.nrg:dicom-xnat-mx` | `org.nrg.xnat:web` |
| `org.nrg:prearc-importer` | `org.nrg.xnat:web` |

```groovy
// Remove — no longer published
implementation "org.nrg.xnat:xnat-data-models"
implementation "org.nrg:dicom-xnat-mx"
```

These classes are already available through `implementation "org.nrg.xnat:web"`.

---

## 4. Declare Dependencies No Longer Transitively Available

In the old multi-repo setup, `xnat-web` declared many libraries as `api`, leaking them onto plugin compile classpaths. The monorepo uses `implementation` for most of these, so plugins that directly use those classes must now declare them explicitly.

**Symptom:** `compileJava` reports `package org.apache.velocity.context does not exist` or `cannot find symbol`.

These are all provided by XNAT at runtime, so declare them as `compileOnly`:

```groovy
// Provided by XNAT at runtime — compileOnly keeps them off the published POM
compileOnly "javax.servlet:javax.servlet-api"        // HttpServletRequest, etc.
compileOnly "javax.jms:javax.jms-api"                // Destination, etc.
compileOnly "org.apache.velocity:velocity"            // Context, etc.
compileOnly "commons-lang:commons-lang"               // commons-lang 2.x (not lang3)
compileOnly "commons-fileupload:commons-fileupload"
compileOnly "fop:fop"                                 // group is fop, not org.apache.fop
```

Add only what your plugin actually imports — not all plugins need all of these.

> **`fop` group name:** the Maven coordinates are `fop:fop`, not `org.apache.fop:fop`.

---

## 5. Add Missing Test-Scope Dependencies

`compileOnly` dependencies are absent from the test compile and runtime classpath. If test code uses the same classes, declare them separately:

```groovy
testImplementation "javax.servlet:javax.servlet-api"
testImplementation "commons-lang:commons-lang"
```

**Symptom:** `compileTestJava` reports `package ... does not exist`, or tests fail with `ClassNotFoundException`.

---

## 6. Dependencies Not in the BOM

Some libraries are in the monorepo version catalog but not in the published `org.nrg:parent` BOM. Declaring them without a version produces `Could not find group:artifact:.` (empty version, not `null`).

**Known case: `xalan:xalan`**

```groovy
// Before — no version, not in BOM → build fails
implementation ("xalan:xalan") { transitive = false }

// After — hardcode the version
implementation ("xalan:xalan:2.7.2") { transitive = false }
```

---

## 7. `bomProperties` Is a No-Op

```groovy
// Has no effect under a Gradle java-platform BOM, but does not cause errors
bomProperties(["javassist.version": vJavassist])
```

This can be left in place or removed — it will not break the build.

---

## 8. dcm4che 2 Is No Longer Provided (1.11.0+)

XNAT 1.10 shipped dcm4che 2.0.29 only for plugins that had not yet moved to dcm4che 5; XNAT itself has not used it since 1.10.0. From 1.11.0 the `org.nrg:parent` BOM no longer manages these coordinates, and the WAR no longer includes them:

| Group | Artifacts |
|-------|-----------|
| `dcm4che` | `dcm4che-core`, `dcm4che-iod`, `dcm4che-image`, `dcm4che-imageio`, `dcm4che-imageio-rle`, `dcm4che-net` |
| `dcm4che.tool` | `dcm4che-tool-dcmecho`, `dcm4che-tool-dcmqr` |

The 1.10 WAR shipped `core`, `iod`, `image`, `imageio` and `net`; the others were only managed in the BOM. dcm4che 5 (group `org.dcm4che`, packages `org.dcm4che3.*`) is unaffected.

**Symptoms:**

- Build: `Could not find dcm4che:dcm4che-core:.` for a dependency declared without a version (see section 6).
- Runtime: a plugin built for 1.10 that uses `org.dcm4che2` classes without bundling them fails with `NoClassDefFoundError: org/dcm4che2/...` on 1.11. The plugin may still load, so the failure can surface only when that code path first runs.

**Find it.** Check your sources and build file, and check your built jar too: a library you bundle can depend on dcm4che 2 even when your own code doesn't.

```bash
grep -rn "org\.dcm4che2" src
grep -n -E "[\"'(]dcm4che(\.tool)?:" build.gradle
# Non-zero means something in the jar references dcm4che 2
unzip -p build/libs/<plugin>.jar '*.class' | LC_ALL=C grep -a -c 'org/dcm4che2/'
```

**Fix**, depending on what you find:

- **Declared but unused:** delete the dependency.
- **Used by your code:** migrate to dcm4che 5. Most `org.dcm4che2.data` types have a counterpart in `org.dcm4che3.data`, and `DicomInputStream` and `DicomOutputStream` are in `org.dcm4che3.io`; the biggest change is that `DicomObject` becomes `Attributes`. dicom-query-retrieve 3.x replaced dcm4che 2's `DcmQR` with a dcm4che 5 C-FIND SCU, if you want a worked example.
- **Can't migrate yet** (for example, a library you depend on needs dcm4che 2): bundle it in your plugin jar with an explicit version, through whichever configuration your build bundles:

  ```groovy
  implementAndInclude("dcm4che:dcm4che-core:2.0.29") { transitive = false }
  ```

  dcm4che 2 is not on Maven Central, so your repository list needs `https://maven.dcm4che.org`. The `org.dcm4che2` and `org.dcm4che3` packages don't overlap, so a bundled copy doesn't conflict with XNAT's dcm4che 5. Bundle only what you compile against: `dcm4che-imageio` and `dcm4che-imageio-rle` register ImageIO readers for the `DICOM` and `rle` format names that dcm4che 5 also registers, and XNAT code that asks ImageIO for a DICOM reader takes the first one it is offered.

---

## 9. pixelmed Is No Longer Provided (1.11.0+)

XNAT 1.10 shipped pixelmed only for plugins built against it. XNAT itself no longer uses it: DicomEdit 6.10.0 dropped its pixelmed-based pixel editing. From 1.11.0 the `org.nrg:parent` BOM no longer manages these coordinates, and the WAR no longer includes them:

| Group | Artifacts |
|-------|-----------|
| `com.dclunie` | `pixelmed` (`nrg-20200327`), `pixelmed-codec` (`20200328`), `pixelmed-imageio` (`20200328`) |

**Symptoms:**

- Build: `Could not find com.dclunie:pixelmed:.` for a dependency declared without a version (see section 6).
- Runtime: a plugin built for 1.10 that uses `com.pixelmed` classes without bundling them fails with `NoClassDefFoundError: com/pixelmed/...` on 1.11. The plugin may still load, so the failure can surface only when that code path first runs.
- ImageIO: `pixelmed-imageio` registered a JPEG Lossless reader under the format name `jpeg-lossless` (file suffixes `ljpeg` and `jpl`). On 1.11 nothing registers that name, so `ImageIO.getImageReadersByFormatName("jpeg-lossless")` returns no readers.

**Find it.** As in section 8, check your built jar as well as your sources and build file.

```bash
grep -rn -E 'com\.pixelmed|"jpeg-lossless"' src
grep -n "com\.dclunie" build.gradle
# Non-zero means something in the jar references pixelmed
unzip -p build/libs/<plugin>.jar '*.class' | LC_ALL=C grep -a -c 'com/pixelmed/'
```

**Fix**, depending on what you find:

- **Declared but unused:** delete the dependency.
- **Used by your code:** move to dcm4che 5, which XNAT provides. pixelmed's `AttributeList` corresponds to `org.dcm4che3.data.Attributes`, read with `org.dcm4che3.io.DicomInputStream`. To decode pixel data, ask ImageIO for a `DICOM` format reader, as XNAT does; compressed transfer syntaxes need the OpenCV native library (see [Installing the OpenCV native library](installing-opencv-native.md)).
- **Can't migrate yet:** bundle pixelmed in your plugin jar with an explicit version, through whichever configuration your build bundles:

  ```groovy
  implementAndInclude("com.dclunie:pixelmed:nrg-20200327") { transitive = false }
  ```

  These jars are in NRG's repository, `https://nrgxnat.jfrog.io/nrgxnat/libs-release`, not Maven Central. `pixelmed` doesn't contain the `com.pixelmed.codec.jpeg` classes that its redaction code (`ImageEditUtilities`) uses; if you need them, add `com.dclunie:pixelmed-codec:20200328`. If you only need the `jpeg-lossless` ImageIO reader, bundle `com.dclunie:pixelmed-imageio:20200328` alone: it already contains the same codec classes. No dcm4che 5 reader uses that format name, so a bundled copy doesn't compete with XNAT's.

