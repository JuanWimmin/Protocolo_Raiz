#!/usr/bin/env python3
"""Qué salió, en una ejecución del CI, de cada test que nombra docs/threat-model.md.

    python3 -I scripts/threat_model_report.py report --cargo RUTA --app CARPETA --relayer RUTA --out CARPETA
    python3 -I scripts/threat_model_report.py check CARPETA

`report` busca cada test que nombra el documento en los resultados de los tres sitios donde corren: lo que escribe
`cargo test`, los XML que deja Gradle y el JUnit del relayer, en el commit fijado. Escribe report.json y report.md en la
carpeta que se le da, y sale con 1 si:
  - una afirmación no nombra ningún test, o nombra algo que no es un test que exista;
  - un test nombrado no corrió, falló o se saltó.

`check` no usa la red. Mira la copia de un informe que se guardó en el repositorio, y sale con 1 si el documento nombra
un test que no está en ella, si corrió los tests de otra versión del relayer o si `[corrida]`, el enlace de las
afirmaciones, no lleva a la ejecución de esa copia.

Los tests de `androidTest` corren en un teléfono, a mano: se listan aparte y no cuentan como respaldo de nada.
Un test que pasa no dice que pruebe lo que el documento afirma: eso lo tiene que leer una persona.
"""
import argparse
import datetime
import html
import json
import os
import re
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import check_docs  # noqa: E402

MODEL, CLAIMS = check_docs.MODEL, check_docs.CLAIMS
APP_TESTS, PHONE_TESTS = "android/app/src/test/java/", "android/app/src/androidTest/java/"
SUITES = {"contracts": "de los contratos", "app": "de la app", "relayer": "del relayer"}
STATUS = {"passed": "pasó", "failed": "FALLÓ", "skipped": "SE SALTÓ", "missing": "NO CORRIÓ"}
CLAIM_COLUMN, TEST_COLUMNS = "Qué se afirma", ("Test", "Archivos de test")
RUN_LINK = re.compile(r"^\[corrida\]:[ \t]*(\S+)", re.M)
# El repositorio del relayer, en un commit: lo que enlazan los tests suyos.
RELAYER_TEST = re.compile(r"\[`([^`]+)`\]\(https://github\.com/[^/\s]+/raiz-relayer/blob/([0-9a-f]{40})/(test/[^)\s#]+)\)")
CLAIM_ID = re.compile(r"TM-[A-Z][A-Z0-9]*-[0-9]{2}")


@dataclass
class Test:
    suite: str
    file: str
    name: str
    status: str = "missing"
    cases: int = 0


@dataclass
class Claim:
    """Una fila de una tabla de afirmaciones. Sin [text], los tests que un apartado nombra fuera de sus tablas."""
    section: str
    id: str
    text: str
    line: int
    tests: list[Test] = field(default_factory=list)


# --- El documento --------------------------------------------------------------------------------


def cells(row: str) -> list[str]:
    return [cell.strip() for cell in re.split(r"(?<!\\)\|", row.strip().strip("|"))]


def plain(markdown: str) -> str:
    """El texto de una celda, sin enlaces, que en la página de la ejecución llevarían a otro sitio."""
    return re.sub(r"\[((?:[^\[\]`]|`[^`]*`)*)\]\([^)]*\)", r"\1", markdown)


def rust_tests(tree, name: str, path: str) -> list[tuple[str, str]]:
    """(archivo, test) de cada test de los contratos que se llama así. Sin archivo, vale cualquiera de contracts/."""
    files = [path] if path else sorted(f for f in tree.files if re.fullmatch(r"contracts/.*\.rs", f))
    return named(tree, name, files)


def named(tree, name: str, files: list[str]) -> list[tuple[str, str]]:
    shape = re.compile(".*".join(re.escape(part) for part in re.split("[*…]", name)))
    return [(file, test) for file in files if file in tree.files for test in tree.tests(file) if shape.fullmatch(test)]


def read_model(tree, relayer) -> tuple[list[Claim], list[str]]:
    """Las afirmaciones del documento, con los tests que nombran, y lo que está mal citado.

    [relayer] es la copia fijada de las afirmaciones del relayer, docs/relayer-threat-model.claims.json.
    """
    text = tree.read(MODEL)
    prose, _ = check_docs.split_markdown(text)
    lines, wrong = prose.splitlines(), []
    claims, by_line, headers, sections = [], {}, {}, {}
    trail, columns = [], None
    for number, line in enumerate(lines, 1):
        heading = check_docs.HEADING.fullmatch(line)
        if heading:
            level = len(line.lstrip()) - len(line.lstrip().lstrip("#"))
            trail = [(n, title) for n, title in trail if n < level] + [(level, plain(heading.group(1)))]
            columns = None
        sections[number] = " › ".join(title for n, title in trail if n > 2) or (trail[-1][1] if trail else "")
        if not line.startswith("|"):
            columns = None
        elif columns is None:
            columns = cells(line)
        elif CLAIM_COLUMN in columns and any(c in columns for c in TEST_COLUMNS) and not re.fullmatch(r"[|\s:-]+", line):
            row = dict(zip(columns, cells(line)))
            claim = Claim(sections[number], row.get("Id", "—").replace("—", ""), plain(row[CLAIM_COLUMN]), number)
            claims.append(claim)
            by_line[number], headers[number] = claim, columns

    pinned = relayer["source"]["commit"]
    offsets = [0]
    for line in lines:
        offsets.append(offsets[-1] + len(line) + 1)
    loose = {}

    def home(number: int) -> Claim:
        """La fila de esa línea o, si no es una afirmación, los tests sueltos de su apartado."""
        return by_line.get(number) or loose.setdefault(sections[number], Claim(sections[number], "", "", number))

    for span in check_docs.CODE_SPAN.finditer(prose):
        number = next(n for n in range(len(offsets) - 1, -1, -1) if offsets[n] <= span.start()) + 1
        link = RELAYER_TEST.match(prose, span.start() - 1) if span.start() else None
        if link:
            name, commit, file = link.groups()
            if commit != pinned:
                wrong.append(f"{MODEL}:{number}: `{name}` enlaza otro commit del relayer que {CLAIMS}")
            # En la tabla copiada del relayer, el texto del enlace es el archivo: vale el test que lleva el Id de su fila.
            if name != file or home(number).id:
                home(number).tests.append(Test("relayer", file, name if name != file else home(number).id))
                continue
        cited = None if link else check_docs.cited_test(MODEL, prose, span)
        if not cited:
            before = prose[offsets[number - 1]:span.start()]
            if number in headers and headers[number][len(re.findall(r"(?<!\\)\|", before)) - 1] in TEST_COLUMNS:
                wrong.append(f"{MODEL}:{number}: `{span.group(2)}` no es un test que se pueda buscar")
            continue
        name, path = cited
        claim = home(number)
        if path.startswith("android/"):
            found = [Test("phone" if path.startswith(PHONE_TESTS) else "app", *pair) for pair in named(tree, name, [path])]
        else:
            found = [Test("contracts", *pair) for pair in rust_tests(tree, name, path)]
        if not found:
            wrong.append(f"{MODEL}:{number}: ningún test de `{path or 'contracts/'}` se llama `{name}`")
        claim.tests += found
    for claim in claims:
        if not any(test.suite in SUITES for test in claim.tests):
            wrong.append(f"{MODEL}:{claim.line}: esta afirmación no nombra ningún test que corra en el CI: «{claim.text}»")
    return claims + [claim for claim in loose.values() if claim.tests], wrong


# --- Los resultados ------------------------------------------------------------------------------


def worst(states: list[str]) -> str:
    """El estado de un test con varios casos: pasó solo si pasaron todos."""
    return next((state for state in ("failed", "skipped", "passed") if state in states), "missing")


def read_cargo(log: str) -> dict[tuple[str, str], str]:
    """{(binario, módulo::test): estado} de lo que escribe `cargo test`."""
    states, target, found = {"ok": "passed", "FAILED": "failed", "ignored": "skipped"}, "", {}
    for line in re.sub(r"\x1b\[[0-9;]*m", "", log).splitlines():
        running = re.search(r"\bRunning (?:unittests )?(\S+) \(\S*?[/\\]deps[/\\](\w+)-[0-9a-f]+", line)
        if running:
            target = running.group(2)
        test = re.search(r"\btest ([\w:]+)(?: - should panic)? \.\.\. (ok|FAILED|ignored)\b", line)
        if test:
            found[target, test.group(1)] = states[test.group(2)]
    return found


def rust_key(file: str, name: str) -> tuple[str, str]:
    """Con qué nombre sale en `cargo test` un test de un archivo de contracts/."""
    _, crate, kind, *rest = file.removesuffix(".rs").split("/")
    if kind == "tests":                      # tests/<binario>/main.rs, o tests/<binario>.rs
        crate, rest = rest[0], rest[1:]
    module = [part for part in rest if part not in ("main", "lib", "mod")]
    return crate.replace("-", "_"), "::".join([*module, name])


def read_app(folder: Path) -> dict[tuple[str, str], list[str]]:
    """{(clase, test): estado de cada caso} de los XML de Gradle. Un test con parámetros lleva cada caso entre corchetes."""
    found = {}
    for file in sorted(folder.glob("TEST-*.xml")):
        for case in ET.parse(file).getroot().iter("testcase"):
            key = case.get("classname", ""), re.sub(r"\[.*\]$", "", case.get("name", ""))
            found.setdefault(key, []).append(junit_state(case))
    return found


def junit_state(case) -> str:
    if case.find("failure") is not None or case.find("error") is not None:
        return "failed"
    return "skipped" if case.find("skipped") is not None else "passed"


def read_relayer(junit: Path) -> dict[str, list[tuple[str, str]]]:
    """{archivo: [(test, estado)]} del JUnit de vitest."""
    found = {}
    for case in ET.parse(junit).getroot().iter("testcase"):
        found.setdefault(case.get("classname", ""), []).append((case.get("name", ""), junit_state(case)))
    return found


def fill(claims: list[Claim], cargo, app, relayer) -> None:
    """Pone a cada test su estado y cuántos casos tuvo."""
    for claim in claims:
        for test in claim.tests:
            if test.suite == "contracts":
                states = [cargo[key]] if (key := rust_key(test.file, test.name)) in cargo else []
            elif test.suite == "app":
                states = app.get((test.file.removeprefix(APP_TESTS).removesuffix(".kt").replace("/", "."), test.name), [])
            elif test.suite == "relayer":
                mark = f"[{test.name}]" if CLAIM_ID.fullmatch(test.name) else test.name
                states = [state for name, state in relayer.get(test.file, []) if mark in name]
            else:
                continue
            test.status, test.cases = worst(states), len(states)


# --- El informe ----------------------------------------------------------------------------------


def build(claims, wrong, suites, relayer, env) -> dict:
    problems = list(wrong)
    for claim in claims:
        problems += [f"{MODEL}:{claim.line}: `{test.name}` ({test.file}): {STATUS[test.status].lower()}"
                     for test in claim.tests if test.suite in SUITES and test.status != "passed"]
    server, repository, run = (env.get(name) for name in ("GITHUB_SERVER_URL", "GITHUB_REPOSITORY", "GITHUB_RUN_ID"))
    cited = {(t.suite, t.file, t.name) for claim in claims for t in claim.tests if t.suite in SUITES}
    return {
        "what": f"Los tests que nombra {MODEL} y qué salió de cada uno",
        "ok": not problems,
        "generatedAt": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "commit": env.get("COMMIT") or env.get("GITHUB_SHA"),
        "ref": env.get("GITHUB_REF_NAME"),
        "run": f"{server}/{repository}/actions/runs/{run}" if server and repository and run else None,
        "relayer": {name: relayer["source"][name] for name in ("repository", "version", "commit")},
        "totals": {"claims": sum(bool(claim.text) for claim in claims), "tests": len(cited),
                   **{suite: sum(kind == suite for kind, *_ in cited) for suite in SUITES}},
        "suites": suites,
        "claims": [{"section": claim.section, "id": claim.id, "claim": claim.text,
                    "tests": [{"suite": t.suite, "file": t.file, "name": t.name, "status": t.status if t.suite in SUITES else "by hand", "cases": t.cases}
                              for t in claim.tests]} for claim in claims],
        "problems": problems,
    }


def render(report: dict) -> str:
    """El informe en Markdown: lo que enseña la página de la ejecución y la copia que se guarda."""
    totals, relayer, short = report["totals"], report["relayer"], (report["commit"] or "sin commit")[:7]
    verdict = "todos en verde" if report["ok"] else f"**{len(report['problems'])} por corregir**"
    out = [
        f"### Modelo de amenazas: {totals['claims']} afirmaciones y {totals['tests']} tests, {verdict}", "",
        f"Cada afirmación de `{MODEL}`, con los tests que nombra y lo que salió de ellos en esta ejecución: "
        f"{totals['contracts']} de los contratos y {totals['app']} de la app, del commit `{short}`, y {totals['relayer']} del relayer "
        f"{relayer['version']}, del commit `{relayer['commit'][:7]}` de su repositorio. Un test que nombran varias afirmaciones cuenta una vez.", "",
        "En la misma ejecución corrieron también los tests que el documento no nombra: "
        + ", ".join(f"{report['suites'][suite]['tests']} {where}" for suite, where in SUITES.items()) + ", contando los nombrados.", "",
    ]
    if report["problems"]:
        out += ["#### Por corregir", "", *(f"- {problem}" for problem in report["problems"]), ""]
    groups = {}
    for claim in report["claims"]:
        groups.setdefault(claim["section"], []).append(claim)
    for section, claims in groups.items():
        rows = [f"| {claim['id'] + ' · ' if claim['id'] else ''}{claim['claim'] or 'Nombrados fuera de las tablas'} | "
                + "<br>".join(show(test) for test in claim["tests"]) + " |" for claim in claims]
        out += [f"<details><summary>{html.escape(section, quote=False)}: {len(claims)}</summary>", "",
                "| Qué se afirma | Test y resultado |", "|---|---|", *rows, "", "</details>", ""]
    return "\n".join(out)


def show(test: dict) -> str:
    result = "se corre a mano, en un teléfono" if test["suite"] not in SUITES else STATUS[test["status"]]
    several = f", {test['cases']} casos" if test["cases"] > 1 else ""
    where = f" de {test['file']}" if test["suite"] == "relayer" else ""
    return f"`{test['name']}`{where}: {result}{several}".replace("|", "\\|")


def check(tree, relayer, report: dict) -> list[str]:
    """Qué dice hoy el documento que la copia guardada del informe no respalda."""
    claims, wrong = read_model(tree, relayer)
    if not report["ok"]:
        wrong.append("el informe guardado tiene tests que no pasaron")
    if report["relayer"]["commit"] != relayer["source"]["commit"]:
        wrong.append(f"el informe guardado corrió los tests de otro commit del relayer que {CLAIMS}")
    passed = {(t["file"], t["name"]) for claim in report["claims"] for t in claim["tests"] if t["status"] == "passed"}
    asked = {(t.file, t.name): claim.line for claim in claims for t in claim.tests if t.suite in SUITES}
    wrong += [f"{MODEL}:{line}: `{name}` ({file}) no está en el informe guardado" for (file, name), line in asked.items() if (file, name) not in passed]
    link = RUN_LINK.search(tree.read(MODEL))
    if not link or link.group(1) != report["run"]:
        wrong.append(f"{MODEL}: `[corrida]` lleva a {link.group(1) if link else 'ninguna parte'} y el informe guardado es de {report['run']}")
    return wrong


def main(args: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1], help="raíz del repo")
    orders = parser.add_subparsers(dest="order", required=True)
    making = orders.add_parser("report", help="cruza el documento con los resultados de una ejecución")
    making.add_argument("--cargo", type=Path, required=True, help="lo que escribió `cargo test`")
    making.add_argument("--app", type=Path, required=True, help="la carpeta con los XML de los tests de la app")
    making.add_argument("--relayer", type=Path, required=True, help="el JUnit del relayer")
    making.add_argument("--out", type=Path, required=True, help="dónde deja report.json y report.md")
    orders.add_parser("check", help="compara el documento con un informe guardado").add_argument("folder", type=Path)
    options = parser.parse_args(args)

    tree = check_docs.Tree(str(options.root))
    relayer = json.loads(tree.read(CLAIMS))
    if options.order == "check":
        report = json.loads((options.folder / "report.json").read_text(encoding="utf-8"))
        wrong = check(tree, relayer, report)
        if not wrong and (options.folder / "report.md").read_text(encoding="utf-8") != render(report):
            wrong.append(f"{options.folder / 'report.md'} no es lo que sale de report.json")
        print("\n".join(wrong) if wrong else f"Los {report['totals']['tests']} tests que nombra {MODEL} pasan en {report['run']}")
        return 1 if wrong else 0

    claims, wrong = read_model(tree, relayer)
    cargo = read_cargo(options.cargo.read_text(encoding="utf-8", errors="replace"))
    app, service = read_app(options.app), read_relayer(options.relayer)
    fill(claims, cargo, app, service)
    states = {"contracts": list(cargo.values()), "app": [s for cases in app.values() for s in cases], "relayer": [s for tests in service.values() for _, s in tests]}
    suites = {suite: {"tests": len(found), **{state: found.count(state) for state in ("passed", "failed", "skipped")}} for suite, found in states.items()}
    report = build(claims, wrong, suites, relayer, os.environ)
    options.out.mkdir(parents=True, exist_ok=True)
    (options.out / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=1) + "\n", encoding="utf-8", newline="\n")
    (options.out / "report.md").write_text(render(report), encoding="utf-8", newline="\n")
    print("\n".join(report["problems"]) if report["problems"] else f"{report['totals']['claims']} afirmaciones, {report['totals']['tests']} tests: todos en verde")
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main(sys.argv[1:]))
