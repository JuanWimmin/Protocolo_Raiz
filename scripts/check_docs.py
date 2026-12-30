#!/usr/bin/env python3
"""Comprueba los enlaces, los comandos y los tests que cita la documentación vigente.

Un documento que enlaza un archivo que ya no está, que manda correr un comando que ya no existe o que
da por probado algo con un test que ya no está, engaña a quien lo lee. Este script lee los Markdown de
`docs/` y los README de `tools/`, menos los históricos (HISTORICAL), y falla si algo no cuadra con el
repo. No usa la red.

Enlaces internos, es decir, los que no llevan a otra web:
  - el archivo o la carpeta existe, con las mismas mayúsculas (también si se corre en Windows);
  - el ancla es la de un título del documento enlazado, con las reglas de GitHub;
  - solo lleva ancla un enlace a un Markdown: la línea de un archivo de código cambia con el
    siguiente PR que lo toque.

Comandos, en los bloques marcados como `bash`, `sh`, `shell` o `console`:
  - el programa es uno de los que el script conoce (PROGRAMS). Si no, es un fallo y no un aviso: o
    está mal escrito, o hay que decidir aquí qué se comprueba de él;
  - el archivo que corren `bash`, `node` o `python3` existe y nombra las opciones `--x` que recibe;
  - el guion que corre `powershell -File` existe y tiene los parámetros `-X` que recibe;
  - el `npm run` está en el package.json de la carpeta;
  - la orden y las opciones de una CLI de `tools/` salen en su texto de uso, el de `--help`;
  - el workflow existe. Si el comando lo lanza, se puede lanzar a mano, tiene las entradas que se le
    pasan y no le falta ninguna obligatoria;
  - las rutas del repo existen.
Cada bloque parte de la raíz del repo o, si desde ahí no cuadra, de la carpeta en la que quedó el
anterior del mismo documento. Un bloque sin lenguaje también es un fallo, porque no se sabe si son
comandos: lo que no se ejecuta se marca como `text`.

Fuera de los bloques, también las rutas entre acentos graves que empiezan por una carpeta de la raíz,
como `contracts/pool/src/lib.rs`. Para citar una del relayer, se enlaza a su repositorio.

Tests:
  - un enlace cuyo texto es el nombre de un test, como [`ct_pay_09_there_is_no_fee`](…/test.rs), lleva a
    un archivo que tiene ese test, y el test no está desactivado. Vale para los de los contratos (Rust) y
    los de la app (Kotlin), también los que corren en un teléfono. Un `*` en el nombre son todos los que casan, y basta con que haya uno;
  - sin enlace, un nombre que empieza como los de los contratos (`ct_…`, `adv_…`, `limit_…`, `test_…`) es
    el de un test de `contracts/`. Ahí sí puede estar desactivado: el documento dice que se corre a mano;
  - la tabla del relayer de docs/threat-model.md dice lo mismo que la copia fijada de sus afirmaciones,
    docs/relayer-threat-model.claims.json.
Que un test pruebe lo que el documento dice de él no lo puede saber un script.

Los comandos del repositorio del relayer van en un bloque marcado como `bash relayer`. GitHub lo
enseña igual que los demás; aquí solo se cuenta. docs/relayer-api.md es una copia de ese repositorio
(scripts/pin_relayer_docs.py): de ella solo se miran los enlaces.

En un comando, `<texto>` es un valor que pone quien lee y vale por cualquier cosa; en una ruta, como
`docs/consent/merchant-v<n>.json`, tiene que casar con algún archivo. `[--opción valor]` es
opcional, y se comprueba igual.

Uso, como en el CI (en Windows, `python -I`):
    python3 -I scripts/check_docs.py              comprueba el repo
    python3 -I scripts/check_docs.py --self-test  comprueba que detecta cada tipo de fallo
Opciones:
    --root RUTA      raíz del repo (por defecto, la carpeta que contiene `scripts/`)
    --summary RUTA   añade el resultado en Markdown a ese archivo (p. ej. $GITHUB_STEP_SUMMARY)

Código de salida: 0 si todo está en orden; 1 si hay algo que corregir; 2 si falló la ejecución o la
autoprueba. Solo usa la biblioteca estándar de Python 3.8+.
"""
import argparse
import collections
import fnmatch
import json
import os
import posixpath
import re
import sys
import tempfile
import unicodedata
import urllib.parse

REPO = "Protocolo_Raiz"
CONSOLE = ("bash", "sh", "shell", "console")
UNREADABLE = ("bat", "cmd", "powershell", "ps1", "pwsh")   # comandos que este script no sabe leer
RELAYER = "relayer"
MAX_ANNOTATIONS = 10                 # GitHub muestra como mucho 10 anotaciones de error por paso

# Documentos que se conservan como registro y no se actualizan: los del apartado "Lo histórico" de
# docs/README.md.
HISTORICAL = (
    "docs/ARQUITECTURA_TECNICA.md",         # la arquitectura de la versión 1
    "docs/raiz_v2_spec_contratos.md",       # la especificación de los contratos de la versión 1
    "docs/PLAN_CLAUDE_CODE_SOW.md",         # el plan del primer SOW
    "docs/ESTADO_PROYECTO_2026-07-31.md",   # revisión de la versión 1
    "docs/REVISION_2026-08-27.md",          # revisión de la versión 1
    "docs/raiz_prompt_claude_code.md",      # el encargo con el que empezó el proyecto
    "docs/NuevaPropuesta/",                 # propuestas anteriores al SOW 2
    "docs/evidencia_sow/",                  # la evidencia del primer SOW
    "docs/presentacion/",                   # presentaciones
)

# Lo que escribe scripts/pin_relayer_docs.py desde el repositorio del relayer: los documentos copiados, la
# tabla de sus afirmaciones y la copia con la que se compara.
PINNED = ("docs/relayer-api.md",)
MODEL, CLAIMS = "docs/threat-model.md", "docs/relayer-threat-model.claims.json"

# Rutas que un comando o un texto puede nombrar aunque no estén en el repo. Un enlace, no: llevaría
# a quien lee a una página que no existe.
ABSENT = (
    # Las escriben el despliegue de v2 (deploy-testnet) y lo que se siembra, se mide y se alarga después.
    "manifest.json",
    "deployments.v1.json",
    "evidence/e2/",
    "evidence/e3/",
    "evidence/e4/",
    "android/app/src/main/assets/deployments.v2.json",
    # Las escribe el despliegue de `pocket` (deploy-pocket).
    "deployments.pocket.json",
    "evidence/s3/",
    # No se versionan: el token de Mapbox de cada persona y lo que deja compilar los contratos.
    "android/local.properties",
    "contracts/target/",
    "contracts/wasm-out/",
)

# Carpetas que no son del repo aunque estén en la copia de quien corre el script. Las que deja compilar van
# con su ruta: el código también tiene carpetas llamadas `build`.
UNTRACKED = {".git", ".gradle", ".kotlin", "node_modules", "__pycache__", "android/build", "android/app/build",
             "android/buildSrc/build", "contracts/target", "contracts/wasm-out"}

ANY = "\ue000"                       # lo que no se puede saber: un <texto> o lo que escribe un $(…)
PLACEHOLDER = re.compile(r"<[^\W\d_](?:[^<>\n]*[^<>\s])?>")
OPTIONAL = re.compile(r"\[(-[^\[\]\n]*)\]")

# Markdown
FENCE = re.compile(r"([ >]*)(`{3,}|~{3,})(.*)")
HEADING = re.compile(r" {0,3}#{1,6}[ \t]+(.*?)(?:[ \t]+#+)?[ \t]*")
CODE_SPAN = re.compile(r"(?<!`)(`+)(?!`)((?:(?!\n[ \t]*\n).)+?)(?<!`)\1(?!`)", re.S)
TARGETS = (
    re.compile(r"\]\(\s*(<[^<>\n]*>|[^()\s]*(?:\([^()\s]*\)[^()\s]*)*)(?:\s+(?:\"[^\"]*\"|'[^']*'))?\s*\)"),
    re.compile(r"^ {0,3}\[[^\]\n]+\]:[ \t]*(\S+)", re.M),
    re.compile(r"<(?:a|img)\b[^>]*?\b(?:href|src)\s*=\s*[\"']([^\"']+)[\"']"),
)
SCHEME = re.compile(r"[a-z][a-z0-9+.-]*:|//", re.I)
EXTERNAL_LINK = re.compile(r"\[((?:[^\[\]]|\[[^\[\]]*\])*)\]\(\s*<?(?:[a-z][a-z0-9+.-]*:|//)", re.I)

# Tests
LINK_END = re.compile(r"\]\(\s*<?([^()\s<>]+)")
TEST_FILE = re.compile(r"(?:^|/)(?:tests?|androidTest)(?:/.*\.(?:rs|kt)|\.rs)$")
CONTRACT_TEST = re.compile(r"(?:ct|adv|limit|test)_[\w*…]+")
TEST = re.compile(r"^((?:[ \t]*(?:#\[|@|//)[^\n]*\n)+)[ \t]*(?:fn (\w+)|fun (?:(\w+)|`([^`\n]+)`))\(", re.M)
CLAIM = re.compile(r"\| (TM-[\w-]+) \| (.+) \| (.+) \|")
CLAIM_TEST = re.compile(r"\[`([^`]+)`\]\(([^()\s]+)\)")

# Bash, lo justo para leer los comandos de un documento
SUBSTITUTION = re.compile(r"\$\(((?:[^()]|\([^()]*\))*)\)")
PART = re.compile(r"'[^']*'|\"(?:\\.|[^\"\\])*\"|\$\((?:[^()]|\([^()]*\))*\)|\\[^\n]|[^\s'\"\\;|&()<>]", re.S)
TOKEN = re.compile(r"(?P<skip>[ \t]+|\\\n|#[^\n]*)|(?P<redirection>\d?(?:>>?|<)(?:&\d)?)|(?P<operator>&&|\|\||[;|&()\n])"
                   r"|(?P<word>(?:" + PART.pattern + r")+)", re.S)
ASSIGNMENT = re.compile(r"[A-Za-z_]\w*=")

Block = collections.namedtuple("Block", "line info text")
Problem = collections.namedtuple("Problem", "path line message")


class Tree:
    """Las rutas del repo tal como están escritas: `os.path.exists` no distingue mayúsculas en Windows."""

    def __init__(self, root):
        self.root = root
        self.files, self.folders = set(), {""}
        for folder, folders, files in os.walk(root):
            base = os.path.relpath(folder, root).replace(os.sep, "/")
            prefix = "" if base == "." else base + "/"
            folders[:] = [name for name in folders if not {name, prefix + name} & UNTRACKED]
            self.folders.update(prefix + name for name in folders)
            self.files.update(prefix + name for name in files)
        self.top = {path for path in self.folders if path and "/" not in path}
        self._anchors, self._tests = {}, {}

    def exists(self, path):
        if "*" in path or ANY in path:
            pattern = re.compile(fnmatch.translate(path.replace(ANY, "*")))
            return any(pattern.match(known) for known in self.files | self.folders)
        return path in self.files or path in self.folders

    def read(self, path):
        with open(os.path.join(self.root, path), encoding="utf-8-sig") as file:
            return file.read()

    def anchors(self, path):
        if path not in self._anchors:
            self._anchors[path] = anchors_of(self.read(path))
        return self._anchors[path]

    def tests(self, path):
        if path not in self._tests:
            self._tests[path] = tests_of(self.read(path))
        return self._tests[path]


def covered(path, entries):
    """Si `path` es una de las entradas o está dentro de ella."""
    return any(path == entry.rstrip("/") or path.startswith(entry.rstrip("/") + "/") for entry in entries)


# --- Markdown ----------------------------------------------------------------------------------


def split_markdown(text):
    """El texto con los bloques de código en blanco, para que las líneas no se muevan, y los bloques."""
    prose, blocks, opening, body = [], [], None, []
    for number, line in enumerate(text.splitlines(), 1):
        fence = FENCE.fullmatch(line)
        if opening is None:
            if fence and "`" not in fence.group(3):
                opening, body = (number, fence), []
            prose.append("" if opening else line)
            continue
        prose.append("")
        start, first = opening
        if fence and fence.group(2).startswith(first.group(2)) and not fence.group(3).strip():
            blocks.append(Block(start, first.group(3).strip(), "\n".join(body)))
            opening = None
        else:                                # sin la sangría de la lista en la que está el bloque
            margin = len(first.group(1))
            body.append(line[margin:] if not line[:margin].strip(" >") else line)
    if opening is not None:
        blocks.append(Block(opening[0], None, ""))
    return "\n".join(prose), blocks


def anchors_of(markdown):
    """Las anclas que pone GitHub: el título en minúsculas, sin signos y con guiones por espacios."""
    prose, _ = split_markdown(markdown)
    found, seen = set(re.findall(r"<a\s+(?:id|name)=[\"']([^\"']+)[\"']", prose)), collections.Counter()
    for line in prose.splitlines():
        heading = HEADING.fullmatch(line)
        if heading:
            title = re.sub(r"!?\[([^\]]*)\]\([^)]*\)", r"\1", heading.group(1))   # de un enlace, su texto
            slug = "".join(c for c in title.strip().lower()
                           if c.isalnum() or c in " -_" or unicodedata.category(c).startswith("M")).replace(" ", "-")
            found.add(f"{slug}-{seen[slug]}" if seen[slug] else slug)
            seen[slug] += 1
    return found


def linked_path(document, target):
    """La ruta, desde la raíz del repo, a la que lleva un enlace interno de `document`."""
    file = target.partition("#")[0]
    base = "" if file.startswith("/") else posixpath.dirname(document)
    path = posixpath.normpath(posixpath.join(base, file.lstrip("/"))) if file else document
    return "" if path == "." else path


def link_problem(tree, document, target):
    """Qué falla en un enlace interno de `document`, o None."""
    path, anchor = linked_path(document, target), target.partition("#")[2]
    if path not in tree.files and path not in tree.folders:
        return f"el enlace a `{target}` no lleva a nada del repo"
    if not anchor:
        return None
    if path in tree.folders:
        path = posixpath.join(path, "README.md")
    if not path.endswith(".md"):
        return f"el enlace a `{target}` lleva ancla y no es un Markdown: enlaza el archivo, sin línea"
    if path not in tree.files or anchor not in tree.anchors(path):
        return f"`{path}` no tiene ningún título con el ancla `#{anchor}`"
    return None


# --- Tests -------------------------------------------------------------------------------------


def tests_of(source):
    """{nombre: si corre} de los tests de un archivo de Rust o de Kotlin."""
    class_off = re.search(r"^@Ignore\b", source, re.M)
    tests = {}
    for marks, *names in TEST.findall(source):
        if re.search(r"^[ \t]*(?:#\[test\]|@Test\b)", marks, re.M):
            tests["".join(names)] = not class_off and not re.search(r"^[ \t]*(?:#\[ignore|@Ignore)\b", marks, re.M)
    return tests


def cited_test(document, prose, span):
    """(nombre, archivo) del test que cita un código en línea, o None. Sin enlace, el archivo es ""."""
    name = " ".join(span.group(2).split())
    link = LINK_END.match(prose, span.end()) if span.start() and prose[span.start() - 1] == "[" else None
    path = linked_path(document, urllib.parse.unquote(link.group(1))) if link else ""
    if TEST_FILE.search(path) and not name.endswith((".rs", ".kt")) and name != posixpath.basename(path)[:-3]:
        return name, path                    # si no, es el archivo, o su clase
    return (name, "") if CONTRACT_TEST.fullmatch(name) else None


def test_problem(tree, name, path):
    """Qué falla al citar el test `name` del archivo `path` o, sin él, de los contratos. O None."""
    if path and path not in tree.files:
        return None                          # ya falla el enlace
    files = [path] if path else [file for file in tree.files if re.fullmatch(r"contracts/.*\.rs", file)]
    shape = re.compile(".*".join(re.escape(part) for part in re.split("[*…]", name)))
    cited = [runs for file in files for test, runs in tree.tests(file).items() if shape.fullmatch(test)]
    if not cited:
        return f"ningún test de `{path or 'contracts/'}` se llama `{name}`"
    if path and not all(cited):
        return f"el test `{name}` de `{path}` está desactivado"
    return None


def claim_problems(tree):
    """(línea, mensaje) de cada afirmación del relayer que MODEL no dice igual que la copia fijada."""
    copy = json.loads(tree.read(CLAIMS))
    source = "{repository}/blob/{commit}/".format(**copy["source"])
    pending = {claim["id"]: (claim["claim"], [(test, source + test) for test in claim["tests"]])
               for claim in copy["claims"]}
    for number, line in enumerate(tree.read(MODEL).splitlines(), 1):
        row = CLAIM.fullmatch(line)
        # Las que citan un test de este repositorio son de los contratos.
        if row and "](../" not in row.group(3) and pending.pop(row.group(1), None) != (row.group(2), CLAIM_TEST.findall(row.group(3))):
            yield number, f"la fila de `{row.group(1)}` no dice lo mismo que `{CLAIMS}`"
    for name in pending:
        yield 1, f"falta la fila de `{name}`, que está en `{CLAIMS}`"


# --- Comandos ----------------------------------------------------------------------------------


def tokens(source):
    """(clase, texto, órdenes de sus $(…), posición) de cada palabra y cada operador, y un salto al final."""
    position = 0
    while position < len(source):
        token = TOKEN.match(source, position)
        if token is None:
            raise ValueError(source.count("\n", 0, position))
        text, nested = token.group(), []
        if token.lastgroup == "word":
            parts = []
            for part in PART.findall(text):
                if part[0] == "'":
                    parts.append(part[1:-1])
                    continue
                nested += SUBSTITUTION.findall(part)
                part = SUBSTITUTION.sub(ANY, part)
                parts.append(re.sub(r"\\(.)", r"\1", part[1:-1] if part[0] == '"' else part, flags=re.S))
            text = "".join(parts)
        if token.lastgroup != "skip":
            yield token.lastgroup, text, nested, position
        position = token.end()
    yield "operator", "\n", [], position


def options_of(args):
    """[(opción o "", valor)] de `--out x`, `--out=x` y los argumentos sueltos."""
    pairs, option = [], ""
    for arg in args:
        if arg.startswith("-"):
            if option:
                pairs.append((option, ""))
            option, equals, value = arg.partition("=")
            if equals:
                pairs.append((option, value))
                option = ""
        else:
            pairs.append((option, arg))
            option = ""
    return pairs + ([(option, "")] if option else [])


def usage_of(tree, folder):
    """{orden: opciones} de una CLI de tools/, sacado de las líneas `node src/cli.ts …` de su uso."""
    usage, options = {}, None
    for name in ("cli.ts", "main.ts"):
        path = f"{folder}/src/{name}"
        for line in tree.read(path).splitlines() if path in tree.files else ():
            line = line.strip(" \t*/\"'`,")
            _, command, rest = line.partition("node src/cli.ts")
            if command:
                order = re.match(r"\s*([\w|-]*)", rest).group(1)
                order = "" if order.startswith("-") else order
                options = None if "|" in order else usage.setdefault(order, set())
            elif not re.match(r"\[?--", line):
                options = None               # lo que sigue ya no es la continuación de una orden
            if options is not None:
                options.update(re.findall(r"--[a-z][a-z0-9-]*", line))
    return usage


def dispatch_inputs(workflow):
    """{entrada: si es obligatoria} de `workflow_dispatch`, o None si el workflow no se lanza a mano."""
    path, inputs = [], None
    for line in workflow.splitlines():
        key = re.fullmatch(r"( *)[\"']?([\w-]+)[\"']?:(?:\s+(.*))?", line.rstrip())
        if not key:
            continue
        indent, name, value = len(key.group(1)), key.group(2), key.group(3) or ""
        while path and path[-1][0] >= indent:
            path.pop()
        path.append((indent, name))
        names = [name for _, name in path]
        if names == ["on", "workflow_dispatch"] or names == ["on"] and "workflow_dispatch" in value:
            inputs = {}
        elif names[:3] == ["on", "workflow_dispatch", "inputs"] and len(names) == 4:
            inputs[name] = False
        elif names[:3] == ["on", "workflow_dispatch", "inputs"] and names[4:] == ["required"]:
            inputs[names[3]] = value.startswith("true")
    return inputs


class Console:
    """Sigue los comandos de un documento: en qué carpeta corre cada uno y qué archivos deja."""

    def __init__(self, tree, folder, created):
        self.tree = tree
        self.folder = folder                 # desde la raíz del repo; None si se salió de él
        self.created = set(created)
        self.problems = []
        self.commands = 0
        self.line = 0

    def fail(self, message):
        self.problems.append((self.line, message))

    def run(self, source, line):
        """Comprueba las órdenes de `source`, que empieza en la línea `line` del documento."""
        source = OPTIONAL.sub(r" \1 ", PLACEHOLDER.sub(ANY, source))
        words, outer, redirected, self.line = [], [], "", line
        try:
            for kind, text, nested, position in tokens(source):
                if not words:
                    self.line = line + source.count("\n", 0, position)
                for order in nested:         # una orden dentro de $(…) no mueve la carpeta de fuera
                    start, here = self.folder, self.line
                    self.run(order, here)
                    self.folder, self.line = start, here
                if kind == "redirection":
                    redirected = "" if "&" in text else text
                elif kind == "word" and redirected:
                    if ">" in redirected:
                        self.create(text)
                    redirected = ""
                elif kind == "word":
                    words.append(text)
                else:
                    if words:
                        self.command(words)
                    words = []
                    if text == "(":
                        outer.append(self.folder)
                    elif text == ")" and outer:
                        self.folder = outer.pop()
        except ValueError as error:
            self.line = line + error.args[0]
            self.fail("no se puede leer este comando: ¿faltan unas comillas?")

    def command(self, words):
        while words and ASSIGNMENT.match(words[0]):     # VARIABLE=valor orden
            words = words[1:]
        if not words:
            return
        self.commands += 1
        name, args = words[0], words[1:]
        if "/" in name:
            self.script(words)
        elif name in PROGRAMS:
            PROGRAMS[name](self, args)
        else:
            self.fail(f"`{name}` no es un programa conocido: o está mal escrito, o falta en PROGRAMS, en "
                      "scripts/check_docs.py")

    # Rutas

    def locate(self, text):
        """`text` desde la raíz del repo, o None si cae fuera o no se puede saber."""
        if self.folder is None or text.startswith(("/", "~")) or re.search(r"[$…\s]|://", text):
            return None
        path = posixpath.normpath(posixpath.join(self.folder, text))
        return "" if path == "." else None if path.split("/")[0] == ".." else path

    def create(self, text):
        self.created.add(self.locate(text) or ANY)

    def check_path(self, text, from_root=False):
        paths = [self.locate(text)] + ([posixpath.normpath(text)] if from_root else [])
        if paths[0] is not None and not any(self.tree.exists(path) or covered(path, ABSENT) or
                                            covered(path, self.created) for path in paths):
            self.fail(f"la ruta `{text.replace(ANY, '<…>')}` no está en el repo")

    # Qué se comprueba de cada programa

    def nothing(self, args):
        """Del intérprete o de fuera del repo, y sin rutas del repo entre sus argumentos."""

    def paths(self, args):
        """De fuera del repo: solo se miran las rutas que recibe."""
        for option, value in options_of(args):
            if option in ("--out-dir", "--out-file"):
                self.create(value)
            elif "/" in value:
                self.check_path(value)

    def mkdir(self, args):
        for folder in args:
            self.create(folder)

    def cd(self, args):
        target = args[0] if args else "~"
        path = "" if posixpath.basename(target.rstrip("/")) == REPO else self.locate(target)
        if path is not None and path not in self.tree.folders:
            if not covered(path, self.created):
                self.fail(f"la carpeta `{target}` no está en el repo")
            path = None
        self.folder = path

    def git(self, args):
        if args[:1] == ["clone"]:
            self.create(posixpath.basename(args[-1]))

    def script(self, args):
        """`bash`, `node` y `python3` corren un archivo del repo, que nombra las opciones que recibe."""
        while args and args[0].startswith("-"):
            if args[0] in ("-c", "-e", "-m", "--eval"):
                return                       # el código va en el propio comando
            args = args[1:]
        path = self.locate(args[0]) if args else None
        if path is None:
            self.fail("no se sabe qué archivo corre este comando. Si es del relayer, va en un bloque `bash relayer`")
        elif path not in self.tree.files:
            self.fail(f"`{args[0]}` no está en el repo")
        elif re.fullmatch(r"tools/[^/]+/src/cli\.ts", path):
            self.cli(path.rsplit("/", 2)[0], args[1:])
        else:
            source = self.tree.read(path)
            for option, _ in options_of(args[1:]):
                if re.fullmatch(r"--\w[\w-]*", option) and not re.search(option + r"(?![\w-])", source):
                    self.fail(f"`{args[0]}` no tiene la opción `{option}`")

    def powershell(self, args):
        """`powershell -File guion.ps1 -Nombre valor`: el guion es del repo y declara esos parámetros."""
        flags = [arg.lower() for arg in args]
        script = args[flags.index("-file") + 1:] if "-file" in flags else []
        path = self.locate(script[0]) if script else None
        if path is None:
            return self.fail("de `powershell` solo se sabe comprobar `-File` con un guion del repo")
        if path not in self.tree.files:
            return self.fail(f"`{script[0]}` no está en el repo")
        block = re.search(r"^param\((.*?)^\)", self.tree.read(path), re.S | re.M | re.I)
        declared = {name.lower() for name in re.findall(r"\]\s*\$(\w+)", block.group(1))} if block else set()
        for word in script[1:]:
            if re.fullmatch(r"-[a-z]\w*", word, re.I) and word[1:].lower() not in declared:
                self.fail(f"`{script[0]}` no tiene el parámetro `{word}`")
        return None

    def cli(self, tool, args):
        usage = usage_of(self.tree, tool)
        order = args[0] if args and not args[0].startswith("-") else ""
        if order not in usage:
            orders = ", ".join(sorted(filter(None, usage))) or "ninguna"
            return self.fail(f"`{tool}` no tiene la orden `{order}`. Las que salen en su uso: {orders}")
        for option, value in options_of(args[1:] if order else args):
            if option and option not in usage[order] and option not in ("--", "--help"):
                self.fail(f"`{tool}` no tiene la opción `{option}`" + (f" en `{order}`" if order else ""))
            elif option in ("--out", "--summary"):
                self.create(value)
            elif option != "--repo" and "=" not in value and ("/" in value or value.endswith(".json")):
                self.check_path(value, from_root=True)   # tools/evidence las resuelve desde la raíz

    def npm(self, args):
        folder = self.folder
        if folder is None or posixpath.join(folder, "package.json") not in self.tree.files:
            return self.fail(f"`npm` corre en una carpeta sin package.json (`{folder or 'la raíz'}`)")
        if args == ["test"]:
            args = ["run", "test"]
        if args[:1] == ["ci"]:
            if posixpath.join(folder, "package-lock.json") not in self.tree.files:
                self.fail(f"`npm ci` necesita un package-lock.json, y `{folder}` no lo tiene")
        elif args[:1] == ["run"] and len(args) > 1:
            script = json.loads(self.tree.read(posixpath.join(folder, "package.json"))).get("scripts", {}).get(args[1])
            if script is None:
                return self.fail(f"`{folder}/package.json` no tiene el script `{args[1]}`")
            words = script.split()
            if words[0] in ("bash", "node", "python3"):  # lo que va tras `--` se lo pasa npm al script
                self.script(words[1:] + (args[args.index("--") + 1:] if "--" in args else []))
        else:
            self.fail(f"`npm {' '.join(args[:1])}` no se sabe comprobar: falta en scripts/check_docs.py")

    def gh(self, args):
        pairs = options_of(args)
        if any(option in ("--repo", "-R") and posixpath.basename(value) != REPO for option, value in pairs):
            return                           # de otro repositorio
        if args[:2] == ["workflow", "run"]:
            name = next((value for option, value in pairs[2:] if not option), "")
            self.workflow(name, [value.partition("=")[0] for option, value in pairs
                                 if option in ("-f", "-F", "--field", "--raw-field")])
        for option, value in pairs:
            if option in ("--dir", "-D"):
                self.create(value)
            elif option in ("--workflow", "-w") or option == "--signer-workflow" and f"/{REPO}/" in value:
                self.workflow(posixpath.basename(value))

    def workflow(self, name, inputs=None):
        path = f".github/workflows/{name}"
        if path not in self.tree.files:
            return self.fail(f"el workflow `{name}` no está en .github/workflows/")
        if inputs is None:
            return None
        declared = dispatch_inputs(self.tree.read(path))
        if declared is None:
            return self.fail(f"el workflow `{name}` no se puede lanzar a mano: no tiene `workflow_dispatch`")
        for entry in inputs:
            if entry not in declared:
                self.fail(f"el workflow `{name}` no tiene la entrada `{entry}`")
        for entry, required in declared.items():
            if required and entry not in inputs:
                self.fail(f"al workflow `{name}` le falta la entrada obligatoria `{entry}`")
        return None


# Los programas que pueden salir en un documento y qué se comprueba de cada uno.
PROGRAMS = {
    "bash": Console.script, "node": Console.script, "python3": Console.script, "powershell": Console.powershell,
    "npm": Console.npm, "gh": Console.gh, "git": Console.git, "cd": Console.cd, "mkdir": Console.mkdir,
    "apksigner": Console.paths, "cat": Console.paths, "curl": Console.paths, "grep": Console.paths,
    "cmp": Console.paths, "jq": Console.paths, "sha256sum": Console.paths, "stellar": Console.paths,
    "export": Console.nothing, "read": Console.nothing, "ssh-keygen": Console.nothing, "unset": Console.nothing,
    "unzip": Console.nothing,                # las rutas que recibe son de dentro del archivo
    "adb": Console.nothing,                  # y aquí, del teléfono
}


# --- El repo -----------------------------------------------------------------------------------


class Result:
    def __init__(self):
        self.problems = []
        self.documents = self.links = self.anchors = self.paths = self.commands = self.relayer = 0
        self.tests = self.claims = 0

    @property
    def ok(self):
        return not self.problems

    @property
    def counts(self):
        return (f"{self.documents} documentos, {self.links} enlaces internos ({self.anchors} con ancla), "
                f"{self.paths} rutas citadas, {self.commands} comandos, {self.tests} tests citados y "
                f"{self.claims} afirmaciones del relayer. Sin comprobar, por ser de su repositorio: "
                f"{self.relayer} bloque{'' if self.relayer == 1 else 's'}.")


def check(root, historical=HISTORICAL):
    tree, result = Tree(root), Result()
    for entry in historical:
        if entry.rstrip("/") not in tree.files | tree.folders:
            result.problems.append(Problem("scripts/check_docs.py", 1, f"HISTORICAL nombra `{entry}`, que ya no está"))
    for path in sorted(tree.files):
        if re.fullmatch(r"docs/.*\.md|tools/[^/]+/README(\.\w+)?\.md", path) and not covered(path, historical):
            result.documents += 1
            check_document(tree, path, result)
    if not result.documents:
        raise RuntimeError(f"no hay documentos en {root}: ¿es la raíz del repo?")
    result.claims = len(json.loads(tree.read(CLAIMS))["claims"])
    result.problems += [Problem(MODEL, line, message) for line, message in claim_problems(tree)]
    return result


def check_document(tree, document, result):
    prose, blocks = split_markdown(tree.read(document))
    found = []                               # (línea, mensaje)

    # El código en línea no tiene enlaces: se tapa sin mover las posiciones.
    masked = CODE_SPAN.sub(lambda span: re.sub(r"[^\n]", "x", span.group()), prose)
    for pattern in TARGETS:
        for link in pattern.finditer(masked):
            target = urllib.parse.unquote(link.group(1).strip("<>"))
            if not SCHEME.match(target):
                result.links += 1
                result.anchors += "#" in target
                found.append((masked.count("\n", 0, link.start()) + 1, link_problem(tree, document, target)))

    if document in PINNED:                   # sus rutas, sus tests y sus comandos son de otro repositorio
        result.relayer += sum((block.info or "?").split()[0] in CONSOLE for block in blocks)
        prose, blocks = "", []

    external = [link.span(1) for link in EXTERNAL_LINK.finditer(masked)]
    for span in CODE_SPAN.finditer(prose):
        if any(start <= span.start() < end for start, end in external):
            continue                         # el texto de un enlace a otro repositorio
        line, cited = prose.count("\n", 0, span.start()) + 1, cited_test(document, prose, span)
        if cited:
            result.tests += 1
            found.append((line, test_problem(tree, *cited)))
        for word in PLACEHOLDER.sub(ANY, span.group(2)).split():
            word = word.strip(",;()\"'")
            if "/" in word and word.split("/")[0] in tree.top and not re.search(r"[$…{}]", word):
                result.paths += 1
                path = posixpath.normpath(word)
                if not tree.exists(path) and not covered(path, ABSENT):
                    found.append((line, f"la ruta `{word.replace(ANY, '<…>')}` no está en el repo"))

    folder, created = "", set()
    for block in blocks:
        language, *marks = (block.info or "?").split()
        if block.info is None:
            found.append((block.line, "este bloque de código no se cierra"))
        elif not block.info:
            found.append((block.line, "este bloque no dice su lenguaje: si son comandos, `bash`; si no, `text`"))
        elif language in UNREADABLE:
            found.append((block.line, f"los comandos de `{language}` no se saben comprobar: falta en scripts/check_docs.py"))
        elif language in CONSOLE and RELAYER in marks:
            result.relayer += 1
        elif language in CONSOLE:
            tries = []
            for start in dict.fromkeys(("", folder)):
                console = Console(tree, start, created)
                console.run(re.sub(r"^\$ ", "", block.text, flags=re.M), block.line + 1)
                tries.insert(0, console)     # con los mismos fallos, cuenta la carpeta del bloque anterior
                if not console.problems:
                    break
            best = min(tries, key=lambda console: len(console.problems))
            result.commands += best.commands
            found += best.problems
            created = best.created
            folder = folder if best.folder is None else best.folder

    result.problems += [Problem(document, line, message) for line, message in sorted(found, key=lambda item: item[0])
                        if message]


def report(result, summary=""):
    for problem in result.problems:
        print(f"{problem.path}:{problem.line}: {problem.message}")
    if os.environ.get("GITHUB_ACTIONS") == "true":
        for problem in result.problems[:MAX_ANNOTATIONS]:
            message = problem.message.replace("%", "%25")
            print(f"::error file={problem.path},line={problem.line}::{message}")
    verdict = "OK" if result.ok else f"FALLO, {len(result.problems)} por corregir"
    print(f"Documentación: {verdict}. {result.counts}")
    if summary:
        with open(summary, "a", encoding="utf-8") as file:
            file.write(f"### Documentación: {verdict}\n\n{result.counts}\n")
            file.writelines(f"\n- `{p.path}:{p.line}`: {p.message}" for p in result.problems)
            file.write("\n")


# --- Autoprueba --------------------------------------------------------------------------------

SAMPLE = {
    "docs/guide.md": "# Guía\n\n## Dos veces\n\n## Dos veces\n\n## `yield_adapter`: qué hace, y qué no\n\n"
                     "```bash\n# esto no es un título\ncd tools\n```\n",
    "docs/old/plan.md": "[roto](nada.md)\n",
    "docs/consent/text-v1.json": "{}\n",
    "docs/relayer-api.md": "[a](#api) `docs/nada.md` `ct_nada`\n\n# API\n\n```\nsin lenguaje\n```\n\n```bash\nnpm run nada\n```\n",
    MODEL: "| TM-A-01 | Uno `x` | [`test/a.ts`](https://r/blob/abc/test/a.ts), [`test/b.ts`](https://r/blob/abc/test/b.ts) |\n"
           "| TM-A-02 | Dos | [`test/a.ts`](https://r/blob/abc/test/a.ts) |\n",
    CLAIMS: "{\"source\": {\"repository\": \"https://r\", \"commit\": \"abc\"}, \"claims\": [\n"
            "{\"id\": \"TM-A-01\", \"claim\": \"Uno `x`\", \"tests\": [\"test/a.ts\", \"test/b.ts\"]},\n"
            "{\"id\": \"TM-A-02\", \"claim\": \"Dos\", \"tests\": [\"test/a.ts\"]}]}\n",
    "contracts/pool/src/lib.rs": "\n",
    "contracts/pool/src/test.rs": "#[test]\nfn ct_a_01_uno() {}\n\n#[test]\n#[should_panic(expected = \"x\")] // nota\n"
                                  "fn ct_a_02_dos() {}\n\n#[test]\n#[ignore = \"tarda\"]\nfn adv_apagado() {}\n\n"
                                  "#[allow(unused)]\nfn test_ayuda() {}\n",
    "android/app/src/test/UnoTest.kt": "class UnoTest {\n    @Test\n    fun `suma, resta y (a veces) falla`() {}\n\n"
                                       "    @Test\n    fun uno() = x()\n\n    @Ignore\n    @Test\n    fun apagado() {}\n}\n",
    "android/app/src/test/DosTest.kt": "@Ignore(\"sin red\")\nclass DosTest {\n    @Test\n    fun dos() {}\n}\n",
    "android/app/src/androidTest/TresTest.kt": "class TresTest {\n    @Test\n    fun tres() {}\n}\n",
    "android/app/src/build/Version.kt": "\n",
    "android/app/build/Version.class": "\n",
    "scripts/build.sh": "case \"$1\" in --print-image) echo imagen ;; esac\n",
    "scripts/look.py": "ap.add_argument(\"--self-test\")\n",
    "scripts/phone.ps1": "[CmdletBinding()]\nparam(\n  [Parameter(Mandatory = $true)][string]$Out,\n  [switch]$Offline\n)\n$Otra = 1\n",
    "tools/foo/README.md": "```bash\ncd tools/foo\nnpm ci --ignore-scripts\n```\n\n"
                           "```bash\nnode src/cli.ts check --manifest foo.json\n```\n",
    "tools/foo/foo.json": "{}\n",
    "tools/foo/package.json": "{\"scripts\": {\"verify\": \"node src/cli.ts check\", \"test\": \"vitest run\"}}\n",
    "tools/foo/package-lock.json": "{}\n",
    "tools/foo/src/cli.ts": "const USAGE = `Uso:\n  node src/cli.ts check  --manifest M [--strict]\n"
                            "                         [--v2-url URL]\n  node src/cli.ts plan   --out CARPETA\n\n"
                            "  --lejos  No es de ninguna orden.`;\n",
    ".github/workflows/ci.yml": "name: ci\non:\n  pull_request:\njobs:\n  a:\n    steps: []\n",
    ".github/workflows/deploy.yml": "name: deploy\non:\n  workflow_dispatch:\n    inputs:\n      release:\n"
                                    "        description: \"Versión\"\n        required: true\n      dry:\n"
                                    "        default: false\npermissions: {}\n",
}


def console(*lines):
    return "```bash\n" + "\n".join(lines) + "\n```\n"


# (qué se prueba, el documento, un trozo de cada mensaje que tiene que salir, en orden)
CASES = (
    # Enlaces
    ("enlaces que valen", "[a](guide.md) [b](guide.md#guía) [c](../contracts/pool) [d](#título) [e](/docs/guide.md)\n"
                          "![f](<guide.md> \"pie\") <a href=\"guide.md\">g</a>\n\n[h]: guide.md\n\n# Título\n", []),
    ("enlaces de otra web, y los que están en código", "[a](https://example.com/x#y) [b](mailto:x) `[c](nada.md)`\n\n"
                                                       "```text\n[d](nada.md)\n```\n", []),
    ("enlace a un archivo que no está", "[a](nada.md)\n", ["`nada.md` no lleva"]),
    ("enlace con otras mayúsculas", "[a](Guide.md)\n", ["`Guide.md` no lleva"]),
    ("enlace que se sale del repo", "[a](../../fuera.md)\n", ["no lleva"]),
    ("enlace a lo que deja compilar", "[a](../android/app/src/build/Version.kt) [b](../android/app/build/Version.class)\n",
     ["Version.class` no lleva"]),
    ("enlace a lo que escribirá el despliegue", "[a](../manifest.json)\n", ["no lleva"]),
    ("enlace de imagen, de referencia y de HTML", "![a](x.png)\n\n[b]: y.md\n\n<img src=\"z.png\">\n",
     ["x.png", "y.md", "z.png"]),
    ("título repetido, con código y con signos", "[a](guide.md#dos-veces-1) "
                                                 "[b](guide.md#yield_adapter-qué-hace-y-qué-no)\n", []),
    ("ancla que no está", "[a](guide.md#otra)\n", ["ancla `#otra`"]),
    ("ancla de un comentario dentro de un bloque", "[a](guide.md#esto-no-es-un-título)\n", ["ancla"]),
    ("ancla del propio documento", "# Uno\n\n[a](#uno) [b](#dos)\n", ["ancla `#dos`"]),
    ("línea de un archivo de código", "[a](../contracts/pool/src/lib.rs#L10)\n", ["sin línea"]),
    # Rutas entre acentos graves
    ("rutas que valen", "`contracts/pool/src/lib.rs`, `docs/consent/text-v<n>.json`, `evidence/e2/REPORT.md`, `a/b` y\n"
                        "`scripts/build.sh --print-image`\n", []),
    ("ruta que no está", "Está en `contracts/nada/src/lib.rs`.\n", ["`contracts/nada/src/lib.rs` no está"]),
    ("ruta con otras mayúsculas", "`contracts/Pool/src/lib.rs`\n", ["`contracts/Pool/src/lib.rs` no está"]),
    ("ruta con un hueco que no casa con nada", "`docs/consent/otro-v<n>.json`\n", ["otro-v<…>.json"]),
    ("ruta del relayer, enlazada", "[`docs/api.md`](https://github.com/x/y/blob/main/docs/api.md)\n", []),
    ("ruta del relayer, sin enlazar", "`docs/api.md`\n", ["`docs/api.md` no está"]),
    # Tests
    ("tests que valen", "[`ct_a_01_uno`](../contracts/pool/src/test.rs) [`ct_a_*`](<../contracts/pool/src/test.rs>)\n"
                        "[`suma, resta y (a veces)\nfalla`](../android/app/src/test/UnoTest.kt) `ct_a_02_dos`, `ct_a_…_dos`\n", []),
    ("tests que corren en un teléfono", "[`tres`](../android/app/src/androidTest/TresTest.kt) [`cuatro`](../android/app/src/androidTest/TresTest.kt)\n",
     ["TresTest.kt` se llama `cuatro`"]),
    ("test que no está en el archivo enlazado", "[`ct_a_01`](../contracts/pool/src/test.rs)\n"
                                                "[`ct_a_01_uno`](../android/app/src/test/UnoTest.kt)\n",
     ["`contracts/pool/src/test.rs` se llama `ct_a_01`", "UnoTest.kt` se llama `ct_a_01_uno`"]),
    ("grupo de tests que no casa con ninguno", "[`ct_b_*`](../contracts/pool/src/test.rs) `ct_b_*`\n", ["`ct_b_*`"] * 2),
    ("función que no es un test", "[`test_ayuda`](../contracts/pool/src/test.rs) `test_ayuda`\n", ["`test_ayuda`"] * 2),
    ("test desactivado", "[`adv_apagado`](../contracts/pool/src/test.rs) [`apagado`](../android/app/src/test/UnoTest.kt)\n"
                         "[`dos`](../android/app/src/test/DosTest.kt) [`*_a*`](../contracts/pool/src/test.rs)\n", ["desactivado"] * 4),
    ("test desactivado, sin enlace: se corre a mano", "`adv_apagado`\n", []),
    ("test de los contratos que no está, sin enlace", "`limit_nada` y `limits_nada`\n", ["`contracts/` se llama `limit_nada`"]),
    ("archivo de tests, enlazado por otro nombre", "[`UnoTest.kt`](../android/app/src/test/UnoTest.kt) "
                                                   "[los de `Uno`](../android/app/src/test/UnoTest.kt) "
                                                   "[`UnoTest`](../android/app/src/test/UnoTest.kt)\n", []),
    ("test de un archivo que no está", "[`uno`](../android/app/src/test/Nada.kt)\n", ["no lleva a nada"]),
    # Bloques
    ("bloque sin lenguaje", "```\nls\n```\n", ["no dice su lenguaje"]),
    ("bloque de PowerShell", "```powershell\nGet-Item x\n```\n", ["`powershell`"]),
    ("bloque sin cerrar", "```bash\ncd tools\n", ["no se cierra"]),
    ("bloque del relayer", "```bash relayer\nnpm run nada\nprograma-raro\n```\n", []),
    ("bloque dentro de una lista", "1. Uno:\n\n   ```bash\n   bash scripts/nada.sh\n   ```\n", ["`scripts/nada.sh` no está"]),
    ("bloque dentro de una cita", "> ```console\n> $ bash scripts/nada.sh\n> ```\n", ["`scripts/nada.sh` no está"]),
    ("bloque dentro de una cita, que vale", "> ```bash\n> cd tools/foo\n> npm test\n> ```\n", []),
    ("comillas sin cerrar", console("cat 'x"), ["comillas"]),
    # Programas y scripts
    ("programa desconocido", console("cargo-raro build"), ["`cargo-raro` no es un programa conocido"]),
    ("programa desconocido detrás de otro", console("cat x | raro && otro", "export A=\"$(tercero)\""),
     ["`raro`", "`otro`", "`tercero`"]),
    ("scripts que valen", console("bash scripts/build.sh --print-image   # comentario", "python3 -I scripts/look.py \\",
                                  "  --self-test", "X=1 bash scripts/build.sh", "node -e 'cosa(\"x/y\")'"), []),
    ("script que no está", console("bash scripts/nada.sh", "python3 scripts/nada.py", "scripts/nada.sh"),
     ["scripts/nada.sh", "scripts/nada.py", "scripts/nada.sh"]),
    ("opción que el script no tiene", console("python3 scripts/look.py --self"), ["opción `--self`"]),
    ("script de una carpeta que no se conoce", console("cd ~/otro && bash x.sh"), ["bloque `bash relayer`"]),
    ("guion de PowerShell que vale", console("powershell -ExecutionPolicy Bypass -File scripts/phone.ps1 -offline -Out ../x/<y>.json",
                                             "adb -s <serie> shell am instrument -w a.b/c.d"), []),
    ("guion de PowerShell que no está", console("powershell -File scripts/nada.ps1 -Out x"), ["`scripts/nada.ps1` no está"]),
    ("parámetro que el guion de PowerShell no tiene", console("powershell -File scripts/phone.ps1 -Nada x -Otra 1", "powershell -File scripts/look.py -Out x"),
     ["parámetro `-Nada`", "parámetro `-Otra`", "parámetro `-Out`"]),
    ("PowerShell sin guion", console("powershell -Command 'Get-Item x'", "powershell -File", "powershell -File C:/x/y.ps1"),
     ["solo se sabe comprobar `-File`"] * 2 + ["`C:/x/y.ps1` no está"]),
    # Carpetas y rutas
    ("carpetas", console("cd tools/foo", "npm test") + "\n" + console("npm run verify") + "\n" + console("cat scripts/look.py"), []),
    ("carpeta que no está", console("cd tools/nada"), ["carpeta `tools/nada`"]),
    ("subcarpeta con paréntesis", console("(cd tools/foo && npm test)", "bash scripts/build.sh"), []),
    ("subcarpeta dentro de $(…)", console("cat \"$(cd tools/foo && cat foo.json)\" scripts/look.py"), []),
    ("clonar y entrar", console("git clone https://github.com/<dueño>/Protocolo_Raiz && cd Protocolo_Raiz",
                                "bash scripts/build.sh"), []),
    ("lo que crea un comando anterior", console("mkdir scripts/a", "cat x > scripts/b", "stellar x --out-dir scripts/c",
                                                "cat scripts/a/1 scripts/b") + "\n" + console("cat scripts/c/<nombre>.wasm"), []),
    ("rutas de fuera o que no se saben", console("cat ~/x/y ../x/y \"$HOME/x\" contracts/target/x.wasm", "curl https://<host>/x"), []),
    ("ruta de un comando que no está", console("sha256sum docs/nada.json"), ["`docs/nada.json` no está"]),
    ("un hueco no es una redirección", console("cat <el archivo> docs/nada.json"), ["`docs/nada.json` no está"]),
    # npm
    ("npm run que no está", console("cd tools/foo", "npm run nada"), ["el script `nada`"]),
    ("npm sin package.json", console("npm ci"), ["sin package.json"]),
    ("orden de npm que no se comprueba", console("cd tools/foo", "npm publish"), ["`npm publish`"]),
    ("opción que npm run pasa a la CLI", console("cd tools/foo", "npm run verify -- --strict", "npm run verify -- --nada"),
     ["opción `--nada` en `check`"]),
    # CLI de tools/
    ("órdenes de una CLI", console("node tools/foo/src/cli.ts check --manifest tools/foo/foo.json [--v2-url URL] [--strict]",
                                   "node tools/foo/src/cli.ts plan --out plan/"), []),
    ("ruta de una CLI desde la raíz", console("cd tools/foo", "node src/cli.ts check --manifest tools/foo/foo.json"), []),
    ("orden que la CLI no tiene", console("node tools/foo/src/cli.ts borrar"), ["orden `borrar`"]),
    ("CLI sin su orden", console("node tools/foo/src/cli.ts --strict"), ["orden ``"]),
    ("opción de otra orden", console("node tools/foo/src/cli.ts plan --strict"), ["opción `--strict` en `plan`"]),
    ("opción optativa que la CLI no tiene", console("node tools/foo/src/cli.ts plan [--nada X]"), ["opción `--nada`"]),
    ("opción que solo sale en una explicación", console("node tools/foo/src/cli.ts plan --lejos"), ["`--lejos`"]),
    ("archivo que se le da a la CLI", console("node tools/foo/src/cli.ts check --manifest nada.json"), ["`nada.json` no está"]),
    # Workflows
    ("workflows que valen", console("gh workflow run deploy.yml --ref main -f release=v1 -f dry=true",
                                    "gh run list --workflow ci.yml", "gh run list --repo x/otro --workflow nada.yml"), []),
    ("workflow que no está", console("gh workflow run nada.yml", "gh run list --workflow nada.yml",
                                     "gh attestation verify x --signer-workflow x/Protocolo_Raiz/.github/workflows/nada.yml"),
     ["`nada.yml`"] * 3),
    ("workflow que no se lanza a mano", console("gh workflow run ci.yml"), ["`workflow_dispatch`"]),
    ("entrada que el workflow no tiene", console("gh workflow run deploy.yml -f release=v1 -f nada=1"), ["entrada `nada`"]),
    ("entrada obligatoria que falta", console("gh workflow run deploy.yml"), ["obligatoria `release`"]),
)


def self_test():
    failures, total = [], 0

    def expect(name, files, wanted, historical=("docs/old/",), counts=""):
        nonlocal total
        total += 1
        with tempfile.TemporaryDirectory() as root:
            for path, text in files.items():
                full = os.path.join(root, *path.split("/"))
                os.makedirs(os.path.dirname(full), exist_ok=True)
                with open(full, "w", encoding="utf-8", newline="\r\n" if "CRLF" in name else "\n") as file:
                    file.write(text)
            try:
                result = check(root, historical)
                got = [problem.message for problem in result.problems]
            except RuntimeError as error:
                got = [str(error)]
        if len(got) != len(wanted) or any(part not in message for part, message in zip(wanted, got)):
            failures.append(f"{name}: esperaba {wanted} y salió {got}")
        elif counts and result.counts != counts:
            failures.append(f"{name}: esperaba {counts!r} y salió {result.counts!r}")

    for name, document, wanted in CASES:
        expect(name, {**SAMPLE, "docs/doc.md": document}, wanted)
    expect("los mismos archivos con CRLF", {**SAMPLE, "docs/doc.md": console("cd tools/foo \\", "  && npm test") +
                                            "\n[a](guide.md#dos-veces-1)\n"}, [])
    expect("npm ci sin package-lock.json", {path: text for path, text in SAMPLE.items() if "package-lock" not in path},
           ["necesita un package-lock.json"])
    expect("los README de tools/ también cuentan", {**SAMPLE, "tools/foo/README.md": "[a](nada.md)\n"}, ["nada.md"])
    expect("un histórico fuera de la lista", SAMPLE, ["nada.md"], historical=())
    expect("un histórico que ya no está", SAMPLE, ["`docs/otro.md`, que ya no está"], historical=("docs/old/", "docs/otro.md"))
    expect("la copia del relayer: solo sus enlaces", {**SAMPLE, PINNED[0]: "[a](nada.md) `docs/nada.md`\n"}, ["nada.md` no lleva"])
    for name, old, new in (("otro texto", "| Dos |", "| Dos. |"), ("otro test", "b.ts`]", "c.ts`]"),
                           ("otro commit", "abc/test/b", "abd/test/b"), ("otro identificador", "TM-A-02", "TM-A-03")):
        expect(f"afirmación del relayer con {name}", {**SAMPLE, MODEL: SAMPLE[MODEL].replace(old, new)},
               ["la fila de"] + ["falta la fila de `TM-A-02`"] * (old == "TM-A-02"))
    expect("afirmación del relayer repetida", {**SAMPLE, MODEL: SAMPLE[MODEL] * 2}, ["la fila de"] * 2)
    ours = "| TM-B-01 | De un contrato | [`ct_a_01_uno`](../contracts/pool/src/test.rs) |\n"
    expect("una afirmación de los contratos no es del relayer", {**SAMPLE, MODEL: SAMPLE[MODEL] + ours}, [])
    expect("ni sirve por la del relayer", {**SAMPLE, MODEL: SAMPLE[MODEL].replace("https://r/blob/abc", "..")},
           ["no lleva a nada"] * 3 + ["falta la fila de `TM-A-01`", "falta la fila de `TM-A-02`"])
    expect("lo que se cuenta", {**SAMPLE, "docs/doc.md": "[a](guide.md#guía) `scripts/look.py` `ct_a_01_uno`\n"
                                                         "[`uno`](../android/app/src/test/UnoTest.kt)\n"}, [],
           counts="5 documentos, 3 enlaces internos (2 con ancla), 1 rutas citadas, 4 comandos, 2 tests citados y "
                  "2 afirmaciones del relayer. Sin comprobar, por ser de su repositorio: 1 bloque.")
    expect("una carpeta que no es el repo", {"otro.txt": "\n"}, ["¿es la raíz del repo?"], historical=())

    for failure in failures:
        print("  FALLO:", failure)
    print(f"Autoprueba: {'FALLO' if failures else 'OK'}, {total - len(failures)} de {total} casos.")
    return 2 if failures else 0


def main():
    for stream in (sys.stdout, sys.stderr):  # en Windows, una tubería no va en UTF-8 si no se pide
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="backslashreplace")
    ap = argparse.ArgumentParser(description="Comprueba los enlaces, los comandos y los tests que cita la documentación.")
    ap.add_argument("--root", default=os.path.dirname(os.path.dirname(os.path.abspath(__file__))), help="raíz del repo")
    ap.add_argument("--summary", default="", help="archivo al que añadir el resultado en Markdown")
    ap.add_argument("--self-test", action="store_true", help="comprueba que detecta cada tipo de fallo")
    args = ap.parse_args()
    if args.self_test:
        return self_test()
    result = check(args.root)
    report(result, args.summary)
    return 0 if result.ok else 1


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as exc:  # noqa: BLE001
        print(f"ERROR: {type(exc).__name__}: {exc}", file=sys.stderr)
        sys.exit(2)
