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
  data, so the value only decrypts in a field with the same name.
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
- Writes the write guard does not see: `runCommand`, aggregations with `$out` or `$merge`,
  client-level bulk writes, clients other than the application's `MongoClient`, and every write
  with `openfle.write-guard=false`. Values written there stay in plaintext unless the application
  encrypts them with the `FieldEncryptor` bean.
- Fields OpenFLE does not find: fields of an entity without `@Document`, fields of a subtype that
  a field does not declare, and fields below the first level of a type that contains itself. They
  are encrypted when Spring Data writes them, but not checked at startup, not migrated and not
  covered by the write guard.
- Plaintext from before the migration. Backups, the oplog and the database's logs keep the values
  that were stored in plaintext. The migration filters each update on the value it read, so the
  server's slow query log or profiler can record that plaintext once more.

## Other limits

- Encrypted fields cannot be queried; only `$exists`, `$type` and queries on `null` work.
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
