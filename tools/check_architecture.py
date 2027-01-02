#!/usr/bin/env python3
"""Module dependency guard (refactoring plan, phase 1).

Reads settings.gradle.kts and every module's build.gradle.kts (text only, no Gradle needed),
and fails on forbidden project dependencies, dependency cycles, or an Android plugin in a
domain module.  Run:  python3 tools/check_architecture.py

Validates: `project(":x")` dependencies declared in module build files (comments are stripped
first), layer direction rules in ALLOWED, self/undeclared dependencies, cycles, and that
`domain` modules apply no Android plugin.
Does NOT validate: Kotlin/Java imports, `api` vs `implementation` exposure, transitive
visibility, typesafe `projects.x` accessors, or dependency versions.
"""
import re, sys, pathlib

ROOT = pathlib.Path(__file__).resolve().parent.parent

# layer of a module = its first path segment
ALLOWED = {
    # layer: (allowed layers, extra exact modules allowed)
    "core":    ({"core"}, set()),
    "domain":  ({"core", "domain"}, set()),
    "data":    ({"core", "domain", "data"}, set()),
    "media":   ({"core", "domain", "media"},
                {":ffmedia3:ffmedia3-extractor", ":ffmedia3:ffmedia3-audio", ":ffmedia3:ffmedia3-video"}),
    # features consume domain contracts and only the client side of playback
    "feature": ({"core", "domain"}, {":media:player-client"}),
    "app":     ({"core", "domain", "data", "media", "feature"}, set()),
    # Vendored FFMedia3 modules (ffmedia3/): self-contained, they depend on no app module.
    "ffmedia3": ({"ffmedia3"}, set()),
}


def layer(mod):
    return mod.strip(":").split(":")[0] if mod != ":app" else "app"


def strip_comments(txt):
    txt = re.sub(r"/\*.*?\*/", "", txt, flags=re.S)
    return re.sub(r"(?m)//.*$", "", txt)


def read(path):
    return strip_comments(path.read_text(encoding="utf-8"))


def modules(root):
    s = read(root / "settings.gradle.kts")
    return re.findall(r'include\("(:[^"]+)"\)', s)


def build_file(root, mod):
    return root / mod.strip(":").replace(":", "/") / "build.gradle.kts"


def deps(root, mods):
    graph = {}
    for m in mods:
        txt = read(build_file(root, m))
        graph[m] = sorted(set(re.findall(r'project\("(:[^"]+)"\)', txt)))
    return graph


def violations(root):
    mods = modules(root)
    graph = deps(root, mods)
    out = []
    for m, ds in graph.items():
        allowed, extra = ALLOWED[layer(m)]
        for d in ds:
            if d not in graph:
                out.append(f"{m} depends on undeclared module {d}")
            elif layer(d) not in allowed and d not in extra:
                out.append(f"{m} -> {d}: {layer(m)} must not depend on {layer(d)}")
            elif d == m:
                out.append(f"{m} depends on itself")
        if layer(m) == "domain":
            txt = read(build_file(root, m))
            if re.search(r"android\.(library|application)|com\.android", txt):
                out.append(f"{m}: domain module must not use an Android plugin")
    # cycles (DFS)
    state = {}

    def dfs(n, path):
        state[n] = 1
        for d in graph.get(n, []):
            if state.get(d) == 1:
                out.append("cycle: " + " -> ".join(path + [n, d]))
            elif d not in state:
                dfs(d, path + [n])
        state[n] = 2

    for m in graph:
        if m not in state:
            dfs(m, [])
    return out


if __name__ == "__main__":
    v = violations(ROOT)
    if v:
        print("Architecture violations:\n  " + "\n  ".join(v))
        sys.exit(1)
    print(f"Architecture OK ({len(modules(ROOT))} modules)")
