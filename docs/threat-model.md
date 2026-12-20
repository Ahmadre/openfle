# Threat model

OpenFLE encrypts field values inside the application, before they reach MongoDB. Someone who sees
only the database sees ciphertext; someone who controls the application sees everything.

<p align="center">
  <picture>
    <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="images/database-view-dark.png">
    <source media="(prefers-reduced-motion: reduce)" srcset="images/database-view-light.png">
    <img src="images/database-view.gif" alt="Animation: the same customer document in mongosh. Without OpenFLE, email and iban are readable. With OpenFLE they are stored as Binary.createFromBase64(..., 128), while _id, name and createdAt stay readable. What stays visible is whether a field is set and roughly how long its value is." width="800">
  </picture>
</p>

## What OpenFLE protects against

- Reading the database without the application's keys: database administrators, and anyone who
  gets a backup, a copy of a replica, a disk, or the database's own logs and diagnostic dumps.
- Changing an encrypted value unnoticed. Every value carries an authentication tag; a changed
  byte makes reading fail.
- Copying an encrypted value into another field. The field name is part of the authenticated
  data, and a value decrypts only with a data key of the field's key scope, so it only decrypts in
  a field with the same name and key scope.
- Writing a plaintext value of one's choice into an encrypted field, as long as
  `openfle.plaintext-read=reject` (the default) is in effect. Reading fails on such a value, and
  the migration at startup leaves it as it is.
- Recording data today and decrypting it later with a quantum computer. OpenFLE uses only
  symmetric algorithms with 256-bit keys (section below).

## What OpenFLE does not protect against

- An attacker on the application server. Master keys, data keys and plaintext are in its
  memory.
- Copying a value into the same field of another document, or putting back an older value of
  the same field. A value is not bound to its document. Binding to `_id` does not work, because
  the id is often not known yet when a document is inserted, and `Update.set` has no entity to take
  it from. MongoDB's client-side field level encryption does not bind either.
- Conclusions from metadata. Whether a field is set, and roughly how long its value is, stays
  visible.
- Deleting values or keys by someone who can write to the database.
- Writes and queries the write guard does not see: `runCommand`, aggregations with `$out` or
  `$merge`, conditions inside `$expr`, `$text`, `$where` and `$jsonSchema`, aggregation
  expressions in projections, aggregation stages after the leading `$match` stages, the pipelines
  of `watch`, the query of `$geoNear`, reads through a view, values that an update pipeline
  computes from other fields, clients other than the application's
  `MongoClient`, and everything with `openfle.write-guard=false`. Bulk writes of the client itself
  (`MongoClient.bulkWrite`) are refused while encrypted fields are known, because their models do
  not show what they write. Values written there stay in plaintext unless the
  application encrypts them with the `FieldEncryptor` bean.
- Fields OpenFLE does not find: fields of an entity without `@Document`, fields of a subtype that
  a field does not declare, and fields below the first level of a type that contains itself. They
  are encrypted when Spring Data writes them, but not checked at startup, not migrated and not
  covered by the write guard. The same holds for documents that the application stores in a
  collection other than the one of their `@Document` type (`insert(entity, "other")`).
- Plaintext from before the migration. Backups, the oplog and the database's logs keep the values
  that were stored in plaintext. The migration filters each update on the value it read, so the
  server's slow query log or profiler can record that plaintext once more.

## Queryable fields

A field marked `queryable = true` (see [Queryable fields](queryable-encryption.md)) is encrypted so
that equal values give equal bytes. Someone who can read the database learns more about it than
about a field with random values:

- Which documents have the same value in the field, also across collections when field name and
  key scope are the same.
- The distribution of the values, if there are few distinct ones. With some background knowledge
  the values can then be told apart.
- Other people's values, if that person can also make the application store values of their
  choice in the same field: storing a candidate value and comparing the bytes tells whether
  someone else has it. This affects every field with a small range of values that users set
  themselves, such as postcodes, birth dates or a status.
- Which value is searched for and how often. The search value is part of the query, so it appears
  in the profiler and in slow query logs.

Unchanged from random encryption: the length of a value stays visible, a value can be copied into
the same field of another document, and there is no key commitment. Values cannot be read or
changed without the key.

So make a field queryable only if it has many distinct values that are hard to guess, ideally one
per document. For a field with unique values the equality tells nothing.

The collection `openfle_fields` names each encrypted field with its phase and the places where it
is stored, never values or keys. Each entry carries a seal: an XAES-256-GCM tag over field name,
key scope and state, under a data key of the scope `openfle/register`. An entry changed in the
database, or a seal copied from another entry, is ignored and logged as an error each time it is
read; the field is then written in its configured mode and not searched. So nobody without the
master key can switch a field that no instance is configured to make queryable to the searchable
form. A field that one instance is configured to make queryable is written in the searchable form
by every instance sharing its name and key scope, by design. Not covered:
putting back an older sealed entry of the same field, deleting an entry (the field starts again from
its configuration), and the state of the data keys. With these, someone who can write to the
database can make searches on a field be refused or miss values, and a field that was queryable
before can be written in the searchable form again. Reading or changing values is not possible that
way.

The construction of algorithm `0x02` ([value format 1](format-1.md#algorithm-0x02)) is built from
standard parts and has had no external review.

## Other limits

- Only fields marked `queryable = true` can be queried, and only for equality. On other encrypted
  fields only `$exists`, `$type` and queries on `null` work.
- Only the blocking stack is supported, not `ReactiveMongoTemplate`.
- Two fields with the same name and key scope are not protected against each other.
- XAES-256-GCM does not bind a ciphertext to exactly one key ("key commitment"). That does not
  matter here: every value carries the id of its data key, and all keys are random 256-bit values,
  not passwords.

## Algorithms and quantum computers

A quantum computer breaks asymmetric algorithms such as RSA, ECDH, ECDSA and EdDSA. Against
symmetric algorithms it gains at most a square-root speed-up (Grover). OpenFLE uses only symmetric
algorithms with 256-bit keys:

| Part | Algorithm |
|---|---|
| Field values | XAES-256-GCM (AES-256 in GCM mode, with a key derived per value) |
| Key derivation per value | CMAC-AES-256 as in NIST SP 800-108r1 |
| Nonce of queryable values | HMAC-SHA-256 under a key derived with CMAC-AES-256 |
| Wrapping data keys | XAES-256-GCM with a 256-bit master key |
| Randomness | the JDK's `SecureRandom` |

NIST IR 8547 (section 4.1.3) rates AES-256 in its highest security category and finds the
symmetric standards much less exposed to known quantum attacks. The German BSI (TR-02102-1) advises
256-bit keys for long-term protection. So encrypted data copied today gains an attacker nothing
from a future quantum computer, as long as the master key does not travel over a classical
asymmetric channel. Hence:

- There is no 128-bit option, for any key or algorithm.
- A `KeyEncryptor` for a key management service may wrap data keys only symmetrically with 256-bit
  keys, or with ML-KEM, possibly hybrid. RSA-OAEP and ECIES are excluded.
- Connections to MongoDB and to a key management service are protected by TLS, outside OpenFLE.
  Prefer TLS 1.3 with the hybrid key exchange `X25519MLKEM768` where your JDK offers it; Java 17
  and 21 do not.
- Releases on Maven Central are signed with OpenPGP keys that are not quantum-safe. This concerns
  the authenticity of the artifacts at the time of publishing, not the confidentiality of your
  data. OpenFLE will switch once Maven Central accepts quantum-safe signatures.
