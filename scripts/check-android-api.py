#!/usr/bin/env python3
"""
Checks that the app's own code only uses platform classes and methods that exist on the oldest
Android version the app supports.

The network and engine modules are plain Kotlin/JVM (so that they can be tested on a PC), and
the JDK offers things that Android does not have. Lint does not look into such modules. This
script reads the finished APK instead of the sources: it lists everything the app's own classes
use from the platform and looks each use up in the android.jar of the oldest supported platform,
which is what such a phone offers to apps. Because it reads the compiled code, it sees what
really runs on the phone, after the build tools replaced what they can replace.

usage: check-android-api.py <apk> [--min-sdk 28] [--package io/github/madtreasures/slicy]
                            [--allow <file>]
       ANDROID_HOME (or ANDROID_SDK_ROOT) has to point to the Android SDK, and the platform of
       the minimum SDK has to be installed in it: sdkmanager "platforms;android-28"

The allow file lists uses that are known to be safe because the code checks the Android version
first: one per line, as printed by this script without the explanation in brackets, "#" starts
a comment.

exit status: 0 if everything is available, 1 otherwise
"""
import argparse
import glob
import os
import re
import struct
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile

PLATFORM_PREFIXES = (
    "java/", "javax/", "android/", "dalvik/", "org/json/", "org/w3c/", "org/xml/", "org/xmlpull/",
    "org/apache/http/", "sun/", "jdk/", "libcore/", "com/android/", "com/sun/",
)


def sdk_dir():
    for name in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(name):
            return os.environ[name]
    sys.exit("ANDROID_HOME is not set")


def newest(pattern, depth):
    """The match of the pattern with the highest version in the path element [depth] from the end."""
    def version(path):
        return [int(n) for n in re.findall(r"\d+", path.split(os.sep)[-depth])]

    found = sorted(glob.glob(pattern), key=version)
    if not found:
        sys.exit("not found: " + pattern)
    return found[-1]


class Hierarchy:
    """Classes with what they inherit from and the members they declare."""

    def __init__(self):
        self.supers = {}
        self.members = {}

    def add(self, name, supers, members):
        self.supers[name] = supers
        self.members[name] = members

    def __contains__(self, name):
        return name in self.supers

    def has_member(self, owner, kind, member):
        """Whether the class or something it inherits from declares the member."""
        seen = set()
        queue = [owner]
        while queue:
            current = queue.pop()
            if current in seen or current not in self.supers:
                continue
            seen.add(current)
            if (kind, member) in self.members[current]:
                return True
            queue.extend(self.supers[current])
        return False


def read_class_file(data):
    """Returns (name, supers, members) of a compiled Java class."""
    count = struct.unpack_from(">H", data, 8)[0]
    pool = [None] * count
    pos = 10
    index = 1
    while index < count:
        tag = data[pos]
        if tag == 1:  # text
            length = struct.unpack_from(">H", data, pos + 1)[0]
            pool[index] = data[pos + 3:pos + 3 + length].decode("utf-8", "replace")
            pos += 3 + length
        elif tag == 7:  # class: the index of its name
            pool[index] = struct.unpack_from(">H", data, pos + 1)[0]
            pos += 3
        elif tag in (5, 6):  # long and double take two entries
            pos += 9
            index += 1
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            pos += 5
        elif tag in (8, 16, 19, 20):
            pos += 3
        elif tag == 15:
            pos += 4
        else:
            raise ValueError("unknown constant %d" % tag)
        index += 1
    _, this, parent, interfaces = struct.unpack_from(">HHHH", data, pos)
    pos += 8
    supers = [pool[pool[i]] for i in struct.unpack_from(">%dH" % interfaces, data, pos)]
    pos += 2 * interfaces
    if parent:
        supers.append(pool[pool[parent]])
    members = set()
    for kind in ("field", "method"):
        number = struct.unpack_from(">H", data, pos)[0]
        pos += 2
        for _ in range(number):
            _, name, descriptor, attributes = struct.unpack_from(">HHHH", data, pos)
            pos += 8
            for _ in range(attributes):
                pos += 6 + struct.unpack_from(">I", data, pos + 2)[0]
            members.add((kind, pool[name] + (pool[descriptor] if kind == "method" else "")))
    return pool[pool[this]], supers, members


def read_platform(jar):
    platform = Hierarchy()
    with zipfile.ZipFile(jar) as archive:
        for name in archive.namelist():
            if name.endswith(".class"):
                platform.add(*read_class_file(archive.read(name)))
    return platform


class ApiLevels:
    """Since when classes and members of the platform exist: only used to explain a problem."""

    def __init__(self, path):
        self.classes = {}
        for cls in ET.parse(path).getroot().iter("class"):
            since = self.level(cls.get("since"), 1)
            members = {}
            supers = []
            for element in cls:
                if element.tag in ("method", "field"):
                    members[(element.tag, element.get("name"))] = (
                        self.level(element.get("since"), since), element.get("removed"))
                elif element.tag in ("extends", "implements"):
                    supers.append((element.get("name"), self.level(element.get("since"), since)))
            self.classes[cls.get("name")] = (since, members, supers, cls.get("removed"))

    @staticmethod
    def level(text, default):
        return int(float(text) + 0.999) if text else default  # "36.1" counts as 37

    def explain(self, owner, kind, member, min_sdk):
        entry = self.classes.get(owner)
        if entry is None:
            return "does not exist on Android"
        if entry[3]:
            return "was removed in API " + entry[3]
        if entry[0] > min_sdk:
            return "needs API %d" % entry[0]
        if member is None:
            return "is not part of API %d" % min_sdk
        best = None
        removed = None
        reached = {}
        queue = [(owner, 1)]
        while queue:
            current, path = queue.pop(0)
            if current not in self.classes or reached.get(current, 1 << 30) <= path:
                continue
            reached[current] = path
            since, members, supers, _ = self.classes[current]
            found = members.get((kind, member))
            if found is not None:
                if found[1]:
                    removed = found[1]
                else:
                    needed = max(found[0], path, since)
                    best = needed if best is None else min(best, needed)
            queue.extend((parent, max(path, edge)) for parent, edge in supers)
        if best is None:
            return "was removed in API " + removed if removed else "does not exist on Android"
        return "needs API %d" % best if best > min_sdk else "is not part of API %d" % min_sdk


CLASS = re.compile(r"^  Class descriptor  : 'L([^;]+);'")
SUPER = re.compile(r"^  Superclass        : 'L([^;]+);'")
SECTION = re.compile(r"^  (Interfaces|Static fields|Instance fields|Direct methods|Virtual methods)\s+-")
INTERFACE = re.compile(r"^    #\d+\s+: 'L([^;]+);'")
NAME = re.compile(r"^      name          : '(.*)'$")
DESCRIPTOR = re.compile(r"^      type          : '(.*)'$")
INVOKE = re.compile(r"\binvoke-[a-z\-/]+ \{[^}]*\}, (\[*L[^;]+;|\[+[A-Z])\.([^:]+):(\S+) //")
FIELD = re.compile(r"\b[is](?:get|put)[a-z\-]* [^,]+(?:, [^,]+)?, (L[^;]+;)\.([^:]+):(\S+) //")
TYPE = re.compile(r"\b(?:new-instance|check-cast|instance-of|const-class|new-array|filled-new-array[a-z/]*) [^/]*?(\[*L[^;]+;) //")
CATCH = re.compile(r"^\s+L([^;]+); -> 0x")
OTHER_CALL = re.compile(r"\b(invoke-polymorphic|invoke-custom|const-method-handle|const-method-type)")


def read_dex(dexdump, dex, package, app, uses, unsupported):
    """
    Adds the classes of a dex file to [app] and what the classes of [package] use to [uses] as
    (using class, kind, owner, member).
    """
    process = subprocess.Popen([dexdump, "-d", dex], stdout=subprocess.PIPE, text=True, errors="replace")
    current = None
    supers = members = None
    own = False
    section = ""
    name = None
    for line in process.stdout:
        if line.startswith("  "):  # the description of a class, not its code
            match = CLASS.match(line)
            if match:
                current = match.group(1)
                supers = []
                members = set()
                app.add(current, supers, members)
                own = current.startswith(package)
                section = ""
                continue
            if current is None:
                continue
            match = SUPER.match(line)
            if match:
                supers.append(match.group(1))
                if own:
                    uses.add((current, "class", match.group(1), None))
                continue
            match = SECTION.match(line)
            if match:
                section = match.group(1)
                continue
            if section == "Interfaces":
                match = INTERFACE.match(line)
                if match:
                    supers.append(match.group(1))
                    if own:
                        uses.add((current, "class", match.group(1), None))
                continue
            match = NAME.match(line)
            if match:
                name = match.group(1)
                if section.endswith("fields"):
                    members.add(("field", name))
                continue
            match = DESCRIPTOR.match(line)
            if match and name is not None:
                if section.endswith("methods"):
                    members.add(("method", name + match.group(1)))
                name = None
                continue
            if own:
                match = CATCH.match(line)
                if match:
                    uses.add((current, "class", match.group(1), None))
            continue
        if not own:
            continue
        match = INVOKE.search(line)
        if match:
            owner = match.group(1)
            if owner.startswith("["):  # a method of an array: those of Object
                owner = "Ljava/lang/Object;"
            uses.add((current, "method", owner[1:-1], match.group(2) + match.group(3)))
            continue
        match = FIELD.search(line)
        if match:
            uses.add((current, "field", match.group(1)[1:-1], match.group(2)))
            continue
        match = TYPE.search(line)
        if match:
            uses.add((current, "class", match.group(1).lstrip("[")[1:-1], None))
            continue
        match = OTHER_CALL.search(line)
        if match:
            unsupported.add((current, match.group(1)))
    process.wait()
    if process.returncode != 0:
        sys.exit("dexdump failed on " + dex)


def is_platform(name):
    return name.startswith(PLATFORM_PREFIXES)


def judge(platform, levels, app, kind, owner, member, min_sdk):
    """Returns (what was used, what is wrong with it) or None."""
    if is_platform(owner):
        if owner not in platform:
            return "class " + owner, levels.explain(owner, kind, None, min_sdk)
        if member is None or platform.has_member(owner, kind, member):
            return None
        return "%s %s.%s" % (kind, owner, member), levels.explain(owner, kind, member, min_sdk)
    if owner not in app:
        return "class " + owner, "is neither in the APK nor part of Android"
    if member is None:
        return None
    # a member used through a class of the app or of a library: find where it comes from
    seen = set()
    queue = [owner]
    roots = []
    while queue:
        current = queue.pop()
        if current in seen:
            continue
        seen.add(current)
        if is_platform(current):
            roots.append(current)
        elif current in app:
            if (kind, member) in app.members[current]:
                return None
            queue.extend(app.supers[current])
    if any(platform.has_member(root, kind, member) for root in roots):
        return None
    reasons = sorted(levels.explain(root, kind, member, min_sdk) for root in roots)
    needs = [reason for reason in reasons if reason.startswith("needs API")]
    return "%s %s.%s" % (kind, owner, member), (needs or reasons or ["cannot be found"])[0] + ", inherited"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("apk")
    parser.add_argument("--min-sdk", type=int, default=28)
    parser.add_argument("--package", default="io/github/madtreasures/slicy")
    parser.add_argument("--allow")
    args = parser.parse_args()

    allowed = {}
    if args.allow:
        with open(args.allow, encoding="utf-8") as file:
            for line in file:
                line = line.split("#")[0].strip()
                if line:
                    allowed[line] = False

    sdk = sdk_dir()
    jar = os.path.join(sdk, "platforms", "android-%d" % args.min_sdk, "android.jar")
    if not os.path.exists(jar):
        sys.exit('%s is missing: install it with  sdkmanager "platforms;android-%d"' % (jar, args.min_sdk))
    platform = read_platform(jar)
    levels = ApiLevels(newest(os.path.join(sdk, "platforms", "android-*", "data", "api-versions.xml"), 3))
    dexdump = newest(os.path.join(sdk, "build-tools", "*", "dexdump"), 2)

    app = Hierarchy()
    uses = set()
    unsupported = set()
    with tempfile.TemporaryDirectory() as tmp, zipfile.ZipFile(args.apk) as apk:
        for name in apk.namelist():
            if re.fullmatch(r"classes\d*\.dex", name):
                read_dex(dexdump, apk.extract(name, tmp), args.package, app, uses, unsupported)

    own = [name for name in app.supers if name.startswith(args.package)]
    if not own:
        sys.exit("no classes of the package found in " + args.apk)

    verdicts = {}
    problems = {}
    platform_uses = set()
    for user, kind, owner, member in uses:
        key = (kind, owner, member)
        if key not in verdicts:
            verdicts[key] = judge(platform, levels, app, kind, owner, member, args.min_sdk)
        if is_platform(owner):
            platform_uses.add(key)
        if verdicts[key] is not None:
            problems.setdefault(verdicts[key], set()).add(user)

    print("%d classes of %s checked against Android API %d (%d classes): %d different uses of the platform" % (
        len(own), args.package.replace("/", "."), args.min_sdk, len(platform.supers), len(platform_uses)))
    failed = 0
    for (what, problem) in sorted(problems):
        users = sorted(problems[(what, problem)])
        if what in allowed:
            allowed[what] = True
            note = ", allowed"
        else:
            failed += 1
            note = ""
        print("  %s  (%s%s)" % (what, problem, note))
        print("      used by " + ", ".join(users[:4]) + (" ..." if len(users) > 4 else ""))
    for user, what in sorted(unsupported):
        failed += 1
        print("  %s uses %s, which this script cannot follow" % (user, what))
    for what, used in sorted(allowed.items()):
        if not used:
            failed += 1
            print("  the allow file lists something that is not a problem (any more): " + what)
    if failed:
        print("%d problem(s)" % failed)
        return 1
    print("everything else exists there" if problems else "all of them exist there")
    return 0


if __name__ == "__main__":
    sys.exit(main())
