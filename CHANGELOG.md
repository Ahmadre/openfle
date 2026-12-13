# Changelog

All notable changes to this project are documented in this file. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- A documentation site at https://ahmadre.github.io/openfle/, built from the pages in this
  repository.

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

[Unreleased]: https://github.com/Ahmadre/openfle/compare/v1.0.0...HEAD
[1.0.0]: https://github.com/Ahmadre/openfle/releases/tag/v1.0.0
