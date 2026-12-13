# Changelog

All notable changes to this project are documented in this file. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.1.0] - 2026-12-13

Adds OpenBao Transit as a key service. Value format 1 and the documents in `openfle_keys` are
unchanged.

### Added

- A documentation site at https://ahmadre.github.io/openfle/, built from the pages in this
  repository.
- `openfle-openbao`: wraps data keys with OpenBao Transit. Signs in with a token file, AppRole or
  Kubernetes, reads secrets from files, and accepts plain http only on localhost.
- Starter: `openfle.openbao.*` settings, a check at startup that the key can be used, and the
  health component `openfleKms`. Together with `openfle.master-keys`, data keys move to OpenBao at
  startup, and back with `openfle.active-master-key`.
- `CompositeKeyEncryptor` combines several key encryptors, for moving from one to another.
- `KeyEncryptor.isCurrent`: `rewrapAll` also wraps again the data keys under an older version of
  the active master key, for example after a Transit key rotation.
- `openfle.revoked-data-keys` and a `DataKeys` constructor with revoked ids: a revoked data key is
  never used to encrypt, is demoted when the key collection names it as active, and values under it
  are not read (`RevokedDataKeyException`).
- Starter: a write guard on the application's `MongoClient` refuses inserts, replacements,
  updates, update pipelines, upserts and bulk writes that would put anything but an OpenFLE value
  or `null` into an encrypted field, also through `@Field` names, map keys and array positions.
  `openfle.write-guard=false` turns it off; `EncryptedFieldWriteGuard` wraps a client of your own.

### Changed

- The migration encrypts plaintext only with `openfle.plaintext-read=accept`. With `reject`, the
  default, it leaves plaintext as it is, counts it as failed and logs the field names. The
  `FieldMigrator` constructor without a `PlaintextRead` argument means `REJECT`.
- In an update, an encrypted field takes only `1` and `true` besides a `String` or `byte[]`, the
  operands `Update.unset` and hand-written `$unset` send. Any other number or boolean throws
  `IllegalArgumentException` before anything is sent.
- `openfle-openbao` accepts only Transit keys of type `aes256-gcm96`, `chacha20-poly1305` or
  `xchacha20-poly1305`.

### Fixed

- Fields of an `@Unwrapped` type are found under their stored name with the prefix, so the startup
  check covers them and the migration encrypts and re-encrypts them.
- `DataKeys` drops expired entries from its caches the next time it asks the store, so an
  unwrapped data key is not kept in memory longer than the cache time.

## [1.0.0] - 2026-12-13

First stable release. Value format 1 and the documents in `openfle_keys` are frozen.

### Added

- `openfle-core`: XAES-256-GCM, value format 1 with test vectors, master and data keys with a key
  cache, `FieldEncryptor` with values bound to their field name, `LegacyValueReader`.
- `openfle-spring-data-mongodb`: `@EncryptedField`, converters for Spring Data MongoDB, key store in
  `openfle_keys`, startup checks, migration of plaintext and old formats, master and data key
  rotation.
- `openfle-spring-boot-starter`: auto-configuration, `openfle.*` settings, health component,
  masking of master key values in the actuator endpoints.
- Documentation and a sample application.
- A logo, and diagrams and animations in the README and the documentation; `docs/images/src`
  rebuilds them.

[Unreleased]: https://github.com/Ahmadre/openfle/compare/v1.1.0...HEAD
[1.1.0]: https://github.com/Ahmadre/openfle/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/Ahmadre/openfle/releases/tag/v1.0.0
