#!/usr/bin/env python3
"""Las comprobaciones de verify-apk que no necesitan GitHub (plan del SOW 2, 9.2 y 9.7).

verify-apk.yml descarga o compila lo que hay que mirar y llama aquí. Cada subcomando hace una
comprobación con archivos locales, dice en una línea qué miró y qué salió y, con --out, deja su
resultado en <carpeta>/<n>.json para el resumen. Sale con 0 si la comprobación pasa, con 1 si falla
y con 2 si no se pudo hacer: una comprobación que no se pudo hacer no pasa.

  mode            de un tag, qué se comprueba: release (0.5.0 o posterior, las ocho) o legacy
                  (anterior, solo los secretos)
  provenance      1. la atestación (la salida JSON de `gh attestation verify`, que ya comprobó su
                  firma) es de este repositorio, de android-release.yml en ese tag y en su commit,
                  en un runner de GitHub, y su sujeto es el APK
  tag-result      2. el veredicto de scripts/verify-tag.sh, con la firma o el motivo
  sha256          3. el SHA-256 del APK es el de su .sha256 publicado
  secrets-result  4. el veredicto de verify_apk_no_secrets.py y de su autoprueba
  fingerprint     5. un solo firmante, su huella es la de android/signing-cert.sha256 y
                  assetlinks.json la autoriza para com.raiz.app
  lockfiles       6. resolver las dependencias no cambió ningún lockfile (git status del árbol)
  sbom            7. el SBOM es CycloneDX y lista el SDK de Stellar con la versión de
                  libs.versions.toml
  smoke           8. en el emulador, la app llegó a la pantalla de bienvenida, sigue viva y el
                  registro no tiene ningún cierre inesperado
  declared        imprime la huella declarada; android-release.yml la compara con
                  RAIZ_SIGNING_SHA256
  receipt-keys    imprime en orden las claves de los recibos, de un archivo o, con «-», de la entrada;
                  android-release.yml compara las que lleva la app con RAIZ_RECEIPT_KEYS
  summary         el resumen: una línea por comprobación, con su resultado y lo que se miró; sale
                  con 1 si alguna de las que tocan no pasó

Solo biblioteca estándar (Python 3.11 o posterior, por tomllib). Tests:
scripts/tests/test_verify_release.py.
"""
import argparse
import glob
import hashlib
import json
import os
import re
import subprocess
import sys
import tomllib

OK, FAIL, COULD_NOT, NOT_APPLICABLE = "ok", "falla", "no-se-pudo", "no-aplica"
EXIT = {OK: 0, FAIL: 1, COULD_NOT: 2, NOT_APPLICABLE: 0}

CHECKS = {
    1: "Procedencia",
    2: "Tag firmado",
    3: "SHA-256",
    4: "Sin secretos",
    5: "Firma",
    6: "Lockfiles",
    7: "SBOM",
    8: "Humo en emulador",
}

# Qué comprobaciones tocan según lo que se comprueba.
REQUIRED = {
    "release": set(CHECKS),
    "legacy": {4},
    "pr": {4, 6, 7, 8},
    "sin-apk": set(),
}

MODES = {
    "release": "un Release de la 0.5.0 o posterior: las ocho comprobaciones",
    "legacy": "un Release anterior a la 0.5.0: solo la búsqueda de secretos, como antes",
    "pr": "un pull request: un APK de release compilado y firmado aquí con una llave de usar y tirar",
    "sin-apk": "un Release sin APK: no hay nada que comprobar",
}

# Por qué una comprobación no toca, en cada caso. Nunca en silencio.
NOT_APPLICABLE_WHY = {
    "legacy": {
        1: "se publicó antes de android-release.yml: no tiene atestación de procedencia",
        2: "su tag no está firmado: la firma de los tags (D-02) llegó después",
        3: "no publicó un .sha256 junto al APK",
        5: "se firmó con una clave debug; la llave de release y su huella declarada llegan con la 0.5.0 (D-30)",
        6: "su commit no tiene lockfiles: el bloqueo de dependencias llegó con la 0.5.0",
        7: "no publicó SBOM: llegó con la 0.5.0",
        8: "la prueba busca la marca de la pantalla de bienvenida, que la app lleva desde la 0.5.0",
    },
    "pr": {
        1: "un APK compilado en el PR no tiene la atestación de un Release",
        2: "en un PR no hay tag",
        3: "en un PR no hay un .sha256 publicado con el que comparar",
        5: "el APK del PR se firma con una llave de usar y tirar, no con la declarada",
    },
}

TAG_FORM = re.compile(r"v([0-9]+)\.([0-9]+)\.([0-9]+)(?:-(alpha|beta|rc)\.[0-9]+)?")
SLSA_PROVENANCE = "https://slsa.dev/provenance/v1"
KEYTOOL_FINGERPRINT = re.compile(r"(?:[0-9A-F]{2}:){31}[0-9A-F]{2}")
# Una línea por firmante. Hasta las build-tools 35, "Signer #1 certificate…"; las 37 ponen delante el esquema de
# firma y dos puntos: "V2 Signer: certificate…", "V2 Signer #1: certificate…". Con rotación de llave, las dos
# añaden los SDK entre paréntesis. "Source Stamp Signer" no firma el APK: no cuenta.
SIGNER_DIGEST = re.compile(r"^(?:V[\d.]+ )?Signer(?: #\d+)?:?(?: \(.*\))? certificate SHA-256 digest: "
                           r"([0-9a-fA-F]{64})\s*$", re.M)
RECEIPT_KEY = re.compile(r"G[A-Z2-7]{55}")
SHA256_LINE = re.compile(r"([0-9a-fA-F]{64})(?:\s+\*?(\S.*))?")


def one_line(text) -> str:
    """Todo en una línea: lo que se imprime no puede abrir otra que el runner lea como un comando."""
    return " ".join(str(text).split())


def last_line(text) -> str:
    lines = [line.strip() for line in (text or "").splitlines() if line.strip()]
    return one_line(lines[-1]) if lines else ""


def read_text(path):
    """El texto de un archivo, o None si no existe."""
    if not path or not os.path.isfile(path):
        return None
    with open(path, encoding="utf-8", errors="replace") as f:
        return f.read()


def sha256_file(path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def emit(check_id, status, detail, out_dir=None) -> int:
    """Dice el resultado en una línea, lo guarda en <out_dir>/<n>.json y devuelve el código de salida."""
    detail = one_line(detail)
    label = {OK: "PASA", FAIL: "FALLA", COULD_NOT: "NO SE PUDO HACER", NOT_APPLICABLE: "NO APLICA"}[status]
    print(f"{check_id}. {CHECKS[check_id]}: {label} — {detail}")
    if os.environ.get("GITHUB_ACTIONS") == "true" and status in (FAIL, COULD_NOT):
        message = detail.replace("%", "%25")
        print(f"::error title={check_id}. {CHECKS[check_id]}::{message}")
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)
        with open(os.path.join(out_dir, f"{check_id}.json"), "w", encoding="utf-8") as f:
            json.dump({"id": check_id, "status": status, "detail": detail}, f, ensure_ascii=False)
    return EXIT[status]


# ── Qué se comprueba ────────────────────────────────────────────────────────────────────────────

def mode_of(tag):
    """release para la 0.5.0 o posterior, legacy para una anterior, None si no es un tag de versión."""
    m = TAG_FORM.fullmatch(tag or "")
    if not m:
        return None
    return "legacy" if tuple(int(x) for x in m.group(1, 2, 3)) < (0, 5, 0) else "release"


# ── 1. Procedencia ─────────────────────────────────────────────────────────────────────────────

def check_provenance(gh_exit, gh_json, gh_stderr, repo, workflow, tag, commit, apk_sha256):
    """Lo que dice la atestación: de quién es y sobre qué. Su firma ya la comprobó gh."""
    if gh_exit != 0:
        return FAIL, f"gh attestation verify no la da por buena: {last_line(gh_stderr) or f'salió con {gh_exit}'}"
    try:
        entries = json.loads(gh_json or "")
    except ValueError:
        return COULD_NOT, "la salida de gh attestation verify no es JSON"
    if not isinstance(entries, list) or not entries:
        return FAIL, "gh attestation verify no devolvió ninguna atestación"
    want_repo = f"https://github.com/{repo}"
    want_ref = f"refs/tags/{tag}"
    want_signer = f"{want_repo}/{workflow}@{want_ref}"
    problems = []
    for entry in entries:
        result = entry.get("verificationResult") or {} if isinstance(entry, dict) else {}
        cert = (result.get("signature") or {}).get("certificate") or {}
        statement = result.get("statement") or {}
        wrong = []
        if cert.get("sourceRepositoryURI") != want_repo:
            wrong.append(f"es del repositorio {cert.get('sourceRepositoryURI')}")
        if cert.get("buildSignerURI") != want_signer:
            wrong.append(f"la hizo {cert.get('buildSignerURI')}")
        if cert.get("sourceRepositoryRef") != want_ref:
            wrong.append(f"es de {cert.get('sourceRepositoryRef')}")
        if cert.get("sourceRepositoryDigest") != commit:
            wrong.append(f"es del commit {cert.get('sourceRepositoryDigest')}")
        if cert.get("runnerEnvironment") != "github-hosted":
            wrong.append(f"corrió en un runner {cert.get('runnerEnvironment')}")
        if statement.get("predicateType") != SLSA_PROVENANCE:
            wrong.append(f"es de tipo {statement.get('predicateType')}")
        digests = {(s.get("digest") or {}).get("sha256") for s in statement.get("subject") or [] if isinstance(s, dict)}
        if apk_sha256 not in digests:
            wrong.append("su sujeto no es este APK")
        if not wrong:
            return OK, (f"atestación SLSA de procedencia firmada (Sigstore) por {want_signer}, del commit {commit}, "
                        f"en un runner de GitHub, sobre el SHA-256 del APK ({apk_sha256})")
        problems.append(", ".join(wrong))
    more = f" (y {len(problems) - 1} atestaciones más que tampoco valen)" if len(problems) > 1 else ""
    return FAIL, f"ninguna atestación es la de este APK: {problems[0]}{more}"


# ── 2. Tag firmado ─────────────────────────────────────────────────────────────────────────────

def check_tag(exit_code, output):
    """El veredicto de scripts/verify-tag.sh, con la firma que encontró o el motivo del rechazo."""
    lines = (output or "").splitlines()

    def field(name):
        return next((line.split(":", 1)[1].strip() for line in lines if line.startswith(f"{name}:")), "")

    if exit_code == 0:
        return OK, f"scripts/verify-tag.sh: {field('firma') or 'firma válida'}; commit {field('commit')}"
    if exit_code == 1:
        reason = next((line[len("verify-tag: "):] for line in lines if line.startswith("verify-tag: ")), last_line(output))
        return FAIL, f"scripts/verify-tag.sh: {reason}"
    return COULD_NOT, f"scripts/verify-tag.sh salió con {exit_code}: {last_line(output)}"


# ── 3. SHA-256 ─────────────────────────────────────────────────────────────────────────────────

def check_sha256(apk_path, sha_path):
    """El SHA-256 del APK descargado es el que dice su .sha256 (una línea de sha256sum)."""
    apk_name = os.path.basename(apk_path)
    sha_name = os.path.basename(sha_path or "") or f"{apk_name}.sha256"
    text = read_text(sha_path)
    if text is None:
        return FAIL, f"el Release no trae {sha_name}"
    lines = [line.strip() for line in text.splitlines() if line.strip()]
    m = SHA256_LINE.fullmatch(lines[0]) if len(lines) == 1 else None
    if not m:
        return FAIL, f"{sha_name} no es una línea de sha256sum: el SHA-256 y el nombre del archivo"
    expected, named = m.group(1).lower(), m.group(2)
    if named is not None and named != apk_name:
        return FAIL, f"{sha_name} es el SHA-256 de {named}, no de {apk_name}"
    actual = sha256_file(apk_path)
    if actual != expected:
        return FAIL, f"el APK descargado da {actual} y {sha_name} dice {expected}"
    return OK, f"{apk_name} da {actual}, el de {sha_name}"


# ── 4. Sin secretos ────────────────────────────────────────────────────────────────────────────

SCAN_FIELDS = ("files", "stellar_secret_keys", "mapbox_secret_tokens", "mapbox_public_tokens")


def check_secrets(self_test_exit, scan_exit, scan_json):
    """El veredicto de verify_apk_no_secrets.py (su resultado con --json), que solo vale si su
    autoprueba pasó."""
    if self_test_exit != 0:
        return COULD_NOT, "la autoprueba de verify_apk_no_secrets.py falló: no se puede fiar de su búsqueda"
    try:
        scan = json.loads(scan_json or "")
    except ValueError:
        scan = None
    if not isinstance(scan, dict) or not all(isinstance(scan.get(k), int) for k in SCAN_FIELDS):
        return COULD_NOT, f"verify_apk_no_secrets.py salió con {scan_exit} sin dejar su resultado"
    keys, secret_tokens = scan["stellar_secret_keys"], scan["mapbox_secret_tokens"]
    if scan_exit == 1 or keys or secret_tokens:
        return FAIL, (f"verify_apk_no_secrets.py encontró {keys} claves privadas de Stellar y "
                      f"{secret_tokens} tokens secretos de Mapbox (sk.) en el APK")
    if scan_exit != 0:
        return COULD_NOT, f"verify_apk_no_secrets.py salió con {scan_exit}"
    return OK, (f"verify_apk_no_secrets.py, con su autoprueba en verde: {scan['files']} archivos, 0 claves privadas "
                f"de Stellar válidas y 0 tokens secretos de Mapbox (sk.); tokens públicos (pk., pueden estar): "
                f"{scan['mapbox_public_tokens']}")


# ── Las claves de los recibos ───────────────────────────────────────────────────────────────────

def read_receipt_keys(text):
    """Las claves públicas con que el relayer firma los recibos, una por línea, en orden alfabético.
    Devuelve (claves, None) o (None, motivo). El motivo no repite lo que hay en la línea: si alguien pegó
    ahí la clave privada, no sale en el registro. Que cada una sea una dirección de verdad, con su suma de
    comprobación, lo prueban los tests de la app."""
    if text is None:
        return None, "no existe el archivo de las claves de los recibos"
    keys = [line.strip() for line in text.splitlines()]
    for number, key in enumerate(keys, 1):
        if key and not RECEIPT_KEY.fullmatch(key):
            return None, f"la línea {number} no es una clave pública de Stellar (una G y 55 caracteres más)"
    keys = sorted(key for key in keys if key)
    if not keys:
        return None, "no hay ninguna clave de los recibos"
    if len(set(keys)) != len(keys):
        return None, "hay una clave de los recibos repetida"
    return keys, None


# ── 5. Firma ───────────────────────────────────────────────────────────────────────────────────

def colon_hex(hex64) -> str:
    return ":".join(hex64[i:i + 2] for i in range(0, 64, 2)).upper()


def read_declared(text):
    """La huella de android/signing-cert.sha256: una línea con la de keytool (mayúsculas y dos puntos);
    lo demás, líneas de comentario con #. Devuelve (huella, None) o (None, motivo)."""
    if text is None:
        return None, "no existe android/signing-cert.sha256: no hay ninguna huella declarada"
    lines = [line.strip() for line in text.splitlines() if line.strip() and not line.strip().startswith("#")]
    if not lines:
        return None, ("android/signing-cert.sha256 no declara ninguna huella: solo tiene comentarios "
                      "(la llave de release no existe todavía o falta anotar su huella)")
    if len(lines) > 1:
        return None, f"android/signing-cert.sha256 tiene {len(lines)} líneas que no son comentarios: tiene que ser una sola huella"
    if not KEYTOOL_FINGERPRINT.fullmatch(lines[0]):
        return None, ("la huella de android/signing-cert.sha256 no tiene la forma de la de keytool: "
                      "32 pares hexadecimales en mayúsculas separados por dos puntos")
    return lines[0], None


def only_signer(certs_text):
    """La huella (64 cifras en minúsculas) del único firmante que enseña `apksigner verify --print-certs`.
    Devuelve (huella, None); (None, None) si no hay ninguna que se sepa leer, o (None, motivo)."""
    signers = SIGNER_DIGEST.findall(certs_text or "")
    if not signers:
        return None, None
    if len(signers) != 1:
        return None, f"el APK tiene {len(signers)} firmantes y tiene que tener uno: la llave de release"
    return signers[0].lower(), None


def check_fingerprint(certs_exit, certs_text, declared_text, assetlinks_text, assetlinks_url, package):
    """Un solo firmante, con la huella declarada en el repositorio, y el dominio la autoriza."""
    if certs_exit != 0:
        return FAIL, f"apksigner no da por buena la firma del APK: {last_line(certs_text)}"
    signer, error = only_signer(certs_text)
    if error:
        return FAIL, error
    if signer is None:
        return COULD_NOT, "apksigner no dio ningún certificado que se sepa leer"
    got = colon_hex(signer)
    declared, error = read_declared(declared_text)
    if error:
        return FAIL, error
    if got != declared:
        return FAIL, f"el APK lo firma {got} y la huella declarada en android/signing-cert.sha256 es {declared}"
    if assetlinks_text is None:
        return COULD_NOT, f"no se pudo descargar {assetlinks_url}"
    try:
        statements = json.loads(assetlinks_text)
    except ValueError:
        return FAIL, f"{assetlinks_url} no es JSON"
    if not isinstance(statements, list):
        return FAIL, f"{assetlinks_url} no es una lista de declaraciones"
    def strings(value):
        return [item for item in value if isinstance(item, str)] if isinstance(value, list) else []

    authorized, relations = set(), set()
    for statement in statements:
        target = statement.get("target") if isinstance(statement, dict) else None
        if isinstance(target, dict) and target.get("namespace") == "android_app" and target.get("package_name") == package:
            authorized.update(fp.strip().upper() for fp in strings(target.get("sha256_cert_fingerprints")))
            relations.update(strings(statement.get("relation")))
    if not authorized:
        return FAIL, f"{assetlinks_url} no tiene ninguna huella para {package}"
    if declared not in authorized:
        return FAIL, f"{assetlinks_url} no autoriza {declared} para {package}: autoriza {', '.join(sorted(authorized))}"
    return OK, (f"un solo firmante, {declared}, que es la huella de android/signing-cert.sha256 y que "
                f"{assetlinks_url} autoriza para {package} ({', '.join(sorted(relations)) or 'sin relaciones'})")


# ── 6. Lockfiles ───────────────────────────────────────────────────────────────────────────────

REGENERATE = "./gradlew dependencies :app:dependencies :buildSrc:dependencies --write-locks --no-configuration-cache"


def lockfile_changes(porcelain):
    """Los lockfiles cambiados, nuevos o borrados en la salida de `git status --porcelain=v1`."""
    changes = []
    for line in (porcelain or "").splitlines():
        if len(line) < 4:
            continue
        path = line[3:].split(" -> ")[-1].strip('"')
        if path.endswith(".lockfile"):
            changes.append(f"{line[:2].strip()} {path}")
    return changes


def git(repo, *args) -> str:
    return subprocess.run(["git", "-C", repo, *args], capture_output=True, text=True, check=True).stdout


def check_lockfiles(repo, gradle_exit, commit):
    """Tras volver a resolver todas las dependencias con --write-locks, ningún lockfile cambia."""
    if gradle_exit != 0:
        return COULD_NOT, f"Gradle no pudo volver a resolver las dependencias (salió con {gradle_exit}): mira el registro del job"
    try:
        tracked = [line for line in git(repo, "ls-files", "--", "*.lockfile").splitlines() if line]
        changes = lockfile_changes(git(repo, "status", "--porcelain=v1", "--untracked-files=all", "--", "*.lockfile"))
    except (OSError, subprocess.CalledProcessError) as exc:
        return COULD_NOT, f"git no pudo decir el estado del árbol: {exc}"
    if not tracked:
        return FAIL, f"el commit {commit} no tiene ningún lockfile: el bloqueo de dependencias (D-36) no está"
    if changes:
        return FAIL, f"volver a resolver cambió {len(changes)} lockfile(s): {', '.join(changes)}"
    return OK, f"los {len(tracked)} lockfiles del commit {commit} quedan iguales tras `{REGENERATE}`"


# ── 7. SBOM ────────────────────────────────────────────────────────────────────────────────────

def stellar_requirement(toml_text):
    """El módulo y la versión del SDK de Stellar que pide libs.versions.toml (biblioteca stellar-sdk)."""
    data = tomllib.loads(toml_text)
    library = (data.get("libraries") or {}).get("stellar-sdk")
    if not isinstance(library, dict) or not isinstance(library.get("module"), str):
        raise ValueError("libs.versions.toml no tiene la biblioteca stellar-sdk con su módulo")
    version = library.get("version")
    if isinstance(version, dict):
        version = (data.get("versions") or {}).get(version.get("ref"))
    if not isinstance(version, str):
        raise ValueError("libs.versions.toml no dice qué versión de stellar-sdk pide")
    return library["module"], version


def iter_components(items):
    for component in items or []:
        if isinstance(component, dict):
            yield component
            yield from iter_components(component.get("components"))


def check_sbom(sbom_path, toml_text):
    """El SBOM adjunto es CycloneDX y lista el SDK de Stellar con la versión que pide libs.versions.toml."""
    try:
        module, version = stellar_requirement(toml_text or "")
    except (ValueError, tomllib.TOMLDecodeError) as exc:
        return COULD_NOT, f"no se pudo leer libs.versions.toml: {exc}"
    text = read_text(sbom_path)
    if text is None:
        return FAIL, "el Release no trae el SBOM (raiz-<versión>.cdx.json)"
    name = os.path.basename(sbom_path)
    try:
        bom = json.loads(text)
    except ValueError:
        return FAIL, f"{name} no es JSON"
    if not isinstance(bom, dict) or bom.get("bomFormat") != "CycloneDX":
        return FAIL, f"{name} no es un SBOM CycloneDX"
    group, _, artifact = module.partition(":")
    components = list(iter_components(bom.get("components")))
    listed = sorted({c.get("version") or "sin versión" for c in components
                     if c.get("group") == group and c.get("name") == artifact})
    if not listed:
        return FAIL, f"{name} no lista {module}"
    if version not in listed:
        return FAIL, f"{name} lista {module} {', '.join(listed)} y libs.versions.toml pide {version}"
    return OK, (f"{name}: CycloneDX {bom.get('specVersion')}, {len(components)} componentes, con {module} {version}, "
                "la versión que pide libs.versions.toml")


# ── 8. Humo en emulador ────────────────────────────────────────────────────────────────────────

def crash_lines(log, package):
    """Las líneas del registro que dicen que la app se cerró: excepción sin capturar, ANR o fallo nativo."""
    pkg = re.escape(package)
    patterns = [re.compile(p) for p in (rf"Process: {pkg}, PID: \d+", rf"ANR in {pkg}\b", rf">>> {pkg} <<<",
                                        rf"Force finishing activity {pkg}/")]
    return [line.strip() for line in (log or "").splitlines() if any(p.search(line) for p in patterns)]


def check_smoke(install_exit, install_log, ui_text, crash_log, main_log, pid_text, package, marker, waited, settle):
    """Se instaló, llegó a la pantalla de bienvenida, el proceso sigue vivo y nadie lo cerró."""
    if install_exit != 0:
        return FAIL, f"adb install no instaló el APK: {last_line(install_log)}"
    crashes = crash_lines(f"{crash_log or ''}\n{main_log or ''}", package)
    if crashes:
        return FAIL, f"el registro tiene un cierre inesperado de {package}: {crashes[0]}"
    if not (ui_text or "").strip():
        return COULD_NOT, "uiautomator no pudo volcar la interfaz del emulador"
    node = re.search(rf'<node\b[^>]*\bresource-id="{re.escape(marker)}"[^>]*>', ui_text)
    if not node or f'package="{package}"' not in node.group(0):
        return FAIL, f"la app no llegó a la pantalla de bienvenida (resource-id {marker}) en {waited} s"
    if not re.fullmatch(r"\d+(\s+\d+)*", (pid_text or "").strip()):
        return FAIL, f"el proceso de {package} ya no estaba vivo {settle} s después de llegar a la bienvenida"
    return OK, (f"adb install, apertura desde el lanzador, pantalla de bienvenida (resource-id {marker}) a los "
                f"{waited} s, el proceso aún vivo {settle} s después y ningún cierre en el registro (main, system y crash)")


# ── Resumen ────────────────────────────────────────────────────────────────────────────────────

STATUS_LABEL = {OK: "✅ pasa", FAIL: "❌ falla", COULD_NOT: "⚠️ no se pudo hacer", NOT_APPLICABLE: "➖ no aplica"}


def load_results(directory):
    results = {}
    for path in sorted(glob.glob(os.path.join(directory or "", "*.json"))):
        try:
            with open(path, encoding="utf-8") as f:
                data = json.load(f)
            if data.get("id") in CHECKS and data.get("status") in STATUS_LABEL:
                results[data["id"]] = data
        except (OSError, ValueError, AttributeError):
            continue
    return results


def build_summary(results, mode, tag, tests="success"):
    """El resumen en Markdown y el código de salida: 1 si alguna de las que tocan no pasó, o si no
    pasaron los tests de los propios verificadores."""
    required = REQUIRED.get(mode, set(CHECKS))
    why = NOT_APPLICABLE_WHY.get(mode, {})
    rows, bad = [], []
    for cid, title in CHECKS.items():
        if cid in required:
            result = results.get(cid)
            if result is None:
                status, detail = COULD_NOT, "el job que la hace no dejó resultado: mira su registro"
            elif result["status"] == NOT_APPLICABLE:
                status, detail = COULD_NOT, f"aquí sí toca, y no se hizo: {result['detail']}"
            else:
                status, detail = result["status"], result["detail"]
        else:
            status, detail = NOT_APPLICABLE, why.get(cid, MODES.get(mode, ""))
        if status in (FAIL, COULD_NOT):
            bad.append(f"{cid} ({STATUS_LABEL[status].split(' ', 1)[1]})")
        rows.append(f"| {cid} | {title} | {STATUS_LABEL[status]} | {one_line(detail).replace('|', chr(92) + '|')} |")
    what = MODES.get(mode, "no se supo qué comprobar: el job que lo decide falló o no corrió")
    lines = [f"### verify-apk · `{tag or 'sin tag'}`", "", f"Qué se comprueba: {what}.", ""]
    if mode == "sin-apk":
        lines += [f"El Release `{tag}` no trae ningún APK (un alpha es el despliegue de los contratos): no hay nada "
                  "que comprobar y no se ha comprobado nada.", ""]
    lines += ["| # | Comprobación | Resultado | Qué se miró |", "|---|---|---|---|", *rows, ""]
    if tests != "success":
        bad.append("los tests de los verificadores")
        lines += [f"Los tests de los verificadores (job `tests`) no pasaron ({tests or 'no corrieron'}): sin ellos no se "
                  "puede fiar de ninguna comprobación.", ""]
    if bad:
        lines.append(f"**Resultado: ❌ no pasa: {', '.join(bad)}.** "
                     "Una comprobación que no se pudo hacer no es una comprobación pasada.")
    else:
        lines.append(f"**Resultado: ✅ pasan las {len(required)} que tocan.**" if required
                     else "**Resultado: nada que comprobar.**")
    return "\n".join(lines) + "\n", 1 if bad else 0


# ── Línea de órdenes ───────────────────────────────────────────────────────────────────────────

def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Las comprobaciones de verify-apk (plan del SOW 2, 9.2).")
    sub = ap.add_subparsers(dest="command", required=True)

    p = sub.add_parser("mode", help="release o legacy, según el tag")
    p.add_argument("tag")

    p = sub.add_parser("provenance", help="1. la atestación de procedencia")
    p.add_argument("--gh-exit", type=int, required=True)
    p.add_argument("--gh-json", required=True)
    p.add_argument("--gh-stderr", default="")
    p.add_argument("--repo", required=True)
    p.add_argument("--workflow", default=".github/workflows/android-release.yml")
    p.add_argument("--tag", required=True)
    p.add_argument("--commit", required=True)
    p.add_argument("--apk", required=True)

    p = sub.add_parser("tag-result", help="2. el veredicto de verify-tag.sh")
    p.add_argument("--exit", dest="exit_code", type=int, required=True)
    p.add_argument("--output", required=True)

    p = sub.add_parser("sha256", help="3. el SHA-256 publicado")
    p.add_argument("--apk", required=True)
    p.add_argument("--sha256-file", required=True)

    p = sub.add_parser("secrets-result", help="4. el veredicto del buscador de secretos")
    p.add_argument("--self-test-exit", type=int, required=True)
    p.add_argument("--exit", dest="exit_code", type=int, required=True)
    p.add_argument("--json", required=True, help="lo que dejó verify_apk_no_secrets.py --json")

    p = sub.add_parser("fingerprint", help="5. la huella de firma")
    p.add_argument("--certs-exit", type=int, required=True)
    p.add_argument("--certs", required=True, help="salida de apksigner verify --print-certs")
    p.add_argument("--declared", required=True, help="android/signing-cert.sha256 del commit")
    p.add_argument("--assetlinks", required=True, help="assetlinks.json descargado (si falta, no se pudo)")
    p.add_argument("--assetlinks-url", default="https://raizapp.xyz/.well-known/assetlinks.json")
    p.add_argument("--package", default="com.raiz.app")

    p = sub.add_parser("lockfiles", help="6. resolver no cambia los lockfiles")
    p.add_argument("--repo", required=True)
    p.add_argument("--gradle-exit", type=int, required=True)
    p.add_argument("--commit", required=True)

    p = sub.add_parser("sbom", help="7. el SBOM y el SDK de Stellar")
    p.add_argument("--sbom", required=True)
    p.add_argument("--toml", required=True, help="android/gradle/libs.versions.toml del commit")

    p = sub.add_parser("smoke", help="8. la prueba de humo en el emulador")
    p.add_argument("--install-exit", type=int, required=True)
    p.add_argument("--install-log", default="")
    p.add_argument("--ui", required=True, help="volcado de uiautomator")
    p.add_argument("--crash-log", default="")
    p.add_argument("--log", default="")
    p.add_argument("--pid", default="")
    p.add_argument("--package", default="com.raiz.app")
    p.add_argument("--marker", default="raiz-welcome")
    p.add_argument("--waited", type=int, default=0, help="segundos hasta la bienvenida")
    p.add_argument("--settle", type=int, default=0, help="segundos que siguió abierta después")

    p = sub.add_parser("declared", help="imprime la huella de android/signing-cert.sha256")
    p.add_argument("file")

    p = sub.add_parser("receipt-keys", help="imprime en orden las claves de los recibos")
    p.add_argument("file", help="el archivo, con una clave por línea, o - para leerlas de la entrada")

    p = sub.add_parser("signer", help="imprime la huella del único firmante de un APK")
    p.add_argument("file", help="salida de apksigner verify --print-certs")

    p = sub.add_parser("summary", help="el resumen de las ocho")
    p.add_argument("--dir", required=True)
    p.add_argument("--mode", default="")
    p.add_argument("--tag", default="")
    p.add_argument("--tests", default="success", help="resultado del job de tests de los verificadores")
    p.add_argument("--summary", default="", help="archivo al que añadirlo (p. ej. $GITHUB_STEP_SUMMARY)")

    for name, parser in sub.choices.items():
        if name not in ("mode", "declared", "receipt-keys", "signer", "summary"):
            parser.add_argument("--out", default="", help="carpeta donde guardar el resultado")

    args = ap.parse_args(argv)

    if args.command == "mode":
        mode = mode_of(args.tag)
        if mode is None:
            print(f"{args.tag} no es un tag de versión (vX.Y.Z, vX.Y.Z-alpha.N, -beta.N o -rc.N)", file=sys.stderr)
            return 2
        print(mode)
        return 0
    if args.command == "declared":
        declared, error = read_declared(read_text(args.file))
        if error:
            print(error, file=sys.stderr)
            return 1
        print(declared)
        return 0
    if args.command == "receipt-keys":
        keys, error = read_receipt_keys(sys.stdin.read() if args.file == "-" else read_text(args.file))
        if error:
            print(error, file=sys.stderr)
            return 1
        print("\n".join(keys))
        return 0
    if args.command == "signer":
        signer, error = only_signer(read_text(args.file))
        if signer is None:
            print(error or "apksigner no dio ningún certificado que se sepa leer", file=sys.stderr)
            return 1
        print(signer)
        return 0
    if args.command == "summary":
        markdown, code = build_summary(load_results(args.dir), args.mode, args.tag, args.tests)
        print(markdown)
        if args.summary:
            with open(args.summary, "a", encoding="utf-8") as f:
                f.write(markdown)
        return code

    cid = {"provenance": 1, "tag-result": 2, "sha256": 3, "secrets-result": 4, "fingerprint": 5, "lockfiles": 6,
           "sbom": 7, "smoke": 8}[args.command]
    try:
        status, detail = run_check(args)
    except OSError as exc:
        status, detail = COULD_NOT, f"no se pudo leer un archivo: {exc}"
    return emit(cid, status, detail, args.out or None)


def run_check(args):
    """La comprobación que pide la línea de órdenes: (resultado, qué se miró)."""
    if args.command == "provenance":
        return check_provenance(args.gh_exit, read_text(args.gh_json), read_text(args.gh_stderr), args.repo,
                                args.workflow, args.tag, args.commit, sha256_file(args.apk))
    if args.command == "tag-result":
        return check_tag(args.exit_code, read_text(args.output))
    if args.command == "sha256":
        return check_sha256(args.apk, args.sha256_file)
    if args.command == "secrets-result":
        return check_secrets(args.self_test_exit, args.exit_code, read_text(args.json))
    if args.command == "fingerprint":
        return check_fingerprint(args.certs_exit, read_text(args.certs), read_text(args.declared),
                                 read_text(args.assetlinks), args.assetlinks_url, args.package)
    if args.command == "lockfiles":
        return check_lockfiles(args.repo, args.gradle_exit, args.commit)
    if args.command == "sbom":
        return check_sbom(args.sbom, read_text(args.toml))
    return check_smoke(args.install_exit, read_text(args.install_log), read_text(args.ui), read_text(args.crash_log),
                       read_text(args.log), read_text(args.pid), args.package, args.marker, args.waited, args.settle)


if __name__ == "__main__":
    sys.exit(main())
