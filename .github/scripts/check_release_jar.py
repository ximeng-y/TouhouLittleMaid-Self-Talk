#!/usr/bin/env python3
"""检查正式 jar 中的 Mixin 注册、类文件、Forge refmap 和内嵌依赖。"""

import argparse
import io
import json
import sys
import tomllib
import zipfile
from pathlib import Path


CONFIG = "maid_self_talk.mixins.json"
ACCESSOR = "com.maidmod.selftalk.mixin.MaidAIChatManagerAccessor"
JARJAR = "META-INF/jarjar/metadata.json"
SNAKEYAML = ("org.yaml", "snakeyaml", "org/yaml/snakeyaml/Yaml.class")
MIXINEXTRAS = (
    "io.github.llamalad7", "mixinextras-forge",
    "com/llamalad7/mixinextras/platform/forge/MixinExtrasConfigPlugin.class",
)


def read_json(jar, path):
    try:
        value = json.loads(jar.read(path))
    except ValueError as exc:
        raise ValueError(f"{path}: {exc}") from exc
    if not isinstance(value, dict):
        raise ValueError(f"{path}: expected a JSON object")
    return value


def tables(document, key):
    items = document.get(key, [])
    if not isinstance(items, list) or not all(isinstance(item, dict) for item in items):
        raise ValueError(f"{key}: expected a list of tables")
    return items


def forge_configs(jar):
    # 只读主段；续行的首个空格是折行标记，不属于配置名。
    raw = jar.read("META-INF/MANIFEST.MF").replace(b"\r\n", b"\n").replace(b"\r", b"\n")
    main = raw.partition(b"\n\n")[0].replace(b"\n ", b"")
    for line in main.splitlines():
        key, _, value = line.partition(b": ")
        if key.lower() == b"mixinconfigs":
            return [name.strip() for name in value.decode().split(",")]
    return []


def check_registration(jar, loader):
    path = "META-INF/mods.toml" if loader == "forge" else "META-INF/neoforge.mods.toml"
    with jar.open(path) as stream:
        metadata = tomllib.load(stream)
    if not any(mod.get("modId") == "maid_self_talk" for mod in tables(metadata, "mods")):
        raise ValueError(f"{path}: missing mod maid_self_talk")
    if loader == "forge":
        configs = forge_configs(jar)
    else:
        configs = [entry.get("config") for entry in tables(metadata, "mixins")]
    if CONFIG not in configs:
        raise ValueError(f"{loader} metadata does not register {CONFIG}")


def check_mixins(jar, config):
    package = config.get("package")
    if not isinstance(package, str) or not package:
        raise ValueError(f"{CONFIG}: missing mixin package")
    count = 0
    for side in ("mixins", "client", "server"):
        names = config.get(side, [])
        if not isinstance(names, list) or not all(isinstance(name, str) for name in names):
            raise ValueError(f"{CONFIG}: {side} must be a list of class names")
        classes = [f"{package}.{name}" for name in names]
        if side == "mixins" and ACCESSOR not in classes:
            raise ValueError(f"{CONFIG}: {ACCESSOR} must be registered in common mixins")
        for cls in classes:
            jar.getinfo(cls.replace(".", "/") + ".class")
        count += len(classes)
    return count


def check_refmap(jar, config):
    path = config.get("refmap")
    if not isinstance(path, str) or not path:
        raise ValueError(f"{CONFIG}: missing Forge refmap")
    refmap = read_json(jar, path)
    # 默认映射和按环境区分的映射都是“类 → 成员 → 目标”。
    mappings = [refmap.get("mappings")]
    if isinstance(refmap.get("data"), dict):
        mappings.extend(refmap["data"].values())
    for table in mappings:
        if not isinstance(table, dict):
            continue
        for owner, members in table.items():
            if owner.strip() and isinstance(members, dict) and any(
                source.strip() and isinstance(target, str) and target.strip()
                for source, target in members.items()
            ):
                return
    raise ValueError(f"{path}: no non-empty member mapping")


def check_jarjar(jar, loader):
    entries = tables(read_json(jar, JARJAR), "jars")
    required = [SNAKEYAML, MIXINEXTRAS] if loader == "forge" else [SNAKEYAML]
    for group, artifact, marker in required:
        for entry in entries:
            ident = entry.get("identifier")
            if not isinstance(ident, dict) or (ident.get("group"), ident.get("artifact")) != (group, artifact):
                continue
            path = entry.get("path")
            if not isinstance(path, str) or not path:
                raise ValueError(f"{group}:{artifact}: missing jarJar path")
            try:
                with zipfile.ZipFile(io.BytesIO(jar.read(path))) as embedded:
                    embedded.getinfo(marker)
            except (KeyError, zipfile.BadZipFile) as exc:
                raise ValueError(f"{group}:{artifact} at {path}: {exc}") from exc
            break
        else:
            raise ValueError(f"{JARJAR}: missing dependency {group}:{artifact}")
    return ", ".join(artifact for _, artifact, _ in required)


def main():
    parser = argparse.ArgumentParser(description="Check a TLM Self-Talk release jar")
    parser.add_argument("--loader", required=True, choices=("forge", "neoforge"))
    parser.add_argument("--jar", required=True, type=Path)
    args = parser.parse_args()
    try:
        with zipfile.ZipFile(args.jar) as jar:
            check_registration(jar, args.loader)
            config = read_json(jar, CONFIG)
            count = check_mixins(jar, config)
            if args.loader == "forge":
                check_refmap(jar, config)
            dependencies = check_jarjar(jar, args.loader)
    except (ValueError, KeyError, OSError, zipfile.BadZipFile) as exc:
        print(f"ERROR [{args.loader}] {args.jar}: {exc}", file=sys.stderr)
        return 1
    print(f"OK [{args.loader}] {args.jar.name}: {count} mixins; jarJar: {dependencies}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
