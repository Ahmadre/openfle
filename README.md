# OpenFLE for Spring Data MongoDB

OpenFLE (Open Field Level Encryption) encrypts single fields of your documents before Spring Data
MongoDB writes them and decrypts them when it reads. You mark a field with an annotation; the rest
of your code stays as it is.

It uses two key levels. A master key, which never goes into the database, wraps data keys, which
are stored in the database. Both can be rotated while the application runs. Values are encrypted
with XAES-256-GCM and bound to their field name. OpenFLE works with every MongoDB edition,
Community included, and needs no native library.

**Status:** under development, not released yet.

## Known limits

Read these before you rely on OpenFLE:

1. **A value is not bound to its document.** Someone who can write to the database can copy the
   encrypted value of a field from document A into the same field of document B, or put back an
   older value of that field. Binding to `_id` does not work, because the id is often not known yet
   when a document is inserted, and `Update.set` has no entity to take it from. MongoDB's
   client-side field level encryption does not bind either.
2. Whether a field is set, and roughly how long its value is, stays visible.
3. Encrypted fields cannot be queried.
4. Only the blocking stack is supported, not `ReactiveMongoTemplate`.
5. Paths where Spring Data calls no converter are not covered: aggregation pipelines, `@Query`
   with a string, direct driver calls and raw `Document` objects. Use the `FieldEncryptor` bean
   there.
6. OpenFLE finds encrypted fields by starting at the `@Document` types and following the
   declared types of their fields. It does not find fields of an entity without `@Document`,
   fields of a subtype that a field does not declare, or fields below the first level of a type
   that contains itself (a tree of nodes, for example). Such fields are still encrypted, but they
   are neither checked at startup nor migrated. `retireDataKey` is not affected: it reads every
   collection before it deletes a key.

[docs/threat-model.md](docs/threat-model.md) says what OpenFLE protects against and what it does
not.

## Getting started

Add the starter. It needs Spring Boot 4 and `spring-boot-starter-data-mongodb`:

```kotlin
implementation("com.ahmadre.openfle:openfle-spring-boot-starter:<version>")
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

## Documentation

- [Getting started](docs/getting-started.md): setup, settings, what the database sees
- [Key management](docs/key-management.md): creating, storing and rotating keys, losing a key
- [Migration](docs/migration.md): adding OpenFLE to an application with existing data
- [Threat model](docs/threat-model.md): what OpenFLE protects against and what it does not
- [Comparison](docs/comparison.md): MongoDB CSFLE and spring-data-mongodb-encrypt
- [Value format 1](docs/format-1.md): the bytes of an encrypted value, with test vectors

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
Spring Boot version, `-PtestJava=<version>` runs the tests on another JVM. The integration tests
start MongoDB with Testcontainers and need Docker.

## Security

Please report security problems privately, as [SECURITY.md](SECURITY.md) describes.

## License

[MIT](LICENSE)
