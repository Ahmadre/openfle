# Queryable fields

A field marked `queryable = true` is encrypted so that the same value always gives the same stored
bytes. MongoDB can then find it with an equality query and use an index on it. The application
writes and queries the field as usual, and OpenFLE turns the operand of each query into the stored
form. Equal values stay visible as equal bytes in the database, so read the limits below before
you mark a field. The examples come from [samples/boot-app](../samples/boot-app).

<p align="center">
  <picture>
    <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="images/queryable-dark.png">
    <source media="(prefers-reduced-motion: reduce)" srcset="images/queryable-light.png">
    <img src="images/queryable.gif" alt="Animation: the application saves ann@example.org in the queryable field account.email. OpenFLE derives the nonce from header, field name and value with HMAC-SHA-256 and encrypts with XAES-256-GCM, algorithm 02. MongoDB stores the same bytes for a-1 and a-3, which both hold ann@example.org, and other bytes for a-2 with grace@example.com. findByEmail encrypts the operand the same way, MongoDB finds a-1 and a-3 through the unique index on email, and OpenFLE decrypts them for the application. Equal values are visible as equal bytes." width="800">
  </picture>
</p>

## Choose the field with care

A queryable field shows more to someone who can read the database than a field with random
encryption:

- **Equal values.** Documents with the same value in the field have the same stored bytes. This
  holds across collections when the field name and key scope are the same.
- **Frequencies.** With few distinct values, the distribution can be read off the stored bytes. A
  `$group` over a stored status field with five values, without any key, gave the shares
  60.0 / 25.0 / 10.0 / 4.9 / 0.1 percent, exactly the real ones. With some background knowledge
  the values can then be told apart.
- **Values of one's choice.** Someone who can read the database and also make the application
  store values of their choice in the same field can build a table from value to stored bytes and
  recognise other people's values. This affects every field with a small range of values that
  users set themselves: postcodes, birth dates, status.
- **Query patterns.** The search value appears in queries, in the profiler and in slow query logs.
  It shows which stored value is searched for and how often.

So make a field queryable only if it has many distinct values that are hard to guess, ideally one
per document: e-mail addresses, account numbers, external ids. For a field with unique values the
equality tells nothing. Leave fields such as status, country, postcode or birth date with random
encryption, and filter on them after a query on another field. MongoDB gives the same advice for
its deterministic encryption.

The construction (below) is built from standard parts and has had no external review.

## Mark the field

```java
@Document("accounts")
public record Account(@Id String id, @EncryptedField(value = "account.email", queryable = true) String email,
        String plan) {
```

Then create an index on the field ([below](#indexes-and-paging)). A new field can be searched right
after the application has started; an existing field needs a short wait, described in
[Making an existing field queryable](#making-an-existing-field-queryable).

## What works

| Query | Result |
|---|---|
| `$eq`, `$ne`, `$in`, `$nin`, also inside `$not`, `$or`, `$and`, `$elemMatch`, in embedded documents and lists | the operand becomes the stored value |
| `null` as operand or inside `$in` | stays `null` |
| `$exists`, `$type` | passed on unchanged |
| repository methods such as `findByEmail`, `findByEmailIn`, `existsByEmail`, `countByEmail`, `deleteByEmail` | work |
| `Page`, `Slice` and `Window` with `ScrollPosition.keyset()` | work; sort by a field that is not encrypted |
| unique index, also partial | works |
| `$lookup` between two fields with the same field name and key scope | works |

Refused with `EncryptedFieldNotQueryableException`, before anything is sent: `$gt`, `$gte`, `$lt`,
`$lte`, `$regex`, `$all`, `$size`, `$mod` and every other operator, and regular expressions as a
value (`StartingWith`, `IgnoreCase`, `Like`). An operand of the wrong Java type fails with
`IllegalArgumentException`. A query on an encrypted field without `queryable = true` is refused as
before.

Sorting by a queryable field does not fail, because Spring Data passes sort keys on without
converting them. The order is stable but follows the stored bytes, not the plaintext.

Some ways of writing do not pass Spring Data's converter: aggregation updates, `@Query` strings,
updates through map keys, and methods that take a collection name. Plaintext written that way is
refused when it is read and is found by no search.

Conditions on a queryable field below a map (`byKind.mobile.phone`) or below a nested list, a
document or list given as such (`where("byKind").is(new Document(...))`) and queries that name only
a collection are not converted by Spring Data. The write guard refuses such queries; without the
guard the operand would be sent as it is.

## Indexes and paging

OpenFLE creates no indexes on your fields. Without an index every search reads the whole
collection. The sample creates its index at startup:

```java
    @Override
    public void run(ApplicationArguments args) {
        template.indexOps(Account.class).createIndex(new Index().on("email", Sort.Direction.ASC).unique()
                .partial(PartialIndexFilter.of(Criteria.where("email").exists(true))));
    }
```

Rules that follow from the query plans:

- Put equality fields first in a compound index, then the field you sort by. A queryable field is
  always an equality field.
- Sort by a field that is not encrypted, such as `_id` or a timestamp.
- Page through large results with a keyset (`Window` and `ScrollPosition.keyset()`), not with an
  offset. `skip` reads every index entry it skips.
- `Page` counts all matches for every page. For large results use `Window`, which does not count.
- `$in` with a sort: up to about 200 values MongoDB merges the sorted index ranges, above that it
  sorts in memory. The limit is not guaranteed.
- A unique index on an optional field should be partial, with `$exists: true`.

A keyset query and the loop over its pages, from the sample:

```java
    Window<Account> findTop20ByEmailInOrderByIdAsc(Collection<String> emails, ScrollPosition position);
```

```java
            Window<Account> page = accounts.findTop20ByEmailInOrderByIdAsc(emails, ScrollPosition.keyset());
            while (!page.isEmpty()) {
                page.forEach(account -> found.add(account.id()));
                if (!page.hasNext()) {
                    break;
                }
                page = accounts.findTop20ByEmailInOrderByIdAsc(emails, page.positionAt(page.size() - 1));
            }
```

Measured on MongoDB 8.0.4 with 5,000,000 documents of 485 bytes on average, 2 CPU cores and a
WiredTiger cache of 2 GB:

| Query | Plan | Keys read | Documents read | Median |
|---|---|---|---|---|
| e-mail = value, unique index | `EXPRESS_IXSCAN` | 1 | 1 | 0.91 ms |
| the same without an index | `COLLSCAN` | 0 | 5,000,000 | 1,525 ms |
| e-mail `$in` 100 values | `IXSCAN` | 200 | 100 | 1.51 ms |
| status = value, sorted by `_id`, first 50 | `IXSCAN(status, _id)` | 50 | 50 | 0.69 ms |
| keyset page in the middle, 50 | `IXSCAN(status, _id)` | 50 | 50 | 0.73 ms |
| offset page, `skip 1,000,000`, 50 | `SKIP ← IXSCAN` | 1,000,050 | 50 | 226.94 ms |
| status `$in` 2 values, sorted by `_id`, 50 | `SORT_MERGE` | 51 | 50 | 0.65 ms |
| owner `$in` 150 values, sorted by `_id`, 50 | `SORT_MERGE` | 199 | 50 | 1.50 ms |
| owner `$in` 250 values, sorted by `_id`, 50 | `SORT` in memory | 12,749 | 50 | 7.44 ms |
| count of 3,000,000 matches | `COUNT_SCAN` | 3,000,001 | 0 | 298.8 ms |

A keyset run over 1,250,000 documents took 1,250 pages of 1,000, without gaps and in order, at
1.57 ms per page. The tests `QueryablePagingIntegrationTest` and `QueryableScaleSlowTest` check the
plans and counts (not the times) with every build.

### Size

A stored value is 61 bytes longer than its plaintext, as with random encryption. An index entry
holds the whole stored value: 372 MB for 5,000,000 e-mail addresses of 18 characters, about 78
bytes per entry. The `_id` index of the same collection had 67 MB. Make short values queryable:
ids, addresses, numbers. Long texts make the index as large as the data.

### Normalize values

The search compares bytes, so `Ann@Example.org` and `ann@example.org` are different values, and
so are the two Unicode forms of `é` (one code point, or `e` with a combining accent). Normalize
before storing and before searching: case, surrounding spaces and, for text from users, the Unicode
form (`java.text.Normalizer` with `Form.NFC`). If the original spelling matters, keep it in a
second field that is not queryable. The sample handles case and spaces:

```java
    public static String normalize(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }
```

## The register of field modes

Every instance of an application has to write a field in the same form, or a search would miss the
values written in the other form. The collection `openfle_fields` holds one document per encrypted
field (field name and key scope), also for fields that were never queryable. **Each instance
writes a field in the mode the register names, not in the mode of its own annotation.** It reads
the entry at most once per `openfle.key-cache-ttl`.

| Phase | Writing | Searching |
|---|---|---|
| `RANDOM` | random (algorithm `0x01`) | refused |
| `TO_QUERYABLE` | queryable (`0x02`) as soon as the instance sees the phase | refused |
| `QUERYABLE` | queryable | allowed once this application's places of the field are confirmed under the active data key |
| `TO_RANDOM` | still queryable | refused as soon as the instance sees the phase |

A search that could miss a value fails with `QueryableFieldNotReadyException` instead.

An instance whose annotation differs from the register follows the register and reads both forms.
It logs a warning at startup with class, property and phase, and the health details show
`configuredDiffers: true` for the field. Its own migration converts nothing back.

The health details of the `openfle` indicator show for each field its `phase`, whether it is
`searchable` now and whether the annotation differs (`configuredDiffers`), and for each key scope
whether its data key is being replaced (`keyChange`). They hold no keys and no values. The startup
log line names each field with its phase.

Several applications with the same field name and key scope share one entry and so one mode. Each
searches only once its own places (`<collection>:<path>`) are confirmed.

A field gets an entry the first time an instance starts with it. A new field that is queryable
from the start is confirmed by the migration at startup and can be searched at once.

Every entry carries a `seal` made with a data key of the scope `openfle/register`, which the master
key wraps like every other data key. An entry whose seal does not match was changed outside
OpenFLE: the instance ignores it, logs an error each time it reads it, writes the field in its
configured mode and does not search it; the health details show `phase: ALTERED`. Find out who
changed it. To start the field again from its configuration, delete the entry; the next instance
registers it again. Do not delete the data keys of `openfle/register`, or every entry counts as
changed.

Entries written by OpenFLE 1.2 have no seal. An instance of a later version seals such an entry as
it is the first time it reads it, unless the entry names searchable values for a field the
instance is configured to write with random values: that is what a changed entry would say, so it
is ignored as above. Update every instance before you change the mode of a field or store it in a
new place (collection or path): an older instance changes entries without renewing their seal, and
the newer ones then ignore them until the entry is deleted.

The seal protects a field that no instance is configured to make queryable. Once one instance is
configured with `queryable = true` for a field name and key scope, it announces the searchable form
at startup and every instance follows, as described above; that holds with or without a seal.

## Making an existing field queryable

1. Run every instance on OpenFLE 1.2.0 or later. Versions 1.0 and 1.1 do not know the register,
   keep writing random values and cannot read queryable ones (they fail with
   `Unknown algorithm code 2`). The library cannot enforce this step.
2. Roll out `queryable = true`, also one instance at a time. The first new instance announces the
   change. All others follow within `openfle.key-cache-ttl`, whatever their annotation says.
   Searches in the code may already be there; they fail with `QueryableFieldNotReadyException`
   until step 3 is done.
3. After the wait (`key-cache-ttl` plus the same again, at least 60 seconds; ten minutes with the
   defaults) a migration run converts the remaining values and confirms the field. The starter
   schedules this run by itself (`openfle.complete-mode-changes`, default `true`). Without the
   starter, or with `openfle.migrate-on-startup=false`, call `FieldMigrator.run()` after the time
   `FieldModes.settledAt` returns.
4. Create a unique index only after that. Before, all values differ, and the migration would fail
   on every real duplicate.

A run that finds values a unique index refuses counts them as `failed` and does not confirm the
field. The log names the field and the document, never the value. A run that finds values in the
wrong form in a field that was already confirmed counts them as `stray` and logs a warning: they
come from an instance that does not follow the register, such as one still on 1.1.

A field that was stored in plaintext before, without `@EncryptedField`, is a different case. No
instance of the version without the annotation may run beside the new one, not even for a moment:
it does not know the register, writes plaintext and does not find the values already encrypted.
Replace all instances at once, or stop the old ones before the first new one starts.

## Turning a field back to random values

1. Remove `queryable = true` and every search on the field from the code and roll that out. The
   instances keep writing queryable values and report the difference.
2. Call `FieldModeSwitch.beginSwitchToRandom(field, keyScope)`.
3. After the wait, call `finishSwitchToRandom(field, keyScope)`. The migration converts the values
   back.

An instance that starts later and still knows the field with `queryable = true` announces the
change again. No match is lost, but every value is converted once more.

## Replacing the data key of queryable fields

Under a new data key every stored value and every search value is different. While values lie
under two keys a search cannot find them all, and a unique index does not see duplicates across
the two keys. So while the key changes, the queryable fields of the key scope can be read but not
written or searched. The library enforces this on every instance.

```java
    public Instant beginReplacingQueryableKey(String scope) {
        return rotation.beginQueryableRekey(scope);
    }
```

```java
    public MigrationReport finishReplacingQueryableKey(String scope) {
        return rotation.finishQueryableRekey(scope);
    }
```

The timeline with the default cache time of five minutes:

| Time | What happens |
|---|---|
| 0:00 | `beginQueryableRekey("default")` creates the new key and returns the earliest time to finish, 10:00. The calling instance refuses writes and searches at once. |
| 0:00 to 5:00 | Instances that have not seen the new key yet keep writing and searching with the old key. That is complete, as no value lies under the new key yet. |
| by 5:00 | Every instance has seen the new key and refuses writes (`KeyChangeInProgressException`) and searches (`QueryableFieldNotReadyException`). Reading works. |
| after 10:00 | `finishQueryableRekey("default")` moves every value to the new key, confirms the fields and deletes the old key. Before 10:00 it fails with `IllegalStateException`. |
| by 15:00 | Every instance writes and searches again. |

A migration run in between, such as the one at the start of an instance, leaves the values of
these fields under the old key and counts them as `skipped` until the time `beginQueryableRekey`
returned. `finishQueryableRekey` moves them.

The old key is deleted only after a run without failed or skipped values, and only once no value
in any collection of the database uses it. If another application keeps values under the old key,
the key stays, a warning names the number of values, and that application calls
`finishQueryableRekey` as well. Re-encrypting keeps equal values equal and different values
different, so a unique index stays valid during the migration.

`rotateDataKey` refuses the key scope of queryable fields (`default/det`) and points to
`beginQueryableRekey`. Rotating `default` does not touch queryable fields. Rotating the master key
(`rewrapDataKeys`) wraps every data key again, queryable ones included; stored values and search
values stay the same.

Requirements: every instance uses the same or a smaller `openfle.key-cache-ttl` than the one that
runs the change, and the clocks of the instances that call `begin` and `finish` are in sync. A
process that is paused for longer than the wait in the middle of a write can still write one value
under the old key afterwards; that value cannot be read once the old key is deleted. Stop the
instances for the change if that must not happen.

## How it works

Queryable fields use algorithm `0x02` of [value format 1](format-1.md#algorithm-0x02): XAES-256-GCM
with a nonce derived from the field name, the header and the plaintext instead of a random one.
Their data keys are separate from those of random fields: the key scope of the annotation plus
`/det`, for example `default/det`. Reading is the same for both algorithms, and every field reads
both, whatever its annotation says.

## Sources

- XAES-256-GCM: [specification](https://c2sp.org/XAES-256-GCM)
- Rogaway and Shrimpton, Deterministic Authenticated-Encryption:
  [paper](https://www.cs.ucdavis.edu/~rogaway/papers/keywrap.pdf), and
  [RFC 5297](https://www.rfc-editor.org/rfc/rfc5297) (AES-SIV)
- Naveed, Kamara and Wright, Inference Attacks on Property-Preserving Encrypted Databases (CCS
  2015): [publication](https://www.microsoft.com/en-us/research/publication/inference-attacks-property-preserving-encrypted-databases/)
- MongoDB: [CSFLE encryption algorithms](https://www.mongodb.com/docs/manual/core/csfle/fundamentals/encryption-algorithms/),
  [equality, sort, range guideline](https://www.mongodb.com/docs/v8.0/tutorial/equality-sort-range-guideline/),
  [`cursor.skip()`](https://www.mongodb.com/docs/manual/reference/method/cursor.skip/),
  [sort order of BSON types](https://www.mongodb.com/docs/manual/reference/bson-type-comparison-order/),
  [multikey indexes](https://www.mongodb.com/docs/manual/core/index-multikey/)
