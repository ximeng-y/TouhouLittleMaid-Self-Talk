#!/usr/bin/env python3
"""校验 TLM Self-Talk 正式发布 jar，不依赖 Gradle 或第三方 Python 包。"""

from __future__ import annotations

import argparse
import io
import json
import re
import sys
import tomllib
import zipfile
from pathlib import Path, PurePosixPath
from typing import Any


MOD_ID = "maid_self_talk"
MIXIN_CONFIG = "maid_self_talk.mixins.json"
JARJAR_METADATA = "META-INF/jarjar/metadata.json"
ACCESSOR_CLASS = "MaidAIChatManagerAccessor"

PLATFORM = {
    "forge": {
        "filename_suffix": "-forge-1.20.1.jar",
        "metadata": "META-INF/mods.toml",
        "unexpected_metadata": "META-INF/neoforge.mods.toml",
        "loader_mod_id": "forge",
        "dependencies": ("forge", "minecraft", "touhou_little_maid"),
        "required_dependency_field": "mandatory",
    },
    "neoforge": {
        "filename_suffix": "-neoforge-1.21.1.jar",
        "metadata": "META-INF/neoforge.mods.toml",
        "unexpected_metadata": "META-INF/mods.toml",
        "loader_mod_id": "neoforge",
        "dependencies": ("neoforge", "minecraft", "touhou_little_maid"),
        "required_dependency_field": "type",
    },
}

REQUIRED_JARS = {
    "forge": {
        ("org.yaml", "snakeyaml"): "org/yaml/snakeyaml/Yaml.class",
        (
            "io.github.llamalad7",
            "mixinextras-forge",
        ): "com/llamalad7/mixinextras/platform/forge/MixinExtrasConfigPlugin.class",
    },
    "neoforge": {
        ("org.yaml", "snakeyaml"): "org/yaml/snakeyaml/Yaml.class",
    },
}

MAVEN_ID = re.compile(r"^[A-Za-z0-9_.-]+$")
MAVEN_VERSION = re.compile(r"^[A-Za-z0-9_.+-]+$")
CLASS_NAME = re.compile(r"^[A-Za-z_$][A-Za-z0-9_$]*(?:\.[A-Za-z_$][A-Za-z0-9_$]*)*$")
SRG_METHOD = re.compile(r"m_\d+_")


class CheckFailure(RuntimeError):
    """输入产物不满足正式 jar 判据。"""


def require(condition: bool, message: str) -> None:
    if not condition:
        raise CheckFailure(message)


def read_unique_bytes(jar: zipfile.ZipFile, member: str) -> bytes:
    entries = [info for info in jar.infolist() if info.filename == member]
    require(len(entries) == 1, f"ZIP entry must appear exactly once: {member}")
    require(not entries[0].is_dir(), f"ZIP entry is not a file: {member}")
    data = jar.read(entries[0])
    require(bool(data), f"ZIP entry is empty: {member}")
    return data


def read_unique_text(jar: zipfile.ZipFile, member: str) -> str:
    try:
        return read_unique_bytes(jar, member).decode("utf-8")
    except UnicodeDecodeError as exc:
        raise CheckFailure(f"ZIP entry is not valid UTF-8: {member}") from exc


def read_unique_json(jar: zipfile.ZipFile, member: str) -> Any:
    text = read_unique_text(jar, member)
    try:
        return json.loads(text)
    except json.JSONDecodeError as exc:
        raise CheckFailure(f"invalid JSON in {member}: {exc}") from exc


def safe_zip_path(value: str, field: str) -> PurePosixPath:
    require(isinstance(value, str) and bool(value), f"{field} must be a non-empty path")
    require("\\" not in value, f"{field} must use ZIP '/' separators: {value}")
    path = PurePosixPath(value)
    require(not path.is_absolute(), f"{field} must be a relative ZIP path: {value}")
    require(".." not in path.parts, f"{field} must not escape its directory: {value}")
    return path


def parse_manifest(data: bytes) -> dict[str, str]:
    try:
        lines = data.decode("utf-8").splitlines()
    except UnicodeDecodeError as exc:
        raise CheckFailure("META-INF/MANIFEST.MF is not valid UTF-8") from exc

    attributes: dict[str, str] = {}
    current: str | None = None
    for line in lines:
        if not line:
            current = None
            continue
        if line.startswith(" "):
            require(current is not None, "manifest continuation has no preceding attribute")
            attributes[current] += line[1:]
            continue
        require(":" in line, f"invalid manifest line: {line!r}")
        key, value = line.split(":", 1)
        current = key.strip().lower()
        attributes[current] = value.lstrip()
    return attributes


def parse_properties(data: bytes) -> dict[str, str]:
    try:
        text = data.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise CheckFailure("embedded pom.properties is not valid UTF-8") from exc

    properties: dict[str, str] = {}
    for line in text.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith(("#", "!")):
            continue
        if "=" in stripped:
            key, value = stripped.split("=", 1)
        elif ":" in stripped:
            key, value = stripped.split(":", 1)
        else:
            raise CheckFailure(f"invalid embedded pom.properties line: {line!r}")
        properties[key.strip()] = value.strip()
    return properties


def official_version(jar_path: Path, loader: str) -> str:
    suffix = PLATFORM[loader]["filename_suffix"]
    prefix = "tlm-self-talk-"
    name = jar_path.name
    require(name.startswith(prefix), f"unexpected jar name, missing prefix {prefix!r}: {name}")
    require(name.endswith(suffix), f"unexpected {loader} jar name, missing suffix {suffix!r}: {name}")
    version = name[len(prefix) : -len(suffix)]
    require(bool(version), f"jar name has an empty version: {name}")
    require("-thin" not in version.lower(), f"thin jar is not a release artifact: {name}")
    return version


def validate_metadata(
    jar: zipfile.ZipFile,
    loader: str,
    filename_version: str,
) -> tuple[dict[str, Any], dict[str, Any]]:
    spec = PLATFORM[loader]
    metadata_name = spec["metadata"]
    opposite_name = spec["unexpected_metadata"]

    require(
        opposite_name not in jar.namelist(),
        f"{loader} jar must not contain {opposite_name}",
    )
    raw = read_unique_text(jar, metadata_name)
    try:
        metadata = tomllib.loads(raw)
    except tomllib.TOMLDecodeError as exc:
        raise CheckFailure(f"invalid TOML in {metadata_name}: {exc}") from exc

    require(metadata.get("modLoader") == "javafml", f"{metadata_name}: modLoader must be javafml")
    require(
        isinstance(metadata.get("loaderVersion"), str) and metadata["loaderVersion"],
        f"{metadata_name}: loaderVersion must be non-empty",
    )

    mods = metadata.get("mods")
    require(isinstance(mods, list) and len(mods) == 1, f"{metadata_name}: expected exactly one [[mods]]")
    mod = mods[0]
    require(isinstance(mod, dict), f"{metadata_name}: [[mods]] entry must be a table")
    require(mod.get("modId") == MOD_ID, f"{metadata_name}: modId must be {MOD_ID}")
    require(
        mod.get("version") == filename_version,
        f"{metadata_name}: mod version {mod.get('version')!r} does not match filename version {filename_version!r}",
    )

    dependencies = metadata.get("dependencies")
    require(isinstance(dependencies, dict), f"{metadata_name}: dependencies table is missing")
    own_dependencies = dependencies.get(MOD_ID)
    require(isinstance(own_dependencies, list), f"{metadata_name}: dependencies.{MOD_ID} must be an array")

    required_field = spec["required_dependency_field"]
    for dependency_id in spec["dependencies"]:
        matches = [
            dependency
            for dependency in own_dependencies
            if isinstance(dependency, dict) and dependency.get("modId") == dependency_id
        ]
        require(
            len(matches) == 1,
            f"{metadata_name}: dependency {dependency_id!r} must appear exactly once",
        )
        dependency = matches[0]
        if loader == "forge":
            require(
                dependency.get(required_field) is True,
                f"{metadata_name}: dependency {dependency_id!r} must set mandatory=true",
            )
        else:
            require(
                dependency.get(required_field) == "required",
                f"{metadata_name}: dependency {dependency_id!r} must set type=\"required\"",
            )
        require(
            isinstance(dependency.get("versionRange"), str)
            and bool(dependency["versionRange"]),
            f"{metadata_name}: dependency {dependency_id!r} must declare versionRange",
        )

    return metadata, mod


def validate_mixin_registration(
    jar: zipfile.ZipFile,
    loader: str,
    metadata: dict[str, Any],
) -> None:
    if loader == "forge":
        manifest = parse_manifest(read_unique_bytes(jar, "META-INF/MANIFEST.MF"))
        raw_configs = manifest.get("mixinconfigs")
        require(raw_configs is not None, "Forge manifest is missing MixinConfigs")
        configs = [item.strip() for item in raw_configs.split(",") if item.strip()]
    else:
        mixin_tables = metadata.get("mixins")
        require(isinstance(mixin_tables, list), "neoforge.mods.toml: [[mixins]] is missing")
        configs = []
        for item in mixin_tables:
            require(isinstance(item, dict), "neoforge.mods.toml: each [[mixins]] item must be a table")
            config = item.get("config")
            require(
                isinstance(config, str) and bool(config),
                "neoforge.mods.toml: [[mixins]].config must be non-empty",
            )
            configs.append(config)

    require(
        configs.count(MIXIN_CONFIG) == 1,
        f"{loader} metadata must register {MIXIN_CONFIG!r} exactly once; got {configs!r}",
    )


def validate_mixin_classes(
    jar: zipfile.ZipFile,
) -> tuple[dict[str, Any], set[str], int, int]:
    config = read_unique_json(jar, MIXIN_CONFIG)
    require(isinstance(config, dict), f"{MIXIN_CONFIG}: top level must be an object")
    require(config.get("required") is True, f"{MIXIN_CONFIG}: required must be true")

    package = config.get("package")
    require(
        isinstance(package, str) and bool(package) and "\\" not in package and "/" not in package,
        f"{MIXIN_CONFIG}: package must be a dotted Java package",
    )
    for segment in package.split("."):
        require(
            CLASS_NAME.fullmatch(segment) is not None,
            f"{MIXIN_CONFIG}: invalid package segment {segment!r}",
        )

    common = config.get("mixins")
    client = config.get("client")
    require(isinstance(common, list) and common, f"{MIXIN_CONFIG}: mixins must be a non-empty array")
    require(isinstance(client, list) and client, f"{MIXIN_CONFIG}: client must be a non-empty array")

    for group_name, names in (("mixins", common), ("client", client)):
        require(
            all(isinstance(name, str) and CLASS_NAME.fullmatch(name) for name in names),
            f"{MIXIN_CONFIG}: every {group_name} entry must be a relative Java class name",
        )
        require(len(names) == len(set(names)), f"{MIXIN_CONFIG}: duplicate class in {group_name}")

    require(
        not (set(common) & set(client)),
        f"{MIXIN_CONFIG}: a mixin must not be listed in both mixins and client",
    )
    require(
        ACCESSOR_CLASS in common,
        f"{MIXIN_CONFIG}: {ACCESSOR_CLASS} must be registered in common mixins",
    )

    package_path = package.replace(".", "/")
    declared_classes: set[str] = set()
    for name in common + client:
        relative_path = name.replace(".", "/") + ".class"
        member = f"{package_path}/{relative_path}"
        safe_zip_path(member, "mixin class path")
        read_unique_bytes(jar, member)
        declared_classes.add(f"{package_path}/{name.replace('.', '/')}")

    return config, declared_classes, len(common), len(client)


def validate_forge_refmap(
    jar: zipfile.ZipFile,
    config: dict[str, Any],
    declared_classes: set[str],
) -> tuple[int, int]:
    refmap_name = config.get("refmap")
    require(
        isinstance(refmap_name, str) and bool(refmap_name),
        f"{MIXIN_CONFIG}: Forge config must declare refmap",
    )
    safe_zip_path(refmap_name, "refmap path")
    refmap = read_unique_json(jar, refmap_name)
    require(isinstance(refmap, dict), f"{refmap_name}: top level must be an object")
    mappings = refmap.get("mappings")
    require(isinstance(mappings, dict), f"{refmap_name}: mappings must be an object")

    mapped_classes: set[str] = set()
    mapping_count = 0
    for mixin_class, entries in mappings.items():
        if mixin_class not in declared_classes:
            continue
        require(
            isinstance(entries, dict),
            f"{refmap_name}: mappings for {mixin_class} must be an object",
        )
        for source, target in entries.items():
            require(
                isinstance(source, str) and bool(source),
                f"{refmap_name}: mapping source in {mixin_class} must be non-empty",
            )
            require(
                isinstance(target, str) and bool(target),
                f"{refmap_name}: mapping target in {mixin_class} must be non-empty",
            )
            require(
                source != target and SRG_METHOD.search(target) is not None,
                f"{refmap_name}: mapping in {mixin_class} is not a real SRG remap",
            )
            mapped_classes.add(mixin_class)
            mapping_count += 1

    require(
        mapping_count > 0,
        f"{refmap_name}: no real mappings for declared mixin classes",
    )
    return mapping_count, len(mapped_classes)


def validate_embedded_jar(
    outer: zipfile.ZipFile,
    member: str,
    group: str,
    artifact: str,
    artifact_version: str,
) -> set[str]:
    data = read_unique_bytes(outer, member)
    try:
        embedded = zipfile.ZipFile(io.BytesIO(data))
    except zipfile.BadZipFile as exc:
        raise CheckFailure(f"embedded jar is not a valid ZIP: {member}") from exc

    with embedded:
        names = set(embedded.namelist())
        pom_path = f"META-INF/maven/{group}/{artifact}/pom.properties"
        pom_entries = [info for info in embedded.infolist() if info.filename == pom_path]
        if pom_entries:
            require(
                len(pom_entries) == 1,
                f"{member}: embedded POM metadata must appear exactly once",
            )
            properties = parse_properties(embedded.read(pom_entries[0]))
            require(
                properties.get("groupId") == group,
                f"{member}: embedded POM groupId does not match {group}",
            )
            require(
                properties.get("artifactId") == artifact,
                f"{member}: embedded POM artifactId does not match {artifact}",
            )
            require(
                properties.get("version") == artifact_version,
                f"{member}: embedded POM version does not match {artifact_version}",
            )
        return names


def validate_jarjar(
    jar: zipfile.ZipFile,
    loader: str,
) -> list[str]:
    metadata = read_unique_json(jar, JARJAR_METADATA)
    require(isinstance(metadata, dict), f"{JARJAR_METADATA}: top level must be an object")
    entries = metadata.get("jars")
    require(isinstance(entries, list) and entries, f"{JARJAR_METADATA}: jars must be a non-empty array")

    embedded_contents: dict[tuple[str, str], set[str]] = {}
    declared_paths: set[str] = set()
    summaries: list[str] = []

    for item in entries:
        require(isinstance(item, dict), f"{JARJAR_METADATA}: each jars entry must be an object")
        identifier = item.get("identifier")
        require(isinstance(identifier, dict), f"{JARJAR_METADATA}: identifier must be an object")
        group = identifier.get("group")
        artifact = identifier.get("artifact")
        require(
            isinstance(group, str) and MAVEN_ID.fullmatch(group) is not None,
            f"{JARJAR_METADATA}: invalid Maven group {group!r}",
        )
        require(
            isinstance(artifact, str) and MAVEN_ID.fullmatch(artifact) is not None,
            f"{JARJAR_METADATA}: invalid Maven artifact {artifact!r}",
        )
        coordinate = (group, artifact)
        require(
            coordinate not in embedded_contents,
            f"{JARJAR_METADATA}: duplicate coordinate {group}:{artifact}",
        )

        version = item.get("version")
        require(isinstance(version, dict), f"{JARJAR_METADATA}: version for {group}:{artifact} must be an object")
        artifact_version = version.get("artifactVersion")
        version_range = version.get("range")
        require(
            isinstance(artifact_version, str) and MAVEN_VERSION.fullmatch(artifact_version) is not None,
            f"{JARJAR_METADATA}: invalid artifactVersion for {group}:{artifact}",
        )
        require(
            isinstance(version_range, str) and bool(version_range),
            f"{JARJAR_METADATA}: empty range for {group}:{artifact}",
        )

        member = safe_zip_path(item.get("path"), f"path for {group}:{artifact}")
        expected_name = f"{artifact}-{artifact_version}.jar"
        require(
            len(member.parts) == 3
            and member.parts[0] == "META-INF"
            and member.parts[1] == "jarjar"
            and member.name == expected_name,
            f"{JARJAR_METADATA}: {group}:{artifact} path must be "
            f"META-INF/jarjar/{expected_name}, got {member}",
        )
        member_text = str(member)
        require(
            member_text not in declared_paths,
            f"{JARJAR_METADATA}: duplicate embedded jar path {member_text}",
        )
        declared_paths.add(member_text)

        names = validate_embedded_jar(
            jar,
            member_text,
            group,
            artifact,
            artifact_version,
        )
        embedded_contents[coordinate] = names
        summaries.append(f"{group}:{artifact}@{artifact_version}")

    direct_jars = [
        info.filename
        for info in jar.infolist()
        if info.filename.startswith("META-INF/jarjar/")
        and not info.is_dir()
        and info.filename.lower().endswith(".jar")
    ]
    require(
        len(direct_jars) == len(set(direct_jars)),
        f"{JARJAR_METADATA}: duplicate direct embedded jar entries",
    )
    direct_jar_set = set(direct_jars)
    require(
        direct_jar_set == declared_paths,
        f"{JARJAR_METADATA}: declared paths and direct embedded jars differ; "
        f"declared={sorted(declared_paths)!r}, actual={sorted(direct_jar_set)!r}",
    )

    for coordinate, required_class in REQUIRED_JARS[loader].items():
        require(
            coordinate in embedded_contents,
            f"{JARJAR_METADATA}: required dependency {coordinate[0]}:{coordinate[1]} is missing",
        )
        require(
            required_class in embedded_contents[coordinate],
            f"{coordinate[0]}:{coordinate[1]} embedded jar is missing {required_class}",
        )

    return summaries


def validate_release_jar(loader: str, jar_path: Path) -> str:
    require(jar_path.is_file(), f"jar does not exist or is not a file: {jar_path}")
    filename_version = official_version(jar_path, loader)
    require(zipfile.is_zipfile(jar_path), f"not a ZIP/jar file: {jar_path}")

    try:
        with zipfile.ZipFile(jar_path) as jar:
            metadata, mod = validate_metadata(jar, loader, filename_version)
            validate_mixin_registration(jar, loader, metadata)
            config, declared_classes, common_count, client_count = validate_mixin_classes(jar)
            refmap_summary = ""
            if loader == "forge":
                mapping_count, mapped_class_count = validate_forge_refmap(
                    jar,
                    config,
                    declared_classes,
                )
                refmap_summary = f", refmap={mapping_count} mappings/{mapped_class_count} classes"
            embedded_summary = validate_jarjar(jar, loader)
    except zipfile.BadZipFile as exc:
        raise CheckFailure(f"invalid jar: {exc}") from exc

    return (
        f"OK [{loader}] {jar_path.resolve()} | modId={mod['modId']} version={mod['version']} | "
        f"mixins={common_count} common + {client_count} client{refmap_summary} | "
        f"jarJar={', '.join(embedded_summary)}"
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Validate a TLM Self-Talk release jar")
    parser.add_argument("--loader", required=True, choices=("forge", "neoforge"))
    parser.add_argument("--jar", required=True, type=Path, help="release (non-thin) jar path")
    args = parser.parse_args(argv)

    try:
        summary = validate_release_jar(args.loader, args.jar)
    except CheckFailure as exc:
        print(f"ERROR [{args.loader}] {exc}", file=sys.stderr)
        return 1
    except OSError as exc:
        print(f"ERROR [{args.loader}] filesystem failure: {exc}", file=sys.stderr)
        return 1

    print(summary)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
