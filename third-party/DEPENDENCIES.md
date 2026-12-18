# Third-party dependencies

Build artifacts are downloaded to `build/deps/`; they are not committed as binaries.
`build.sh` checks each downloaded or cached artifact against the SHA-256 value below
before compilation.

| Component | Version | Maven coordinate | Use | SHA-256 |
| --- | --- | --- | --- | --- |
| jsoup | 1.14.3 | `org.jsoup:jsoup:1.14.3` | App HTML parsing; no script execution | `92af19ec57cc77637db4490f0f5011f0444d353209ce36083bac428f9b81a39c` |
| JSON-java | 20240303 | `org.json:json:20240303` | JVM tests only; Android provides `org.json` at runtime | `3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed` |

The jars are fetched from Maven Central. jsoup 1.14.3 is selected because its
project POM checks compatibility against Android API 8, keeping the min-API-23
app independent of core-library desugaring. The app uses only APIs present in
that release. Both hashes pin the exact Maven artifact contents.

Licenses: jsoup is MIT licensed (see `JSOUP-LICENSE.txt` and
<https://jsoup.org/license>). JSON-java's published Maven metadata declares the
Public Domain (see `JSON-JAVA-LICENSE.txt` and
<https://github.com/stleary/JSON-java/blob/20240303/LICENSE>).
