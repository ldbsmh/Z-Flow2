#!/usr/bin/env python3
"""Check production source ownership, literal Gradle wiring and Xposed invariants.

Transitional contract: app may use only the public gesture/zflow types listed below;
Engine is confined to its named Android adapters
(NcWindowBackend, WindowEngineSettings, and the SystemUI notification hook,
which reads host state through Engine statics like upstream reads SystemUiHost.live). ncengine may call same-package JVM
rules. Separate feature runtime modules have not yet been extracted.
shortcut: this lexical check supports literal KTS dependencies, not arbitrary Gradle
execution or computed/reflected class names; the Gradle task also checks the resolved
app compile classpath. Update this policy explicitly when introducing new wiring.
"""
from dataclasses import dataclass
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
JVM_LIBS = ("foundation", "contracts", "window-core", "gesture-core", "audio-core",
            "zflow-core", "diagnostics-core")
SHARED = {"foundation", "contracts"}
ALLOWED = {
    "foundation": set(), "contracts": {"foundation"},
    **{m: SHARED.copy() for m in JVM_LIBS if m not in SHARED},
    "ncengine": {"contracts", "window-core", "audio-core", "diagnostics-core"},
    "app": {"ncengine", "contracts", "foundation", "gesture-core", "zflow-core"},
}
PACKAGES = {
    "foundation": {"io.relimus.zflow.foundation"},
    "contracts": {"io.relimus.zflow.contracts"},
    "window-core": {"dev.local.sunwindowdemo"},
    "gesture-core": {"io.relimus.zflow.gesture", "io.relimus.zflow.gesture.radial"},
    "audio-core": {"io.relimus.zflow.audio.core"},
    "zflow-core": {"io.relimus.zflow.core"},
    "diagnostics-core": {"dev.local.sunwindowdemo.features.diagnostics"},
}
APP_RULE_API = {
    "io.relimus.zflow.gesture." + n for n in (
        "SwipeProgressZone", "SwipeProgressGate", "SwipeProgressAction",
        "SwipeProgressRules", "SwipeLaunchGate", "SwipeCallbackGate",
        "DropTargetGeometry", "DropTargetRect")
} | {
    "io.relimus.zflow.gesture.radial." + n for n in (
        "RadialCorner", "RadialPoint", "RadialLayout", "RadialGeometry",
        "RadialGestureGate", "RadialMetrics", "RadialLayoutSpec", "RadialEntryFrame",
        "RadialExitFrame", "RadialMotion", "CubicMotionCurve", "RadialTriggerArea")
} | {
    "io.relimus.zflow.core." + n for n in (
        "UidPolicy", "CapabilityToken", "RequestAdmission", "HintState")
}
ENGINE = "dev.local.sunwindowdemo.Engine"
ENGINE_ADAPTERS = {"io.relimus.zflow.service.NcWindowBackend",
                   "io.relimus.zflow.providers.WindowEngineSettings",
                   "io.relimus.zflow.xposed.hook.HookNotificationAction"}
MODERN_ENTRIES = ("dev.local.sunwindowdemo.SunWindowModule",
                  "dev.local.sunwindowdemo.BackBridge",
                  "io.relimus.zflow.xposed.hook.ZFlowModule")
SCOPES = ("system", "com.google.android.apps.nexuslauncher", "com.android.systemui",
          "io.relimus.zflow")
META = "ncengine/src/main/resources/META-INF/xposed/"
PINNED_LISTS = {META + "java_init.list": MODERN_ENTRIES,
                META + "scope.list": SCOPES,
                "app/src/main/assets/xposed_init": ("io.relimus.zflow.xposed.hook.MainHook",)}
IDENT = r"[A-Za-z_$][\w$]*"
QUAL = IDENT + r"(?:[ \t]*\.[ \t]*(?:" + IDENT + r"|\*))*"
LITERALS = re.compile(r'//[^\n]*|/\*.*?\*/|""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'', re.S)
WORDS = re.compile(QUAL)
IMPORT = re.compile(r"(?:^|(?<=;))[ \t]*import\s+(?:static\s+)?(" + QUAL + r")(?:[ \t]+as[ \t]+(" + IDENT + r"))?[ \t]*;?", re.M)
PACKAGE = re.compile(r"^\s*package\s+(" + QUAL + r")[ \t]*;?", re.M)
PLATFORM = ("android", "androidx", "com.android", "dalvik", "de.robv.android.xposed",
            "io.github.libxposed", "org.lsposed")
PROJECT_NAMESPACES = ("io.relimus.zflow", "dev.local.sunwindowdemo", "com.qauxv")


def within(name, prefixes):
    return any(name == p or name.startswith(p + ".") for p in prefixes)


def mask(text, strings=True):
    return LITERALS.sub(lambda m: re.sub(r"[^\n]", " ", m[0])
                        if strings or m[0].startswith(("//", "/*")) else m[0], text)


def declarations(code, kotlin):
    tokens = list(re.finditer(IDENT + r"|[{};()\[\].:]", code))
    brace = paren = bracket = 0
    result = {}
    kinds = {"class", "interface", "object", "enum", "typealias", "fun", "val", "var"} if kotlin else {"class", "interface", "enum", "record"}
    for i, token in enumerate(tokens):
        word = token[0]
        if brace == paren == bracket == 0 and word in kinds and not re.search(r"::\s*$", code[:token.start()]):
            following = tokens[i + 1:] if word == "fun" else tokens[i + 1:i + 2]
            if word == "fun":
                before_args = []
                for item in following:
                    if item[0] == "(":
                        break
                    before_args.append(item[0])
                name = before_args[-1] if before_args else ""
            else:
                name = following[0][0] if following else ""
            if not (word == "enum" and name == "class" or word == "fun" and name == "interface") and re.fullmatch(IDENT, name):
                modifiers = re.search(r"(?:\b(?:public|private|internal|protected|static|final|abstract|sealed|open|data|enum|value|annotation|inline|suspend|override|actual|expect)\s+)*$", code[:token.start()])[0]
                public = not re.search(r"\b(private|internal|protected)\b", modifiers) if kotlin else bool(re.search(r"\bpublic\b", modifiers))
                result[name] = public
        if word == "{":
            brace += 1
        elif word == "}":
            brace -= 1
        elif word == "(":
            paren += 1
        elif word == ")":
            paren -= 1
        elif word == "[":
            bracket += 1
        elif word == "]":
            bracket -= 1
    return result


@dataclass
class Source:
    path: Path
    module: str
    package: str
    text: str
    code: str
    names: dict


def read_sources(root, errors):
    sources, symbols = [], {}
    for module in ALLOWED:
        files = sorted(p for p in (root / module / "src").rglob("*")
                       if p.suffix in {".kt", ".java"}
                       and not re.match(r"(?i)(test|androidtest)", p.relative_to(root / module / "src").parts[0]))
        if not files or not (root / module / "src/main").is_dir():
            errors.append(f"{module}: missing production sources/src/main")
        for path in files:
            text = path.read_text(encoding="utf-8")
            code = mask(text)
            package = PACKAGE.search(code)
            package = re.sub(r"\s", "", package[1]) if package else ""
            if not package or module in PACKAGES and package not in PACKAGES[module]:
                errors.append(f"{path.relative_to(root)}: unexpected package {package!r}")
            names = {package + "." + n: public for n, public in declarations(code, path.suffix == ".kt").items()}
            source = Source(path.relative_to(root), module, package, text, code, names)
            sources.append(source)
            for name in names:
                if name in symbols:
                    errors.append(f"duplicate production owner {name}: {symbols[name].path}, {source.path}")
                symbols[name] = source
    generated = {"io.relimus.zflow.R": "app", "io.relimus.zflow.BuildConfig": "app",
                 "dev.local.sunwindowdemo.R": "ncengine", "dev.local.sunwindowdemo.BuildConfig": "ncengine"}
    for source in sources:
        for match in WORDS.finditer(source.code):
            name = re.sub(r"\s", "", match[0])
            if name.startswith("io.relimus.zflow.databinding."):
                generated[".".join(name.split(".")[:5])] = "app"
    for name, module in generated.items():
        symbols[name] = Source(Path(module + "/build/generated"), module, name.rpartition(".")[0], "", "", {name: True})
    return sources, symbols


def owner_of(name, symbols):
    while name:
        if name in symbols:
            return name, symbols[name]
        name = name.rpartition(".")[0]
    return "", None


def check_reference(source, name, symbols, graph, errors):
    target_name, target = owner_of(name, symbols)
    reason = ""
    if source.module in JVM_LIBS and within(name, PLATFORM):
        reason = "Android/hook dependency in JVM production source"
    elif target and target.module != source.module:
        if target.module not in ALLOWED[source.module]:
            reason = f"forbidden {source.module} -> {target.module}"
        elif target.module not in reachable(source.module, graph):
            reason = f"source dependency missing from Gradle: {source.module} -> {target.module}"
        elif source.module == "app":
            if target.module == "ncengine" and (target_name != ENGINE or not ENGINE_ADAPTERS.intersection(source.names)):
                reason = "backend implementation outside the named Engine adapters"
            elif target.module in {"gesture-core", "zflow-core"} and target_name not in APP_RULE_API:
                reason = "not in the explicit app rule API"
            elif not target.names[target_name]:
                reason = "app rule/contract must be public"
    elif not target and within(name, PROJECT_NAMESPACES):
        reason = "unknown project symbol (ownership cannot be checked)"
    if reason:
        errors.add(f"{source.path}: {reason}: {name}")


def check_sources(sources, symbols, graph, errors):
    bad = set()
    for source in sources:
        imports, bindings = list(IMPORT.finditer(source.code)), {}
        references = set()
        for match in imports:
            name = re.sub(r"\s", "", match[1])
            if name.endswith(".*"):
                base = name[:-2]
                candidates = {n for n in symbols if n.rpartition(".")[0] == base}
                references.update(candidates or {base})
                for name in candidates:
                    bindings[name.rsplit(".", 1)[-1]] = name
            else:
                references.add(name)
                bindings[match[2] or name.rsplit(".", 1)[-1]] = name
        # The same package can span ncengine and window-core; imports alone miss it.
        for name in symbols:
            if name.rpartition(".")[0] == source.package:
                bindings.setdefault(name.rsplit(".", 1)[-1], name)
        body = IMPORT.sub("", PACKAGE.sub("", source.code))
        for token in WORDS.finditer(body):
            name = re.sub(r"\s", "", token[0])
            first, dot, rest = name.partition(".")
            if first in bindings:
                references.add(bindings[first] + (dot + rest if dot else ""))
            elif within(name, PLATFORM + PROJECT_NAMESPACES):
                references.add(name)
        for match in re.finditer(r'\b(?:forName|loadClass)\s*\(\s*"([^"\n]+)"', mask(source.text, False)):
            references.add(match[1])
        for name in references:
            check_reference(source, name, symbols, graph, bad)
    for name in APP_RULE_API:
        if name in symbols and not symbols[name].names[name]:
            bad.add(f"{symbols[name].path}: transitional app rule API must be public: {name}")
    errors.extend(sorted(bad))


def reachable(module, graph):
    seen, pending = set(), list(graph.get(module, ()))
    while pending:
        target = pending.pop()
        if target not in seen:
            seen.add(target)
            pending.extend(graph.get(target, ()))
    return seen


def closing(code, opening, left="{", right="}"):
    depth = 0
    for i in range(opening, len(code)):
        if code[i] == left:
            depth += 1
        elif code[i] == right:
            depth -= 1
            if depth == 0:
                return i
    raise ValueError("unbalanced source/Gradle block")


def blocks(text, pattern):
    code = mask(text)
    for match in re.finditer(pattern, code):
        start = code.index("{", match.start(), match.end())
        yield start + 1, closing(code, start)


def project_calls(text):
    return list(re.finditer(r'\bproject\s*\(\s*(?:path\s*=\s*)?"(:[\w:-]+)"\s*\)', text))


def check_gradle(root, errors):
    graph = {m: set() for m in ALLOWED}
    settings = mask((root / "settings.gradle.kts").read_text(encoding="utf-8"), False)
    includes = re.findall(r'\binclude\s*\(([^)]*)\)', settings)
    modules = re.findall(r'"(:[\w:-]+)"', " ".join(includes))
    expected = {":" + m for m in ALLOWED}
    if set(modules) != expected or len(modules) != len(expected):
        errors.append(f"settings.gradle.kts: expected nine unique modules {sorted(expected)}, got {modules}")
    root_code = mask((root / "build.gradle.kts").read_text(encoding="utf-8"))
    if re.search(r"\b(subprojects|allprojects|project)\s*[(\{]", root_code):
        errors.append("build.gradle.kts: shared project wiring needs an explicit boundary policy")
    for module in graph:
        path = root / module / "build.gradle.kts"
        if not path.is_file():
            errors.append(f"{module}: missing build.gradle.kts")
            continue
        text = mask(path.read_text(encoding="utf-8"), False)
        if module in JVM_LIBS:
            plugin = " ".join(text[a:b] for a, b in blocks(text, r"\bplugins\s*\{"))
            if "android" in plugin.lower() or not re.search(r'\bjava\b|kotlin\s*\(\s*"jvm"\s*\)', plugin):
                errors.append(f"{module}: must use a JVM plugin, never an Android plugin")
        covered_projects = 0
        for a, b in blocks(text, r"\bdependencies\s*\{"):
            body, pos = text[a:b], 0
            code = mask(body)
            while match := re.search(r"\b(\w+)\s*\(", code[pos:]):
                start = pos + match.start()
                opening = pos + match.end() - 1
                end = closing(code, opening, "(", ")")
                config, value = match[1], body[opening + 1:end]
                pos = end + 1
                if config == "add":
                    added = re.fullmatch(r'\s*"(\w+)"\s*,(.*)', value, re.S)
                    if not added:
                        errors.append(f"{module}: unsupported computed dependency configuration")
                        continue
                    config, value = added[1], added[2]
                projects = project_calls(value)
                covered_projects += len(projects)
                if "test" in config.lower():
                    continue
                graph[module].update(m[1][1:] for m in projects)
                if projects and config!="implementation":
                    errors.append(f"{module}: project dependencies must hide implementations, got {config}")
                if module in JVM_LIBS and not projects and not re.fullmatch(r'\s*kotlin\s*\(\s*"stdlib(?:-jdk[78])?"\s*\)\s*', value):
                    errors.append(f"{module}: unapproved JVM production dependency {config}({value.strip()})")
        if covered_projects != len(project_calls(text)) or len(project_calls(text)) != len(re.findall(r"\bproject\s*\(", mask(text))):
            errors.append(f"{module}: project dependencies must be literal calls inside dependencies blocks")
        forbidden = graph[module] - ALLOWED[module]
        if forbidden:
            errors.append(f"{module}: forbidden Gradle project dependencies {sorted(forbidden)}")
    for module in ("app", "ncengine", "contracts"):
        missing = ALLOWED[module] - graph[module]
        if missing:
            errors.append(f"{module}: missing required Gradle wiring {sorted(missing)}")
    for module in graph:
        if module in reachable(module, graph):
            errors.append(f"Gradle dependency cycle through {module}")
    return graph


def check_entries(root, symbols, errors):
    for relative, expected in PINNED_LISTS.items():
        path = root / relative
        actual = tuple(line.strip() for line in path.read_text(encoding="utf-8").splitlines() if line.strip()) if path.is_file() else ()
        if actual != expected:
            errors.append(f"{relative}: pinned entries changed: expected {expected}, got {actual}")
    for module in ALLOWED:
        for path in (root / module / "src").rglob("*"):
            if path.name in {"java_init.list", "scope.list", "xposed_init"} and path.relative_to(root).as_posix() not in PINNED_LISTS:
                errors.append(f"{path.relative_to(root)}: unexpected additional Xposed entry/scope list")
    for name in MODERN_ENTRIES + PINNED_LISTS["app/src/main/assets/xposed_init"]:
        source = symbols.get(name)
        expected = "ncengine" if name.startswith("dev.local.") else "app"
        if not source or source.module != expected or not source.names[name]:
            errors.append(f"Xposed entry missing/public owner changed: {name}")
    wire, engine = symbols.get("dev.local.sunwindowdemo.Wire"), symbols.get("dev.local.sunwindowdemo.WindowEngine")
    if not wire or not re.search(r"\bstatic\s+final\s+int\s+PROTOCOL\s*=\s*16\s*;", wire.code):
        errors.append("Wire.PROTOCOL must remain the literal 16")
    if wire and not re.search(r'\.\s*putExtra\s*\(\s*"notificationLaunch"\s*,\s*true\s*\)', mask(wire.text, False)):
        errors.append("Wire must preserve notificationLaunch=true on the notification path")
    if not engine or not re.search(r'\.\s*getBooleanExtra\s*\(\s*"notificationLaunch"\s*,\s*false\s*\)', mask(engine.text, False)):
        errors.append("WindowEngine must consume notificationLaunch")


def check_adapters(symbols, errors):
    expected = {
        ENGINE: r"\bclass\s+Engine\s+implements\s+WindowBackend\b",
        "io.relimus.zflow.service.NcWindowBackend": r"\bclass\s+NcWindowBackend\b[^\n{]*:\s*WindowBackend\b",
    }
    for name, pattern in expected.items():
        if name not in symbols or not re.search(pattern, symbols[name].code):
            errors.append(f"{name}: must implement the WindowBackend contract")
    adapter = symbols.get("io.relimus.zflow.service.NcWindowBackend")
    if not adapter or not re.search(r"\bengine\s*=\s*Engine\s*\(\s*context\s*\)", adapter.code) or not re.search(r"\bengine\s*\.\s*open\s*\(\s*request\s*\)", adapter.code):
        errors.append("NcWindowBackend: missing bound Engine(context).open(request) wiring")
    dispatcher=symbols.get("io.relimus.zflow.service.FreeformRequestHandler")
    if not dispatcher or not re.search(r"\bNcWindowBackend\s*\.\s*bind\s*\(",dispatcher.code) or not re.search(r"\btarget\s*\.\s*open\s*\(\s*request\s*\)",dispatcher.code):
        errors.append("FreeformRequestHandler: must use the bound backend contract")


def check_session(symbols, sources, errors):
    engine = symbols.get("dev.local.sunwindowdemo.WindowEngine")
    state = symbols.get("dev.local.sunwindowdemo.WindowSessionState")
    if not state or state.module != "window-core" or not re.search(r"\bpublic\s+record\s+WindowSessionState\s*\(", state.code) or not re.search(r"\benum\s+Event\b", state.code):
        errors.append("WindowSessionState: public immutable window-core record/Event required")
    sessions = list(blocks(engine.code, r"\bclass\s+Session\b[^{}]*\{")) if engine else []
    if len(sessions) != 1:
        errors.append("WindowEngine: exactly one Session owner required")
        return
    a, b = sessions[0]
    session = engine.code[a:b]
    field = list(re.finditer(r"\bprivate\s+volatile\s+WindowSessionState\s+state\s*=\s*WindowSessionState\s*\.\s*initial\s*\(\s*\)\s*;", session))
    writers = list(blocks(session, r"\bsynchronized\s+void\s+advance\s*\(\s*WindowSessionState\s*\.\s*Event\s+event\s*\)\s*\{"))
    if len(field) != 1 or len(writers) != 1:
        errors.append("Session: private volatile state initializer and synchronized advance(Event event) required")
        return
    wa, wb = writers[0]
    if re.sub(r"\s", "", session[wa:wb]) not in {"state=state.next(event);", "this.state=state.next(event);"}:
        errors.append("Session.advance: must exclusively assign state.next(event)")
    remaining = session[:wa] + " " * (wb - wa) + session[wb:]
    remaining = remaining[:field[0].start()] + " " * len(field[0][0]) + remaining[field[0].end():]
    if re.search(r"(?<![\w.])(?:this\s*\.\s*)?state\s*=(?!=)", remaining):
        errors.append("Session: state assignment outside advance")
    lifecycle = r"(?:frame|parked|returning|restoring|closing|entering|transitioning|fullTransition|revision)"
    if re.search(r"\b(?:boolean|int|String)\s+[^;{}]*\b" + lifecycle + r"\s*(?:=|,|;)", session):
        errors.append("Session: lifecycle fields must live only in WindowSessionState")
    if not re.search(r"\bWindowSessionState\s+state\s*\(\s*\)\s*\{\s*return\s+state\s*;\s*\}", session):
        errors.append("Session: read-only state() accessor required")
    for source in sources:
        if "io.relimus.zflow.xposed.hook.HookNotificationAction" in source.names:
            # 通知点击改道（上游同步）：主路径合成 lambda 对 + Lineage 路径，
            # 两组安装都必须走 HookRegistry 成组安装（reset 时统一撤销），
            # 不得绕过 scope 直接 hook。
            scopes=len(re.findall(r"HookRegistry\s*\.\s*beginInstallation\s*\(",source.code))
            scoped_hooks=len(re.findall(r"\bscope\s*\.\s*hookMethod\s*\(",source.code))
            direct=len(re.findall(r"XposedBridge\s*\.\s*hook|findAndHookMethod",source.code))
            if scopes<2 or scoped_hooks<3 or direct:
                errors.append("HookNotificationAction: notification click hooks must install via HookRegistry scopes")
        if source.module != "ncengine":
            continue
        code = source.code
        if source is engine:
            code = code[:a] + " " * (b - a) + code[b:]
        if re.search(r"(?<![\w.])(?:[A-Za-z_$][\w$]*\s*\.\s*)state\s*=(?!=)", code) and (source is engine or not re.search(r"\bthis\s*\.\s*state\s*=(?!=)", code)):
            errors.append(f"{source.path}: direct Session.state write outside its owner")
        # Receiver names come from Session declarations, not a fixed list of aliases.
        receivers = set(re.findall(r"\b(?:WindowEngine\s*\.\s*)?Session\s+(\w+)", source.code))
        for receiver in receivers:
            if re.search(r"\b" + re.escape(receiver) + r"\s*\.\s*" + lifecycle + r"\s*(?:=(?!=)|[+\-*/|&^]=|\+\+|--)", code):
                errors.append(f"{source.path}: direct Session lifecycle write on {receiver}")
        if "dev.local.sunwindowdemo.AndroidWindowPresentation" in source.names and re.search(r"\.\s*advance\s*\(", source.code):
            errors.append(f"{source.path}: presentation adapter may only read Session lifecycle")


def verify(root=ROOT):
    errors = []
    try:
        graph = check_gradle(root, errors)
        sources, symbols = read_sources(root, errors)
        check_sources(sources, symbols, graph, errors)
        check_entries(root, symbols, errors)
        check_adapters(symbols, errors)
        check_session(symbols, sources, errors)
    except (OSError, ValueError) as error:
        errors.append(f"architecture check could not inspect required input: {error}")
    return errors


def main():
    errors = verify()
    if errors:
        print("Architecture violations:\n" + "\n".join(errors))
        return 1
    print("Architecture OK: seven JVM libraries, source owners, Gradle DAG, app adapters/public rule API, Session single writer, protocol 16, three entries/four scopes")
    return 0


if __name__ == "__main__":
    sys.exit(main())
