# Key management

OpenFLE has two key levels.

- Master keys live outside the database: in an environment variable, a secret store or a key
  management service. A master key never encrypts field values. It only wraps data keys.
- Data keys encrypt the field values. There is one active data key per key scope. Data keys
  are stored in the collection `openfle_keys`, each one wrapped under a master key.

The id of a data key is part of every value it encrypts. The id of the master key is stored with
every data key it wraps. Several master keys can be configured at the same time; exactly one is
active and wraps new data keys.

<p align="center">
  <picture>
    <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="images/key-levels-dark.png">
    <source media="(prefers-reduced-motion: reduce)" srcset="images/key-levels-light.png">
    <img src="images/key-levels.gif" alt="Diagram: a master key outside the database wraps two data keys in openfle_keys, one for the key scope default and one for payments. Each data key encrypts one field of a customers document. Every value names its data key, and every data key names the master key that wrapped it." width="800">
  </picture>
</p>

## 1. Create and store a master key

A master key is 32 random bytes in standard Base64:

```sh
openssl rand -base64 32
```

Give it an id you will recognise later, such as the month it was made (`2026-12`). The id is
stored in the database, the key is not.

Hand the key to the application as an environment variable or through your platform's secret
mechanism, and refer to it from the configuration:

```properties
openfle.master-keys[0].id=2026-12
openfle.master-keys[0].value=${OPENFLE_MASTER_KEY}
```

Rules:

- Never commit a key, and never put it in the database or next to the database backups.
- Keep a copy in a second place that does not depend on the application or the database, for
  example a password manager or an offline vault with restricted access. Without the master key
  every encrypted value is lost (section 4).
- A database backup can only be read with the master keys its data keys were wrapped under when
  the backup was taken. Keep an old master key for as long as you keep backups that need it.

### A key management service instead of a local key

Instead of `openfle.master-keys`, an application can define its own `KeyEncryptor` bean, for
example one that calls a key management service. The starter then uses it and creates no local
key. A `KeyEncryptor` must wrap data keys only symmetrically with 256-bit keys (such as an AES-256
key inside the service) or with ML-KEM, possibly in a hybrid scheme. RSA-OAEP and ECIES are not
allowed: a wrapped data key recorded today could be unwrapped later with a quantum computer.

## 2. Rotate the master key

The field values do not change. Only the data keys are wrapped again.

<p align="center">
  <picture>
    <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="images/rotate-master-key-dark.png">
    <source media="(prefers-reduced-motion: reduce)" srcset="images/rotate-master-key-light.png">
    <img src="images/rotate-master-key.gif" alt="Animation: the new master key 2027-01 is added next to 2026-12 and made active. At startup each of three data keys in openfle_keys is unwrapped with 2026-12 and wrapped again with 2027-01, and the health detail dataKeysByMasterKey moves from 3 under 2026-12 to 3 under 2027-01. The encrypted values in customers stay unchanged. Then the old master key is removed." width="800">
  </picture>
</p>

Step 1: add the new key next to the old one and make it active, then roll out:

```properties
openfle.master-keys[0].id=2026-12
openfle.master-keys[0].value=${OPENFLE_MASTER_KEY}
openfle.master-keys[1].id=2027-01
openfle.master-keys[1].value=${OPENFLE_NEW_MASTER_KEY}
openfle.active-master-key=2027-01
```

At startup (`openfle.rewrap-on-startup`, on by default) every data key that is still wrapped under
another master key is wrapped again under the active one. `KeyRotation.rewrapDataKeys()` does the
same on demand. Each change is bound to the previously stored wrapped key, so several instances
can do this at the same time without getting in each other's way.

Step 2: check the health component `openfle`. `dataKeysByMasterKey` counts the data keys under
each master key. Once `2026-12` no longer appears there, remove the old key:

```properties
openfle.master-keys[0].id=2027-01
openfle.master-keys[0].value=${OPENFLE_NEW_MASTER_KEY}
```

If a data key still needs a master key that is gone, the application does not start. The message
names the master key id and the number of data keys, so you can put the key back.

The sample application has both steps as the profiles `rotation` and `rotated`, and its end-to-end
test runs them against MongoDB.

## 3. Rotate a data key

Rotating a data key encrypts the values of its scope again. Do it when a data key may have been
exposed, or on a schedule.

<p align="center">
  <picture>
    <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="images/rotate-data-key-dark.png">
    <source media="(prefers-reduced-motion: reduce)" srcset="images/rotate-data-key-light.png">
    <img src="images/rotate-data-key.gif" alt="Animation: rotateDataKey makes data key A decrypt-only and data key B active, and a new document is written with B. FieldMigrator.run() encrypts the six values under A again with B. retireDataKey finds no value left under A and deletes it." width="800">
  </picture>
</p>

```java
    public UUID replaceDataKey(String scope) {
        UUID old = store.findActive(scope).orElseThrow().id();
        rotation.rotateDataKey(scope);
        migrator.run();
        rotation.retireDataKey(old);
        return old;
    }
```

What each call does:

1. `rotateDataKey(scope)` sets the current key to `DECRYPT_ONLY` and creates a new active key. New
   writes use the new key; the old one still decrypts.
2. `FieldMigrator.run()` encrypts every value that still uses the old key again with the new one.
   It can be stopped and started again at any time.
3. `retireDataKey(id)` counts the values that still use the old key and deletes it only when there
   are none. Otherwise it throws `IllegalStateException` with the count. It reads every collection
   of the database, at any depth, so it also finds values in fields the migration does not know,
   for example a field removed from the model. On a large database this takes a while.

Other instances keep the active key in their cache for up to `openfle.key-cache-ttl` and may write
with the old key during that time. In an application with several instances, wait that long after
step 1, run the migration once more, and retire the key then.

## 4. When a key is lost

If a master key is lost, the data keys wrapped under it cannot be unwrapped, and every value they
encrypt is gone for good. Section 1 explains how to keep a copy.

A deleted data key makes every value of its key scope unreadable for good. The migration
counts such values as failed and leaves them alone; reading one fails with `UnknownDataKeyException`
naming the key id.

This can be used on purpose. Give a kind of data a key scope of its own. To erase it, call
`KeyRotation.rotateDataKey(scope)` and then `DataKeys.delete(id)` with the id of the old key,
without running the migration in between. `DataKeys.delete` refuses an active key but does not
count the values that still use the key; every one of them becomes unreadable. Instances that
still hold the old key in their cache can read for up to `openfle.key-cache-ttl` longer.

If a master key may have leaked, rotate it (section 2). Rotation keeps the data keys, so if the
database may have been copied together with the leaked master key, rotate the data keys as well
(section 3).
