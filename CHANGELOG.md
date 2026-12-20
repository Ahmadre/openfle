# Changelog

All notable changes to this project are documented in this file. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.3.0] - 2026-12-21

### Changed

- A value decrypts only with a data key of the field's key scope or of its queryable scope
  (`<scope>/det`). Before, a value copied into a field with the same name and another key scope
  decrypted there as well. Changing the `key` of an `@EncryptedField` that already holds values
  therefore makes those values unreadable; move them yourself, with `FieldEncryptor` under the
  old and the new field. New: `DataKeys.byId(UUID, Set<String>)`.
- The write guard checks every condition on an encrypted field in a filter, not only those
  reached through a map key: a condition may hold only OpenFLE values or `null`, also in a document
  or list compared as a whole, in a filter set later with `FindIterable.filter` or
  `DistinctIterable.filter`, and in array filters. Spring Data converts the conditions of its
  queries, so they pass; a filter written for the driver, a query that names only a collection or
  a document given as such (`where("byKind").is(new Document(...))`) is refused before it is sent.
  In the filter of an upsert, the elements of `$in` and `$all` must be OpenFLE values or `null`
  as well. The same check covers the conditions of `$pull` and `$pullAll`, the `$elemMatch` of a
  projection, `min` and `max`, the partial filter of an index and the leading `$match` stages of a
  view.
- Copies of a guarded client made with `withWriteConcern`, `withTimeout` and the other `with...`
  methods are guarded as well. A bulk write of the client itself (`MongoClient.bulkWrite`) is
  refused while encrypted fields are known, because its models do not show what they write; use
  Spring Data or the `bulkWrite` of each collection.
- `OpenBaoKeyEncryptor.wrap` checks the type of the Transit key before it sends a data key, as
  `isCurrent` already did, so a key of another type is refused from the first data key on.
- The application stops at startup if a stored name on the way to an encrypted field cannot be
  told apart from a path: a dot in a name stored as one key
  (`@Field(name = "a.b", nameType = KEY)`), a part `*`, or a part starting with `$`.
- The migration matches the document it rewrites with `$expr`, so that a guarded client lets the
  old value through. When a guarded client refuses to write a field back, because a value in it
  stays unencrypted next to a changed one, the migration counts the field as failed and goes on,
  as it does for a duplicate key; before, the exception stopped the run.

- The register of field modes (`openfle_fields`) is sealed. Each entry carries an XAES-256-GCM tag
  over field name, key scope and state, under a data key of the new scope `openfle/register`. An
  entry whose seal does not match is ignored and logged as an error, and the field is written in
  its configured mode; a field configured with random values can no longer be switched to the
  searchable form by changing its entry in the database. Entries from 1.2 are sealed as they are
  when first read, except one that names searchable values for a field configured with random
  values. Update every instance before changing the mode of a field. New: `FieldStateSeal`,
  `AlteredFieldModeException`, `UnsealedFieldModeException`, `FieldModeStore.adopt` and a
  `MongoFieldModeStore` constructor with a seal, which the starter uses. The health details show
  `phase: ALTERED` for an ignored entry.

### Fixed

- Encrypted fields inside nested lists and maps, such as `List<List<Device>>` or
  `Map<String, List<Device>>`, and inside generic types such as `Box<Device>`, are found at
  startup, migrated and covered by the write guard.

## [1.2.2] - 2026-12-17

### Changed

- `openfle-spring-data-mongodb` depends on `org.mongodb:mongodb-driver-sync` 5.17.0 and
  `openfle-openbao` on `tools.jackson.core:jackson-databind` 3.1.10. Both are newer than the
  versions in the Spring Boot BOMs of 4.0, 4.1 and 4.2, so the published POMs name them directly.
  An application that manages these libraries itself, for example through the Spring Boot BOM,
  keeps the versions it sets; it should set at least these.
- The javadoc jars no longer bundle the JDK's web fonts, which made up about 4 MB of each jar.
  Browsers show the pages in their own fonts.

## [1.2.1] - 2026-12-14

### Added

- `FieldEncryptor.mayMoveToActiveKey(FieldContext)` and `FieldMigrator.fieldsHeldByKeyChange()`.

### Fixed

- A migration run while the data key of queryable fields is being replaced leaves their values
  under the old key and counts them as `skipped`, until the time `beginQueryableRekey` returned.
  Before, a run in that time, such as the one at the start of an instance, moved them to the new
  key while other instances could still search with the old one and missed them.
  `finishQueryableRekey` moves them as before. A run decides this once at its start, and the
  migration at startup does not repeat itself for these values.
- The guide to queryable fields says that a field stored in plaintext before cannot be made
  encrypted and queryable while an instance without the annotation still runs.

## [1.2.0] - 2026-12-14

Adds queryable fields: equality queries on encrypted fields. Run every instance on 1.2.0 before
the first field becomes queryable; versions 1.0 and 1.1 cannot read the new values and fail with
`Unknown algorithm code 2`. The library cannot enforce that. The layout of value format 1 and the
documents in `openfle_keys` are unchanged.

To make an existing field queryable: run every instance on 1.2.0, roll out `queryable = true`,
wait until the migration has confirmed the field (ten minutes with the defaults; the starter
schedules the run), and create a unique index only after that. The way back goes through
`FieldModeSwitch.beginSwitchToRandom` and `finishSwitchToRandom`. Applications without queryable
fields get the collection `openfle_fields` with one entry per encrypted field and nothing else
changes.

### Added

- `@EncryptedField(queryable = true)`: the field is encrypted with algorithm `0x02` (XAES-256-GCM
  with a synthetic nonce), so the same value gives the same bytes. `$eq`, `$ne`, `$in` and `$nin`
  work, also in repository methods, with `Page` and `Window`, and with a unique index. Other
  operators throw `EncryptedFieldNotQueryableException`. Test vectors in
  `vectors/queryable-1.json`.
- Queryable fields have their own data keys, in the key scope plus `/det`.
  `KeyRotation.beginQueryableRekey` and `finishQueryableRekey` replace them; `rotateDataKey`
  refuses such a scope.
- The collection `openfle_fields` holds one document per encrypted field name and key scope and
  records whether the field is written in random or queryable form. Every instance writes a field
  in the recorded form, whatever its own annotation says, and searches only after a migration run
  has confirmed the field. `FieldModeStore`, `MongoFieldModeStore`, `FieldModes`,
  `FieldModeReconciler`.
- `FieldModeSwitch` turns a queryable field back to random values.
- Documentation: a page on queryable fields with an animation, and the sample application with a
  queryable e-mail address, a unique index and keyset paging.
- `KeyChangeInProgressException` (writing a queryable field while its data key is replaced) and
  `QueryableFieldNotReadyException` (searching a field that is not confirmed).
- `MigrationReport` counts `stray` values: values in the wrong form in a confirmed field.
- Starter: `openfle.fields-collection` and `openfle.complete-mode-changes`, which schedules the
  confirming migration run. The health component shows each field's phase and whether it can be
  searched, and whether a data key is being replaced. The startup log names each field with its
  phase.
- The startup check refuses a field name and key scope that is queryable in one place and not in
  another.

### Changed

- `FieldContext` has a third component, `queryable`. The constructor with two arguments stays and
  means `false`.
- The `FieldEncryptor` constructor takes `FieldModes`; the constructor with `DataKeys` alone stays.
- The migration converts values between random and queryable form, and counts a value that a
  unique index refuses as failed, naming the field and the document id.
- Key caches expire by monotonic time, so a clock set back does not keep an entry longer.
- `DataKeys.delete` also clears the active key of the scope from the cache.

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

[Unreleased]: https://github.com/Ahmadre/openfle/compare/v1.3.0...HEAD
[1.3.0]: https://github.com/Ahmadre/openfle/compare/v1.2.2...v1.3.0
[1.2.2]: https://github.com/Ahmadre/openfle/compare/v1.2.1...v1.2.2
[1.2.1]: https://github.com/Ahmadre/openfle/compare/v1.2.0...v1.2.1
[1.2.0]: https://github.com/Ahmadre/openfle/compare/v1.1.0...v1.2.0
[1.1.0]: https://github.com/Ahmadre/openfle/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/Ahmadre/openfle/releases/tag/v1.0.0
