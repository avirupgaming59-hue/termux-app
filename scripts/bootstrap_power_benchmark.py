#!/usr/bin/env python3
"""Static integrity and capability comparison for two APK-embedded Termux bootstraps."""
import argparse, collections, io, json, re, struct, subprocess, sys, zipfile
from pathlib import Path, PurePosixPath

ARM64 = 183
LINKER = "/system/bin/linker64"
REQUIRED_PKGS = {"apt", "dpkg", "bash", "coreutils", "ca-certificates", "termux-keyring",
                 "curl", "openssl", "zlib", "tar", "gzip", "xz-utils", "zstd", "unzip",
                 "nano", "procps", "grep", "sed", "findutils"}
REQUIRED_PATHS = {"bin/bash", "bin/apt", "bin/dpkg", "bin/curl", "bin/tar", "bin/gzip",
                  "bin/xz", "bin/zstd", "bin/unzip", "bin/grep", "bin/sed", "bin/awk",
                  "bin/find", "bin/ps", "bin/top", "bin/nano", "etc/apt/sources.list",
                  "var/lib/dpkg/status"}
PKG_RE = re.compile(r"^\s*([a-z0-9][a-z0-9+.-]*)(?::[a-z0-9-]+)?")

def check(ok, message):
    if not ok:
        raise RuntimeError(message)

def parse_status(raw):
    packages = {}
    for para in re.split(r"\n\s*\n", raw.decode("utf-8").strip()):
        fields, key = {}, None
        for line in para.splitlines():
            if line[:1] in (" ", "\t") and key:
                fields[key] += " " + line.strip()
            elif ": " in line:
                key, value = line.split(": ", 1)
                fields[key] = value
        if fields.get("Package"):
            check(fields["Package"] not in packages, "Duplicate dpkg record: " + fields["Package"])
            packages[fields["Package"]] = fields
    return packages

def dependency_errors(packages):
    installed, provided = set(packages), set()
    for fields in packages.values():
        for item in fields.get("Provides", "").split(","):
            match = PKG_RE.match(item)
            if match:
                provided.add(match.group(1))
    errors = []
    for name, fields in packages.items():
        for field in ("Pre-Depends", "Depends"):
            for clause in fields.get(field, "").split(","):
                alternatives = [m.group(1) for item in clause.split("|") if (m := PKG_RE.match(item))]
                if alternatives and not any(x in installed or x in provided for x in alternatives):
                    errors.append(f"{name}: {field}: {clause.strip()}")
    return errors

def elf_header(data, name):
    if len(data) < 64 or data[:4] != b"\x7fELF":
        return None
    check(data[4] == 2, f"Non-ELF64 object: {name}")
    endian = "<" if data[5] == 1 else ">"
    elf_type, machine = struct.unpack(endian + "HH", data[16:20])
    check(machine == ARM64, f"Wrong ELF machine {machine}: {name}")
    check(elf_type in (2, 3), f"Unexpected ELF type {elf_type}: {name}")
    phoff = struct.unpack(endian + "Q", data[32:40])[0]
    entsize, count = struct.unpack(endian + "HH", data[54:58])
    return endian, phoff, entsize, count

def inspect(apk_path, label):
    with zipfile.ZipFile(apk_path) as apk:
        check(apk.testzip() is None, f"{label} APK CRC error")
        key = "lib/arm64-v8a/libtermux-bootstrap.so"
        check(key in apk.namelist(), f"{label} has no ARM64 bootstrap")
        so = apk.read(key)
    check(elf_header(so[:128], key) is not None, "Bootstrap container is not an ARM64 ELF")
    with zipfile.ZipFile(io.BytesIO(so)) as archive:
        check(archive.testzip() is None, f"{label} bootstrap member CRC error")
        infos = archive.infolist()
        names = [item.filename for item in infos]
        name_set = set(names)
        check(len(name_set) == len(names), f"{label}: duplicate archive paths")
        for name in names:
            path = PurePosixPath(name)
            check(not path.is_absolute() and ".." not in path.parts, f"{label}: unsafe path {name}")
        check("SYMLINKS.txt" in name_set and "var/lib/dpkg/status" in name_set,
              f"{label}: bootstrap metadata missing")
        links = []
        for line in archive.read("SYMLINKS.txt").decode().splitlines():
            if not line:
                continue
            check("←" in line and "\0" not in line, f"{label}: malformed symlink line")
            target, link = line.split("←", 1)
            check(target.strip() and link.strip(), f"{label}: empty symlink component")
            links.append(link.removeprefix("./"))
        check(len(links) == len(set(links)), f"{label}: duplicate symlink destinations")

        packages = parse_status(archive.read("var/lib/dpkg/status"))
        wrong_arch = {n: p.get("Architecture") for n, p in packages.items()
                      if p.get("Architecture") not in ("aarch64", "all")}
        check(not wrong_arch, f"{label}: wrong package architectures {wrong_arch}")
        wrong_states = {n: p.get("Status") for n, p in packages.items()
                        if p.get("Status") != "install ok installed"}
        check(not wrong_states, f"{label}: not-installed package records {wrong_states}")
        unresolved = dependency_errors(packages)
        check(not unresolved, f"{label}: unresolved dependencies {unresolved[:10]}")
        missing = sorted(REQUIRED_PKGS - set(packages))
        check(not missing, f"{label}: missing required packages {missing}")

        paths = name_set | set(links)
        missing = sorted(REQUIRED_PATHS - paths)
        check(not missing, f"{label}: missing paths {missing}")
        sources = archive.read("etc/apt/sources.list").decode(errors="replace")
        check("stable main" in sources, f"{label}: no Termux stable/main source")
        check({"etc/tls/cert.pem", "etc/tls-3/cert.pem"} & paths, f"{label}: CA bundle missing")

        elf_count, executable_count = 0, 0
        interpreters, commands = collections.Counter(), set()
        for info in infos:
            mode = (info.external_attr >> 16) & 0xffff
            if mode & 0o111:
                executable_count += 1
            if info.filename.startswith("bin/") and info.filename.count("/") == 1 and not info.is_dir():
                commands.add(info.filename[4:])
            if info.is_dir() or info.file_size < 64:
                continue
            with archive.open(info) as stream:
                header = stream.read(128)
            parsed = elf_header(header, info.filename)
            if not parsed:
                continue
            endian, phoff, entsize, count = parsed
            elf_count += 1
            with archive.open(info) as stream:
                binary = stream.read()
            for index in range(count):
                offset = phoff + index * entsize
                if offset + entsize > len(binary):
                    break
                if struct.unpack(endian + "I", binary[offset:offset + 4])[0] == 3:
                    pos = struct.unpack(endian + "Q", binary[offset + 8:offset + 16])[0]
                    size = struct.unpack(endian + "Q", binary[offset + 32:offset + 40])[0]
                    interpreter = binary[pos:pos + size].split(b"\0")[0].decode(errors="replace")
                    interpreters[interpreter] += 1
        check(elf_count > 0, f"{label}: no ARM64 ELF payloads")
        unexpected = {k: v for k, v in interpreters.items() if k != LINKER}
        check(not unexpected, f"{label}: unexpected ELF interpreters {unexpected}")
        return {
            "label": label, "apk": apk_path.name, "bootstrap_library_bytes": len(so),
            "archive_entries": len(infos),
            "archive_uncompressed_bytes": sum(i.file_size for i in infos),
            "archive_compressed_bytes": sum(i.compress_size for i in infos),
            "symlink_count": len(links), "installed_package_count": len(packages),
            "packages": packages, "missing_dependency_count": len(unresolved),
            "elf_count": elf_count, "android_linker_binary_count": sum(interpreters.values()),
            "executable_file_count": executable_count, "bin_command_count": len(commands),
            "bin_commands": sorted(commands),
            "versions": {n: packages[n].get("Version") for n in
                         ("apt", "bash", "coreutils", "openssl", "openssl3",
                          "ca-certificates", "curl", "libcurl") if n in packages},
        }

def compare_versions(a, b):
    for operator, result in (("gt", 1), ("lt", -1), ("eq", 0)):
        if subprocess.run(["dpkg", "--compare-versions", a, operator, b]).returncode == 0:
            return result
    raise RuntimeError(f"Cannot compare package versions: {a} and {b}")

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--first-apk", type=Path, required=True)
    parser.add_argument("--current-apk", type=Path, required=True)
    parser.add_argument("--report-dir", type=Path, required=True)
    args = parser.parse_args()
    args.report_dir.mkdir(parents=True, exist_ok=True)
    first = inspect(args.first_apk, "First CI bootstrap")
    current = inspect(args.current_apk, "Current signed bootstrap")
    old_packages, new_packages = first["packages"], current["packages"]
    added = sorted(set(new_packages) - set(old_packages))
    removed = sorted(set(old_packages) - set(new_packages))
    newer, older, same = [], [], []
    for name in sorted(set(old_packages) & set(new_packages)):
        old_v, new_v = old_packages[name].get("Version", ""), new_packages[name].get("Version", "")
        result = compare_versions(new_v, old_v)
        target = newer if result > 0 else older if result < 0 else same
        target.append({"package": name, "first": old_v, "current": new_v})
    old_commands, new_commands = set(first["bin_commands"]), set(current["bin_commands"])
    result = "PASS" if not removed and not older else "FAIL"
    report = {
        "first": {k: v for k, v in first.items() if k != "packages"},
        "current": {k: v for k, v in current.items() if k != "packages"},
        "package_comparison": {"added": added, "removed": removed, "newer": newer, "older": older, "same": same},
        "command_comparison": {"added": sorted(new_commands - old_commands),
                               "removed": sorted(old_commands - new_commands)},
        "result": result,
        "limitations": ["No APK/AAB build or install was performed.",
          "Android/Bionic binaries were statically checked, not run on Ubuntu; device runtime speed/network performance is not claimed."],
    }
    (args.report_dir / "bootstrap-benchmark.json").write_text(json.dumps(report, indent=2))
    lines = [
        "# Termux Bootstrap Capability Benchmark", "", f"**Result: {result}**", "",
        "| Metric | First CI APK | Current signed APK |", "|---|---:|---:|",
        f"| Bootstrap library | {first['bootstrap_library_bytes']:,} B | {current['bootstrap_library_bytes']:,} B |",
        f"| Archive entries | {first['archive_entries']:,} | {current['archive_entries']:,} |",
        f"| Uncompressed payload | {first['archive_uncompressed_bytes']:,} B | {current['archive_uncompressed_bytes']:,} B |",
        f"| Installed packages | {first['installed_package_count']} | {current['installed_package_count']} |",
        f"| ARM64 ELF objects | {first['elf_count']} | {current['elf_count']} |",
        f"| Android-linker binaries | {first['android_linker_binary_count']} | {current['android_linker_binary_count']} |",
        f"| Top-level bin commands | {first['bin_command_count']} | {current['bin_command_count']} |",
        f"| Executable files | {first['executable_file_count']} | {current['executable_file_count']} |",
        "", "## Package comparison",
        f"- Added: **{len(added)}** — {', '.join(added) or 'none'}",
        f"- Removed: **{len(removed)}** — {', '.join(removed) or 'none'}",
        f"- Version upgrades: **{len(newer)}**", f"- Version downgrades: **{len(older)}**",
        f"- Unchanged versions: **{len(same)}**", "- Unresolved Depends/Pre-Depends: **0 in both**",
        "", "## Core versions",
    ]
    for name in ("apt", "bash", "coreutils", "curl", "openssl", "openssl3", "ca-certificates", "libcurl"):
        lines.append(f"- {name}: {first['versions'].get(name, 'not installed')} → {current['versions'].get(name, 'not installed')}")
    lines += ["", "## Added top-level commands", ", ".join(sorted(new_commands - old_commands)) or "None",
        "", "## Integrity checks", "- APK ZIP CRC and every bootstrap member CRC: PASS",
        "- ARM64 ELF64 architecture and Android linker path: PASS",
        "- dpkg records, architectures, dependency closure, required package/command inventory: PASS",
        "- APT stable/main source, TLS CA bundle, archive paths and symlink map consistency: PASS",
        "", "**Limitations:** runtime execution and real-device performance were not measured; Android/Bionic runtime is required.",
        "This workflow contains no Gradle or APK build steps."]
    (args.report_dir / "summary.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))
    return 0 if result == "PASS" else 1

if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as error:
        print("BENCHMARK FAILED:", error, file=sys.stderr)
        raise
