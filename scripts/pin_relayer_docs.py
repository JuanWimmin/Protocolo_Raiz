#!/usr/bin/env python3
"""Fija en esta documentación lo que sale del repositorio del relayer.

raiz-relayer tiene su propia documentación. Aquí hacen falta su API y las afirmaciones de su modelo de
amenazas, fijadas a un commit para que no cambien sin que nadie lo decida. Este script las escribe en tres
sitios, y ninguno se edita a mano:

  - docs/relayer-api.md: su docs/api.md. Arriba lleva un aviso con la versión, el commit y el enlace al
    original. Los enlaces a otros archivos del relayer pasan a apuntar a ese commit en GitHub. Lo demás
    queda idéntico;
  - docs/relayer-threat-model.claims.json: su docs/threat-model.claims.json. Añade de qué commit sale y los
    archivos de test que da a cada afirmación la tabla de su docs/threat-model.md. Es con lo que
    scripts/check_docs.py compara lo que docs/threat-model.md dice del relayer;
  - la tabla del relayer en docs/threat-model.md, entre las marcas BEGIN y END. En el resto de ese documento
    solo pone el commit de los enlaces a sus tests.

Uso, con una copia del relayer (en Windows, `python -I`):
    python3 -I scripts/pin_relayer_docs.py --relayer ../raiz-relayer --ref v0.5.0   fija ese tag o commit
    python3 -I scripts/pin_relayer_docs.py --relayer ../raiz-relayer --check        comprueba lo fijado
    python3 -I scripts/pin_relayer_docs.py --self-test                              comprueba el script

Lee con `git show` el commit que se le diga: no importa en qué rama esté la copia ni qué tenga a medias. De
una rama, mejor la remota (`--ref origin/main`): la local puede ir atrasada. `--check` saca el commit de lo
que ya está fijado, y falla si algo no es lo que saldría de él.

Código de salida: 0 si todo está en orden; 1 si `--check` encuentra algo distinto; 2 si falló la ejecución o
la autoprueba. Solo usa `git` y la biblioteca estándar de Python 3.8+.
"""
import argparse
import functools
import json
import os
import posixpath
import re
import subprocess
import sys

URL = "https://github.com/JuanWimmin/raiz-relayer"
API, CLAIMS, MODEL = "docs/relayer-api.md", "docs/relayer-threat-model.claims.json", "docs/threat-model.md"
BEGIN = "<!-- Desde aquí escribe scripts/pin_relayer_docs.py: no se edita a mano. -->"
END = "<!-- Hasta aquí escribe scripts/pin_relayer_docs.py. -->"

# Un enlace relativo, o el código en el que un enlace no lo es: un bloque o un texto entre acentos graves.
LINK = re.compile(r"^[ >]*(?P<fence>`{3,})[^`\n]*\n.*?^[ >]*(?P=fence)[ \t]*$"
                  r"|(?<!`)(?P<ticks>`+)(?!`)(?:(?!\n[ \t]*\n).)+?(?<!`)(?P=ticks)(?!`)"
                  r"|\]\((?![a-z][a-z0-9+.-]*:|//|#)(?P<target>[^()\s]+)\)", re.I | re.M | re.S)
ROW = re.compile(r"^\| (TM-[\w-]+) \| (.+) \| ((?:`[^`|]+`(?:, )?)+) \|$", re.M)
TEST_LINK = re.compile(re.escape(URL) + r"/blob/[0-9a-f]{40}/(test/[^()\s#]+)")


class Commit:
    """Los archivos del relayer en un commit."""

    def __init__(self, copy, ref):
        self.copy, self.ref = copy, re.sub(r"^origin/", "", ref)
        self.id = self.git("rev-parse", "--verify", ref + "^{commit}").strip()

    def git(self, *args):
        done = subprocess.run(["git", "-C", self.copy, *args], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        if done.returncode:
            raise RuntimeError(f"git {' '.join(args)}: {done.stderr.decode('utf-8', 'replace').strip()}")
        return done.stdout.decode("utf-8")

    @functools.lru_cache(maxsize=None)
    def read(self, path):
        return self.git("show", f"{self.id}:{path}")

    @functools.lru_cache(maxsize=None)
    def kind(self, path):
        """`blob` o `tree`, que es también como GitHub llama en sus direcciones a un archivo y a una carpeta."""
        return self.git("cat-file", "-t", f"{self.id}:{path}").strip()


def relink(markdown, commit):
    """Un documento de docs/ del relayer, con sus enlaces relativos apuntando a ese commit en GitHub."""
    def replace(match):
        if match.group("target") is None:
            return match.group()
        file, mark, anchor = match.group("target").partition("#")
        path = posixpath.normpath(posixpath.join("docs", file))
        return f"]({URL}/{commit.kind(path)}/{commit.id}/{path}{mark}{anchor})"
    return LINK.sub(replace, markdown)


def repin(markdown, commit):
    """Los enlaces a los tests del relayer que hay fuera de su tabla, en ese commit."""
    return TEST_LINK.sub(lambda link: f"{URL}/{commit.kind(link.group(1))}/{commit.id}/{link.group(1)}", markdown)


def claims_of(commit):
    """Las afirmaciones del relayer, cada una con sus archivos de test."""
    claims = json.loads(commit.read("docs/threat-model.claims.json"))["claims"]
    rows = {row[0]: row[1:] for row in ROW.findall(commit.read("docs/threat-model.md"))}
    if {claim["id"]: claim["claim"] for claim in claims} != {name: text for name, (text, _) in rows.items()}:
        raise RuntimeError("el relayer no dice lo mismo en docs/threat-model.claims.json y en la tabla de "
                           "docs/threat-model.md")
    for claim in claims:
        claim["tests"] = re.findall(r"`([^`]+)`", rows[claim["id"]][1])
        for test in claim["tests"]:
            if f"[{claim['id']}]" not in commit.read(test):
                raise RuntimeError(f"en {test} del relayer ningún test nombra {claim['id']}")
    return claims


def render(commit, model):
    """{ruta: contenido} de los tres sitios. `model` es el docs/threat-model.md de ahora."""
    version = json.loads(commit.read("package.json"))["version"]
    origin = f"versión {version} (`{commit.ref}`, commit `{commit.id[:7]}`)"
    claims = claims_of(commit)

    notice = (f"> **Esto es una copia.** Es la [API de raiz-relayer]({URL}/blob/{commit.id}/docs/api.md), {origin}. "
              "Los enlaces a otros documentos del relayer llevan a ese mismo commit. La escribe "
              "`scripts/pin_relayer_docs.py`: no se edita a mano.\n\n")

    source = {"repository": URL, "version": version, "ref": commit.ref, "commit": commit.id,
              "document": "docs/threat-model.md"}
    pinned = ('{\n  "schema": "raiz-relayer-claims/1",\n  "source": ' + json.dumps(source, ensure_ascii=False) +
              ',\n  "claims": [\n' +
              ",\n".join("    " + json.dumps(claim, ensure_ascii=False) for claim in claims) + "\n  ]\n}\n")

    start, end = model.find(BEGIN), model.find(END)
    if not 0 <= start < end:
        raise RuntimeError(f"{MODEL} no tiene las dos marcas entre las que va la tabla del relayer")
    table = [f"Son {len(claims)}, de la {origin}.", "", "| Id | Qué se afirma | Archivos de test |", "|---|---|---|"]
    for claim in claims:
        tests = ", ".join(f"[`{test}`]({URL}/blob/{commit.id}/{test})" for test in claim["tests"])
        table.append(f"| {claim['id']} | {claim['claim']} | {tests} |")

    return {API: notice + relink(commit.read("docs/api.md"), commit), CLAIMS: pinned,
            MODEL: repin(model[:start], commit) + "\n".join([BEGIN, "", *table, "", ""]) + repin(model[end:], commit)}


def differences(wanted, found):
    """(ruta, línea) de lo que no es lo que saldría: la primera línea distinta de cada archivo."""
    for path, text in wanted.items():
        if text != found[path]:
            pairs = zip(text.splitlines(), found[path].splitlines())
            same = next((number for number, (a, b) in enumerate(pairs) if a != b), None)
            yield path, min(text.count("\n"), found[path].count("\n")) + 1 if same is None else same + 1


# --- Autoprueba --------------------------------------------------------------------------------


class Sample:
    """Un relayer de mentira, con los archivos en memoria."""
    ref, id = "v9.9.9", "a" * 40

    def __init__(self, changes=()):
        self.files = {
            "package.json": '{"version": "9.9.9"}',
            "docs/api.md": "# API\n\n[a](x.md#uno) [b](../config/e.json) [c](../config) [d](#api) [`e`](x.md)\n"
                           "[f](https://example.com/x.md) `[g](x.md)`\n\n```text\n[h](x.md)\n\n[i](x.md)\n```\n[j](x.md)\n",
            "docs/x.md": "", "config/e.json": "",
            "docs/threat-model.claims.json": '{"claims": [{"id": "TM-A-01", "group": "g", "claim": "Uno `x`"}]}',
            "docs/threat-model.md": "| Id | … |\n| TM-A-01 | Uno `x` | `test/a.test.ts`, `test/b.test.ts` |\n",
            "test/a.test.ts": 'it("uno [TM-A-01]")', "test/b.test.ts": 'it("dos [TM-A-01]")',
            **dict(changes)}

    def read(self, path):
        return self.files[path]

    def kind(self, path):
        if path in self.files:
            return "blob"
        if any(file.startswith(path + "/") for file in self.files):
            return "tree"
        raise RuntimeError(f"{path} no está")


def self_test():
    failures = []

    def expect(name, got, wanted):
        if got != wanted:
            failures.append(f"{name}: esperaba {wanted!r} y salió {got!r}")

    def fails(name, part, changes=()):
        try:
            render(Sample(changes), model)
        except (RuntimeError, KeyError) as error:
            expect(name, part in str(error), True)
        else:
            failures.append(f"{name}: no falló")

    model = f"Antes\n\n{BEGIN}\nviejo\n{END}\n\nDespués\n"
    out = render(Sample(), model)
    blob, tree = f"{URL}/blob/{Sample.id}", f"{URL}/tree/{Sample.id}"
    notice, _, api = out[API].partition("\n\n")
    expect("el aviso dice de dónde sale", [part in notice for part in ("9.9.9", "`v9.9.9`", "`aaaaaaa`", f"({blob}/docs/api.md)")],
           [True] * 4)
    expect("enlaces", api, f"# API\n\n[a]({blob}/docs/x.md#uno) [b]({blob}/config/e.json) [c]({tree}/config) [d](#api) "
           f"[`e`]({blob}/docs/x.md)\n[f](https://example.com/x.md) `[g](x.md)`\n\n```text\n[h](x.md)\n\n[i](x.md)\n```\n"
           f"[j]({blob}/docs/x.md)\n")
    pinned = json.loads(out[CLAIMS])
    expect("de dónde salen las afirmaciones", (pinned["source"]["ref"], pinned["source"]["commit"]), ("v9.9.9", "a" * 40))
    expect("las afirmaciones", pinned["claims"],
           [{"id": "TM-A-01", "group": "g", "claim": "Uno `x`", "tests": ["test/a.test.ts", "test/b.test.ts"]}])
    expect("la fila", f"| TM-A-01 | Uno `x` | [`test/a.test.ts`]({blob}/test/a.test.ts), "
           f"[`test/b.test.ts`]({blob}/test/b.test.ts) |\n\n{END}\n\nDespués\n" in out[MODEL], True)
    expect("lo de antes de las marcas", out[MODEL].startswith(f"Antes\n\n{BEGIN}\n\nSon 1, "), True)
    expect("repetirlo no cambia nada", render(Sample(), out[MODEL]), out)
    expect("sin diferencias", list(differences(out, dict(out))), [])
    expect("una línea cambiada", list(differences(out, {**out, API: out[API].replace("# API", "# Api")})), [(API, 3)])
    expect("una línea de menos", list(differences(out, {**out, CLAIMS: out[CLAIMS][:-2]})), [(CLAIMS, 7)])
    old = f"[`x`]({URL}/blob/{'b' * 40}/test/a.test.ts) y [así]({URL}/blob/{'b' * 40}/docs/x.md)\n"
    expect("los enlaces a sus tests, a los dos lados de la tabla",
           render(Sample(), old + model + old)[MODEL].count(f"{blob}/test/a.test.ts) y [así]({URL}/blob/{'b' * 40}/docs/x.md)"), 2)
    fails("enlace a un archivo que no está", "docs/nada.md", {"docs/api.md": "[a](nada.md)"})
    fails("la tabla y el JSON no coinciden", "no dice lo mismo", {"docs/threat-model.md": "| TM-A-01 | Otra | `test/a.test.ts` |\n"})
    fails("una afirmación sin fila", "no dice lo mismo", {"docs/threat-model.md": "\n"})
    fails("un test que no nombra su afirmación", "test/b.test.ts", {"test/b.test.ts": 'it("dos [TM-A-02]")'})
    model += old.replace("a.test.ts", "nada.test.ts")
    fails("un enlace a un test que ya no está", "test/nada.test.ts")
    model = "Sin marcas\n"
    fails("un modelo sin las marcas", "marcas")

    for failure in failures:
        print("  FALLO:", failure)
    print(f"Autoprueba: {'FALLO' if failures else 'OK'}.")
    return 2 if failures else 0


def main():
    for stream in (sys.stdout, sys.stderr):  # en Windows, una tubería no va en UTF-8 si no se pide
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="backslashreplace")
    ap = argparse.ArgumentParser(description="Fija la API y las afirmaciones del relayer en esta documentación.")
    ap.add_argument("--relayer", metavar="RUTA", help="una copia (clon o árbol de trabajo) de raiz-relayer")
    mode = ap.add_mutually_exclusive_group(required=True)
    mode.add_argument("--ref", help="el tag, la rama o el commit del relayer que se fija")
    mode.add_argument("--check", action="store_true", help="comprueba que lo fijado es lo que saldría de su commit")
    mode.add_argument("--self-test", action="store_true", help="comprueba el propio script")
    ap.add_argument("--root", default=os.path.dirname(os.path.dirname(os.path.abspath(__file__))), help="raíz del repo")
    args = ap.parse_args()
    if args.self_test:
        return self_test()
    if not args.relayer:
        ap.error("falta --relayer, la copia del relayer de la que se lee")

    def read(path):
        with open(os.path.join(args.root, path), encoding="utf-8") as file:
            return file.read()

    if args.ref:
        commit = Commit(args.relayer, args.ref)
    else:
        source = json.loads(read(CLAIMS))["source"]
        commit = Commit(args.relayer, source["commit"])
        commit.ref = source["ref"]
    files = render(commit, read(MODEL))
    label = f"raiz-relayer en {commit.id[:7]} ({commit.ref}), {len(json.loads(files[CLAIMS])['claims'])} afirmaciones"
    if args.ref:
        for path, text in files.items():
            with open(os.path.join(args.root, path), "w", encoding="utf-8", newline="\n") as file:
                file.write(text)
        print(f"Fijado: {label}. Escritos {', '.join(files)}.")
        return 0
    wrong = list(differences(files, {path: read(path) for path in files}))
    for path, line in wrong:
        print(f"{path}:{line}: no es lo que sale de ese commit: ¿se editó a mano?")
    print(f"Lo fijado: {'FALLO' if wrong else 'OK'}. {label}.")
    return 1 if wrong else 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as exc:  # noqa: BLE001
        print(f"ERROR: {type(exc).__name__}: {exc}", file=sys.stderr)
        sys.exit(2)
