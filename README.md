<p align="center">
  <img src="docs/images/logo/openfle-logo-light.png#gh-light-mode-only" alt="OpenFLE" width="380">
  <img src="docs/images/logo/openfle-logo-dark.png#gh-dark-mode-only" alt="OpenFLE" width="380">
</p>

# OpenFLE for Spring Data MongoDB

[![Maven Central](https://img.shields.io/maven-central/v/com.ahmadre.openfle/openfle-spring-boot-starter)](https://central.sonatype.com/namespace/com.ahmadre.openfle)
[![CI](https://github.com/Ahmadre/openfle/actions/workflows/ci.yml/badge.svg)](https://github.com/Ahmadre/openfle/actions/workflows/ci.yml)
[![Documentation](https://img.shields.io/badge/docs-ahmadre.github.io%2Fopenfle-D9A032)](https://ahmadre.github.io/openfle/)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

OpenFLE (Open Field Level Encryption) encrypts single fields of your documents before Spring Data
MongoDB writes them and decrypts them when it reads. You mark a field with an annotation; the rest
of your code stays as it is.

It uses two key levels. A master key, which never goes into the database, wraps data keys, which
are stored in the database. Both can be rotated while the application runs. Values are encrypted
with XAES-256-GCM and bound to their field name. Fields marked `queryable = true` can be found
with equality queries and a unique index ([limits](docs/queryable-encryption.md#choose-the-field-with-care)).
OpenFLE works with every MongoDB edition, Community included, and needs no native library.

<p align="center">
  <picture>
    <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/images/write-and-read-dark.png">
    <source media="(prefers-reduced-motion: reduce)" srcset="docs/images/write-and-read-light.png">
    <img src="docs/images/write-and-read.gif" alt="Animation: inside a Spring Data application, the value of a field marked with @EncryptedField goes to OpenFLE. The data key comes wrapped from the collection openfle_keys and is unwrapped with the master key from configuration. XAES-256-GCM turns the value into 76 bytes of BSON binary subtype 0x80 (header, data key id, nonce, ciphertext, tag), which MongoDB stores. On reading, OpenFLE checks the tag first, then decrypts and hands the plaintext back." width="800">
  </picture>
</p>

**Status:** `1.2.2` on Maven Central. Value format 1 and the key documents in `openfle_keys` are
frozen: later versions keep reading them.

## Known limits

Read these before you rely on OpenFLE:

1. **A value is not bound to its document.** Someone who can write to the database can copy the
   encrypted value of a field from document A into the same field of document B, or put back an
   older value of that field. Binding to `_id` does not work, because the id is often not known yet
   when a document is inserted, and `Update.set` has no entity to take it from. MongoDB's
   client-side field level encryption does not bind either.
2. Whether a field is set, and roughly how long its value is, stays visible.
3. Only fields marked `queryable = true` can be queried, and only for equality. Such a field shows
   which documents share a value, so it suits only fields with many distinct values
   ([queryable fields](docs/queryable-encryption.md#choose-the-field-with-care)).
4. Only the blocking stack is supported, not `ReactiveMongoTemplate`.
5. Spring Data calls no converter in aggregation pipelines, `@Query` with a string, direct
   driver calls and on raw `Document` objects. Encrypt values there with the `FieldEncryptor`
   bean. The starter's write guard refuses an unencrypted value for an encrypted field on these
   paths as long as they go through the application's `MongoClient`, and refuses bulk writes of
   the client itself. It does not see `runCommand`, aggregations with `$out` or `$merge` or other
   clients.
6. OpenFLE finds encrypted fields by starting at the `@Document` types and following the
   declared types of their fields, including `@Unwrapped` types with their prefix. It does not
   find fields of an entity without `@Document`, fields of a subtype that a field does not
   declare, or fields below the first level of a type that contains itself (a tree of nodes, for
   example). Such fields are still encrypted when Spring Data writes them, but they are not
   checked at startup, not migrated and not covered by the write guard. `retireDataKey` is not
   affected: it reads every collection before it deletes a key.

[docs/threat-model.md](docs/threat-model.md) says what OpenFLE protects against and what it does
not.

## Getting started

Add the starter. It needs Spring Boot 4 and `spring-boot-starter-data-mongodb`:

```kotlin
implementation("com.ahmadre.openfle:openfle-spring-boot-starter:1.2.2")
```

or with Maven:

```xml
<dependency>
    <groupId>com.ahmadre.openfle</groupId>
    <artifactId>openfle-spring-boot-starter</artifactId>
    <version>1.2.2</version>
</dependency>
```

Mark the field and give it a name. The name is part of every encrypted value, so keep it when you
rename the Java field:

```java
@Document("customers")
public record Customer(@Id String id, String name, @EncryptedField("customer.email") String email) {
}
```

Configure a master key, standard Base64 of exactly 32 random bytes, for example from
`openssl rand -base64 32`:

```properties
openfle.master-keys[0].id=2026-12
openfle.master-keys[0].value=${OPENFLE_MASTER_KEY}
```

Nothing else is needed. `email` is now stored as an encrypted binary value, and reading a
`Customer` gives back the plain address. The application refuses to start if an annotated field would not be
encrypted, if the master key is missing or malformed, or if a stored data key needs a master key
that is no longer configured.

The code above comes from [samples/boot-app](samples/boot-app), which has an end-to-end test
against MongoDB.

## How it works

A master key outside the database wraps the data keys; the data keys encrypt the field values.

<p align="center">
  <picture>
    <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/images/key-levels-dark.png">
    <source media="(prefers-reduced-motion: reduce)" srcset="docs/images/key-levels-light.png">
    <img src="docs/images/key-levels.gif" alt="Diagram: a master key outside the database wraps two data keys in openfle_keys, one for the key scope default and one for payments. Each data key encrypts one field of a customers document. Every value names its data key, and every data key names the master key that wrapped it." width="800">
  </picture>
</p>

What someone with access to the database sees, without and with OpenFLE:

<p align="center">
  <picture>
    <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/images/database-view-dark.png">
    <source media="(prefers-reduced-motion: reduce)" srcset="docs/images/database-view-light.png">
    <img src="docs/images/database-view.gif" alt="Animation: the same customer document in mongosh. Without OpenFLE, email and iban are readable. With OpenFLE they are stored as Binary.createFromBase64(..., 128), while _id, name and createdAt stay readable. What stays visible is whether a field is set and roughly how long its value is." width="800">
  </picture>
</p>

The documentation below has animations for rotating keys, for the migration and for the bytes of a
stored value.

## Documentation

The documentation site is at **[ahmadre.github.io/openfle](https://ahmadre.github.io/openfle/)**, with
search and the animations in both themes. The same pages are in this repository:

- [Getting started](docs/getting-started.md): setup, settings, what the database sees
- [Key management](docs/key-management.md): creating, storing and rotating keys, losing a key
- [Migration](docs/migration.md): adding OpenFLE to an application with existing data
- [Queryable fields](docs/queryable-encryption.md): equality queries, indexes, paging and what a
  queryable field reveals
- [Threat model](docs/threat-model.md): what OpenFLE protects against and what it does not
- [Comparison](docs/comparison.md): MongoDB CSFLE and spring-data-mongodb-encrypt
- [Value format 1](docs/format-1.md): the bytes of an encrypted value, with test vectors

## Modules

| Module | Contents |
|---|---|
| `openfle-core` | XAES-256-GCM, the value format and key handling. Depends on the JDK only. |
| `openfle-spring-data-mongodb` | Annotation, converters, key store, migration and key rotation for Spring Data MongoDB |
| `openfle-openbao` | Wraps data keys with OpenBao Transit; optional, without Spring (since 1.1.0) |
| `openfle-spring-boot-starter` | Auto-configuration for Spring Boot |

## Requirements

Java 17 or newer, Spring Boot 4.0 or newer, Spring Data MongoDB 5.

## Building

```sh
./gradlew build
```

`./gradlew slowTest` runs the long-running tests. `-PbootVersion=<version>` builds against another
Spring Boot version, `-PtestJava=<version>` runs the tests on another JVM. The integration tests
start MongoDB with Testcontainers and need Docker.

## Security

Please report security problems privately, as [SECURITY.md](SECURITY.md) describes.

## License

[MIT](LICENSE)
