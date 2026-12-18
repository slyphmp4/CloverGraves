import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
from urllib.parse import urlparse

MOJANG = "https://piston-data.mojang.com/v1/objects/61082a6d523bb729ae1e775a0c3c74bdee576c27/server.jar"
MOJANG_SHA = "1b7108022d738aa558ae4834cc361f9fc0082f63b9d4962f21b191866e62465d"
PAPER_SHA = "28ba4b3342c4fe2396e8798ace8a924e61798cef0efbf4547244ba3d5a65864b"
AGENT = "CloverGraves/2.3.1 (https://github.com/slyphmp4/CloverGraves)"
PASS = "CLOVERGRAVES_COMPAT_SELFTEST_PASS"
FAILURES = (
    "CLOVERGRAVES_COMPAT_SELFTEST_FAIL", "grave storage could not be loaded",
    "Error occurred while enabling CloverGraves", "Error occurred while disabling CloverGraves",
    "Could not load 'plugins/CloverGraves", "Could not load plugin 'CloverGraves",
    "Mixin apply failed", "NoClassDefFoundError", "NoSuchMethodError", "AbstractMethodError", "Unsupported API version",
    "compatibility test cleanup failed", "grave storage shutdown failed", "failed to flush grave storage",
)


PAPER_BUILDS = {"26.2": 110, "26.3": 257}
CARDBOARD = {
    "26.2": ("26.2.27", "0.19.3", "0.161.0+26.2",
             "04289962aeeff84201afdf5b5d02e40a89acdff33fc00ccae4f06d6ddd1e938a"),
    "26.3": ("26.3.1", "0.20.1", "0.166.2+26.3",
             "3b9d4fee10978c2317ab3232100ddfaedd913f62d620ed59a11d4e8173ab2b68"),
    "26.4": ("26.4.1", "0.20.1", "0.169.3+26.4",
             "518486d3156979914e6d65e08733d67fad05c4fbb6cbaf2622fc6ee3667ea8dc"),
}
INSTALLER = "https://maven.fabricmc.net/net/fabricmc/fabric-installer/1.1.2/fabric-installer-1.1.2.jar"


def curl(url, *args):
    return subprocess.check_output(
        ["curl", "--fail", "--silent", "--show-error", "--location", "--proto", "=https",
         "--retry", "3", "--max-time", "180", "--user-agent", AGENT, *args, url])


def download(path, url, expected, algorithm="sha256"):
    path.parent.mkdir(parents=True, exist_ok=True)
    curl(url, "--output", str(path))
    with path.open("rb") as stream:
        actual = hashlib.file_digest(stream, algorithm).hexdigest()
    if actual != expected:
        raise RuntimeError(f"Unexpected {algorithm} for {path.name} ({actual})")


def maven_download(path, url):
    checksum = curl(url + ".sha1").decode("ascii").strip().split()[0].lower()
    if len(checksum) != 40 or any(c not in "0123456789abcdef" for c in checksum):
        raise RuntimeError(f"Invalid Maven checksum for {url}")
    download(path, url, checksum, "sha1")


def mojang_download(path, version):
    if version == "26.4":
        download(path, MOJANG, MOJANG_SHA)
        return
    manifest = json.loads(curl("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"))
    entry = next(v for v in manifest["versions"] if v["id"] == version)
    if urlparse(entry["url"]).hostname not in ("piston-meta.mojang.com", "launchermeta.mojang.com"):
        raise RuntimeError("Unexpected Mojang version metadata host")
    raw = curl(entry["url"])
    if hashlib.sha1(raw).hexdigest() != entry["sha1"]:
        raise RuntimeError("Mojang version metadata checksum mismatch")
    server = json.loads(raw)["downloads"]["server"]
    if urlparse(server["url"]).hostname not in ("piston-data.mojang.com", "launcher.mojang.com"):
        raise RuntimeError("Unexpected Mojang server download host")
    download(path, server["url"], server["sha1"], "sha1")


def install(folder, platform, version):
    if version not in CARDBOARD:
        raise ValueError(version)
    if platform == "paper":
        mojang_download(folder / f"cache/mojang_{version}.jar", version)
        if version == "26.4":
            download(folder / "paper.jar", f"https://fill-data.papermc.io/v1/objects/{PAPER_SHA}/paper-26.4-70.jar",
                     PAPER_SHA)
        else:
            builds = json.loads(curl(f"https://fill.papermc.io/v3/projects/paper/versions/{version}/builds"))
            build = next(b for b in builds if b["id"] == PAPER_BUILDS[version] and b["channel"] == "STABLE")
            asset = build["downloads"]["server:default"]
            if urlparse(asset["url"]).hostname != "fill-data.papermc.io":
                raise RuntimeError("Unexpected Paper download host")
            download(folder / "paper.jar", asset["url"], asset["checksums"]["sha256"])
        return "paper.jar"
    if platform == "purpur":
        if version != "26.3":
            raise ValueError("Purpur smoke is pinned to 26.3 build 2662")
        mojang_download(folder / f"cache/mojang_{version}.jar", version)
        base = "https://api.purpurmc.org/v2/purpur/26.3/2662"
        build = json.loads(curl(base))
        download(folder / "purpur.jar", base + "/download", build["md5"], "md5")
        return "purpur.jar"
    if platform != "cardboard":
        raise ValueError(platform)
    cardboard, loader, fabric_api, checksum = CARDBOARD[version]
    if version == "26.4":
        mojang_download(folder / f".fabric/server/{version}-server.jar", version)
        download(folder / "fabric-server-launch.jar",
                 "https://meta.fabricmc.net/v2/versions/loader/26.4/0.20.1/1.1.2/server/jar",
                 "c77571c34e23b273e7e974826b001ab6452feb9077f5b70db947ded06438e8f0")
        download(folder / "mods/fabric-api.jar",
                 "https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.169.3+26.4/fabric-api-0.169.3+26.4.jar",
                 "53b9c4db99453483854381d6147f1ae4865aed50c348a38c3108765e04cdf926")
    else:
        maven_download(folder / "fabric-installer.jar", INSTALLER)
        mojang_download(folder / "server.jar", version)
        subprocess.run(["java", "-jar", "fabric-installer.jar", "server", "-mcversion", version,
                        "-loader", loader, "-dir", str(folder)], cwd=folder, check=True, timeout=180)
        api_url = f"https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/{fabric_api}/fabric-api-{fabric_api}.jar"
        maven_download(folder / "mods/fabric-api.jar", api_url)
    download(folder / "mods/Cardboard.jar",
             f"https://github.com/slyphmp4/Cardboard/releases/download/v{cardboard}/Cardboard-{cardboard}.jar",
             checksum)
    return "fabric-server-launch.jar"


def run(folder, platform, version):
    jar = install(folder, platform, version)
    plugin, = [p for p in Path("build/libs").glob("CloverGraves-*.jar") if not p.name.endswith("-unshaded.jar")]
    (folder / "plugins").mkdir()
    shutil.copyfile(plugin, folder / "plugins/CloverGraves.jar")
    (folder / "eula.txt").write_text("eula=true\n")
    (folder / "server.properties").write_text(
        "server-ip=127.0.0.1\nserver-port=0\nonline-mode=false\nwhite-list=true\n"
        "view-distance=3\nsimulation-distance=3\npause-when-empty-seconds=0\ngenerate-structures=false\n"
    )
    log = Path(f"clovergraves-{platform}-{version}.log")
    args = ["java", "-Xmx2G", "-Dclovergraves.compatTest=true", "-jar", jar, "nogui"]
    with log.open("w") as stream:
        server = subprocess.Popen(args, cwd=folder, stdin=subprocess.PIPE, stdout=stream, stderr=subprocess.STDOUT)
        try:
            for _ in range(300):
                text = log.read_text(errors="replace")
                if server.poll() is not None or any(marker in text for marker in FAILURES):
                    raise RuntimeError(f"{platform} failed to start cleanly")
                if "Done (" in text and PASS in text:
                    break
                time.sleep(1)
            else:
                raise TimeoutError(f"{platform} did not finish its CloverGraves self-test")
        finally:
            if server.poll() is None:
                try:
                    server.communicate(b"stop\n", timeout=60)
                except subprocess.TimeoutExpired:
                    server.kill()
                    server.wait()
                    raise
    text = log.read_text(errors="replace")
    if server.returncode or "Disabling CloverGraves" not in text or any(marker in text for marker in FAILURES):
        raise RuntimeError(f"{platform} failed to stop cleanly")
    print(f"{platform} {version} passed plugin startup, self-test and shutdown")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as work:
        run(Path(work), sys.argv[1], sys.argv[2])
