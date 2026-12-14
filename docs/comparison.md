# Comparison

Two other ways to encrypt fields with Spring Data MongoDB are MongoDB's own client-side field level
encryption (CSFLE) and the library spring-data-mongodb-encrypt. The table compares them, as their
documentation described them on 2026-12-13, with OpenFLE 1.2.0.

| | MongoDB CSFLE | spring-data-mongodb-encrypt 2.9.2 | OpenFLE 1.2.0 |
|---|---|---|---|
| Automatic encryption | Enterprise and Atlas only; Community decrypts only | annotation `@Encrypted` | annotation `@EncryptedField` |
| MongoDB Community | explicit encryption only, in Spring Data through `@ExplicitEncrypted` | yes | yes |
| Algorithm | AES-256-CBC with HMAC-SHA-512 | AES-256-CBC with PKCS5 padding, no authentication | XAES-256-GCM, authenticated |
| Value bound to its field | not described in the documentation | no | yes |
| Key levels | master key in a KMS, data keys in `__keyVault` | one, versioned keys in the configuration | master keys, data keys in their own collection |
| Master key rotation | `rewrapManyDataKey` | new key version; existing values keep the old one | data keys wrapped again, automatically at startup |
| Data key rotation | not described in the documentation | no | yes, with re-encryption of the values |
| Migration from plaintext | no | no | yes |
| Queries on encrypted fields | equality (deterministic); more in Enterprise | no | equality (deterministic, `queryable = true`) |
| Native dependency | `libmongocrypt` | no | no |
| License | driver Apache-2.0, automatic encryption commercial | Apache-2.0 | MIT |

## When OpenFLE is not the right choice

Use MongoDB's Queryable Encryption if you need range or prefix queries on encrypted fields, or
equality queries that do not show which documents share a value. From 1.2.0 OpenFLE offers
equality queries with deterministic encryption, like CSFLE, with the same limits
([queryable fields](queryable-encryption.md)). For key management services, OpenFLE has a module for OpenBao Transit since 1.1.0 and an
interface for any other service; CSFLE connects to more services out of the box.

## Sources

- MongoDB CSFLE: [overview](https://www.mongodb.com/docs/manual/core/csfle/),
  [automatic encryption](https://www.mongodb.com/docs/manual/core/csfle/fundamentals/automatic-encryption/),
  [algorithms](https://www.mongodb.com/docs/manual/core/csfle/fundamentals/encryption-algorithms/),
  [keys and key vaults](https://www.mongodb.com/docs/manual/core/csfle/fundamentals/keys-key-vaults/),
  [managing keys](https://www.mongodb.com/docs/manual/core/csfle/fundamentals/manage-keys/)
- Spring Data MongoDB: [encryption](https://docs.spring.io/spring-data/mongodb/reference/mongodb/mongo-encryption.html)
- spring-data-mongodb-encrypt: [README](https://github.com/agoston/spring-data-mongodb-encrypt)
- XAES-256-GCM: [specification](https://c2sp.org/XAES-256-GCM)
