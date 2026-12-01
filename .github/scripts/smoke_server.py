#!/usr/bin/env python3
"""正式 jar 的专服双启动冒烟；仅使用 Python 3.11+ 标准库。

python .github/scripts/smoke_server.py --loader forge --jar build/libs/mod.jar \
    --tlm-jar /cache/touhou-little-maid.jar --accept-eula

运行目录必须不存在。每次验收创建新世界，两次启动共用该世界。
--server-install 只复用已由官方安装器生成的 libraries，不复制世界、配置或 mods。
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import subprocess
import sys
import threading
import time
import tomllib
import urllib.request
import uuid
import zipfile


PLATFORMS = {
    "forge": ("1.20.1", "47.2.0", 17),
    "neoforge": ("1.21.1", "21.1.219", 21),
}
FATAL = re.compile(
    r"Mixin apply for mod .* failed|InvalidInjectionException|MixinTransformerError|"
    r"MixinApplyError|Mixin apply failed|ModLoadingException|LoadingFailedException|"
    r"Exception in server tick loop|Encountered an unexpected exception|"
    r"Failed to start the minecraft server|Failed to load datapacks|"
    r"Could not find or load main class|You need to agree to the EULA",
    re.I,
)


def digest(path, algorithm="sha256"):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, algorithm).hexdigest()


def fetch(url, destination=None):
    # 与浏览器使用一致的标准请求头，避免 Maven 拒绝 urllib 的默认 UA。
    request = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0 TLM-CI2"})
    with urllib.request.urlopen(request, timeout=30) as response:
        data = response.read()
    if destination:
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(data)
    return data


def terminate(process):
    """只清理本脚本直接启动的进程树，不按名称查杀其他专服。"""
    if process.poll() is not None:
        return
    if os.name == "nt":
        subprocess.run(
            ["taskkill", "/PID", str(process.pid), "/T", "/F"],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=15,
        )
    else:
        os.killpg(process.pid, signal.SIGTERM)
        try:
            process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGKILL)
    process.wait(timeout=15)


class Console:
    def __init__(self, argv, cwd, log, deadline):
        self.deadline = deadline
        self.lines = []
        self.condition = threading.Condition()
        self.error = None
        self.log = log.open("w", encoding="utf-8")
        options = (
            {"creationflags": subprocess.CREATE_NEW_PROCESS_GROUP}
            if os.name == "nt" else {"start_new_session": True}
        )
        try:
            self.process = subprocess.Popen(
                argv, cwd=cwd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT, text=True, encoding="utf-8",
                errors="replace", bufsize=1, **options,
            )
        except BaseException:
            self.log.close()
            raise
        self.reader = threading.Thread(target=self._read, daemon=True)
        self.reader.start()

    def _read(self):
        try:
            for line in self.process.stdout:
                self.log.write(line)
                self.log.flush()
                with self.condition:
                    self.lines.append(line.rstrip())
                    self.condition.notify_all()
        except BaseException as error:
            self.error = error
        finally:
            with self.condition:
                self.condition.notify_all()

    def healthy(self):
        if self.error:
            raise RuntimeError(f"stdout reader failed: {self.error}")
        for line in self.lines:
            if FATAL.search(line):
                raise RuntimeError(f"fatal server output: {line}")
            if "joined the game" in line:
                raise RuntimeError(f"unexpected player login: {line}")
        if time.monotonic() >= self.deadline:
            raise TimeoutError("total runtime deadline exceeded")

    def wait_line(self, predicate, start, timeout, label):
        deadline = min(self.deadline, time.monotonic() + timeout)
        with self.condition:
            cursor = start
            while True:
                self.healthy()
                for line in self.lines[cursor:]:
                    if predicate(line):
                        return line
                cursor = len(self.lines)
                if self.process.poll() is not None:
                    raise RuntimeError(f"{label}: process exited {self.process.returncode}")
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise TimeoutError(f"{label}: no response within {timeout}s")
                self.condition.wait(min(remaining, 0.2))

    def send(self, command):
        self.healthy()
        self.process.stdin.write(command + "\n")
        self.process.stdin.flush()

    def command(self, command, timeout=20):
        start = len(self.lines)
        marker = "CI2_ACK_" + uuid.uuid4().hex
        self.send(command)
        self.send("say " + marker)
        self.wait_line(lambda line: "[Server] " + marker in line, start, timeout, command)
        return self.lines[start:]

    def finish(self):
        terminate(self.process)
        self.reader.join(timeout=5)
        self.log.close()
        self.process.stdin.close()
        self.process.stdout.close()


class Smoke:
    def __init__(self, args):
        self.args = args
        self.run = args.run_dir.resolve()
        self.run.mkdir(parents=True, exist_ok=False)
        self.deadline = time.monotonic() + args.max_runtime
        self.stage = "inputs"
        self.last_passed = None
        self.server = None
        self.report = {
            "status": "running", "loader": args.loader,
            "minecraft": args.minecraft_version, "loader_version": args.loader_version,
            "source_revision": args.source_revision,
            "invocation": [sys.executable, str(Path(__file__).resolve()), *sys.argv[1:]],
            "python": sys.version, "os": sys.platform,
            "run_dir": str(self.run), "uuid": None,
            "marker": "ci2_" + uuid.uuid4().hex, "assertions": [],
        }
        self.events = (self.run / "events.jsonl").open("w", encoding="utf-8")
        self.write_report()

    def write_report(self):
        (self.run / "summary.json").write_text(
            json.dumps(self.report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )

    def passed(self, label, **evidence):
        self.last_passed = label
        event = {"time": time.strftime("%Y-%m-%d %H:%M:%S"), "assertion": label, **evidence}
        self.report["assertions"].append(event)
        self.events.write(json.dumps(event, ensure_ascii=False) + "\n")
        self.events.flush()
        self.write_report()
        print(f"[{event['time']}] PASS {label} {json.dumps(evidence, ensure_ascii=False)}", flush=True)

    def inspect_mod(self, path, mod_id):
        path = path.resolve(strict=True)
        with zipfile.ZipFile(path) as jar:
            metadata = (
                "META-INF/mods.toml" if self.args.loader == "forge"
                else "META-INF/neoforge.mods.toml"
            )
            data = tomllib.loads(jar.read(metadata).decode("utf-8"))
            mods = [mod for mod in data["mods"] if mod["modId"] == mod_id]
            if len(mods) != 1:
                raise ValueError(f"{path}: expected one {mod_id} entry")
            mod_version = mods[0]["version"]
            if mod_version == "${file.jarVersion}":
                manifest = jar.read("META-INF/MANIFEST.MF").decode("utf-8")
                resolved = re.search(r"^Implementation-Version:\s*(.+)$", manifest, re.M)
                if not resolved:
                    raise ValueError(f"{path}: mod version could not be resolved")
                mod_version = resolved[1].strip()
            dependencies = data.get("dependencies", {}).get(mod_id, [])
            if not any(item["modId"] == self.args.loader for item in dependencies):
                raise ValueError(f"{path}: wrong loader metadata")
            if mod_id == "maid_self_talk":
                if "-thin" in path.name:
                    raise ValueError("thin jar is not an installable release artifact")
                nested = json.loads(jar.read("META-INF/jarjar/metadata.json"))["jars"]
                expected = {"snakeyaml"}
                if self.args.loader == "forge":
                    expected.add("mixinextras-forge")
                found = {item["identifier"]["artifact"] for item in nested}
                if not expected <= found:
                    raise ValueError(f"release jar missing nested dependencies: {expected - found}")
                for item in nested:
                    jar.getinfo(item["path"])
            # 原始 TLM 不接受 ForgeGradle 重映射缓存或已解包的开发类路径。
            if mod_id == "touhou_little_maid" and (
                "_mapped_" in path.name or "deobf_dependencies" in path.parts
            ):
                raise ValueError("TLM must be the original distribution jar, not fg.deobf")
        return {"path": str(path), "sha256": digest(path), "version": mod_version}

    def install(self):
        self.stage = "official-installer"
        a = self.args
        if a.loader == "forge":
            coordinate = f"{a.minecraft_version}-{a.loader_version}"
            artifact = f"forge-{coordinate}-installer.jar"
            url = f"https://maven.minecraftforge.net/net/minecraftforge/forge/{coordinate}/{artifact}"
            args_relative = Path("libraries/net/minecraftforge/forge") / coordinate
        else:
            artifact = f"neoforge-{a.loader_version}-installer.jar"
            url = f"https://maven.neoforged.net/releases/net/neoforged/neoforge/{a.loader_version}/{artifact}"
            args_relative = Path("libraries/net/neoforged/neoforge") / a.loader_version
        installer = self.run / "downloads" / artifact
        installer.parent.mkdir()
        if a.installer_jar:
            shutil.copyfile(a.installer_jar.resolve(strict=True), installer)
        else:
            fetch(url, installer)
        expected_sha1 = fetch(url + ".sha1").decode("ascii").split()[0]
        if not re.fullmatch(r"[0-9a-fA-F]{40}", expected_sha1):
            raise ValueError("official Maven did not return a SHA1 digest")
        if digest(installer, "sha1") != expected_sha1.lower():
            raise ValueError("installer does not match the official Maven SHA1")
        self.report["installer"] = {"url": url, "sha1": expected_sha1}
        with zipfile.ZipFile(installer) as jar:
            profile = json.loads(jar.read("install_profile.json"))
            if profile["minecraft"] != a.minecraft_version:
                raise ValueError("installer Minecraft version mismatch")
            version = json.loads(jar.read("version.json"))
            argument_name = "win_args.txt" if os.name == "nt" else "unix_args.txt"
            official_arguments = jar.read("data/" + argument_name).decode("utf-8")
        self.arguments = args_relative / argument_name
        if a.server_install:
            cached = a.server_install.resolve(strict=True)
            cache_args = cached / self.arguments
            if not cache_args.is_file():
                raise ValueError(f"official installation has no {self.arguments}")
            # 只复用安装器的 libraries，不能把旧世界或旧 mods 带入验收。
            shutil.copytree(cached / "libraries", self.run / "libraries")
            self.passed("official-installation-cache", path=str(cached))
        else:
            if a.libraries_cache:
                cache = a.libraries_cache.resolve(strict=True)
                for library in profile["libraries"] + version["libraries"]:
                    item = library.get("downloads", {}).get("artifact", {})
                    relative = item.get("path")
                    if not relative:
                        continue
                    source = cache / relative
                    if source.is_file() and item.get("sha1") == digest(source, "sha1"):
                        destination = self.run / "libraries" / relative
                        destination.parent.mkdir(parents=True, exist_ok=True)
                        shutil.copyfile(source, destination)
            temp = self.run / "installer-tmp"
            temp.mkdir()
            argv = [
                str(a.java), f"-Djava.io.tmpdir={temp}", "-jar", str(installer),
                "--installServer", str(self.run),
            ]
            self.report["install_command"] = argv
            process = Console(argv, self.run, self.run / "installer.log", self.deadline)
            try:
                process.process.wait(timeout=min(a.install_timeout, self.remaining()))
                if process.process.returncode != 0:
                    raise RuntimeError(f"official installer exited {process.process.returncode}")
            finally:
                process.finish()
        if not (self.run / self.arguments).is_file():
            raise RuntimeError(f"installer did not create {self.arguments}")
        actual_arguments = (self.run / self.arguments).read_text(encoding="utf-8")
        if actual_arguments.replace("\r\n", "\n") != official_arguments.replace("\r\n", "\n"):
            raise ValueError("server arguments differ from the official installer; no userdev classpath allowed")
        self.passed("official-server-installed", arguments=str(self.arguments))

    def remaining(self):
        remaining = self.deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError("total runtime deadline exceeded")
        return remaining

    def prepare(self):
        a = self.args
        self.report["jar"] = self.inspect_mod(a.jar, "maid_self_talk")
        if not a.tlm_jar:
            filename = f"touhou-little-maid-1.5.3-{a.loader}+mc{a.minecraft_version}.jar"
            a.tlm_jar = self.run / "downloads-tlm" / filename
            fetch(
                "https://api.modrinth.com/maven/maven/modrinth/touhou-little-maid/"
                f"1.5.3-{a.loader}+mc{a.minecraft_version}/{filename}", a.tlm_jar,
            )
        self.report["tlm"] = self.inspect_mod(a.tlm_jar, "touhou_little_maid")
        java = subprocess.run(
            [str(a.java), "-version"], capture_output=True, text=True,
            encoding="utf-8", errors="replace", timeout=15, check=True,
        )
        java_version = java.stderr + java.stdout
        major = re.search(r'version "(\d+)', java_version)
        if not major or int(major[1]) != PLATFORMS[a.loader][2]:
            raise ValueError(f"{a.loader} requires JDK {PLATFORMS[a.loader][2]}: {java_version}")
        self.report["java"] = {"executable": str(a.java), "version": java_version.strip()}
        self.passed("release-inputs-verified", jar=self.report["jar"], tlm=self.report["tlm"])
        self.install()
        mods = self.run / "mods"
        mods.mkdir()
        shutil.copyfile(a.jar, mods / a.jar.name)
        shutil.copyfile(a.tlm_jar, mods / a.tlm_jar.name)
        (self.run / "eula.txt").write_text("eula=true\n", encoding="ascii")
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        self.report["port"] = port
        properties = {
            "server-ip": "127.0.0.1", "server-port": port, "level-name": "world",
            "level-type": "minecraft:flat", "difficulty": "peaceful",
            "generator-settings": json.dumps({
                "biome": "minecraft:plains",
                "layers": [
                    {"block": "minecraft:bedrock", "height": 1},
                    {"block": "minecraft:dirt", "height": 2},
                    {"block": "minecraft:grass_block", "height": 1},
                ],
                "structure_overrides": [],
            }, separators=(",", ":")),
            "spawn-animals": "true", "spawn-monsters": "false", "spawn-npcs": "true",
            "online-mode": "true", "white-list": "true", "enforce-whitelist": "true",
            "max-players": 1, "enable-rcon": "false", "enable-query": "false",
            "view-distance": 3, "simulation-distance": 3, "spawn-protection": 0,
            "generate-structures": "false", "sync-chunk-writes": "true",
        }
        (self.run / "server.properties").write_text(
            "".join(f"{key}={value}\n" for key, value in properties.items()), encoding="ascii"
        )
        (self.run / "whitelist.json").write_text("[]\n", encoding="ascii")

    def start(self, number):
        self.stage = f"boot-{number}"
        argv = [
            str(self.args.java), "-Xms512M", "-Xmx2G", "-Dfile.encoding=UTF-8",
            "@" + self.arguments.as_posix(), "nogui",
        ]
        self.report.setdefault("server_commands", []).append(argv)
        self.server = Console(
            argv, self.run, self.run / f"boot-{number}.log", self.deadline
        )
        line = self.server.wait_line(
            lambda line: "Done (" in line, 0, self.args.startup_timeout, self.stage
        )
        self.passed(self.stage + "-done", pid=self.server.process.pid, response=line)

    def observable(self, command, label, timeout=None):
        timeout = timeout or self.args.command_timeout
        deadline = min(self.deadline, time.monotonic() + timeout)
        while time.monotonic() < deadline:
            marker = "CI2_RESULT_" + uuid.uuid4().hex
            lines = self.server.command(command + " run say " + marker, timeout)
            if any("[Server] " + marker in line for line in lines):
                self.passed(label, response=lines)
                return
            time.sleep(0.2)
        raise TimeoutError(f"{label}: predicate remained false for {timeout}s")

    def chunk_ready(self, number):
        self.stage = f"boot-{number}-chunk"
        if number == 1:
            self.server.command("forceload add 32 32")
        else:
            lines = self.server.command("forceload query 32 32")
            if not any("marked for force loading" in line for line in lines):
                raise RuntimeError(f"persisted forceload missing: {lines}")
            self.passed("boot-2-forceload-persisted", response=lines)
        self.observable("execute if loaded 32 80 32", self.stage + "-loaded")

    def gametime(self):
        lines = self.server.command("time query gametime", self.args.command_timeout)
        for line in lines:
            found = re.search(r"The time is (\d+)", line)
            if found:
                return int(found[1])
        raise RuntimeError(f"gametime query failed: {lines}")

    def wait_ticks(self):
        self.stage = "live-ticks"
        start = self.gametime()
        deadline = min(self.deadline, time.monotonic() + self.args.command_timeout)
        while time.monotonic() < deadline:
            current = self.gametime()
            if current - start >= self.args.ticks:
                self.passed("live-ticks-observed", start=start, end=current, ticks=current - start)
                return
            time.sleep(0.2)
        raise TimeoutError(f"server did not advance {self.args.ticks} ticks")

    def read_uuid(self, selector):
        lines = self.server.command(f"data get entity {selector} UUID", self.args.command_timeout)
        for line in lines:
            found = re.search(r"\[I;\s*(-?\d+),\s*(-?\d+),\s*(-?\d+),\s*(-?\d+)\]", line)
            if found:
                value = 0
                for part in found.groups():
                    value = (value << 32) | (int(part) & 0xFFFFFFFF)
                return str(uuid.UUID(int=value)), lines
        raise RuntimeError(f"maid UUID query failed: {lines}")

    def identity(self, label):
        self.stage = label
        expected = self.report["uuid"]
        found, evidence = self.read_uuid(expected)
        if found != expected:
            raise RuntimeError(f"UUID mismatch: expected {expected}, found {found}")
        lines = self.server.command(f"data get entity {expected} Tags", self.args.command_timeout)
        if not any('"' + self.report["marker"] + '"' in line for line in lines):
            raise RuntimeError(f"maid marker mismatch: {lines}")
        self.passed(label, uuid=found, marker=self.report["marker"], response=evidence + lines)

    def create(self):
        self.stage = "create-maid"
        for command in (
            "difficulty peaceful", "gamerule doMobSpawning false",
            "gamerule doDaylightCycle false", "gamerule doWeatherCycle false",
            "time set day", "weather clear",
            "fill 32 79 32 47 87 47 minecraft:stone",
            "fill 33 80 33 46 86 46 minecraft:air",
            "fill 33 86 33 46 86 46 minecraft:sea_lantern",
        ):
            lines = self.server.command(command, self.args.command_timeout)
            if any(re.search(r"Unknown or incomplete command|Incorrect argument|"
                             r"That position is not loaded|Too many blocks", line) for line in lines):
                raise RuntimeError(f"safe-room command failed: {lines}")
            if command.startswith("fill ") and not any(
                re.search(r"Successfully filled \d+ block", line) for line in lines
            ):
                raise RuntimeError(f"safe-room fill not acknowledged: {lines}")
        self.passed("safe-room-ready", chunk=[2, 2], ai="enabled", spawn_animals=True)
        marker = self.report["marker"]
        self.server.command(
            'summon touhou_little_maid:maid 40 80 40 '
            f'{{Tags:["{marker}"],CustomName:\'{{"text":"CI2 Maid B"}}\'}}',
            self.args.command_timeout,
        )
        selector = f"@e[type=touhou_little_maid:maid,tag={marker},limit=1]"
        found, lines = self.read_uuid(selector)
        self.report["uuid"] = found
        self.passed("maid-created-uuid", uuid=found, marker=marker, response=lines)
        self.identity("maid-created-marker")
        self.wait_ticks()
        self.identity("maid-alive-after-ticks")

    def stop(self, number):
        self.stage = f"boot-{number}-save-stop"
        lines = self.server.command("save-all flush", self.args.command_timeout)
        if not any("Saved the game" in line for line in lines):
            raise RuntimeError(f"save-all not acknowledged: {lines}")
        self.passed(f"boot-{number}-saved", response=lines)
        self.server.send("stop")
        self.server.process.wait(timeout=min(self.args.stop_timeout, self.remaining()))
        self.server.reader.join(timeout=5)
        self.server.healthy()
        if self.server.process.returncode != 0:
            raise RuntimeError(f"normal stop exited {self.server.process.returncode}")
        if not any("Stopping server" in line for line in self.server.lines):
            raise RuntimeError("normal stop did not report Stopping server")
        self.passed(f"boot-{number}-stopped", exit_code=self.server.process.returncode)
        self.server.finish()
        self.server = None

    def execute(self):
        try:
            self.prepare()
            self.start(1)
            self.chunk_ready(1)
            self.create()
            self.stop(1)
            self.start(2)
            self.chunk_ready(2)
            self.observable(
                f"execute if entity {self.report['uuid']}", "boot-2-original-uuid-loaded"
            )
            self.identity("boot-2-original-uuid-marker")
            self.stop(2)
            self.report["status"] = "passed"
            self.passed("double-boot-smoke-passed", uuid=self.report["uuid"])
            return 0
        except (Exception, KeyboardInterrupt) as error:
            self.report.update(
                status="failed", failed_step=self.stage,
                last_passed=self.last_passed, error=f"{type(error).__name__}: {error}",
            )
            print(
                f"FAIL loader={self.args.loader} mc={self.args.minecraft_version} "
                f"version={self.args.loader_version} step={self.stage} "
                f"last_passed={self.last_passed} uuid={self.report['uuid']} "
                f"marker={self.report['marker']}: {error}", file=sys.stderr, flush=True,
            )
            if self.server:
                print("\n".join(self.server.lines[-25:]), file=sys.stderr)
            elif (self.run / "installer.log").exists():
                print("\n".join((self.run / "installer.log").read_text(
                    encoding="utf-8", errors="replace"
                ).splitlines()[-25:]), file=sys.stderr)
            return 1
        finally:
            try:
                if self.server:
                    self.server.finish()
            finally:
                self.write_report()
                self.events.close()


def main():
    # Windows 重定向输出也使用 UTF-8，与证据文件和服务端日志保持一致。
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8")

    def interrupted(signum, frame):
        raise KeyboardInterrupt(f"signal {signum}")

    signal.signal(signal.SIGTERM, interrupted)
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--loader", required=True, choices=PLATFORMS)
    parser.add_argument("--jar", required=True, type=Path, help="正式安装的 Self-Talk jar，不能是 thin")
    parser.add_argument("--tlm-jar", type=Path, help="原始 TLM 分发 jar；省略时从 Modrinth Maven 下载 1.5.3")
    parser.add_argument("--java", type=Path, help="JDK17/21 的 java 可执行文件")
    parser.add_argument("--minecraft-version", help="默认 Forge=1.20.1，NeoForge=1.21.1")
    parser.add_argument("--loader-version", help="默认 Forge=47.2.0，NeoForge=21.1.219")
    parser.add_argument("--run-dir", type=Path, help="必须不存在的隔离目录；默认工作目录 .XMTEMP 下")
    parser.add_argument("--installer-jar", type=Path, help="显式本地安装器缓存；核对官方 Maven SHA1")
    parser.add_argument("--libraries-cache", type=Path, help="显式 libraries 缓存；只复制与官方 SHA1 相符的依赖")
    parser.add_argument("--server-install", type=Path, help="显式官方专服安装目录，只复用 libraries")
    parser.add_argument("--source-revision", help="由构建方提供的源码 SHA，写入证据；不从 jar 猜测")
    parser.add_argument("--accept-eula", action="store_true", help="同意 Minecraft EULA 才运行专服")
    parser.add_argument("--install-timeout", type=int, default=240)
    parser.add_argument("--startup-timeout", type=int, default=180)
    parser.add_argument("--command-timeout", type=int, default=30)
    parser.add_argument("--stop-timeout", type=int, default=60)
    parser.add_argument("--max-runtime", type=int, default=900)
    parser.add_argument("--ticks", type=int, default=100)
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("--accept-eula is required: https://aka.ms/MinecraftEULA")
    if min(args.install_timeout, args.startup_timeout, args.command_timeout,
           args.stop_timeout, args.max_runtime, args.ticks) <= 0:
        parser.error("timeouts and ticks must be positive")
    mc, loader, _ = PLATFORMS[args.loader]
    args.minecraft_version = args.minecraft_version or mc
    args.loader_version = args.loader_version or loader
    if args.minecraft_version != mc:
        parser.error(f"this smoke supports {args.loader} Minecraft {mc}")
    args.jar = args.jar.resolve()
    if args.tlm_jar:
        args.tlm_jar = args.tlm_jar.resolve()
    args.java = args.java or Path(shutil.which("java") or "java")
    if args.java.is_file():
        args.java = args.java.resolve()
    args.run_dir = args.run_dir or Path(".XMTEMP") / ("smoke-" + uuid.uuid4().hex)
    if args.server_install and args.libraries_cache:
        parser.error("--server-install and --libraries-cache are alternatives")
    try:
        return Smoke(args).execute()
    except (OSError, ValueError) as error:
        print(f"FAIL setup: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
