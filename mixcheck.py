"""Check Polarium's mixin hooks against Minecraft versions, without starting the game.

Usage (from anywhere, JDK on JAVA_HOME):
    python mixcheck.py 26.2 26.1.2 ...
Each version must have been compiled once (./gradlew compileJava
-Pminecraft_version=<version>), so its preprocessed sources and Loom's named
jar exist.

Prints, per version, every hooked method, accessor, INVOKE target and
@Shadow member that doesn't exist, and every INVOKE target the hooked method
never calls: each of those crashes the game at startup (or silently does
nothing). Mixins a version leaves out of polarium.mixins.json are skipped when
the expanded config is available. Exit code 1 if anything is wrong.
"""
import glob
import json
import os
import re
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
JAVAP = os.path.join(os.environ.get("JAVA_HOME", ""), "bin", "javap")
LOOM = os.path.expanduser("~/.gradle/caches/fabric-loom/minecraftMaven/net/minecraft")
# javap only lists declared members. Bound the search for inherited members.
MAX_SUPERS = 6
METHOD = re.compile(r'\bmethod\s*=\s*("[^"]*"|\w+|\{[^}]*\})')


def resolve_selector(token, consts):
    """A quoted method selector or a local String constant."""
    return token[1:-1] if token.startswith('"') else consts.get(token)


def jar_for(version):
    found = glob.glob(f"{LOOM}/minecraft-merged-deobf/{version}/*.jar") + glob.glob(f"{LOOM}/minecraft-merged/{version}-loom*/*.jar")
    found += glob.glob(f"{LOOM}/minecraft-merged-legacy-intermediary-1-v2/{version}-*/*.jar")
    found = [j for j in found if not j.endswith("-sources.jar")]
    return found[0] if found else None


class Jar:
    def __init__(self, path):
        self.path = path
        self.members_cache = {}
        self.code_cache = {}

    def members(self, cls):
        if cls not in self.members_cache:
            out = subprocess.run([JAVAP, "-cp", self.path, "-p", "-s", cls], capture_output=True, text=True).stdout
            self.members_cache[cls] = out
        return self.members_cache[cls]

    def hierarchy(self, cls):
        """The class and the superclasses and interfaces visible in the game jar."""
        yield cls
        seen = {cls}
        frontier = [cls]
        for _ in range(MAX_SUPERS):
            parents = []
            for child in frontier:
                header = self.members(child).split("{", 1)[0]
                # Type-parameter bounds also use "extends" in javap's output.
                while True:
                    erased = re.sub(r"<[^<>]*>", "", header)
                    if erased == header:
                        break
                    header = erased
                for clause in re.findall(r"\b(?:extends|implements) ([\w.$]+(?:,\s*[\w.$]+)*)", header):
                    for parent in clause.strip().split(","):
                        parent = parent.strip()
                        if parent.startswith(("net.minecraft.", "com.mojang.")) and parent not in seen:
                            seen.add(parent)
                            parents.append(parent)
                            yield parent
            if not parents:
                break
            frontier = parents

    def has_member(self, cls, name):
        if name == "<init>":
            # javap lists constructors by the class's own name.
            simple = cls.split(".")[-1].split("$")[-1]
            return re.search(r"[ .$]" + re.escape(simple) + r"\(", self.members(cls)) is not None
        pat = re.compile(r"[ .]" + re.escape(name) + r"(\(|;)")
        return any(pat.search(self.members(c)) for c in self.hierarchy(cls))

    def body(self, cls, method):
        if cls not in self.code_cache:
            self.code_cache[cls] = subprocess.run([JAVAP, "-cp", self.path, "-p", "-c", cls], capture_output=True, text=True).stdout
        name = method.split("(")[0]
        return "\n".join(re.findall(r"\n  [^\n]*[ .]" + re.escape(name) + r"\([^\n]*\n(.*?)\n\n", self.code_cache[cls], re.S))


def active_mixins(version):
    """Mixin names this version's expanded config lists, or None when unknown."""
    build = build_dir(version)
    legacy = os.path.basename(os.path.dirname(build)) == "legacy"
    config = "polarium-legacy.mixins.json" if legacy else "polarium.mixins.json"
    path = os.path.join(build, "resources", "main", config)
    pre = os.path.join(build, "preprocessed", version)
    if not os.path.isfile(path) or not os.path.isdir(pre):
        return None
    if os.path.getmtime(path) < os.path.getmtime(pre):
        # The expanded config is from another version's build.
        return None
    try:
        with open(path, encoding="utf-8") as config_file:
            config = json.load(config_file)
        return set(config.get("client", []) + config.get("mixins", []))
    except ValueError:
        return None


def build_dir(version):
    legacy = glob.glob(f"{LOOM}/minecraft-merged-legacy-intermediary-1-v2/{version}-*/*.jar")
    return os.path.join(HERE, "legacy", "build") if legacy else os.path.join(HERE, "build")


def check(version):
    jar_path = jar_for(version)
    build = build_dir(version)
    package = ["com", "arcticlauncher", "polarium"]
    if os.path.basename(os.path.dirname(build)) == "legacy":
        package.append("legacy")
    src_dir = os.path.join(build, "preprocessed", version, "java", *package, "mixin")
    if not jar_path or not os.path.isdir(src_dir):
        print(f"{version}: compile it first (no named jar or preprocessed sources)")
        return 1
    jar = Jar(jar_path)
    listed = active_mixins(version)
    problems = []
    for path in sorted(glob.glob(os.path.join(src_dir, "*.java"))):
        f = os.path.basename(path)
        src = open(path, encoding="utf-8").read()
        m = re.search(r"@Mixin\(([\w.]+)\.class\)", src)
        target_name = re.search(r'@Mixin\(targets\s*=\s*"([\w.$]+)"\)', src)
        if not m and not target_name:
            continue
        if listed is not None and f[:-5] not in listed:
            continue
        imports = dict((i.group(2), i.group(1) + "." + i.group(2))
                       for i in re.finditer(r"import ((?:net\.minecraft|com\.mojang)[\w.]*)\.(\w+);", src))
        target = (m or target_name).group(1)
        cls = imports.get(target.split(".")[0], target)
        if "." in target and target.split(".")[0] in imports:
            cls = imports[target.split(".")[0]] + "$" + ".".join(target.split(".")[1:]).replace(".", "$")
        if not jar.members(cls):
            problems.append(f"{f}: target class missing {cls}")
            continue
        consts = dict(re.findall(r'\bString\s+(\w+)\s*=\s*"([^"]*)"\s*;', src))
        for value in METHOD.findall(src):
            for token in re.findall(r'"[^"]*"|\w+', value):
                method = resolve_selector(token, consts)
                if method is None:
                    problems.append(f"{f}: unresolved method selector {token}")
                elif not jar.has_member(cls, method.split("(")[0]):
                    problems.append(f"{f}: method {method} missing in {cls}")
        for acc in re.findall(r'@(?:Accessor|Invoker)\("(\w+)"\)', src):
            if not jar.has_member(cls, acc):
                problems.append(f"{f}: member {acc} missing in {cls}")
        for shadow in re.finditer(r"@Shadow[^;{]*?\s(\w+)\s*(?:;|\()", src):
            if not jar.has_member(cls, shadow.group(1)):
                problems.append(f"{f}: shadow {shadow.group(1)} missing in {cls}")
        for owner, name in re.findall(r'target\s*=\s*"L([\w/$]+);([\w<>$]+)\(', src):
            if not owner.startswith(("net/minecraft", "com/mojang")):
                # Netty, LWJGL and the JDK aren't in the game jar.
                continue
            owner_cls = owner.replace("/", ".")
            if not jar.members(owner_cls):
                problems.append(f"{f}: target class missing {owner}")
            elif not jar.has_member(owner_cls, name):
                problems.append(f"{f}: target {owner}.{name} missing")
        for ann in re.finditer(r"@(?:Inject|Redirect|ModifyArg|ModifyArgs|ModifyVariable|WrapOperation)\((.*?)\)\n\s*(?://[^\n]*\n\s*)*(?:private|public|protected)([^{;]*)", src, re.S):
            a = ann.group(1)
            mm = METHOD.search(a)
            method = resolve_selector(mm.group(1), consts) if mm else None
            if not method:
                continue
            # @Local(argsOnly = true) needs the hooked method to take an argument of that type.
            for arg in re.findall(r"@Local\(argsOnly\s*=\s*true\)\s*(?:final\s+)?([\w.$]+)", ann.group(2)):
                hooked = method.split("(")[0]
                simple = arg.split(".")[-1]
                params = [p for c in jar.hierarchy(cls)
                          for p in re.findall(r"\n  [^\n]*[ .]" + re.escape(hooked) + r"\(([^)]*)\)", jar.members(c))]
                if params and not any(re.search(r"(^|[.$ ,])" + re.escape(simple) + r"($|[ ,])", p) for p in params):
                    problems.append(f"{f}: {hooked} takes no {simple} argument (@Local argsOnly)")
            tm = re.search(r'value\s*=\s*"INVOKE"[^)]*?target\s*=\s*(?:"([^"]+)"|(\w+))', a, re.S)
            if not tm:
                continue
            invoke = tm.group(1) or consts.get(tm.group(2), "?")
            tn = re.match(r"L([\w/$]+);([\w<>$]+)(\(.*)", invoke)
            if not tn:
                continue
            owner, name, desc = tn.groups()
            body = jar.body(cls, method)
            # javap quotes constructor names: Owner."<init>":(...)V
            called = r'"?' + re.escape(name) + r'"?:' + re.escape(desc)
            # javap omits the owner on calls to the class itself. Another class's
            # update() in the same method must not hide a changed Gui.update signature.
            qualified = re.escape(owner) + r"\." + called
            local = owner.replace("/", ".") == cls and re.search(r"Method " + called, body)
            if body and not re.search(qualified, body) and not local:
                problems.append(f"{f}: {method} never calls {owner}.{name}{desc}")
    problems = list(dict.fromkeys(problems))
    for p in problems:
        print(f"{version}: {p}")
    print(f"{version}: {'OK' if not problems else str(len(problems)) + ' problem(s)'}")
    return 1 if problems else 0


def main():
    versions = sys.argv[1:]
    if not versions:
        print(__doc__)
        sys.exit(2)
    sys.exit(max(check(v) for v in versions))


if __name__ == "__main__":
    main()
