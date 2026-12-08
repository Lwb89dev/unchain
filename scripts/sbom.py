#!/usr/bin/env python3
"""Writes sbom.cdx.json (CycloneDX 1.6) from what the release build really uses.

* JVM and Android libraries: Gradle's resolved runtime classpath, licenses read from their POMs.
* Python packages: the pins in app/build.gradle.kts.
* Native components: the pins in native/build.sh and the libraries Chaquopy bundles.
* Arti: Cargo's locked target dependencies. Their notices are bundled in the Android app.

POMs missing from Gradle's cache are downloaded. It fails when a component has no
license or one that is not in ALLOWED, so that a new dependency is looked at by a person.

Usage: scripts/sbom.py [--check]   (--check compares with the committed file, writing nothing)
"""

import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUTPUT = ROOT / "sbom.cdx.json"
ARTI = ROOT / "native/arti"
RUST_NOTICES = ARTI / "THIRD_PARTY_LICENSES.txt"
CONFIGURATION = "universalReleaseRuntimeClasspath"
CACHE = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"

# The repositories of settings.gradle.kts, for POMs the cache does not hold.
REPOSITORIES = ("https://dl.google.com/dl/android/maven2", "https://repo.maven.apache.org/maven2")

# License names found in POMs, as SPDX identifiers.
SPDX = {
    "the apache software license, version 2.0": "Apache-2.0",
    "the apache license, version 2.0": "Apache-2.0",
    "apache license, version 2.0": "Apache-2.0",
    "apache license version 2.0": "Apache-2.0",
    "apache license 2.0": "Apache-2.0",
    "apache 2.0": "Apache-2.0",
    "apache license v2.0": "Apache-2.0",
    "apache-2.0": "Apache-2.0",
    "mit license": "MIT",
    "the mit license": "MIT",
    "the mit license": "MIT",
    "mit": "MIT",
}

# Licenses reviewed as compatible with distributing an MIT application (see THIRD_PARTY_LICENSES.md).
ALLOWED = {
    "Apache-2.0", "MIT", "ISC", "BSD-2-Clause", "BSD-3-Clause", "MPL-2.0", "Unlicense", "PSF-2.0",
    "LGPL-2.0-or-later", "LGPL-2.1-or-later", "bzip2-1.0.6", "blessing", "0BSD",
    "CC0-1.0", "Unicode-3.0", "Zlib",
}

# Declared by each wheel's own metadata.
PYTHON_LICENSES = {
    "yt-dlp": ["Unlicense"],
    "yt-dlp-ejs": ["Unlicense", "MIT", "ISC"],
    "certifi": ["MPL-2.0"],
    "charset-normalizer": ["MIT"],
    "idna": ["BSD-3-Clause"],
    "requests": ["Apache-2.0"],
    "urllib3": ["MIT"],
    "websockets": ["BSD-3-Clause"],
    "pycryptodomex": ["BSD-2-Clause", "Unlicense"],
    "Brotli": ["MIT"],
}

# Shipped inside the Python runtime that Chaquopy provides for CHAQUOPY_PYTHON.
CHAQUOPY = "17.2.0"
CHAQUOPY_PYTHON = "3.11.17"
RUNTIME = [
    ("chaquopy", CHAQUOPY, ["MIT"]),
    ("cpython", CHAQUOPY_PYTHON, ["PSF-2.0"]),
    ("openssl", "3.5.9", ["Apache-2.0"]),
    ("sqlite", "3.53.4", ["blessing"]),
    ("bzip2", "1.0.8", ["bzip2-1.0.6"]),
    ("xz", "bundled", ["0BSD"]),
    ("libffi", "bundled", ["MIT"]),
    ("setuptools", "68.2.2", ["MIT"]),
]


def fail(message):
    raise SystemExit(f"sbom: {message}")


def maven_dependencies():
    output = subprocess.run(
        [str(ROOT / "gradlew"), "-q", ":app:dependencies", "--configuration", CONFIGURATION, "--console=plain"],
        cwd=ROOT, check=True, capture_output=True, text=True,
    ).stdout
    found = set()
    for line in output.splitlines():
        match = re.search(r"[+\\]--- ([^ :]+):([^ :]+)(?::(\{[^}]*\}|[^ ]+))?(?: -> ([^ ]+))?(.*)$", line)
        if not match or line.rstrip().endswith("(c)"):
            continue
        group, name, declared, selected, _ = match.groups()
        version = selected or declared
        if group == "project" or name.endswith("-bom"):
            continue
        if not version:
            fail(f"no version for {group}:{name}")
        found.add((group, name, version))
    if not found:
        fail("Gradle reported no dependencies")
    return sorted(found)


def pom(group, name, version):
    for path in (CACHE / group / name / version).glob("*/*.pom"):
        return ET.parse(path).getroot()
    # A restored Gradle cache resolves from its own metadata and may no longer hold the POM.
    relative = f"{group.replace('.', '/')}/{name}/{version}/{name}-{version}.pom"
    for repository in REPOSITORIES:
        try:
            with urllib.request.urlopen(f"{repository}/{relative}", timeout=30) as response:
                return ET.fromstring(response.read())
        except urllib.error.HTTPError as error:
            if error.code != 404:
                raise
    return None


def licenses_of(group, name, version, depth=0):
    root = pom(group, name, version)
    if root is None:
        return []
    namespace = root.tag.partition("}")[0] + "}" if root.tag.startswith("{") else ""
    names = [
        (node.findtext(f"{namespace}name") or "").strip()
        for node in root.findall(f"{namespace}licenses/{namespace}license")
    ]
    if names:
        return [SPDX.get(value.lower(), value) for value in names]
    parent = root.find(f"{namespace}parent")
    if parent is None or depth > 4:
        return []
    return licenses_of(
        parent.findtext(f"{namespace}groupId"), parent.findtext(f"{namespace}artifactId"),
        parent.findtext(f"{namespace}version"), depth + 1,
    )


def python_pins():
    text = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
    pins = re.findall(r'install\("([A-Za-z0-9_.-]+)==([^"]+)"\)', text)
    if not pins:
        fail("no Python pins found in app/build.gradle.kts")
    return pins


def native_pins():
    text = (ROOT / "native/build.sh").read_text(encoding="utf-8")

    def value(key):
        match = re.search(rf"^{key}=(\S+)$", text, re.MULTILINE)
        return match.group(1) if match else fail(f"{key} not found in native/build.sh")

    return [
        ("ffmpeg", value("FFMPEG_VERSION"), ["LGPL-2.1-or-later"], value("FFMPEG_SHA256")),
        ("lame", value("LAME_VERSION"), ["LGPL-2.0-or-later"], value("LAME_SHA256")),
        ("opus", value("OPUS_VERSION"), ["BSD-3-Clause"], value("OPUS_SHA256")),
        ("quickjs", value("QUICKJS_VERSION"), ["MIT"], value("QUICKJS_SHA256")),
    ]


def component(name, version, licenses, purl, group=None, digest=None):
    unknown = [value for value in licenses if value not in ALLOWED]
    if not licenses or unknown:
        fail(f"{group or ''}:{name}:{version} has an unreviewed license: {licenses or 'none declared'}")
    entry = {"type": "library", "name": name, "version": version, "purl": purl,
             "licenses": [{"license": {"id": value}} for value in licenses]}
    if group:
        entry["group"] = group
    if digest:
        entry["hashes"] = [{"alg": "SHA-256", "content": digest}]
    return entry


def rust_packages():
    packages = {}
    for target in ("aarch64-linux-android", "armv7-linux-androideabi", "x86_64-linux-android"):
        output = subprocess.run(
            ["cargo", "metadata", "--locked", "--format-version", "1", "--filter-platform", target],
            cwd=ARTI, check=True, capture_output=True, text=True,
        ).stdout
        data = json.loads(output)
        nodes = {node["id"]: node for node in data["resolve"]["nodes"]}
        by_id = {pkg["id"]: pkg for pkg in data["packages"]}
        pending = [data["resolve"]["root"]]
        seen = set()
        while pending:
            key = pending.pop()
            if key in seen:
                continue
            seen.add(key)
            package = by_id[key]
            packages[package["name"], package["version"]] = package
            pending.extend(dep["pkg"] for dep in nodes[key]["deps"]
                           if any(kind["kind"] is None for kind in dep["dep_kinds"]))
    return [packages[key] for key in sorted(packages)]


def rust_license(pkg):
    expression = re.sub(r"\s*/\s*", " OR ", pkg["license"] or "")
    ids = set(re.findall(r"[A-Za-z0-9][A-Za-z0-9.+-]*", expression)) - {"AND", "OR"}
    if not ids or not ids <= ALLOWED:
        fail(f"{pkg['name']}:{pkg['version']} has an unreviewed license: {expression or 'none declared'}")
    return expression


def rust_notices(packages):
    texts = {}
    summary = []
    for pkg in packages:
        name, version = pkg["name"], pkg["version"]
        label = f"{name} {version}"
        expression = rust_license(pkg)
        homepage = pkg["repository"] or f"https://crates.io/crates/{name}/{version}"
        summary.append(f"{label} — {expression}\n{homepage}")
        path = Path(pkg["manifest_path"]).parent
        prefixes = ("LICENSE", "LICENCE", "COPYING", "NOTICE", "COPYRIGHT", "UNLICENSE")
        files = {f for f in path.iterdir() if f.is_file() and f.name.upper().startswith(prefixes)}
        if pkg["license_file"]:
            files.add(path / pkg["license_file"])
        if name == "zstd-sys":
            files.add(path / "zstd/LICENSE")
        if not files and "gitlab.torproject.org/tpo/core/arti" in homepage:
            files.update([ARTI / "ARTI-LICENSE-MIT", ARTI / "ARTI-LICENSE-APACHE"])
        for file in sorted(files):
            lines = file.read_text(encoding="utf-8", errors="replace").splitlines()
            content = "\n".join(line.rstrip() for line in lines).strip()
            if content and label not in texts.setdefault(content, []):
                texts[content].append(label)
    notices = ["\n".join(labels) + "\n\n" + license for license, labels in texts.items()]
    return "# Arti and its dependencies\n\n" + "\n\n".join(summary + notices) + "\n"


def build(packages):
    components = [
        component(name, version, licenses_of(group, name, version), f"pkg:maven/{group}/{name}@{version}", group)
        for group, name, version in maven_dependencies()
    ]
    for name, version in python_pins():
        components.append(component(name, version, PYTHON_LICENSES.get(name, []), f"pkg:pypi/{name.lower()}@{version}"))
    for name, version, licenses, digest in native_pins():
        components.append(component(name, version, licenses, f"pkg:generic/{name}@{version}", digest=digest))
    for name, version, licenses in RUNTIME:
        components.append(component(name, version, licenses, f"pkg:generic/{name}@{version}"))
    for pkg in packages:
        name, version = pkg["name"], pkg["version"]
        components.append({"type": "library", "name": name, "version": version,
                           "purl": f"pkg:cargo/{name}@{version}", "licenses": [{"expression": rust_license(pkg)}]})
    properties = (ROOT / "gradle.properties").read_text(encoding="utf-8")
    version = re.search(r"^unchain\.versionName=(\S+)$", properties, re.MULTILINE).group(1)
    return {
        "bomFormat": "CycloneDX",
        "specVersion": "1.6",
        "version": 1,
        "metadata": {"component": {"type": "application", "name": "unchain", "version": version,
                                   "licenses": [{"license": {"id": "MIT"}}]}},
        "components": components,
    }


def main():
    packages = rust_packages()
    document = json.dumps(build(packages), indent=1, ensure_ascii=False) + "\n"
    notices = rust_notices(packages)
    if "--check" in sys.argv[1:]:
        if not OUTPUT.exists() or OUTPUT.read_text(encoding="utf-8") != document:
            fail(f"{OUTPUT.name} is out of date: run scripts/sbom.py")
        if not RUST_NOTICES.exists() or RUST_NOTICES.read_text(encoding="utf-8") != notices:
            fail(f"{RUST_NOTICES.name} is out of date: run scripts/sbom.py")
        print(f"{OUTPUT.name} and the Arti license notices are up to date")
        return
    OUTPUT.write_text(document, encoding="utf-8")
    RUST_NOTICES.write_text(notices, encoding="utf-8")
    counts = {}
    for entry in json.loads(document)["components"]:
        key = " AND ".join(item["expression"] if "expression" in item else item["license"]["id"]
                           for item in entry["licenses"])
        counts[key] = counts.get(key, 0) + 1
    print(f"{OUTPUT.name}: {sum(counts.values())} components")
    for key, total in sorted(counts.items(), key=lambda item: -item[1]):
        print(f"  {total:4d}  {key}")


if __name__ == "__main__":
    main()
