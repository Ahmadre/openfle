# Security policy

## Reporting a vulnerability

Please do not open a public issue for a security problem. Report it privately through
[GitHub Security Advisories](https://github.com/Ahmadre/openfle/security/advisories/new).

You will get an answer within seven days. Please include the affected version, what an attacker
needs (for example write access to the database), and a way to reproduce it if you have one.

## Supported versions

Until 1.0.0 is released, only the latest release candidate gets fixes.

## Scope

A security problem is anything that lets someone read, change or swap encrypted values without the
keys, makes OpenFLE write plaintext where a field is annotated, or puts a key, a plaintext or a
ciphertext into a log line or an exception message. [docs/threat-model.md](docs/threat-model.md)
lists what OpenFLE does not protect against; those are known limits, not vulnerabilities.
