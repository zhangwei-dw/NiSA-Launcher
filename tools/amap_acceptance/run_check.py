import argparse
import os
from pathlib import Path
import shutil
import subprocess
import zipfile


def env_path(name):
    value = os.environ.get(name)
    return Path(value) if value else None


def run(arguments, **options):
    return subprocess.run([str(argument) for argument in arguments], check=True, **options)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--device", help="ADB serial, if more than one device is connected")
    parser.add_argument("--build-tools", type=Path,
                        default=env_path("ANDROID_BUILD_TOOLS"))
    parser.add_argument("--android-jar", type=Path,
                        default=env_path("ANDROID_JAR"))
    parser.add_argument("--java-home", type=Path,
                        default=env_path("JAVA_HOME"))
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--baseline", action="store_true")
    mode.add_argument("--observe", choices=("cold", "foreground", "background"))
    options = parser.parse_args()
    source = Path(__file__).resolve().parent
    project = source.parents[1]
    work = project / "launcher/build/acceptance/amap-r4"
    work.mkdir(parents=True, exist_ok=True)
    objects = work / "obj"
    if objects.exists():
        shutil.rmtree(objects)
    objects.mkdir(exist_ok=True)
    build = options.build_tools
    android = options.android_jar
    java_home = options.java_home
    if build is None or android is None or java_home is None:
        parser.error("set --build-tools, --android-jar and --java-home, or ANDROID_BUILD_TOOLS, ANDROID_JAR and JAVA_HOME")
    java = java_home / "bin"
    compiled = project / "launcher/build/local/classes.jar"
    package = "io.github.ybshayu.ns.amapcheck"
    prefix = "before" if options.baseline else "after"
    run([java / "javac", "-encoding", "UTF-8", "-source", "8", "-target", "8",
         "-bootclasspath", android, "-classpath", compiled, "-d", objects, source / "InteropCheck.java"])
    with zipfile.ZipFile(work / "checks.jar", "w") as archive:
        test_classes = objects / "io/github/ybshayu/ns/amapcheck"
        for path in test_classes.rglob("*.class"):
            archive.write(path, str(path.relative_to(objects)))
    run([java / "java", "-cp", build / "lib/d8.jar", "com.android.tools.r8.D8",
         "--min-api", "19", "--classpath", android, "--output", work, compiled, work / "checks.jar"])
    run([build / "aapt2", "link", "-I", android, "--manifest", source / "AndroidManifest.xml",
         "--custom-package", "io.github.ybshayu.ns", "--auto-add-overlay", "-o", work / "base.apk",
         project / "launcher/build/local/gen/resources.zip"])
    with zipfile.ZipFile(work / "base.apk") as base, zipfile.ZipFile(
            work / "unsigned.apk", "w", zipfile.ZIP_DEFLATED) as output:
        for entry in base.infolist():
            output.writestr(entry, base.read(entry.filename))
        output.write(work / "classes.dex", "classes.dex")
    run([build / "zipalign", "-f", "4", work / "unsigned.apk", work / "aligned.apk"])
    run([java / "java", "-cp", build / "lib/apksigner.jar", "com.android.apksigner.ApkSignerTool",
         "sign", "--ks", project / "launcher/keystore/debug.keystore", "--ks-pass", "pass:android",
         "--key-pass", "pass:android", "--out", work / "amap-check.apk", work / "aligned.apk"])
    adb = ["adb"] + (["-s", options.device] if options.device else [])
    run(adb + ["install", "-r", work / "amap-check.apk"])
    if options.observe:
        adb_shell = adb + ["shell"]

        def top_activity():
            activities = run(adb_shell + ["dumpsys", "activity", "activities"], stdout=subprocess.PIPE, text=True)
            return next((line.strip() for line in activities.stdout.splitlines()
                         if "topResumedActivity=" in line or "mResumedActivity:" in line), "unknown")

        before = top_activity()
        observation = run(adb_shell + ["am", "instrument", "-w", "-r", "-e", "observe", options.observe,
                                 package + "/" + package + ".InteropCheck"], stdout=subprocess.PIPE, text=True)
        result = before + "\n" + observation.stdout + "\n" + top_activity() + "\n"
        (work / ("observe-" + options.observe + ".txt")).write_text(result)
        print(result)
        if "received=" not in result:
            raise SystemExit("Missing observation report")
        return
    execution = run(adb + ["shell", "am", "instrument", "-w", "-r",
                     package + "/" + package + ".InteropCheck"],
                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    (work / (prefix + "-instrumentation.txt")).write_text(execution.stdout)
    report = run(adb + ["exec-out", "run-as", package,
                  "cat", "files/amap-check.txt"], stdout=subprocess.PIPE)
    (work / (prefix + "-checks.txt")).write_bytes(report.stdout)
    print(execution.stdout)
    expected = "result=FAIL" if options.baseline else "result=PASS"
    if expected not in execution.stdout:
        raise SystemExit("Unexpected result; see " + str(work / (prefix + "-checks.txt")))
    if not options.baseline:
        for name in ("standard-navigation", "modified-cruise", "three-lights-after-single", "cruise-red-three",
                     "navigation-combined", "cruise-lanes-cards",
                     "cruise-lanes-information", "cruise-lanes-minimal"):
            capture = run(adb + ["exec-out", "run-as", package,
                           "cat", "files/amapcheck/" + name + ".png"], stdout=subprocess.PIPE)
            (work / (name + ".png")).write_bytes(capture.stdout)
    print(work / (prefix + "-checks.txt"))


if __name__ == "__main__":
    main()
