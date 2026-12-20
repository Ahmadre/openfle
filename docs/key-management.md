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

A key management service is the better place for a master key: the key never leaves the service,
access is checked and recorded there, and the application holds only a credential that can be
revoked. OpenFLE has a module for OpenBao Transit (section 5). For another service, define a
`KeyEncryptor` bean; the starter then uses it and creates no local key. A `KeyEncryptor` must wrap
data keys only symmetrically with 256-bit keys (such as an AES-256 key inside the service) or with
ML-KEM, possibly in a hybrid scheme. RSA-OAEP and ECIES are not allowed: a wrapped data key
recorded today could be unwrapped later with a quantum computer.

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

### When the data key was exposed

Two more steps keep an exposed key out of use for good, independent of what the key collection
says about it:

1. Add its id to `openfle.revoked-data-keys`. OpenFLE then never encrypts with it, demotes it if
   the key collection names it as active, and refuses to read values under it
   (`RevokedDataKeyException`). Do this after the migration has moved its values to the new
   key:

   ```properties
   openfle.revoked-data-keys[0]=1b4e28ba-2fa1-41d2-883f-0016d3cca427
   ```

2. Rotate the master key and remove the old one (section 2). With OpenBao: rotate the Transit
   key, run `KeyRotation.rewrapDataKeys()` and raise `min_decryption_version`. A copy of the old
   key document can then no longer be unwrapped at all.

### Data keys of queryable fields

Fields with `queryable = true` have their own data keys, in the scope of the annotation plus
`/det` (for example `default/det`). Rotating `default` does not touch them. `rotateDataKey`
refuses a scope that ends in `/det`, because under a new key every search value changes: while
values lie under two keys, a search would miss some of them and a unique index would not see
duplicates.

Replace such a key in two steps instead, with a wait in between (ten minutes with the default
`openfle.key-cache-ttl`):

1. `KeyRotation.beginQueryableRekey(scope)` creates the new key and returns the earliest time for
   step 2. From then on, and on every instance within `openfle.key-cache-ttl`, the queryable fields
   of the scope can be read but not written (`KeyChangeInProgressException`) or searched
   (`QueryableFieldNotReadyException`).
2. `KeyRotation.finishQueryableRekey(scope)` moves every value to the new key, confirms the fields
   and deletes the old key once no value in the database uses it. Called too early, it throws
   `IllegalStateException` with the time.

[Queryable fields](queryable-encryption.md#replacing-the-data-key-of-queryable-fields) shows the
timeline and the sample application's two methods for it. Rotating the master key wraps the data
keys of queryable fields again like all others; their values and search values stay the same.

### Data keys of the register

The data keys of the scope `openfle/register` seal the entries of the register of field modes
(`openfle_fields`), see [the register](queryable-encryption.md#the-register-of-field-modes). They
encrypt no values. `rotateDataKey("openfle/register")` creates a new key for new seals; the old
key stays `DECRYPT_ONLY` and still checks the entries sealed with it, so do not delete it while
entries carry it. Re-wrapping under a new master key covers them like every other data key.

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

A backup of the key collection brings the key back as long as its master key is configured. If
the erasure must be final, add the id to `openfle.revoked-data-keys` and rotate the master key
(section 2).

If a master key may have leaked, rotate it (section 2). Rotation keeps the data keys, so if the
database may have been copied together with the leaked master key, rotate the data keys as well
(section 3).

## 5. OpenBao Transit as key service

From release 1.1.0 on, the module `openfle-openbao` wraps data keys with a key in the Transit
engine of [OpenBao](https://openbao.org). The master key stays inside OpenBao. The application
sends a data key to be wrapped when it creates one and to be unwrapped when it first needs it;
after that the data key is in the key cache for `openfle.key-cache-ttl`. OpenFLE's associated data
goes along as `associated_data`, so a wrapped data key opens only for its own id and key scope.

```kotlin
implementation("com.ahmadre.openfle:openfle-spring-boot-starter:1.2.2")
implementation("com.ahmadre.openfle:openfle-openbao:1.2.2")
```

The module itself needs no Spring; `OpenBaoKeyEncryptor` and `OpenBaoClient` can be used on their
own.

### Set up the key in OpenBao

```sh
bao secrets enable transit
bao write -f transit/keys/my-app type=aes256-gcm96
```

OpenFLE accepts only the key types `aes256-gcm96`, `chacha20-poly1305` and
`xchacha20-poly1305`; with any other type the check at startup fails and names the type, and so
does every attempt to wrap a data key.
Leave `exportable` and `allow_plaintext_backup` off. Give the application a policy with exactly
what OpenFLE needs and nothing else:

```hcl
path "transit/encrypt/my-app" { capabilities = ["update"] }
path "transit/decrypt/my-app" { capabilities = ["update"] }
path "transit/keys/my-app"    { capabilities = ["read"] }
```

`read` on the key returns its metadata (versions and settings), never key material.

### Configure the application

```properties
openfle.openbao.address=https://openbao.internal:8200
openfle.openbao.ca-cert=/etc/openbao/ca.pem
openfle.openbao.key=my-app
openfle.openbao.auth.method=kubernetes
openfle.openbao.auth.role=my-app
```

| Setting | Default | Meaning |
|---|---|---|
| `openfle.openbao.address` | | Address of OpenBao. Setting it turns OpenBao on. Plain `http` is accepted only for `localhost`, `127.0.0.1` and `::1`. |
| `openfle.openbao.ca-cert` | JDK trust store | PEM file with the CA certificates to trust, instead of the JDK's. |
| `openfle.openbao.mount` | `transit` | Where the Transit engine is mounted. |
| `openfle.openbao.key` | | Name of the Transit key. |
| `openfle.openbao.timeout` | `5s` | Time limit for connecting and for each answer. |
| `openfle.openbao.auth.method` | | `token`, `approle` or `kubernetes`. |
| `openfle.openbao.auth.token-file` | | With `token`: file holding the token. |
| `openfle.openbao.auth.role-id` | | With `approle`: the role id. |
| `openfle.openbao.auth.secret-id-file` | | With `approle`: file holding the secret id. |
| `openfle.openbao.auth.role` | | With `kubernetes`: the OpenBao role bound to the service account. |
| `openfle.openbao.auth.jwt-file` | `/var/run/secrets/kubernetes.io/serviceaccount/token` | With `kubernetes`: the service account token. |
| `openfle.openbao.auth.mount` | `approle` or `kubernetes` | Where the sign-in method is mounted. |

Secrets are always read from files, never set as values, and read again at every sign-in, so a
rotated service account token or secret id is picked up without a restart. OpenFLE signs in again
before a token runs out, and once more when OpenBao refuses a token; if that fails too, the call
fails. Error messages name the address, the path and the status, never a token or a secret id.

In Kubernetes, use `kubernetes`. Outside Kubernetes, use `approle` and deliver the secret id as a
file through your platform's secret mechanism. Keep `token` for development.

The master key id of a data key wrapped by OpenBao is `openbao:<mount>/<key>`, for example
`openbao:transit/my-app`; the health detail `dataKeysByMasterKey` counts by this id. The stored
wrapped key is OpenBao's ciphertext (`vault:v1:...`), not the 72-byte form of section 1.

Before the application starts, OpenFLE wraps and unwraps a throwaway data key once and reads the
key's versions. A wrong address, certificate, token or policy stops the start with a message that
says which. The health component `openfleKms` reports whether OpenBao is reachable, initialized and
unsealed, with its address and version; it is down when OpenBao is sealed or cannot be reached.

### When OpenBao is not available

Data keys already in the key cache keep working for up to `openfle.key-cache-ttl`. Reading or
writing a value whose data key is not in the cache fails with `OpenBaoException`. A new instance
does not start. Run OpenBao with the same care as the database: highly available or with a
restart plan, its storage backed up, and its unseal or recovery keys kept apart from the backups.

### Rotate the Transit key

```sh
bao write -f transit/keys/my-app/rotate
```

This adds a version to the key; new data keys are wrapped with it at once. OpenFLE looks the
newest version up at most once a minute. At the next start (`openfle.rewrap-on-startup`) or with
`KeyRotation.rewrapDataKeys()`, every data key under an older version is wrapped again. Raise
`min_decryption_version` on the key only after that has run, or the data keys still under an
older version can no longer be unwrapped.

### Move from a local master key to OpenBao

Step 1: keep `openfle.master-keys` and add the `openfle.openbao` settings. OpenBao becomes the
active master key, and at startup every data key is wrapped again by OpenBao:

```properties
openfle.master-keys[0].id=2026-12
openfle.master-keys[0].value=${OPENFLE_MASTER_KEY}
openfle.openbao.address=https://openbao.internal:8200
openfle.openbao.key=my-app
openfle.openbao.auth.method=kubernetes
openfle.openbao.auth.role=my-app
```

Step 2: once `dataKeysByMasterKey` in the health component `openfle` lists only
`openbao:transit/my-app`, remove `openfle.master-keys`. Keep the old master key safe for as long
as you keep backups that need it.

To go back, put the local master key in again, set `openfle.active-master-key` to its id and
restart; the data keys move back the same way. Then remove the `openfle.openbao` settings.

The sample application has step 1 as the profile `openbao`, and its end-to-end test runs it
against OpenBao.
