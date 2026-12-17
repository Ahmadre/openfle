#!/usr/bin/env python3
# Copyright (c) 2026 - Rebar Ahmad
# SPDX-License-Identifier: MIT
"""Checks the POM and Gradle module metadata of the published modules in a local Maven repository.

Usage: check-published-metadata.py <repository> <version>

- openfle-core has no dependency at all.
- No module imports or requires the Spring Boot BOM: a consumer's own Spring Boot version decides.
- Every dependency in a POM has a version.
- Pinned dependencies are named at least at the version in MINIMUM.
- The files of a module stay below MAX_MODULE_BYTES; the javadoc jar carries no web fonts.
"""
import json
import pathlib
import sys
import xml.etree.ElementTree as ET
import zipfile

NS = {"m": "http://maven.apache.org/POM/4.0.0"}
MODULES = ["openfle-core", "openfle-spring-data-mongodb", "openfle-openbao", "openfle-spring-boot-starter"]
# Lowest version a published POM may name, whatever the Spring Boot BOM of the build says
# Maven Central counts the size of every release against a monthly limit
MAX_MODULE_BYTES = 1024 * 1024
MINIMUM = {"mongodb-driver-sync": "5.17.0", "jackson-databind": "3.1.10"}


def version_key(text):
    return tuple(int(part) for part in text.split("."))


def main(repository, version):
    problems = []
    for module in MODULES:
        base = pathlib.Path(repository) / "com/ahmadre/openfle" / module / version / f"{module}-{version}"
        pom = ET.parse(f"{base}.pom").getroot()
        dependencies = pom.findall("m:dependencies/m:dependency", NS)
        if module == "openfle-core" and dependencies:
            problems.append(f"{module}: has dependencies")
        if pom.find("m:dependencyManagement", NS) is not None:
            problems.append(f"{module}: POM has a dependencyManagement section")
        for dependency in dependencies:
            name = dependency.findtext("m:artifactId", namespaces=NS)
            named = dependency.findtext("m:version", namespaces=NS)
            if not named:
                problems.append(f"{module}: POM dependency {name} has no version")
            elif name in MINIMUM and version_key(named) < version_key(MINIMUM[name]):
                problems.append(f"{module}: POM dependency {name} is {named}, lowest allowed {MINIMUM[name]}")
        size = sum(file.stat().st_size for file in base.parent.iterdir() if file.is_file())
        if size > MAX_MODULE_BYTES:
            problems.append(f"{module}: published files take {size} bytes, more than {MAX_MODULE_BYTES}")
        with zipfile.ZipFile(f"{base}-javadoc.jar") as javadoc:
            if any("/fonts/" in name for name in javadoc.namelist()):
                problems.append(f"{module}: javadoc jar contains web fonts")
        metadata = pathlib.Path(f"{base}.module").read_text(encoding="utf-8")
        if "spring-boot-dependencies" in metadata:
            problems.append(f"{module}: Gradle module metadata requires spring-boot-dependencies")
        for variant in json.loads(metadata)["variants"]:
            if module == "openfle-core" and variant.get("dependencies"):
                problems.append(f"{module}: variant {variant['name']} has dependencies")
    for problem in problems:
        print(problem)
    print(f"{len(MODULES)} modules checked, {len(problems)} problems")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1], sys.argv[2]))
