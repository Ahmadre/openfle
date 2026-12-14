# Migration

This guide adds OpenFLE to an application whose database already holds the fields in plaintext, or
encrypted by some earlier scheme of your own.

## What the migration does

`FieldMigrator` knows every annotated field and works on the raw documents. One run does four
things:

1. encrypts plaintext values,
2. converts values that a `LegacyValueReader` can read into the OpenFLE format,
3. encrypts values under a data key that is no longer active again with the active one,
4. converts values between random and queryable form, as `openfle_fields` names it for the field
   ([queryable fields](queryable-encryption.md#the-register-of-field-modes)), and confirms a field
   that becomes queryable once no value is left in the other form.

For each collection it reads the documents in batches, ordered by `_id`, and only the top-level
fields that contain encrypted fields. It changes the value in memory, through lists and maps where
needed, and writes it back with a filter on `_id` and on the value it read. If someone wrote the
document in between, the filter does not match; the value counts as skipped and is picked up by
the next run. While the data key of queryable fields is being replaced, their values count as
skipped too, until the time `beginQueryableRekey` returned
([replacing the data key](queryable-encryption.md#replacing-the-data-key-of-queryable-fields)).

The filter contains the old value. For a value still in plaintext, the server's slow query log or
profiler can record it; check their settings before the first run.

A run only touches values that are not in their final state yet, so it can be repeated as often as
you like and resumed after it was stopped. Several instances can run it at the same time. A value
that cannot be read (wrong key, damaged) is left as it is and counted as failed. The migration never
overwrites anything it could not decrypt first.

Every run returns a `MigrationReport` with counts per field (encrypted, converted, re-encrypted,
skipped, failed) and writes them to the log. The log contains field names and counts only. A value
that a unique index refuses after conversion counts as failed; the log names the field and the
document id, not the value. Values in the wrong form in a field that was already confirmed count as
`stray`, with a warning: an instance wrote them that does not follow `openfle_fields`.

With the starter the migration runs at every startup (`openfle.migrate-on-startup`, on by
default). The `FieldMigrator` bean can also be called directly.

## Rolling out to an application with data

The order matters, because old instances still write plaintext while new ones roll out.

<p align="center">
  <picture>
    <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="images/migration-dark.png">
    <source media="(prefers-reduced-motion: reduce)" srcset="images/migration-light.png">
    <img src="images/migration.gif" alt="Animation: old instances store customer.email in plaintext. Step 1: new instances run with plaintext-read=accept and encrypt every value they save. Step 2: once the old instances are gone, the migration encrypts the remaining values and reports 5 encrypted, 0 skipped and 0 failed. Step 3: with plaintext-read=reject, a plaintext value written directly into the database fails on reading." width="800">
  </picture>
</p>

1. Roll out with `plaintext-read=accept`. New instances read the plaintext that old ones still
   write, and encrypt every value they save. The sample application keeps this setting in its
   `migration` profile:

   ```properties
   openfle.plaintext-read=accept
   ```

2. Let the migration run until its report counts no plaintext and no failures. With the
   starter that happens at startup; restart an instance or call `FieldMigrator.run()` once all old
   instances are gone. The migration encrypts plaintext only while `plaintext-read=accept` is in
   effect. With `reject` it leaves plaintext as it is, counts it as failed and logs a warning that
   names the fields, without their values.

3. Switch back to the default, `reject`. From now on a plaintext value in an encrypted field
   is an error, so nobody can slip in a value of their choice by writing plaintext into the
   database.

Before step 1, check your `$jsonSchema` validation: an encrypted field holds `binData`, not a
string.

## Making a field queryable, and back

A field that already holds values becomes queryable in four steps:

1. Run every instance on OpenFLE 1.2.0 or later. Versions 1.0 and 1.1 keep writing random values
   and cannot read queryable ones; the library cannot enforce this step. Such an instance shows up
   by failing with `Unknown algorithm code 2` on reading, and its values count as `stray`.
2. Roll out `queryable = true`. The first new instance records the change in `openfle_fields`, and
   all others follow within `openfle.key-cache-ttl`.
3. After the wait (ten minutes with the defaults) a migration run converts the remaining values and
   confirms the field; searches are refused until then. The starter schedules this run
   (`openfle.complete-mode-changes`, on by default).
4. Create a unique index only after that.

The way back takes three steps: remove `queryable = true` and the searches and roll that out, call
`FieldModeSwitch.beginSwitchToRandom(field, keyScope)`, and after the wait
`finishSwitchToRandom(field, keyScope)`, which converts the values back.
[Queryable fields](queryable-encryption.md#making-an-existing-field-queryable) has the details.

## Values encrypted by an earlier scheme

A `LegacyValueReader` bean teaches OpenFLE to read your old format. Reads go through it, and the
migration converts what it reads into the OpenFLE format. This one, from the tests, reads values
that are stored as `legacy:` followed by the reversed text:

```java
        @Bean
        LegacyValueReader reversingLegacyReader() {
            return new LegacyValueReader() {
                @Override
                public boolean supports(Object stored, FieldContext context) {
                    return stored instanceof String text && text.startsWith("legacy:");
                }

                @Override
                public Object read(Object stored, FieldContext context) {
                    return new StringBuilder(((String) stored).substring("legacy:".length())).reverse().toString();
                }
            };
        }
```

`supports` decides by looking at the stored value, and `context` tells which field it comes from.
`read` returns the plaintext as a `String` or `byte[]`. If it cannot decrypt, it throws a
`FieldEncryptionException`; the migration then counts the value as failed and leaves it alone.
Never put the plaintext or a key into the message.

The starter collects every `LegacyValueReader` bean. Once the report counts nothing left to
convert, you can remove the reader together with your old encryption code.
