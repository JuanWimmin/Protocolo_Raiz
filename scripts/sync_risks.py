#!/usr/bin/env python3
"""Copia a los documentos los riesgos del pago sin señal, con las palabras que enseña la app.

Los textos son los de la pantalla «Lo que conviene saber», y viven en un solo sitio: strings_risks.xml, en español y en inglés. Este
script los escribe entre dos marcas en README.md, docs/limits.md y docs/limits.en.md. Lo de dentro no se edita a mano: se cambia el
texto de la app y se corre otra vez.

    python3 -I scripts/sync_risks.py            escribe las copias
    python3 -I scripts/sync_risks.py --check    no escribe nada: falla si alguna no dice lo mismo que la app

Código de salida: 0 si las copias están al día; 1 si `--check` encuentra una que no; 2 si un texto no se puede copiar tal cual, o si
un documento no tiene sus marcas.
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

STRINGS = {"es": "android/app/src/main/res/values-es/strings_risks.xml", "en": "android/app/src/main/res/values/strings_risks.xml"}
COPIES = (("README.md", "es"), ("README.md", "en"), ("docs/limits.md", "es"), ("docs/limits.en.md", "en"))
BEGIN = "<!-- Desde aquí escribe scripts/sync_risks.py ({}): no se edita a mano. -->"
END = "<!-- Hasta aquí escribe scripts/sync_risks.py. -->"

HEADINGS = ("risks_paying", "risks_collecting")
# El título de la pantalla, su primera línea y sus botones.
NOT_COPIED = ("risks_title", "risks_intro", "risks_back", "risks_got_it", "risks_explain")


def plain(item: ET.Element) -> str:
    """Un texto de la app como se ve en ella. No se admiten etiquetas, ni comillas sin barra (Android las quita), ni los signos con los
    que Markdown haría otra cosa."""
    raw = "".join(item.itertext())
    text = re.sub(r"""\\(['"])""", r"\1", raw)
    if len(item) or not text or text != " ".join(text.split()) or re.search(r"[\\*_`<>\[\]|~]", text) or re.search(r'(?<!\\)"', raw):
        raise ValueError(f"«{item.get('name')}» no se puede copiar tal cual: {raw!r}")
    return text


def render(xml: str) -> str:
    """Los riesgos de un strings_risks.xml, en su orden: una lista por cada grupo, y la primera sin encabezado."""
    items = iter([(item.get("name", ""), plain(item)) for item in ET.fromstring(xml).iter("string")])
    lines = []
    for name, text in items:
        if name in NOT_COPIED:
            continue
        if name in HEADINGS:
            lines += ["", f"**{text}**", ""]
            continue
        after, body = next(items, ("", ""))
        if not name.endswith("_title") or after != name.removesuffix("title") + "text":
            raise ValueError(f"«{name}» y «{after}» no son el título y el texto de un riesgo")
        lines.append(f"- **{text}{'' if text[-1] in '.?!…' else '.'}** {body}")
    return "\n".join(lines)


def updated(document: str, language: str, risks: str) -> str:
    """[document] con [risks] entre las marcas de su idioma."""
    begin = BEGIN.format(language)
    before, found, rest = document.partition(begin)
    _, closed, after = rest.partition(END)
    if not found or not closed or begin in rest:
        raise ValueError(f"tiene que llevar una vez «{begin}», y debajo «{END}»")
    return f"{before}{begin}\n\n{risks}\n\n{END}{after}"


def main(args: list[str], root: Path) -> int:
    if args not in ([], ["--check"]):
        print(__doc__, file=sys.stderr)
        return 2
    stale = []
    try:
        risks = {language: render((root / path).read_text(encoding="utf-8")) for language, path in STRINGS.items()}
        documents = {path: (root / path).read_text(encoding="utf-8") for path, _ in COPIES}
        for path, language in COPIES:
            try:
                wanted = updated(documents[path], language, risks[language])
            except ValueError as error:
                raise ValueError(f"{path}: {error}") from None
            if wanted != documents[path]:
                stale.append(f"{path} ({language})")
                documents[path] = wanted
        # Se escribe al final: si a un documento le falta una marca, no se toca ninguno.
        for path, text in documents.items() if stale and not args else ():
            (root / path).write_text(text, encoding="utf-8")
    except (ValueError, OSError, ET.ParseError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2
    if args and stale:
        print(f"No dicen lo mismo que la app: {', '.join(stale)}. Corre `python3 -I scripts/sync_risks.py`.", file=sys.stderr)
        return 1
    print(f"Copiados: {', '.join(stale)}." if stale else "La app, el README y los límites dicen lo mismo.")
    return 0


if __name__ == "__main__":
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")
    sys.exit(main(sys.argv[1:], Path(__file__).resolve().parents[1]))
