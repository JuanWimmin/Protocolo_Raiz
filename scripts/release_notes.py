#!/usr/bin/env python3
"""Las notas del Release de la app, en Markdown (plan del SOW 2, 9.2 y 10.4).

android-release.yml las escribe en su job `build`, el que solo puede leer, y `draft` las publica tal
cual. Salen, en este orden:

  1. el rótulo, en español y en inglés, siempre lo primero;
  2. lo que trae la versión, cómo se instala, la prueba rápida y los límites: docs/notas-X.Y.Z.md, con
     sus enlaces relativos llevados al commit etiquetado;
  3. una tabla con cada archivo adjunto, qué es y su SHA-256;
  4. con qué se compiló;
  5. cómo se comprueba.

    python3 -I scripts/release_notes.py --tag v0.5.0-beta.1 --commit <sha> --repo <dueño>/<repo> \\
      --files <carpeta de los adjuntos> --signing-sha256 <huella> --build "Java=17.0.17" --out notas.md

Falla si falta el archivo de notas de la versión, si falta un adjunto o si hay uno que no sabe
describir: un Release no lleva nada sin explicar. Solo biblioteca estándar (Python 3.11 o posterior,
por tomllib). Tests: scripts/tests/test_release_notes.py.
"""
import argparse
import hashlib
import posixpath
import re
import sys
import tomllib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TAG_RE = re.compile(r"v(\d+\.\d+\.\d+)(?:-(?:beta|rc)\.\d+)?")

# Las palabras son las del SOW para la candidata del E4; aquí abren las notas de todas las versiones.
LABEL = (
    "> **No lista para producción; no apta para pagos con valor real; sin auditoría de seguridad; solo testnet.**\n"
    ">\n"
    "> *Not production-ready; not suitable for payments with real value; no security audit; testnet only.*\n"
)

# Los adjuntos, en el orden de la tabla. {v} es la versión sin la "v".
FILES = {
    "raiz-{v}.apk": "La app Android, firmada con la llave de release del proyecto",
    "raiz-{v}.apk.sha256": "El SHA-256 del APK, para `sha256sum --check`",
    "raiz-{v}.cdx.json": "El SBOM CycloneDX: las dependencias que van dentro del APK",
    "manifest.json": "El manifiesto del despliegue de los contratos con los que habla la app",
    "deployments.json": "Sus direcciones en testnet. El APK lleva dentro este mismo archivo",
    "deployments.pocket.json": "La dirección en testnet de `pocket`, el contrato de los pagos sin señal. También va dentro del APK",
    "vectors.tar": "Los vectores de prueba de los contratos (`contracts/vectors/`), que también pasan la app y el relayer",
}

LINK_RE = re.compile(r"(?<!!)\]\(([^()\s]+)\)")


class NotesError(Exception):
    """Las notas no se pueden escribir; el mensaje dice por qué."""


def version_of(tag: str) -> str:
    if not TAG_RE.fullmatch(tag):
        raise NotesError(f"{tag}: no es el tag de una beta, una candidata o una final de la app")
    return tag[1:]


def notes_path(tag: str) -> str:
    """El archivo de notas: uno por X.Y.Z, el mismo para sus betas, sus candidatas y la final."""
    return f"docs/notas-{TAG_RE.fullmatch(tag)[1]}.md"


def absolute_links(markdown: str, source: str, blob: str) -> str:
    """Los enlaces relativos de [source] (ruta desde la raíz), como URL del commit: en un Release no valen."""

    def absolute(match: re.Match) -> str:
        target = match[1]
        if re.match(r"[a-z][a-z0-9+.-]*:", target):
            return match[0]
        path, mark, anchor = target.partition("#")
        full = posixpath.normpath(posixpath.join(posixpath.dirname(source), path)) if path else source
        if full.startswith("../"):
            raise NotesError(f"{source}: el enlace {target} sale del repositorio")
        return f"]({blob}/{full}{mark}{anchor})"

    return LINK_RE.sub(absolute, markdown)


def body_of(tag: str, root: Path, blob: str) -> str:
    source = notes_path(tag)
    path = root / source
    if not path.is_file():
        raise NotesError(f"falta {source}: las notas de la versión se escriben antes de etiquetar")
    title, _, body = path.read_text(encoding="utf-8").partition("\n")
    if not title.startswith("# ") or not body.strip():
        raise NotesError(f"{source}: tiene que empezar por un título (# …) y llevar texto")
    return absolute_links(body.strip(), source, blob)


def files_table(folder: Path, version: str) -> str:
    known = {name.format(v=version): text for name, text in FILES.items()}
    present = {p.name for p in folder.iterdir()}
    if missing := [name for name in known if name not in present]:
        raise NotesError(f"faltan adjuntos: {', '.join(missing)}")
    if extra := sorted(present - known.keys()):
        raise NotesError(f"adjuntos sin describir en scripts/release_notes.py: {', '.join(extra)}")
    rows = ["| Archivo | Qué es | SHA-256 |", "|---|---|---|"]
    for name, text in known.items():
        digest = hashlib.sha256((folder / name).read_bytes()).hexdigest()
        rows.append(f"| `{name}` | {text} | `{digest}` |")
    return "\n".join(rows)


def pinned_versions(root: Path) -> dict[str, str]:
    """Las versiones que fija el repositorio. Las del runner llegan por --build."""
    versions = tomllib.loads((root / "android/gradle/libs.versions.toml").read_text(encoding="utf-8"))["versions"]
    wrapper = (root / "android/gradle/wrapper/gradle-wrapper.properties").read_text(encoding="utf-8")
    gradle = re.search(r"gradle-([\d.]+)-(?:bin|all)\.zip", wrapper)
    sdk = re.search(r"compileSdk\s*=\s*(\d+)", (root / "android/app/build.gradle.kts").read_text(encoding="utf-8"))
    if not gradle or not sdk:
        raise NotesError("no encuentro la versión de Gradle o la de compileSdk en android/")
    return {
        "Gradle": gradle[1],
        "Android Gradle Plugin": versions["agp"],
        "Kotlin": versions["kotlin"],
        "SDK de Android": f"API {sdk[1]}",
    }


def build_table(values: dict[str, str]) -> str:
    return "\n".join(["| Con qué se compiló | Versión |", "|---|---|"] + [f"| {name} | {value} |" for name, value in values.items()])


def fingerprint(hex_digest: str) -> str:
    """La huella como la da keytool: pares en mayúsculas con dos puntos."""
    digits = hex_digest.replace(":", "").upper()
    if not re.fullmatch(r"[0-9A-F]{64}", digits):
        raise NotesError("--signing-sha256 no es una huella SHA-256")
    return ":".join(digits[i:i + 2] for i in range(0, 64, 2))


def compose(tag: str, commit: str, repo: str, folder: Path, signing: str, build: dict[str, str], root: Path = ROOT) -> str:
    version = version_of(tag)
    if not re.fullmatch(r"[0-9a-f]{40}", commit):
        raise NotesError("--commit tiene que ser el SHA completo del commit")
    url = f"https://github.com/{repo}"
    blob = f"{url}/blob/{commit}"
    apk = f"raiz-{version}.apk"
    return f"""{LABEL}
RAÍZ `{version}`, la app Android. La compiló [`android-release`]({blob}/.github/workflows/android-release.yml) desde el tag firmado `{tag}`, commit [`{commit}`]({url}/commit/{commit}).

{body_of(tag, root, blob)}

## Archivos y procedencia / Files and provenance

{files_table(folder, version)}

Huella SHA-256 del certificado que firma el APK: `{fingerprint(signing)}`. Es la que declara [`android/signing-cert.sha256`]({blob}/android/signing-cert.sha256).

{build_table(build | pinned_versions(root))}

Las dependencias son las de los lockfiles del commit.

## Cómo comprobarlo / How to check it

```bash
gh release download {tag} --repo {repo} --dir raiz-{version}
cd raiz-{version}
sha256sum --check {apk}.sha256
gh attestation verify {apk} --repo {repo} \\
  --signer-workflow {repo}/.github/workflows/android-release.yml \\
  --source-ref refs/tags/{tag} --deny-self-hosted-runners
```

Al publicarse, [`verify-apk`]({url}/actions/workflows/verify-apk.yml) hace ocho comprobaciones sobre estos archivos. Cuáles son y cómo se repiten sin GitHub: [`docs/release.md`]({blob}/docs/release.md#el-apk-android-release-y-verify-apk).
"""


def pair(text: str) -> tuple[str, str]:
    name, mark, value = text.partition("=")
    if not mark or not name.strip() or not value.strip():
        raise argparse.ArgumentTypeError(f"{text!r}: se espera Nombre=valor, con los dos")
    return name.strip(), value.strip()


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Las notas del Release de la app.")
    parser.add_argument("--tag", required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--repo", required=True, help="<dueño>/<repositorio>")
    parser.add_argument("--files", required=True, type=Path, help="carpeta con los adjuntos y nada más")
    parser.add_argument("--signing-sha256", required=True)
    parser.add_argument("--build", action="append", type=pair, default=[], metavar="Nombre=valor", help="una versión del runner; se repite")
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args(argv)
    try:
        notes = compose(args.tag, args.commit, args.repo, args.files, args.signing_sha256, dict(args.build))
    except NotesError as e:
        print(f"release_notes: {e}", file=sys.stderr)
        return 1
    args.out.write_text(notes, encoding="utf-8", newline="\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
