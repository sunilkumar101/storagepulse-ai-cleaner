"""Finds casts to Android classes that are newer than minSdk in a release APK/AAB.

A cast (check-cast) to a missing class crashes with NoClassDefFoundError. R8 can add such casts to
code that runs on every Android version, so this only shows up in minified builds on old phones.
Guarded code (SDK_INT checks) is listed too: look at new entries by hand.

Usage: python scripts/check_api_casts.py <apk|aab> [mapping.txt] [minSdk=26]
"""
import collections, glob, os, re, subprocess, sys, tempfile, zipfile

apk = sys.argv[1]
mapping = sys.argv[2] if len(sys.argv) > 2 else None
min_sdk = int(sys.argv[3]) if len(sys.argv) > 3 else 26
sdk = os.environ.get("ANDROID_HOME") or os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk")
dexdump = sorted(glob.glob(os.path.join(sdk, "build-tools", "36*", "dexdump*")))[-1]
api = sorted(glob.glob(os.path.join(sdk, "platforms", "android-36*", "data", "api-versions.xml")))[0]

newer = {}
for name, since in re.findall(r'<class name="([^"]+)" since="(\d+)', open(api, encoding="utf-8").read()):
    if int(since) > min_sdk:
        newer[f"L{name};"] = int(since)

names = {}
if mapping:
    for line in open(mapping, encoding="utf-8"):
        m = re.match(r"^(\S+) -> (\S+):$", line)
        if m:
            names[m[2]] = m[1]

found = collections.defaultdict(set)
with zipfile.ZipFile(apk) as z, tempfile.TemporaryDirectory() as tmp:
    for entry in z.namelist():
        if not entry.endswith(".dex"):
            continue
        path = z.extract(entry, tmp)
        cls = method = ""
        out = subprocess.Popen([dexdump, "-d", path], stdout=subprocess.PIPE, text=True, encoding="utf-8", errors="replace")
        for line in out.stdout:
            if "Class descriptor" in line:
                cls = line.split("'")[1][1:-1].replace("/", ".")
            elif re.match(r"\s+name\s+:", line):
                method = line.split("'")[1]
            elif "check-cast" in line:
                m = re.search(r"(L[^;]+;)", line)
                if m and m[1] in newer:
                    found[m[1]].add(f"{names.get(cls, cls)}.{method}")
for t, places in sorted(found.items()):
    print(f"{t} (API {newer[t]})")
    for p in sorted(places):
        print("   ", p)
print(len(found), "newer types are cast to")
