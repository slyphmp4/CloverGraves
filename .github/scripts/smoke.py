import hashlib
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time

MOJANG = "https://piston-data.mojang.com/v1/objects/61082a6d523bb729ae1e775a0c3c74bdee576c27/server.jar"
MOJANG_SHA = "1b7108022d738aa558ae4834cc361f9fc0082f63b9d4962f21b191866e62465d"
PAPER_SHA = "28ba4b3342c4fe2396e8798ace8a924e61798cef0efbf4547244ba3d5a65864b"
AGENT = "CloverGraves/2.3.0 (https://github.com/slyphmp4/CloverGraves)"
PASS = "CLOVERGRAVES_CARDBOARD_26_4_SELFTEST_PASS"
FAILURES = (
    "CLOVERGRAVES_CARDBOARD_26_4_SELFTEST_FAIL", "grave storage could not be loaded",
    "Error occurred while enabling CloverGraves", "Error occurred while disabling CloverGraves",
    "Could not load 'plugins/CloverGraves", "Mixin apply failed", "NoClassDefFoundError",
    "compatibility test cleanup failed", "grave storage shutdown failed", "failed to flush grave storage",
)


def download(path, url, expected):
    path.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(["curl", "--fail", "--silent", "--show-error", "--location", "--proto", "=https",
                    "--retry", "3", "--max-time", "180", "--user-agent", AGENT, "--output", str(path), url],
                   check=True)
    with path.open("rb") as stream:
        actual = hashlib.file_digest(stream, "sha256").hexdigest()
    if actual != expected:
        raise RuntimeError(f"Unexpected SHA-256 for {path.name} ({actual})")


def install(folder, platform):
    if platform == "paper":
        download(folder / "cache/mojang_26.4.jar", MOJANG, MOJANG_SHA)
        download(folder / "paper.jar", f"https://fill-data.papermc.io/v1/objects/{PAPER_SHA}/paper-26.4-70.jar",
                 PAPER_SHA)
        return "paper.jar"
    if platform != "cardboard":
        raise ValueError(platform)
    download(folder / ".fabric/server/26.4-server.jar", MOJANG, MOJANG_SHA)
    download(folder / "fabric-server-launch.jar",
             "https://meta.fabricmc.net/v2/versions/loader/26.4/0.20.1/1.1.2/server/jar",
             "c77571c34e23b273e7e974826b001ab6452feb9077f5b70db947ded06438e8f0")
    download(folder / "mods/fabric-api.jar",
             "https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.169.3+26.4/fabric-api-0.169.3+26.4.jar",
             "53b9c4db99453483854381d6147f1ae4865aed50c348a38c3108765e04cdf926")
    download(folder / "mods/Cardboard.jar",
             "https://github.com/slyphmp4/Cardboard/releases/download/v26.4.0/Cardboard-26.4.0.jar",
             "f94c2ddaaab8b353b2f68a72baddd1817b2c2e40b78f3209871379ef4fbf32d2")
    return "fabric-server-launch.jar"


def run(folder, platform):
    jar = install(folder, platform)
    plugin, = [p for p in Path("build/libs").glob("CloverGraves-*.jar") if not p.name.endswith("-unshaded.jar")]
    (folder / "plugins").mkdir()
    shutil.copyfile(plugin, folder / "plugins/CloverGraves.jar")
    (folder / "eula.txt").write_text("eula=true\n")
    (folder / "server.properties").write_text(
        "server-ip=127.0.0.1\nserver-port=0\nonline-mode=false\nwhite-list=true\n"
        "view-distance=3\nsimulation-distance=3\npause-when-empty-seconds=0\ngenerate-structures=false\n"
    )
    log = Path(f"clovergraves-{platform}.log")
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
    print(f"{platform} 26.4 passed plugin startup, self-test and shutdown")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as work:
        run(Path(work), sys.argv[1])
