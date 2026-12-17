#!/usr/bin/env python3
"""
Rewrites a built APK in the classic layout before it is signed again: AndroidManifest.xml first, then the code
and resources, then everything else; the old signature files and Gradle's build-info entries left out. Simple file
viewers (the ICC's, browsing a phone over MTP) recognise an APK by its first entries and its META-INF/MANIFEST.MF
(the v1 signature), and show Gradle's default layout as a plain file.

    repack.py <in.apk> <out-unsigned.apk>

Then: zipalign -p -f 4, and apksigner sign --min-sdk-version 21 (so the v1 signature is written too).
Each entry keeps its own compression (resources.arsc and native libraries stay stored).
"""
import re
import sys
import zipfile

DROP = re.compile(r"^META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC)|com/android/build/gradle/app-metadata\.properties|version-control-info\.textproto)$")


def rank(name: str) -> tuple:
    if name == "AndroidManifest.xml":
        return (0, name)
    if re.fullmatch(r"classes\d*\.dex", name):
        return (1, len(name), name)          # classes.dex before classes2.dex ... classes10.dex
    if name == "resources.arsc":
        return (2, name)
    return (3, name)


def main(src: str, dst: str) -> None:
    with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w") as zout:
        entries = [i for i in zin.infolist() if not DROP.match(i.filename)]
        names = [i.filename for i in entries]
        if "AndroidManifest.xml" not in names:
            sys.exit(f"{src}: no AndroidManifest.xml")
        for info in sorted(entries, key=lambda i: rank(i.filename)):
            out = zipfile.ZipInfo(info.filename, date_time=info.date_time)
            out.compress_type = info.compress_type
            out.external_attr = info.external_attr
            zout.writestr(out, zin.read(info.filename))


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
