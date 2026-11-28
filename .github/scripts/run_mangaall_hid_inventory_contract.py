import subprocess
from pathlib import Path
targets = [p for p in Path("app/build/outputs/apk/debug").rglob("*.apk") if p.name == "app-debug.apk" or "universal" in p.name]
tests = list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
assert len(targets) == len(tests) == 1
for apk in targets + tests:
    subprocess.run(["adb","install","-r",str(apk)],check=True)
r = subprocess.run(["adb","shell","am","instrument","-w","-r","-e","class","eu.kanade.tachiyomi.data.tsuzuki.instrumentation.CanonicalHidInventoryAuditTest","app.tsuzuki.dev.test/androidx.test.runner.AndroidJUnitRunner"], text=True, capture_output=True, timeout=120)
print(r.stdout)
assert r.returncode == 0 and "INSTRUMENTATION_CODE: -1" in r.stdout and "OK (3 tests)" in r.stdout
