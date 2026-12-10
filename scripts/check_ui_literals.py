#!/usr/bin/env python3
"""Comprueba que no quedan textos visibles escritos en el código Kotlin de la interfaz.

Regla de la app (E3 del SOW 2): ningún texto visible queda en Kotlin. Todos salen de
`res/values/strings_*.xml` (inglés) y `res/values-es/strings_*.xml` (español), y ningún mensaje
del servidor o de la capa de datos se muestra tal cual. Este script recorre
`android/app/src/main/java/com/raiz/app/ui/` y `MainActivity.kt`, lee los literales de cadena de
Kotlin y falla si un archivo ya migrado conserva alguno "con letras".

Qué entiende de Kotlin: cadenas normales y de triple comilla, escapes, plantillas `$nombre` y
`${…}` (con cadenas, llaves y comentarios dentro, a cualquier profundidad), caracteres `'x'`,
identificadores entre acentos graves y comentarios `//` y `/* */` anidados. No entiende la
interpolación multidólar (`$$"…"`, Kotlin 2.2); la app usa Kotlin 2.1.

Un literal "con letras" es el que conserva dos letras seguidas después de quitar sus plantillas:
`"Pagar"` y `"$monto USDC"` lo son, y también `"x${a}y"` (queda "xy"); `"$a · $b"`, `"%.3f"` y
`"\\n"` no. En los mensajes y en las excepciones `text`, cada plantilla se ve como `${}`.

Excepciones (`android/i18n-exceptions.txt`): literales que no son texto visible. Una por línea,
con su motivo en el comentario de encima (obligatorio):
    call  <regex>   el literal está entre los paréntesis de una llamada con ese nombre, tal
                    como se escribe (`Log.i`, `savedStateHandle.get`, `@Suppress`). No cubre lo
                    que haya dentro de una lambda `{ }` pasada a esa llamada.
    const <nombre>  el literal es el valor de un `const val` con ese nombre calificado por sus
                    clases u objetos, escrito literal: `PayViewModel\\.DEMO_MERCHANT_NAME`, sin
                    comodines, alternativas ni clases de caracteres. Los únicos comodines que se
                    admiten están en CONST_WILDCARDS, con su motivo (hoy, `Routes\\.[A-Z_]+`). Un
                    prefijo del nombre (`TAG`, `KEY_…`, `DEMO_…`) no exime nada por convención.
    text  <regex>   el contenido del literal, con las plantillas como `${}`, casa entero.
Las tres comparan con el nombre o el contenido completo (`re.fullmatch`). Es un error la excepción
que no lleva motivo, el `const` que no es un nombre calificado literal ni un comodín de
CONST_WILDCARDS, la excepción que eximiría alguno de los textos visibles de muestra
(`VISIBLE_SAMPLES`) y la que ya no casa con ningún literal, que se borra. Una `call` o una `text`
más ancha de lo necesario que no exima ninguna muestra pasa: eso lo revisa quien lee el PR. No hay
forma de silenciar una línea desde el código.

Montos: un archivo migrado tampoco puede usar `formatUsdc` (punto decimal en cualquier idioma) ni
`toUsdc` (el monto en `Double`); un monto visible sale de `usdcText()` o de `UiText.Usdc`
(`ui/i18n/`). Un archivo pendiente que aún los usa sigue pendiente aunque ya no tenga literales.
El script no busca `"%.2f".format(…)`: un `%.Nf` también formatea porcentajes y coordenadas, que no
son montos. Esa regla está en la guía.

Módulos pendientes (`android/i18n-pending/<módulo>.txt`): mientras dure la migración, cada
módulo sin migrar declara ahí sus archivos con literales, uno por línea, con la ruta desde la
raíz del repo. El PR que migra un módulo borra su archivo. El script falla si un archivo que no
está declarado tiene literales, y también si uno declarado ya no existe o ya no tiene ninguno.
Cuando se borra el último `.txt`, se borra la carpeta. Los pasos de un PR de módulo están en
`android/i18n-pending/README.md`, que se va con ella.

Uso, como en el CI (en Windows, `python -I`):
    python3 -I scripts/check_ui_literals.py              comprueba el repo
    python3 -I scripts/check_ui_literals.py --self-test  comprueba que el analizador detecta lo que debe
Opciones:
    --root RUTA      raíz del repo (por defecto, la carpeta que contiene `scripts/`)
    --summary RUTA   añade el resultado en Markdown a ese archivo (p. ej. $GITHUB_STEP_SUMMARY)

Código de salida: 0 si todo está en orden; 1 si hay literales, usos de `formatUsdc` o `toUsdc`,
pendientes o excepciones que corregir; 2 si falló la ejecución (un archivo que no se pudo leer o
analizar, una excepción sin motivo o mal escrita, la autoprueba).
Solo usa la biblioteca estándar de Python 3.8+.
"""
import argparse
import bisect
import os
import re
import sys
import tempfile

UI_ROOTS = (
    "android/app/src/main/java/com/raiz/app/ui",
    "android/app/src/main/java/com/raiz/app/MainActivity.kt",
)
PENDING_DIR = "android/i18n-pending"
GUIDE = PENDING_DIR + "/README.md"        # pasos de un PR de módulo; se va con la carpeta
EXCEPTIONS_FILE = "android/i18n-exceptions.txt"
EXCEPTION_KINDS = ("call", "const", "text")
PLACEHOLDER = "${}"                       # lo que queda de una plantilla en el texto del literal
TWO_LETTERS = re.compile(r"[^\W\d_]{2}")  # dos letras seguidas, de cualquier alfabeto
MAX_ANNOTATIONS = 10                      # GitHub muestra como mucho 10 anotaciones de error por paso

# Nombres que un archivo migrado no puede usar, con lo que va en su lugar.
FORBIDDEN_NAMES = {
    "formatUsdc": "un monto visible sale de usdcText() o de UiText.Usdc (ui/i18n/)",
    "toUsdc": "un monto visible sale de usdcText() o de UiText.Usdc (ui/i18n/), en stroops y sin pasar por Double",
}

# Una excepción `const` nombra su constante con el nombre calificado, escrito literal: sus clases
# u objetos y el nombre, separados por `\.` (`PayViewModel\.DEMO_MERCHANT_NAME`), sin comodines,
# alternativas ni clases de caracteres.
CONST_LITERAL_NAME = re.compile(r"[^\W\d]\w*(?:\\\.[^\W\d]\w*)+")

# Los únicos comodines que admite una excepción `const`. Añadir uno es cambiar este script y se
# revisa como tal: un comodín como `DepositViewModel\.[A-Z_]+` eximiría todos los mensajes
# visibles de un ViewModel.
CONST_WILDCARDS = (
    # El objeto Routes de MainActivity.kt solo guarda rutas de navegación: con el comodín, la lista
    # de excepciones no necesita una línea por ruta. Ojo: también eximiría una constante con texto
    # visible que alguien pusiera en un objeto llamado `Routes`; eso lo ve quien revisa el PR.
    r"Routes\.[A-Z_]+",
)

# Textos visibles de muestra, en las formas en que una excepción demasiado ancha los dejaría
# pasar: ninguna excepción puede eximir uno.
VISIBLE_SAMPLES = (
    "object Muestra {\n"
    '    const val TAG = "Bienvenido a RAÍZ"\n'
    '    const val KEY_TITLE = "Confirmar pago"\n'
    '    const val DEMO_TITLE = "Pay now"\n'
    "}\n"
    "fun muestra(monto: String) {\n"
    '    Text("Pagar ahora")\n'
    '    Text(text = "Confirm payment")\n'
    '    Icon(icono, contentDescription = "Verificado")\n'
    '    Toast.makeText(contexto, "Guardado", Toast.LENGTH_SHORT).show()\n'
    '    Text("$monto USDC")\n'
    "}\n"
)


class ScanError(Exception):
    """El archivo no se pudo analizar: mejor fallar que dar por bueno lo que no se entendió."""


class Literal:
    """Un literal de cadena: dónde está, qué texto conserva y en qué contexto aparece."""

    __slots__ = ("line", "col", "text", "source", "calls", "const")

    def __init__(self, line, col, calls, const):
        self.line = line
        self.col = col
        self.text = ""        # contenido con los escapes resueltos y las plantillas como ${}
        self.source = ""      # tal como está escrito, con sus comillas
        self.calls = calls    # llamadas que lo envuelven, de dentro afuera, hasta la primera lambda
        self.const = const    # nombre calificado del `const val` del que es valor, o None

    def has_letters(self):
        return TWO_LETTERS.search(self.text.replace(PLACEHOLDER, "")) is not None

    def short(self, width=70):
        flat = " ".join(self.source.split())
        return flat if len(flat) <= width else flat[: width - 1] + "…"


class Mention:
    """Un nombre de FORBIDDEN_NAMES escrito en el código, fuera de cadenas y comentarios."""

    __slots__ = ("line", "col", "name")

    def __init__(self, line, col, name):
        self.line = line
        self.col = col
        self.name = name


class Frame:
    """Un delimitador abierto: `(` o `[` con el nombre de su llamada, `{` con el de su clase, o `$`."""

    __slots__ = ("kind", "name")

    def __init__(self, kind, name=None):
        self.kind = kind
        self.name = name


def is_word(token):
    return token[:1].isalpha() or token[:1] == "_"


def callee_of(tokens):
    """Nombre de la llamada que abre el paréntesis o corchete que sigue a `tokens`, o None.

    `Log.i(` -> "Log.i"; `handle.get<String>(` -> "handle.get"; `@Suppress(` -> "@Suppress".
    """
    j = len(tokens) - 1
    if j >= 0 and tokens[j] == ">":       # argumentos de tipo: nombre<A, B<C>>(
        depth = 0
        while j >= 0:
            token = tokens[j]
            if token == ">":
                depth += 1
            elif token == "<":
                depth -= 1
                if depth == 0:
                    break
            elif not (is_word(token) or token in (",", ".", "?", "*")):
                return None
            j -= 1
        j -= 1
    if j < 0 or not is_word(tokens[j]):
        return None
    parts = [tokens[j]]
    j -= 1
    while j >= 1 and tokens[j] in (".", "?.", "::") and is_word(tokens[j - 1]):
        parts.append(tokens[j - 1])
        j -= 2
    name = ".".join(reversed(parts))
    if j >= 0 and tokens[j] == "@":
        return "@" + name
    if j >= 2 and tokens[j] == ":" and is_word(tokens[j - 1]) and tokens[j - 2] == "@":
        return "@" + name                 # @file:Suppress(, @field:Named(
    return name


class KotlinScanner:
    """Recorre un archivo Kotlin y devuelve sus literales de cadena con su contexto."""

    DECLARATIONS = ("class", "object", "interface")
    ENDS_HEADER = ("fun", "val", "var", "class", "object", "interface", "typealias", "init")

    def __init__(self, text, path="<memoria>"):
        self.s = text
        self.n = len(text)
        self.path = path
        self.i = 0
        self.line_starts = [0] + [m.end() for m in re.finditer("\n", text)]
        self.stack = []
        self.literals = []
        self.mentions = []          # usos de FORBIDDEN_NAMES
        self.pending_decl = None    # (nombre, profundidad) de un class/object que aún no abrió su cuerpo
        self.const_name = None      # `const val` cuyo valor se está leyendo
        self.const_state = None     # "eq": falta el `=`; "value": leyendo el valor
        self.const_depth = 0

    def scan(self):
        self.scan_code(in_template=False)
        if self.stack:
            raise self.error("faltan delimitadores por cerrar al final del archivo", self.n)
        return self.literals

    def position(self, index):
        line = bisect.bisect_right(self.line_starts, index)
        return line, index - self.line_starts[line - 1] + 1

    def error(self, message, index):
        line, col = self.position(min(index, self.n))
        return ScanError(f"{self.path}:{line}:{col}: {message}")

    def scan_code(self, in_template):
        s, n = self.s, self.n
        tokens = []     # tokens de este tramo de código (cada plantilla tiene el suyo)
        while self.i < n:
            c = s[self.i]
            if c == "\n":
                self.end_of_line(tokens)
                self.i += 1
            elif c in " \t\r":
                self.i += 1
            elif c == "/" and s.startswith("//", self.i):
                end = s.find("\n", self.i)
                self.i = n if end < 0 else end
            elif c == "/" and s.startswith("/*", self.i):
                self.skip_block_comment()
            elif c == '"':
                self.scan_string()
                tokens.append('""')
            elif c == "'":
                self.skip_char()
                tokens.append("''")
            elif c == "`":
                end = s.find("`", self.i + 1)
                if end < 0:
                    raise self.error("identificador entre acentos graves sin cerrar", self.i)
                self.on_word(tokens, "_" + s[self.i + 1:end])
                self.i = end + 1
            elif c.isalpha() or c == "_":
                end = self.i + 1
                while end < n and (s[end].isalnum() or s[end] == "_"):
                    end += 1
                self.on_word(tokens, s[self.i:end])
                self.i = end
            elif c.isdigit():
                end = self.i + 1
                while end < n and (s[end].isalnum() or s[end] == "_"
                                   or (s[end] == "." and end + 1 < n and s[end + 1].isdigit())):
                    end += 1
                tokens.append("0")
                self.i = end
            elif c in "([":
                self.stack.append(Frame(c, callee_of(tokens)))
                tokens.append(c)
                self.i += 1
            elif c == "{":
                name = None
                if self.pending_decl and self.pending_decl[1] == len(self.stack):
                    name = self.pending_decl[0]
                    self.pending_decl = None
                self.stack.append(Frame("{", name))
                tokens.append(c)
                self.i += 1
            elif c in ")]}":
                if not self.stack:
                    raise self.error(f"`{c}` sin su apertura", self.i)
                top = self.stack.pop()
                if c == "}" and top.kind == "$":
                    if not in_template:
                        raise self.error("`}` de plantilla fuera de una cadena", self.i)
                    self.i += 1
                    return
                if top.kind != {")": "(", "]": "[", "}": "{"}[c]:
                    raise self.error(f"`{c}` no cierra el `{top.kind}` abierto", self.i)
                if self.pending_decl and self.pending_decl[1] > len(self.stack):
                    self.pending_decl = None
                if self.const_state and self.const_depth > len(self.stack):
                    self.end_const()
                tokens.append(c)
                self.i += 1
            elif s.startswith("?.", self.i) or s.startswith("::", self.i):
                tokens.append(s[self.i:self.i + 2])
                self.i += 2
            else:
                if self.const_state and len(self.stack) == self.const_depth:
                    if c == "=" and self.const_state == "eq":
                        self.const_state = "value"
                    elif c == ";":
                        self.end_const()
                tokens.append(c)
                self.i += 1
        if in_template:
            raise self.error("plantilla `${` sin cerrar", self.n)

    def on_word(self, tokens, word):
        if word in FORBIDDEN_NAMES:       # self.i está al principio de la palabra
            self.mentions.append(Mention(*self.position(self.i), word))
        depth = len(self.stack)
        if word in self.ENDS_HEADER and self.pending_decl and self.pending_decl[1] == depth:
            self.pending_decl = None      # la declaración anterior no tenía cuerpo
        previous = tokens[-1] if tokens else ""
        if previous in self.DECLARATIONS and (len(tokens) < 2 or tokens[-2] != "::"):
            self.pending_decl = (word, depth)
        if tokens[-2:] == ["const", "val"]:
            owners = [f.name for f in self.stack if f.kind == "{" and f.name]
            self.const_name = ".".join(owners + [word])
            self.const_state = "eq"
            self.const_depth = depth
        tokens.append(word)

    def end_of_line(self, tokens):
        """Un `const val` termina en el salto de línea, salvo que la línea acabe en `=` o `+`."""
        if self.const_state and len(self.stack) == self.const_depth:
            if not tokens or tokens[-1] not in ("=", "+"):
                self.end_const()

    def end_const(self):
        self.const_state = None
        self.const_name = None

    def enclosing_calls(self):
        calls = []
        for frame in reversed(self.stack):
            if frame.kind == "{":
                break
            if frame.kind in "([" and frame.name:
                calls.append(frame.name)
        return calls

    def skip_block_comment(self):
        s, n = self.s, self.n
        start = self.i
        depth = 0
        while self.i < n:
            if s.startswith("/*", self.i):
                depth += 1
                self.i += 2
            elif s.startswith("*/", self.i):
                depth -= 1
                self.i += 2
                if depth == 0:
                    return
            else:
                self.i += 1
        raise self.error("comentario `/*` sin cerrar", start)

    def skip_char(self):
        s = self.s
        start = self.i
        if s.startswith("\\u", start + 1):
            end = start + 7
        elif s.startswith("\\", start + 1):
            end = start + 3
        else:
            end = start + 2
        if end >= self.n or s[end] != "'":
            raise self.error("carácter `'` sin cerrar", start)
        self.i = end + 1

    def read_escape(self):
        s = self.s
        if self.i + 1 >= self.n:
            raise self.error("escape `\\` al final del archivo", self.i)
        c = s[self.i + 1]
        if c == "u":
            digits = s[self.i + 2:self.i + 6]
            if not re.fullmatch(r"[0-9a-fA-F]{4}", digits):
                raise self.error("escape `\\u` sin cuatro dígitos hexadecimales", self.i)
            self.i += 6
            return chr(int(digits, 16))
        self.i += 2
        return {"n": "\n", "t": "\t", "r": "\r", "b": "\b"}.get(c, c)

    def scan_string(self):
        s, n = self.s, self.n
        start = self.i
        raw = s.startswith('"""', start)
        line, col = self.position(start)
        literal = Literal(line, col, self.enclosing_calls(),
                          self.const_name if self.const_state == "value" else None)
        self.literals.append(literal)
        self.i += 3 if raw else 1
        parts = []
        while True:
            if self.i >= n:
                raise self.error("cadena sin cerrar", start)
            c = s[self.i]
            if raw and s.startswith('"""', self.i):
                end = self.i
                while end < n and s[end] == '"':
                    end += 1
                parts.append('"' * (end - self.i - 3))   # las comillas de más son contenido
                self.i = end
                break
            if not raw:
                if c == '"':
                    self.i += 1
                    break
                if c == "\n":
                    raise self.error("cadena sin cerrar antes del fin de línea", start)
                if c == "\\":
                    parts.append(self.read_escape())
                    continue
            if c == "$" and self.i + 1 < n:
                following = s[self.i + 1]
                if following == "{":
                    self.stack.append(Frame("$"))
                    self.i += 2
                    self.scan_code(in_template=True)
                    parts.append(PLACEHOLDER)
                    continue
                if following.isalpha() or following == "_":
                    end = self.i + 2
                    while end < n and (s[end].isalnum() or s[end] == "_"):
                        end += 1
                    self.i = end
                    parts.append(PLACEHOLDER)
                    continue
                if following == "`":
                    end = s.find("`", self.i + 2)
                    if end < 0:
                        raise self.error("plantilla entre acentos graves sin cerrar", self.i)
                    self.i = end + 1
                    parts.append(PLACEHOLDER)
                    continue
            parts.append(c)
            self.i += 1
        literal.text = "".join(parts)
        literal.source = s[start:self.i]


def scan_text(text, path="<memoria>"):
    return KotlinScanner(text, path).scan()


def scan_source(text, path="<memoria>"):
    """Los literales de un archivo Kotlin y sus usos de FORBIDDEN_NAMES."""
    scanner = KotlinScanner(text, path)
    scanner.scan()
    return scanner.literals, scanner.mentions


class Rule:
    """Una excepción del archivo: tipo, expresión y dónde está escrita."""

    def __init__(self, kind, pattern, line):
        self.kind = kind
        self.pattern = pattern
        self.regex = re.compile(pattern)
        self.line = line
        self.used = False

    def matches(self, literal):
        if self.kind == "text":
            return self.regex.fullmatch(literal.text) is not None
        if self.kind == "const":
            return literal.const is not None and self.regex.fullmatch(literal.const) is not None
        return any(self.regex.fullmatch(call) for call in literal.calls)


def parse_exceptions(text, origin=EXCEPTIONS_FILE):
    """Lee las excepciones. Cada una necesita su motivo en un comentario justo encima."""
    rules = []
    has_reason = False
    for number, raw_line in enumerate(text.splitlines(), 1):
        line = raw_line.strip()
        if not line:
            has_reason = False
            continue
        if line.startswith("#"):
            has_reason = len(line.lstrip("#").strip()) > 0 or has_reason
            continue
        kind, _, pattern = line.partition(" ")
        pattern = pattern.strip()
        if kind not in EXCEPTION_KINDS or not pattern:
            raise ScanError(f"{origin}:{number}: se esperaba `call`, `const` o `text` y una expresión regular")
        if not has_reason:
            raise ScanError(f"{origin}:{number}: la excepción no tiene su motivo en un comentario justo encima")
        try:
            rules.append(Rule(kind, pattern, number))
        except re.error as exc:
            raise ScanError(f"{origin}:{number}: expresión regular inválida: {exc}") from None
    return rules


def exception_scope_problems(rules, origin=EXCEPTIONS_FILE):
    """Excepciones demasiado anchas: un `const` que no es un nombre calificado literal ni un
    comodín de CONST_WILDCARDS, o cualquiera que eximiría un texto visible de VISIBLE_SAMPLES.
    Devuelve una lista de (regla, problema)."""
    samples = [literal for literal in scan_text(VISIBLE_SAMPLES, "<muestras>") if literal.has_letters()]
    problems = []
    for rule in rules:
        if rule.kind == "const" and rule.pattern not in CONST_WILDCARDS \
                and not CONST_LITERAL_NAME.fullmatch(rule.pattern):
            problems.append((rule, f"{origin}:{rule.line}: `const {rule.pattern}` no es un nombre calificado "
                                   "literal: escribe la clase u objeto y el nombre de la constante, separados "
                                   "por `\\.` y sin comodines ni alternativas (`PayViewModel\\.DEMO_MERCHANT_NAME`); "
                                   "los únicos comodines admitidos están en CONST_WILDCARDS"))
            continue
        hit = next((literal for literal in samples if rule.matches(literal)), None)
        if hit is not None:
            problems.append((rule, f"{origin}:{rule.line}: `{rule.kind} {rule.pattern}` eximiría un texto "
                                   f"visible ({hit.short()}); hazla más estrecha"))
    return problems


def read_text(path):
    with open(path, encoding="utf-8") as handle:
        return handle.read()


def ui_files(root):
    """Archivos Kotlin de la interfaz, con la ruta desde la raíz del repo."""
    found = []
    for relative in UI_ROOTS:
        full = os.path.join(root, relative)
        if os.path.isfile(full):
            found.append(relative)
        elif os.path.isdir(full):
            for folder, dirs, names in os.walk(full):
                dirs.sort()
                for name in names:
                    if name.endswith(".kt"):
                        path = os.path.relpath(os.path.join(folder, name), root)
                        found.append(path.replace(os.sep, "/"))
        else:
            raise ScanError(f"no existe {relative} bajo {root}: ¿es la raíz del repo?")
    return sorted(found)


def load_pending(root, problems):
    """Devuelve {módulo: [rutas]} y anota en `problems` lo que esté mal declarado."""
    folder = os.path.join(root, PENDING_DIR)
    modules = {}
    if not os.path.isdir(folder):
        return modules
    lists = sorted(name for name in os.listdir(folder) if name.endswith(".txt"))
    if not lists:
        problems.append(f"{PENDING_DIR}/: ya no queda ningún módulo pendiente; borra la carpeta")
    declared = {}
    for name in lists:
        origin = f"{PENDING_DIR}/{name}"
        paths = []
        for line in read_text(os.path.join(folder, name)).splitlines():
            path = line.split("#", 1)[0].strip().replace("\\", "/")
            if not path:
                continue
            if path in declared:
                problems.append(f"{origin}: {path} ya está declarado en {declared[path]}")
                continue
            declared[path] = origin
            paths.append(path)
        if not paths:
            problems.append(f"{origin}: no declara ningún archivo; bórralo")
        modules[name[:-4]] = paths
    return modules


class Result:
    def __init__(self):
        self.files = 0
        self.literals = []      # (ruta, Literal) en archivos migrados
        self.mentions = []      # (ruta, Mention) en archivos migrados
        self.problems = []      # pendientes mal declarados y excepciones sin uso o demasiado anchas
        self.pending = {}       # módulo -> (archivos, literales por extraer)

    @property
    def ok(self):
        return not self.literals and not self.mentions and not self.problems


def check(root):
    result = Result()
    files = ui_files(root)
    result.files = len(files)
    exceptions_path = os.path.join(root, EXCEPTIONS_FILE)
    rules = parse_exceptions(read_text(exceptions_path)) if os.path.isfile(exceptions_path) else []
    modules = load_pending(root, result.problems)
    declared = {path: module for module, paths in modules.items() for path in paths}

    remaining = {}
    mentions = {}
    for path in files:
        literals, mentions[path] = scan_source(read_text(os.path.join(root, path)), path)
        left = []
        for literal in literals:
            if not literal.has_letters():
                continue
            exempt = False
            for rule in rules:
                if rule.matches(literal):
                    rule.used = True
                    exempt = True
            if not exempt:
                left.append(literal)
        remaining[path] = left

    for path in files:
        if path not in declared:
            result.literals.extend((path, literal) for literal in remaining[path])
            result.mentions.extend((path, mention) for mention in mentions[path])
    for module, paths in sorted(modules.items()):
        origin = f"{PENDING_DIR}/{module}.txt"
        count = 0
        for path in paths:
            if path not in remaining:
                reason = "no es un archivo Kotlin de la interfaz" if os.path.exists(os.path.join(root, path)) \
                    else "ya no existe"
                result.problems.append(f"{origin}: {path} {reason}; quita su línea")
            elif not remaining[path] and not mentions[path]:
                result.problems.append(f"{origin}: {path} ya no tiene literales; quita su línea")
            else:
                count += len(remaining[path])
        result.pending[module] = (len(paths), count)
    result.problems.extend(problem for _, problem in exception_scope_problems(rules))
    for rule in rules:
        if not rule.used:
            result.problems.append(
                f"{EXCEPTIONS_FILE}:{rule.line}: `{rule.kind} {rule.pattern}` ya no casa con ningún literal; bórrala")
    return result


def report(result, root, summary=""):
    migrated = result.files - sum(files for files, _ in result.pending.values())
    left = sum(count for _, count in result.pending.values())
    print(f"Archivos de la interfaz: {result.files} ({migrated} migrados, {result.files - migrated} pendientes)")
    if result.pending:
        print(f"Módulos pendientes: {len(result.pending)}, con {left} literales por extraer")
        for module, (files, count) in sorted(result.pending.items()):
            print(f"    {module:<18} {files:3d} archivos  {count:4d} literales")
    if result.literals:
        print(f"Literales con letras en archivos ya migrados: {len(result.literals)}")
        for path, literal in result.literals:
            print(f"    {path}:{literal.line}:{literal.col}: {literal.short()}")
        guide = GUIDE if os.path.isfile(os.path.join(root, GUIDE)) else "la cabecera de este script"
        print(f"  Pásalos a res/values/strings_<módulo>.xml y res/values-es/ (ver {guide}).")
    if result.mentions:
        print(f"Nombres que un archivo migrado no puede usar: {len(result.mentions)}")
        for path, mention in result.mentions:
            print(f"    {path}:{mention.line}:{mention.col}: {mention.name}: {FORBIDDEN_NAMES[mention.name]}")
    if result.problems:
        print(f"Declaraciones que corregir: {len(result.problems)}")
        for problem in result.problems:
            print(f"    {problem}")
    print("RESULTADO:", "OK — ningún texto visible en el código migrado" if result.ok
          else "FALLO — hay literales, nombres o declaraciones que corregir")

    if os.environ.get("GITHUB_ACTIONS") == "true":
        for path, literal in result.literals[:MAX_ANNOTATIONS]:
            print(f"::error file={path},line={literal.line},col={literal.col},"
                  f"title=Texto visible en el código::Pasa este literal a los recursos de cadenas.")
        for path, mention in result.mentions[:MAX_ANNOTATIONS]:
            print(f"::error file={path},line={mention.line},col={mention.col},"
                  f"title={mention.name} en un archivo migrado::{FORBIDDEN_NAMES[mention.name]}")
        for problem in result.problems[:MAX_ANNOTATIONS]:
            print(f"::error title=Textos de la interfaz::{problem}")

    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write("### Textos de la interfaz fuera del código\n\n")
            out.write(f"{result.files} archivos Kotlin de la interfaz: {migrated} migrados y "
                      f"{result.files - migrated} pendientes, con {left} literales por extraer.\n\n")
            if result.pending:
                out.write("| Módulo pendiente | Archivos | Literales por extraer |\n|---|---:|---:|\n")
                for module, (files, count) in sorted(result.pending.items()):
                    out.write(f"| `{module}` | {files} | {count} |\n")
                out.write("\n")
            for path, literal in result.literals:
                out.write(f"- `{path}:{literal.line}`: literal con letras en un archivo migrado\n")
            for path, mention in result.mentions:
                out.write(f"- `{path}:{mention.line}`: `{mention.name}` en un archivo migrado; "
                          f"{FORBIDDEN_NAMES[mention.name]}\n")
            for problem in result.problems:
                out.write(f"- {problem}\n")
            out.write(f"\n**Resultado: {'✅ sin textos en el código migrado' if result.ok else '❌ hay que corregir'}**\n")


# ── Autoprueba ───────────────────────────────────────────────────────────────────────────────

# Cada caso: código Kotlin y los literales con letras que debe encontrar, como
# (texto, llamadas que lo envuelven, const). Las comillas triples de Kotlin van como Q3.
Q3 = '"""'
BS = chr(92)    # la barra invertida, para escribir escapes de Kotlin sin que Python los resuelva
LEXER_CASES = [
    ("cadena simple", 'val a = "Pagar"', [("Pagar", [], None)]),
    ("escapes", r'val a = "dijo \"hola\" y \\ adiós\n"', [('dijo "hola" y \\ adiós\n', [], None)]),
    ("un escape no es una letra", f'val a = "{BS}n{BS}t"; val b = "{BS}u00e1{BS}u00e9"', [("áé", [], None)]),
    ("sin dos letras seguidas",
     'val a = "a"; val b = "·"; val c = "%.3f"; val d = "${x}%"; val e = "x ${a} y"; val f = "+$n"', []),
    ("las letras que quedan juntas al quitar una plantilla cuentan",
     'val a = "x${a}y"; val b = "$n·h"; val c = "${h}h${m}m"', [("x${}y", [], None), ("${}h${}m", [], None)]),
    ("plantillas", 'val a = "$monto USDC"; val b = "${a.b} a ${c}"; val c = "$a.pts"',
     [("${} USDC", [], None), ("${}.pts", [], None)]),
    ("plantilla con un nombre entre acentos graves", 'val a = "hola $`nombre raro` y más"',
     [("hola ${} y más", [], None)]),
    ("el dólar suelto y el escapado no son plantillas", r'val a = "$%.2f de ${x}"; val b = "\$nombre"',
     [("$%.2f de ${}", [], None), ("$nombre", [], None)]),
    ("cadenas dentro de plantillas",
     'val a = "uno ${f("dos ${g("tres y más")} fin")} cuatro"',
     [("uno ${} cuatro", [], None), ("dos ${} fin", ["f"], None), ("tres y más", ["g", "f"], None)]),
    ("llaves y lambdas dentro de una plantilla",
     'val a = "${lista.joinToString { "elemento ${it.nombre}" }} en total"',
     [("${} en total", [], None), ("elemento ${}", [], None)]),
    ("triple comilla", f'val a = {Q3}línea "con comillas"\n  y ${{"$"}}5 de $nombre{Q3}',
     [('línea "con comillas"\n  y ${}5 de ${}', [], None)]),
    ("triple comilla que termina en comilla", f'val a = {Q3}dice "hola"{Q3}; val b = "otra"',
     [('dice "hola"', [], None), ("otra", [], None)]),
    ("triple comilla sin escapes", f'val a = {Q3}ruta\\nombre{Q3}', [("ruta\\nombre", [], None)]),
    ("comentarios",
     '// "no cuenta"\n/* "tampoco" /* "anidado" */ "ni esto" */\nval a = "http://sí.cuenta" // "no"',
     [("http://sí.cuenta", [], None)]),
    ("caracteres", "val a = '\"'; val b = '\\''; val c = '\\\\'; val d = '\\u0041'; val e = \"después\"",
     [("después", [], None)]),
    ("identificador entre acentos graves", 'fun `prueba con "comillas" y \'apóstrofo`() { f("dentro") }',
     [("dentro", ["f"], None)]),
    ("llamada con su nombre completo", 'fun f() { Log.i(TAG, "Cargando $x") }', [("Cargando ${}", ["Log.i"], None)]),
    ("llamada dentro de otra", 'fun f() { Log.e(TAG, "falló: ${describe("un detalle")}") }',
     [("falló: ${}", ["Log.e"], None), ("un detalle", ["describe", "Log.e"], None)]),
    ("una lambda corta el contexto", 'fun f() { Button(onClick = { Text("Hola") }) { Text("Pagar") } }',
     [("Hola", ["Text"], None), ("Pagar", ["Text"], None)]),
    ("la lambda de una llamada no es su paréntesis", 'fun f() { require(x > 0) { "debe ser positivo" } }',
     [("debe ser positivo", [], None)]),
    ("argumentos de tipo, índices y anotaciones",
     '@Suppress("UNUSED") fun f() { h.get<String>("clave_uno"); m?.get<Map<String, Int>>("clave_dos"); '
     'h["clave_tres"] }\n@file:OptIn("experimental")',
     [("UNUSED", ["@Suppress"], None), ("clave_uno", ["h.get"], None), ("clave_dos", ["m.get"], None),
      ("clave_tres", ["h"], None), ("experimental", ["@OptIn"], None)]),
    ("paréntesis que no son una llamada", 'val a = ("suelto"); val b = if (c) "sí va" else "no va"',
     [("suelto", [], None), ("sí va", [], None), ("no va", [], None)]),
    ("const val calificado",
     'const val ARRIBA = "arriba"; val abajo = "abajo"\nclass A(val x: String = "por defecto") {\n'
     '  companion object {\n    private const val TAG = "RAIZ"\n    val otro = "no es const"\n  }\n}\n'
     'private object Routes {\n  const val WALLET: String = "wallet"\n  const val LARGA = "primera " +\n'
     '      "segunda"\n  val despues = "fuera"\n}',
     [("arriba", [], "ARRIBA"), ("abajo", [], None), ("por defecto", ["A"], None), ("RAIZ", [], "A.TAG"),
      ("no es const", [], None), ("wallet", [], "Routes.WALLET"), ("primera ", [], "Routes.LARGA"),
      ("segunda", [], "Routes.LARGA"), ("fuera", [], None)]),
    ("una clase sin cuerpo no da nombre al bloque siguiente",
     'sealed interface S {\n  data object Cargando : S\n  data class Listo(val a: Int) : S\n'
     '  companion object { const val CLAVE = "clave" }\n}\n'
     'class SinCuerpo\nfun f() { g("texto") }\nobject O { const val K = "valor" }\nval r = S::class\n'
     'val t = run { "suelto" }',
     [("clave", [], "S.CLAVE"), ("texto", ["g"], None), ("valor", [], "O.K"), ("suelto", [], None)]),
]

SCAN_ERRORS = [
    ("cadena sin cerrar", 'val a = "sin cerrar\nval b = 1'),
    ("salto de línea dentro de una cadena", 'val a = "uno\nval b = 1"'),
    ("triple comilla sin cerrar", f"val a = {Q3}sin cerrar"),
    ("plantilla sin cerrar", 'val a = "${f(1)"'),
    ("comentario sin cerrar", "/* sin cerrar"),
    ("paréntesis cruzados", "fun f() { g(1] }"),
    ("llave de más", "fun f() { } }"),
    ("falta una llave", "fun f() { g()"),
]


def lexer_failures():
    """Devuelve (casos comprobados, fallos) del analizador de Kotlin."""
    failures = []
    for name, source, expected in LEXER_CASES:
        try:
            found = [(lit.text, lit.calls, lit.const) for lit in scan_text(source) if lit.has_letters()]
        except ScanError as exc:
            failures.append(f"{name}: no se pudo analizar ({exc})")
            continue
        if found != expected:
            failures.append(f"{name}: esperaba {expected!r} y encontró {found!r}")
    for name, source in SCAN_ERRORS:
        try:
            scan_text(source)
            failures.append(f"{name}: debía rechazarse y se dio por bueno")
        except ScanError:
            pass
    literal = scan_text('fun f() {\n    Text(\n        text = "Pagar",\n    )\n}')[0]
    if (literal.line, literal.col, literal.source) != (3, 16, '"Pagar"'):
        failures.append(f"posición: esperaba 3:16 y encontró {literal.line}:{literal.col} {literal.source}")
    # formatUsdc y toUsdc cuentan en el código, también dentro de una plantilla; en cadenas y
    # comentarios no, ni como parte de otro nombre.
    _, mentions = scan_source('import com.raiz.app.data.model.formatUsdc\nfun f(n: Long) {\n'
                              '    Text(n.formatUsdc()) // formatUsdc() en un comentario\n'
                              '    Text("formatUsdc() en una cadena; ${n.formatUsdc()} en su plantilla")\n'
                              '    val g = Long::formatUsdc; val h = formatUsdcViejo(n)\n'
                              '    val u = n.toUsdc(); val s = n.toUsdcStroops(); Text("${n.toUsdc()} USDC")\n}')
    found = [(mention.line, mention.col, mention.name) for mention in mentions]
    if found != [(1, 32, "formatUsdc"), (3, 12, "formatUsdc"), (4, 43, "formatUsdc"), (5, 19, "formatUsdc"),
                 (6, 15, "toUsdc"), (6, 62, "toUsdc")]:
        failures.append(f"usos de formatUsdc y toUsdc: encontró {found!r}")
    return len(LEXER_CASES) + len(SCAN_ERRORS) + 2, failures


def exception_failures():
    """Devuelve (casos comprobados, fallos) del archivo de excepciones."""
    failures = []
    rules = parse_exceptions("# Los registros no se muestran.\ncall Log\\.[a-z]+\n\n"
                             "# Etiquetas.\n# (dos líneas de motivo)\nconst (.*\\.)?TAG\n"
                             "# Claves en snake_case.\ntext [a-z]+(_[a-z]+)+\n")
    # Las expresiones casan con el nombre o el texto entero: BackLog.add, V.TAGLINE y un texto que
    # solo contiene una clave no se eximen.
    literals = scan_text('class V { companion object { const val TAG = "RAIZ"; const val NOMBRE = "Pagar"\n'
                         '  const val TAGLINE = "Tu paga, el barrio crece" }\n'
                         'fun f() { Log.i(TAG, "mensaje de registro"); Text("Confirmar pago"); '
                         'Log.i(TAG, run { "dentro de una lambda" }); nav("merchant_address"); nav("Log.i"); '
                         'BackLog.add("pendiente visible"); Text("ver mi_cuenta ahora") } }')
    exempt = [lit.text for lit in literals if any(rule.matches(lit) for rule in rules)]
    if exempt != ["RAIZ", "mensaje de registro", "merchant_address"]:
        failures.append(f"excepciones: eximió {exempt!r}")
    rejected = [
        ("sin motivo", "call Log\\.i\n"),
        ("motivo separado por una línea en blanco", "# motivo\n\ncall Log\\.i\n"),
        ("comentario vacío como motivo", "#\ncall Log\\.i\n"),
        ("tipo desconocido", "# motivo\nline Log\\.i\n"),
        ("sin expresión", "# motivo\ncall\n"),
        ("expresión inválida", "# motivo\ntext (sin cerrar\n"),
    ]
    for name, text in rejected:
        try:
            parse_exceptions(text)
            failures.append(f"excepciones, {name}: debía rechazarse")
        except ScanError:
            pass
    # Demasiado anchas: un `const` que no es un nombre calificado literal ni un comodín de
    # CONST_WILDCARDS, aunque no exima ninguna muestra (un comodín después de la clase, una
    # alternativa, un punto sin escapar), o cualquiera que exima una muestra.
    scoped = parse_exceptions("# Motivo.\nconst (.*\\.)?TAG\nconst .*\\.KEY_[A-Z0-9_]+\nconst DEMO_NOMBRE\n"
                              "const PayViewModel\\.DEMO_MERCHANT_NAME\nconst Routes\\.[A-Z_]+\n"
                              "const DepositViewModel\\.[A-Z_]+\n"
                              "const PayViewModel\\.DEMO_MERCHANT_NAME|.*\\.LABEL_[A-Z_]+\n"
                              "const PayViewModel\\..*\nconst PayViewModel.DEMO_MERCHANT_NAME\n"
                              "const Pantalla\\.Estado\\.NOMBRE_CORTO\n"
                              "const Routes\\.[A-Z_]+|.*\ntext RAIZ\ntext .*\ntext [A-Z][a-z]+\n"
                              "text \\$\\{\\} USDC\ncall Text\ncall Toast\\.makeText\ncall Log\\.[a-z]+\n")
    flagged = [rule.pattern for rule, _ in exception_scope_problems(scoped)]
    want = ["(.*\\.)?TAG", ".*\\.KEY_[A-Z0-9_]+", "DEMO_NOMBRE", "DepositViewModel\\.[A-Z_]+",
            "PayViewModel\\.DEMO_MERCHANT_NAME|.*\\.LABEL_[A-Z_]+", "PayViewModel\\..*",
            "PayViewModel.DEMO_MERCHANT_NAME", "Routes\\.[A-Z_]+|.*", ".*", "[A-Z][a-z]+",
            "\\$\\{\\} USDC", "Text", "Toast\\.makeText"]
    if flagged != want:
        failures.append(f"excepciones demasiado anchas: señaló {flagged!r}")
    return 2 + len(rejected), failures


def write_tree(root, files):
    for relative, content in files.items():
        path = os.path.join(root, relative)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w", encoding="utf-8", newline="\n") as out:
            out.write(content)


def repo_failures():
    """Monta repos de mentira y comprueba que cada regla falla cuando debe, y solo entonces.

    Devuelve (casos comprobados, fallos).
    """
    ui = "android/app/src/main/java/com/raiz/app"
    clean = 'fun f() { Log.i("RAIZ", "solo registro"); Text(stringResource(R.string.pay_title)) }\n'
    dirty = 'fun f() {\n    Log.i("RAIZ", "registro")\n    Text("Pagar")\n}\n'
    exceptions = "# Los registros no se muestran.\ncall Log\\.i\n"
    base = {
        f"{ui}/MainActivity.kt": dirty,
        f"{ui}/ui/pay/PayScreen.kt": clean,
        f"{ui}/ui/deposit/DepositScreen.kt": dirty,
        f"{ui}/ui/deposit/CustomTabs.kt": "val sinLiterales = 1\n",
        EXCEPTIONS_FILE: exceptions,
        f"{PENDING_DIR}/deposit.txt": f"# módulo de depósito\n{ui}/ui/deposit/DepositScreen.kt\n",
        f"{PENDING_DIR}/main_activity.txt": f"{ui}/MainActivity.kt\n",
    }
    amounts = "fun g(n: Long) = n.formatUsdc()\n"
    # Cada caso: cambios, archivos quitados y cuántos literales, usos de nombres prohibidos
    # (FORBIDDEN_NAMES) y declaraciones que corregir debe dar.
    cases = [
        ("repo en orden", {}, [], 0, 0, 0),
        ("literal en un archivo migrado", {f"{ui}/ui/pay/PayScreen.kt": dirty}, [], 1, 0, 0),
        ("archivo nuevo con literal en un módulo pendiente", {f"{ui}/ui/deposit/Nuevo.kt": dirty}, [], 1, 0, 0),
        ("pendiente que ya no tiene literales", {f"{ui}/ui/deposit/DepositScreen.kt": clean}, [], 0, 0, 1),
        ("pendiente que ya no existe", {}, [f"{ui}/ui/deposit/DepositScreen.kt"], 0, 0, 1),
        ("pendiente que no es de la interfaz",
         {f"{PENDING_DIR}/deposit.txt": f"{ui}/ui/deposit/DepositScreen.kt\n{EXCEPTIONS_FILE}\n"}, [], 0, 0, 1),
        ("declarado dos veces",
         {f"{PENDING_DIR}/main_activity.txt": f"{ui}/MainActivity.kt\n{ui}/ui/deposit/DepositScreen.kt\n"}, [], 0, 0, 1),
        ("lista de pendientes vacía", {f"{PENDING_DIR}/main_activity.txt": "# nada\n"}, [], 1, 0, 1),
        ("excepción sin uso", {EXCEPTIONS_FILE: exceptions + "# Ya no se usa.\ntext nunca aparece\n"}, [], 0, 0, 1),
        ("carpeta de pendientes sin listas", {f"{ui}/MainActivity.kt": clean, f"{ui}/ui/deposit/DepositScreen.kt": clean,
                                              f"{PENDING_DIR}/README.md": "guía\n"},
         [f"{PENDING_DIR}/deposit.txt", f"{PENDING_DIR}/main_activity.txt"], 0, 0, 1),
        ("excepción por prefijo que exime un texto visible",
         {EXCEPTIONS_FILE: exceptions + "# Etiquetas.\nconst (.*\\.)?TAG\n",
          f"{ui}/ui/pay/PayScreen.kt": clean + 'object Banner { const val TAG = "Bienvenido" }\n'}, [], 0, 0, 1),
        ("const con comodín después de la clase que exime un texto visible",
         {EXCEPTIONS_FILE: exceptions + "# Datos de demostración.\nconst PayViewModel\\.DEMO_[A-Z_]+\n",
          f"{ui}/ui/pay/PayScreen.kt": clean + 'class PayViewModel { companion object {\n'
                                              '    const val DEMO_GREETING = "Bienvenido, paga aquí" } }\n'},
         [], 0, 0, 1),
        ("const con alternativa que exime un texto visible",
         {EXCEPTIONS_FILE: exceptions + "# Nombre de demostración.\n"
                                        "const PayViewModel\\.DEMO_MERCHANT_NAME|.*\\.LABEL_[A-Z_]+\n",
          f"{ui}/ui/pay/PayScreen.kt": clean + 'object Rotulos { const val LABEL_TITLE = "Bienvenido" }\n'
                                              'fun g() { Text(Rotulos.LABEL_TITLE) }\n'}, [], 0, 0, 1),
        ("el comodín de rutas de CONST_WILDCARDS vale",
         {EXCEPTIONS_FILE: exceptions + "# Rutas de navegación.\nconst Routes\\.[A-Z_]+\n",
          f"{ui}/ui/pay/PayScreen.kt": clean + 'private object Routes {\n    const val WALLET = "wallet"\n'
                                              '    const val PAY = "pay/merchant"\n}\n'}, [], 0, 0, 0),
        ("formatUsdc en un archivo migrado", {f"{ui}/ui/pay/PayScreen.kt": clean + amounts}, [], 0, 1, 0),
        ("toUsdc en un archivo migrado",
         {f"{ui}/ui/pay/PayScreen.kt": clean + "fun h(n: Long) = Text(n.toUsdc().toString())\n"}, [], 0, 1, 0),
        ("un pendiente que solo usa formatUsdc sigue pendiente",
         {f"{ui}/ui/deposit/DepositScreen.kt": amounts}, [], 0, 0, 0),
    ]
    failures = []
    for name, changes, removed, want_literals, want_mentions, want_problems in cases:
        with tempfile.TemporaryDirectory() as root:
            files = dict(base)
            files.update(changes)
            for path in removed:
                del files[path]
            write_tree(root, files)
            result = check(root)
            got = (len(result.literals), len(result.mentions), len(result.problems))
            if got != (want_literals, want_mentions, want_problems):
                failures.append(f"{name}: esperaba {want_literals} literales, {want_mentions} nombres prohibidos y "
                                f"{want_problems} declaraciones que corregir, y hubo {got[0]}, {got[1]} y {got[2]}: "
                                f"{result.problems}")
            elif result.ok != (got == (0, 0, 0)):
                failures.append(f"{name}: el resultado dice {'OK' if result.ok else 'FALLO'} con {got}")
    with tempfile.TemporaryDirectory() as root:     # migración terminada: sin carpeta ni excepciones
        write_tree(root, {f"{ui}/MainActivity.kt": "val a = 1\n", f"{ui}/ui/pay/PayScreen.kt": "val b = 2\n"})
        result = check(root)
        if not result.ok or result.files != 2 or result.pending:
            failures.append("migración terminada: un repo sin pendientes ni literales debía pasar")
    return len(cases) + 1, failures


def self_test():
    total = 0
    failures = []
    for part in (lexer_failures, exception_failures, repo_failures):
        cases, failed = part()
        total += cases
        failures += failed
    for failure in failures:
        print("  FALLO:", failure)
    print("Autoprueba:", "OK" if not failures else "FALLO",
          f"— {total - len(failures)} de {total} casos: literales de Kotlin (plantillas anidadas, triple "
          "comilla, escapes, comentarios), usos de formatUsdc y toUsdc, archivos que no se entienden, "
          "excepciones (también las demasiado anchas) y reglas de migrados y pendientes.")
    return 0 if not failures else 2


def main():
    # UTF-8 también cuando la salida va a una tubería (en Windows sería la página de códigos ANSI y
    # los acentos saldrían rotos); lo que no se pueda escribir sale escapado, sin romper la ejecución.
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="backslashreplace")
    default_root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    ap = argparse.ArgumentParser(description="Comprueba que no quedan textos visibles en el Kotlin de la interfaz.")
    ap.add_argument("--root", default=default_root, help="raíz del repo")
    ap.add_argument("--summary", default="", help="archivo al que añadir el resultado en Markdown")
    ap.add_argument("--self-test", action="store_true", help="comprueba que el analizador detecta lo que debe")
    args = ap.parse_args()

    if args.self_test:
        return self_test()
    result = check(args.root)
    report(result, args.root, args.summary)
    return 0 if result.ok else 1


if __name__ == "__main__":
    try:
        sys.exit(main())
    except SystemExit:
        raise
    except Exception as exc:  # noqa: BLE001
        print(f"ERROR: {type(exc).__name__}: {exc}", file=sys.stderr)
        sys.exit(2)
