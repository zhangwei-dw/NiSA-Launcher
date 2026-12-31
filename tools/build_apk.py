import argparse
import re
from pathlib import Path
import shutil
import subprocess
import xml.etree.ElementTree as ElementTree
import zipfile


def run(arguments, **options):
    subprocess.run([str(argument) for argument in arguments], check=True, **options)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--build-tools", required=True, type=Path)
    parser.add_argument("--android-jar", required=True, type=Path)
    parser.add_argument("--java-home", required=True, type=Path)
    parser.add_argument("--preview", action="store_true")
    parser.add_argument("--preview-suffix", default="preview")
    parser.add_argument("--preview-label")
    # 预览包默认剥掉 HOME 分类（避免验收包抢系统桌面）；验收要“设为桌面”时加 --keep-home。
    parser.add_argument("--keep-home", action="store_true")
    # 预览包默认也剥掉 BootReceiver / AccStateReceiver；验收要“开机自启”时加 --keep-boot。
    parser.add_argument("--keep-boot", action="store_true")
    # 仅影响输出文件名（包名仍由 --preview-suffix 决定）：同名包直接覆盖安装，文件名带代号便于区分轮次。
    parser.add_argument("--apk-tag", default="")
    options = parser.parse_args()
    if not re.fullmatch(r"[a-z][a-z0-9_]*", options.preview_suffix):
        parser.error("preview suffix must be a lowercase package segment")
    project = Path(__file__).resolve().parents[1]
    source = project / "launcher/app/src/main"
    work = project / "launcher/build" / (options.preview_suffix if options.preview else "local")
    generated = work / "gen"
    objects = work / "obj"
    output = project / "launcher/build/out"
    if work.exists():
        shutil.rmtree(work)
    for directory in (generated, objects, output):
        directory.mkdir(parents=True, exist_ok=True)
    java = options.java_home / "bin/java"
    resources = generated / "resources.zip"
    manifest = ElementTree.parse(source / "AndroidManifest.xml")
    android = "{http://schemas.android.com/apk/res/android}"
    root = manifest.getroot()
    package = root.attrib["package"]
    version = root.attrib[android + "versionName"]
    if options.preview:
        root.set("package", package + "." + options.preview_suffix)
        root.set(android + "versionName", version + "-preview")
        application = root.find("application")
        application.set(android + "debuggable", "true")
        application.set(android + "label", options.preview_label or ("NiSA验收版" if options.preview_suffix == "preview" else "NiSA动态验收版"))
        for element in root.iter():
            name = element.get(android + "name", "")
            if name.startswith("."):
                element.set(android + "name", package + name)
        if not options.keep_home:
            for intent_filter in application.findall("activity/intent-filter"):
                for category in list(intent_filter.findall("category")):
                    if category.get(android + "name") in ("android.intent.category.HOME", "android.intent.category.DEFAULT"):
                        intent_filter.remove(category)
        if not options.keep_boot:
            for receiver in list(application.findall("receiver")):
                if receiver.get(android + "name", "").endswith(("BootReceiver", "AccStateReceiver")):
                    application.remove(receiver)
    ElementTree.register_namespace("android", "http://schemas.android.com/apk/res/android")
    manifest_path = work / "AndroidManifest.xml"
    manifest.write(manifest_path, encoding="utf-8", xml_declaration=True)
    run([options.build_tools / "aapt2", "compile", "--dir", source / "res", "-o", resources])
    base = work / "base.apk"
    run([options.build_tools / "aapt2", "link", "-I", options.android_jar,
         "--manifest", manifest_path, "--custom-package", package, "-o", base,
         "--java", generated, "--auto-add-overlay", resources])
    java_files = sorted((source / "java").rglob("*.java")) + list(generated.rglob("R.java"))
    run([options.java_home / "bin/javac", "-encoding", "UTF-8", "-source", "8", "-target", "8",
         "-bootclasspath", options.android_jar, "-d", objects] + java_files)
    classes = work / "classes.jar"
    with zipfile.ZipFile(classes, "w", zipfile.ZIP_DEFLATED) as archive:
        for compiled in objects.rglob("*.class"):
            archive.write(compiled, str(compiled.relative_to(objects)))
    run([java, "-cp", options.build_tools / "lib/d8.jar", "com.android.tools.r8.D8",
         "--min-api", "16", "--classpath", options.android_jar, "--output", work,
         classes])
    unsigned = work / "unsigned.apk"
    with zipfile.ZipFile(base) as original, zipfile.ZipFile(unsigned, "w", zipfile.ZIP_DEFLATED) as apk:
        for entry in original.infolist():
            apk.writestr(entry, original.read(entry.filename))
        apk.write(work / "classes.dex", "classes.dex")
        assets = source / "assets"
        if assets.exists():
            for asset in assets.rglob("*"):
                if asset.is_file() and asset.name != "changelog.txt":
                    apk.write(asset, "assets/" + str(asset.relative_to(assets)))
        apk.writestr("assets/changelog.txt", (project / "CHANGELOG.md").read_text())
        # 本地私有 Key（local.properties 已被 .gitignore 忽略）：只注入本地构建的 APK，不写源码/assets 目录
        amap_key = ""
        local_props = project / "local.properties"
        if local_props.is_file():
            for line in local_props.read_text(encoding="utf-8").splitlines():
                line = line.strip()
                if not line or line.startswith("#") or "=" not in line:
                    continue
                k, v = line.split("=", 1)
                if k.strip() == "amap.web.key":
                    amap_key = v.strip()
                    break
        if amap_key:
            apk.writestr("assets/local_amap_key.txt", amap_key)
    aligned = work / "aligned.apk"
    run([options.build_tools / "zipalign", "-f", "4", unsigned, aligned])
    key = project / "launcher/keystore/debug.keystore"
    key.parent.mkdir(exist_ok=True)
    if not key.exists():
        run([options.java_home / "bin/keytool", "-genkeypair", "-keystore", key,
             "-alias", "androiddebugkey", "-storepass", "android", "-keypass", "android",
             "-keyalg", "RSA", "-validity", "10000", "-dname", "CN=Android Debug,O=Android,C=US"])
    final = output / ("NiSA_" + version
                      + ("-" + options.preview_suffix if options.preview else "-local")
                      + ("-" + options.apk_tag if options.apk_tag else "") + ".apk")
    signer = [java, "-cp", options.build_tools / "lib/apksigner.jar", "com.android.apksigner.ApkSignerTool"]
    run(signer + ["sign", "--ks", key, "--ks-key-alias", "androiddebugkey", "--ks-pass",
                  "pass:android", "--key-pass", "pass:android", "--out", final, aligned])
    run(signer + ["verify", "--verbose", final])
    print(final)


if __name__ == "__main__":
    main()
