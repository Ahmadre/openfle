# Getting started

This guide sets up OpenFLE in a Spring Boot 4 application that uses Spring Data MongoDB. The
examples come from [samples/boot-app](../samples/boot-app) and from the tests.

## Add the starter

```kotlin
implementation("com.ahmadre.openfle:openfle-spring-boot-starter:1.2.2")
```

The starter brings `openfle-core` and `openfle-spring-data-mongodb`. Your application needs
`spring-boot-starter-data-mongodb` as well; OpenFLE sets itself up only when Spring Data MongoDB
is configured.

## Mark fields

```java
@Document("customers")
public record Customer(@Id String id, String name, @EncryptedField("customer.email") String email) {
}
```

`String` and `byte[]` fields can be encrypted, on the document itself and in embedded documents,
also inside lists and maps of embedded documents, nested ones included. Other types fail at startup.

The value of the annotation is the field name. It goes into every encrypted value, and a value
only decrypts under the same name. That is what stops someone from copying an encrypted value
into another field. The name is required: a name taken from the Java field would change on a
rename and make every stored value unreadable. It has 1 to 128 characters from `A–Z a–z 0–9 . _ -`.

Two fields with the same name and key scope are not protected against each other. That is
allowed so that an embedded type can appear in several documents.

### Key scopes

Every field uses the data key of its key scope, `default` unless the annotation names another:

```java
    @EncryptedField(value = "device.token", key = "devices")
    private String token;
```

A scope of its own for one kind of data lets you make that data unreadable for good by deleting
its data key. Scope names follow the same character rule, with at most 64 characters.

### Queryable fields

A field with `queryable = true` can be found with an equality query, because the same value always
gives the same stored bytes. That shows which documents share a value, so use it only for fields
with many distinct values, such as e-mail addresses or account numbers.
[Queryable fields](queryable-encryption.md) explains what works, what it reveals and how to make an
existing field queryable.

### Projections

A projection or DTO that reads an encrypted field carries the same annotation with the same name:

```java
    @EncryptedField("account.secret")
    private String secret;
```

## Configure a master key

```properties
openfle.master-keys[0].id=2026-12
openfle.master-keys[0].value=${OPENFLE_MASTER_KEY}
```

The value is standard Base64 of exactly 32 random bytes. Spaces and line breaks at either end
are ignored, because values read from files often end in a newline. Never commit a real key.
[Key management](key-management.md) explains how to create and store one.

Without annotated fields OpenFLE does nothing and needs no key.

## Settings

| Property | Default | Meaning |
|---|---|---|
| `openfle.master-keys[n].id` | | Id of a master key, stored with every data key it wraps |
| `openfle.master-keys[n].value` | | The master key, standard Base64 of 32 bytes |
| `openfle.active-master-key` | the only key | Id of the master key that wraps data keys. Required with more than one key. |
| `openfle.key-collection` | `openfle_keys` | Collection that holds the wrapped data keys |
| `openfle.key-cache-ttl` | `5m` | How long unwrapped data keys stay in memory |
| `openfle.revoked-data-keys` | empty | Data key ids that are never used to encrypt or read, whatever the key collection says ([key management](key-management.md#when-the-data-key-was-exposed)) |
| `openfle.plaintext-read` | `reject` | `reject` fails on a plaintext value in an encrypted field, `accept` reads it. Use `accept` only while migrating. |
| `openfle.migrate-on-startup` | `true` | Encrypt plaintext (only with `plaintext-read=accept`), convert old formats and re-encrypt values under old data keys at startup |
| `openfle.rewrap-on-startup` | `true` | Wrap data keys again under the active master key at startup |
| `openfle.write-guard` | `true` | Refuse writes through the application's `MongoClient` that would put anything but an OpenFLE value or `null` into an encrypted field |
| `openfle.migration-batch-size` | `200` | Documents per batch read during the migration |
| `openfle.fields-collection` | `openfle_fields` | Collection that records for every encrypted field whether it is written in random or queryable form |
| `openfle.complete-mode-changes` | `true` | Run the migration that confirms a field which is becoming queryable once the wait is over ([queryable fields](queryable-encryption.md#making-an-existing-field-queryable)) |

## What happens at startup

The application stops with a message that names class and property if

- an annotated field has another type than `String` or `byte[]`,
- a field name or key scope breaks the character rule,
- a stored field name on the way to an encrypted field holds a dot that is not a path
  (`@Field(name = "a.b", nameType = KEY)`),
- the same field name and key scope is queryable in one place and not in another,
- Spring Data would not use the OpenFLE converter for an annotated field,
- there are annotated fields but no master key,
- a master key is not Base64, is not exactly 32 bytes long, or two keys share an id,
- the active master key cannot wrap and unwrap a test key,
- a data key in the store is wrapped under a master key that is not configured. The message names
  the master key id and how many data keys need it.

Then OpenFLE records every encrypted field in `openfle_fields` (one small document per field name
and key scope, also for fields that are never queryable), creates the index of the key store, wraps
data keys again if needed, runs the migration and writes one log line with field names and counts.
The log never contains values or keys.

## What the database sees

An encrypted value is a BSON binary with subtype `0x80`. It is 61 bytes longer than the
plaintext. A `$jsonSchema` rule that requires `bsonType: "string"` for such a field has to accept
`binData` instead. [Value format 1](format-1.md) describes the bytes.

<p align="center">
  <picture>
    <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="images/database-view-dark.png">
    <source media="(prefers-reduced-motion: reduce)" srcset="images/database-view-light.png">
    <img src="images/database-view.gif" alt="Animation: the same customer document in mongosh. Without OpenFLE, email and iban are readable. With OpenFLE they are stored as Binary.createFromBase64(..., 128), while _id, name and createdAt stay readable. What stays visible is whether a field is set and roughly how long its value is." width="800">
  </picture>
</p>

## Reading, writing and querying

| What you do | What happens |
|---|---|
| Save an entity | the field is encrypted |
| `Update.set` or `setOnInsert` with a `String` or `byte[]` | the value is encrypted |
| `Update.unset` | works; the `1` Spring Data passes goes through unchanged |
| `Update.set` or `setOnInsert` with any other number or a boolean | `IllegalArgumentException`, nothing is sent |
| Query with `$exists` or `$type` | works, the operand goes through unchanged |
| Query on `null` | works, Spring Data calls no converter for it |
| Query with `$eq`, `$ne`, `$in` or `$nin` on a field with `queryable = true` | works, the operand is encrypted the same way ([queryable fields](queryable-encryption.md)) |
| Any other query on the field | `EncryptedFieldNotQueryableException` naming field and operator |
| Read a value encrypted by OpenFLE | decrypted |
| Read a plaintext value | `PlaintextRejectedException`, or the value with `plaintext-read=accept` |
| Write anything else into an encrypted field, on any path | `UnencryptedWriteException` naming collection and field |

Without `queryable = true` a query on an encrypted field would otherwise never match, because
every encryption of the same plaintext gives a different value. The exception makes that visible.

Spring Data calls no converter in aggregation pipelines, in `@Query` with a string, in direct
driver calls and on raw `Document` objects. Encrypt and decrypt there with the `FieldEncryptor`
bean, using the same field name.

The starter puts the application's `MongoClient` behind a write guard. Before anything goes to
MongoDB, it looks at every insert, replacement, update, update pipeline and bulk write, and at the
filter of an upsert, whose equality conditions MongoDB copies into the new document. It uses the
field names as stored: `@Field` names, the prefixes of `@Unwrapped`, map keys and array positions.
At an encrypted field it lets through an OpenFLE value, `null`, `$unset` and `$pop`. Anything else
ends in `UnencryptedWriteException`, before the write. It also checks the filters of reads, counts,
deletes and updates, the conditions of `$pull` and `$pullAll`, array filters, the `$elemMatch` of
a projection, `min` and `max`, the partial filters of indexes and the leading `$match` stages of
aggregations and views: a condition on an encrypted field may hold only OpenFLE values or `null`,
which is what Spring Data's converter produces. A filter that Spring Data did not convert, for
example one written for the driver or a document given as such, ends in
`EncryptedFieldNotQueryableException` before it is sent. Copies of the client made with
`withWriteConcern`, `withTimeout` and the other `with...` methods are guarded as well; a bulk write
of the client itself (`MongoClient.bulkWrite`) is refused, because its models do not show what
they write. The guard does not see `runCommand`, aggregations with `$out` or `$merge`, conditions
inside `$expr`, `$text`, `$where` and `$jsonSchema`, aggregation expressions in projections, or
reads through a view.
`openfle.write-guard=false` turns it off. For a client of your own, wrap it with
`new EncryptedFieldWriteGuard(locations).guard(client)`.

## Health and actuator

With Spring Boot's health support on the classpath, the health component `openfle` reports the
active master key id, the number of data keys under each master key and the number of data keys
that only decrypt. For each encrypted field it shows the phase in `openfle_fields`, whether the
field can be searched now and whether the annotation differs from the recorded mode; for each key
scope it shows whether its data key is being replaced. `management.health.openfle.enabled=false`
turns it off.

Master key values are not shown by the `configprops` and `env` endpoints, even when these are set
to show values. The same goes for environment variables named `OPENFLE_MASTER_KEY…`. Other names
you use for the key are up to your own actuator settings.

## Without the starter

`openfle-spring-data-mongodb` works without Spring Boot. Register a
`FieldEncryptionConversionsPostProcessor`; it puts the OpenFLE converters in front of those of
every `MongoCustomConversions` bean. If your conversions do not use
`SimplePropertyValueConversions`, the post-processor stops the startup and points to
`OpenFle.chain(factory, existing)` for wiring by hand. Run `StartupValidator` at startup, so that
a field that would not be encrypted stops the application.
