# OpenFLE for Spring Data MongoDB

OpenFLE (Open Field Level Encryption) encrypts single fields in your documents before Spring Data
MongoDB writes them, and decrypts them when it reads. It uses two key levels: a master key that
never touches the database, and data keys that are stored in the database wrapped by the master
key. Both can be rotated while the application runs. Values are encrypted with XAES-256-GCM. It
works with every MongoDB edition, Community included, and needs no native library.

**Status:** under development, not released yet.

## Modules

| Module | Contents |
|---|---|
| `openfle-core` | XAES-256-GCM, the value format and key handling. Depends on the JDK only. |
| `openfle-spring-data-mongodb` | Annotation, converters, key store, migration and key rotation for Spring Data MongoDB |
| `openfle-spring-boot-starter` | Auto-configuration for Spring Boot |

## Requirements

Java 17 or newer, Spring Boot 4.0 or newer, Spring Data MongoDB 5.

## Building

```sh
./gradlew build
```

`./gradlew slowTest` runs the long-running tests. `-PbootVersion=<version>` builds against another
Spring Boot version, `-PtestJava=<version>` runs the tests on another JVM.

## License

[MIT](LICENSE)
