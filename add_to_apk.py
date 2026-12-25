import sys, zipfile, pathlib
apk, dex, libdir = sys.argv[1], sys.argv[2], pathlib.Path(sys.argv[3])
with zipfile.ZipFile(apk, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
    for so in sorted(libdir.glob("*.so")):
        z.write(str(so), "lib/armeabi-v7a/" + so.name)
        print("added", so.name)
print("done", apk)
