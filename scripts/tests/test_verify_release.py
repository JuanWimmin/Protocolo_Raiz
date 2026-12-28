"""Tests de scripts/verify_release.py y de la búsqueda de tokens de Mapbox de
scripts/verify_apk_no_secrets.py (verify-apk, plan del SOW 2, 9.2).

Cada comprobación tiene sus casos que pasan y, sobre todo, los que tienen que fallar: atestación de
otro repositorio, hash cambiado, otra huella, huella que el dominio no autoriza, lockfile cambiado,
SBOM sin el SDK o con otra versión, app que se cierra al abrirse. Solo biblioteca estándar y git:

    python3 -I -m unittest discover -s scripts/tests -v
"""
import base64
import contextlib
import hashlib
import io
import json
import os
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

SCRIPTS = Path(__file__).resolve().parents[1]
REPO = SCRIPTS.parent
sys.path.insert(0, str(SCRIPTS))

import verify_apk_no_secrets as secrets  # noqa: E402
import verify_release as vr  # noqa: E402

REPO_NAME = "JuanWimmin/Protocolo_Raiz"
TAG = "v0.5.0-beta.1"
COMMIT = "0123456789abcdef0123456789abcdef01234567"
NEW_FP = ":".join(["5A"] * 32)
OLD_FP = "AB:0F:7A:CB:0C:3B:B1:74:F8:BB:98:FB:0A:8E:B6:F0:4B:F5:36:B9:C2:B8:C4:51:18:34:FD:AC:40:09:A7:13"


def attestation(repo=REPO_NAME, workflow=".github/workflows/android-release.yml", ref=f"refs/tags/{TAG}",
                commit=COMMIT, digest="aa" * 32, runner="github-hosted", predicate=vr.SLSA_PROVENANCE):
    """Una entrada de `gh attestation verify --format json`, con la forma de la salida real de gh."""
    url = f"https://github.com/{repo}"
    signer = f"{url}/{workflow}@{ref}"
    return {
        "attestation": {"bundle": {}},
        "verificationResult": {
            "mediaType": "application/vnd.dev.sigstore.verificationresult+json;version=0.1",
            "signature": {"certificate": {
                "certificateIssuer": "CN=sigstore-intermediate,O=sigstore.dev",
                "subjectAlternativeName": signer,
                "issuer": "https://token.actions.githubusercontent.com",
                "buildSignerURI": signer,
                "buildSignerDigest": commit,
                "runnerEnvironment": runner,
                "sourceRepositoryURI": url,
                "sourceRepositoryDigest": commit,
                "sourceRepositoryRef": ref,
            }},
            "statement": {
                "_type": "https://in-toto.io/Statement/v1",
                "subject": [{"name": "raiz-0.5.0-beta.1.apk", "digest": {"sha256": digest}}],
                "predicateType": predicate,
                "predicate": {},
            },
        },
    }


def provenance(entries, gh_exit=0, stderr="", digest="aa" * 32):
    return vr.check_provenance(gh_exit, json.dumps(entries), stderr, REPO_NAME,
                               ".github/workflows/android-release.yml", TAG, COMMIT, digest)


class ModeTest(unittest.TestCase):
    def test_before_0_5_0_is_legacy(self):
        for tag in ("v0.4.0", "v0.3.9", "v0.1.0", "v0.4.9-rc.2"):
            self.assertEqual(vr.mode_of(tag), "legacy", tag)

    def test_0_5_0_and_later_is_release(self):
        for tag in ("v0.5.0-alpha.1", "v0.5.0-beta.1", "v0.5.0-rc.1", "v0.5.0", "v0.10.0", "v1.0.0"):
            self.assertEqual(vr.mode_of(tag), "release", tag)

    def test_anything_else_is_not_a_version(self):
        for tag in ("", "main", "v0.5", "0.5.0", "v0.5.0-beta", "v0.5.0-beta.1\n", "v0.5.0;rm -rf /"):
            self.assertIsNone(vr.mode_of(tag), repr(tag))


class ProvenanceTest(unittest.TestCase):
    def test_attestation_of_this_repo_workflow_tag_and_apk_passes(self):
        status, detail = provenance([attestation()])
        self.assertEqual(status, vr.OK, detail)
        self.assertIn("android-release.yml@refs/tags/v0.5.0-beta.1", detail)

    def test_attestation_of_another_repo_fails(self):
        status, detail = provenance([attestation(repo="alguien/Protocolo_Raiz")])
        self.assertEqual(status, vr.FAIL)
        self.assertIn("es del repositorio https://github.com/alguien/Protocolo_Raiz", detail)

    def test_attestation_of_another_workflow_fails(self):
        status, detail = provenance([attestation(workflow=".github/workflows/android.yml")])
        self.assertEqual(status, vr.FAIL)
        self.assertIn("android.yml", detail)

    def test_attestation_of_another_tag_or_branch_fails(self):
        for ref in ("refs/tags/v0.5.0-beta.2", "refs/heads/main"):
            status, _ = provenance([attestation(ref=ref)])
            self.assertEqual(status, vr.FAIL, ref)

    def test_attestation_of_another_commit_fails(self):
        status, detail = provenance([attestation(commit="f" * 40)])
        self.assertEqual(status, vr.FAIL)
        self.assertIn("es del commit", detail)

    def test_self_hosted_runner_fails(self):
        status, _ = provenance([attestation(runner="self-hosted")])
        self.assertEqual(status, vr.FAIL)

    def test_other_predicate_fails(self):
        status, _ = provenance([attestation(predicate="https://spdx.dev/Document/v2.3")])
        self.assertEqual(status, vr.FAIL)

    def test_attestation_of_another_apk_fails(self):
        status, detail = provenance([attestation(digest="bb" * 32)])
        self.assertEqual(status, vr.FAIL)
        self.assertIn("su sujeto no es este APK", detail)

    def test_one_good_attestation_among_others_passes(self):
        status, _ = provenance([attestation(repo="otro/repo"), attestation()])
        self.assertEqual(status, vr.OK)

    def test_gh_rejection_fails_with_its_reason(self):
        status, detail = provenance([], gh_exit=1, stderr="Loading...\nError: no attestations found\n")
        self.assertEqual(status, vr.FAIL)
        self.assertIn("no attestations found", detail)

    def test_no_attestations_fails(self):
        self.assertEqual(provenance([])[0], vr.FAIL)

    def test_unreadable_output_could_not_be_done(self):
        status, _ = vr.check_provenance(0, "no es json", "", REPO_NAME, ".github/workflows/android-release.yml",
                                        TAG, COMMIT, "aa" * 32)
        self.assertEqual(status, vr.COULD_NOT)


class TagTest(unittest.TestCase):
    GOOD = ("tag:      v0.5.0-beta.1\ntipo:     beta\nversión:  0.5.0-beta.1 (la app la toma del tag al compilar)\n"
            f"commit:   {COMMIT} (está en origin/main)\n"
            'firma:    Good "git" signature for juan with ED25519 key SHA256:abc\n')

    def test_signed_tag_passes_with_its_signature(self):
        status, detail = vr.check_tag(0, self.GOOD)
        self.assertEqual(status, vr.OK)
        self.assertIn('Good "git" signature for juan', detail)

    def test_rejected_tag_fails_with_the_reason(self):
        output = "verify-tag: el tag v0.5.0-beta.1 es ligero: no lleva firma. Hay que crearlo con git tag -s\n"
        status, detail = vr.check_tag(1, output + "::error::el tag v0.5.0-beta.1 es ligero\n")
        self.assertEqual(status, vr.FAIL)
        self.assertIn("es ligero: no lleva firma", detail)

    def test_misuse_could_not_be_done(self):
        self.assertEqual(vr.check_tag(2, "Uso: bash scripts/verify-tag.sh <tag>")[0], vr.COULD_NOT)


class Sha256Test(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.apk = Path(self.dir.name) / "raiz-0.5.0-beta.1.apk"
        self.apk.write_bytes(b"PK\x03\x04 un APK de mentira")
        self.digest = hashlib.sha256(self.apk.read_bytes()).hexdigest()
        self.sha = Path(self.dir.name) / "raiz-0.5.0-beta.1.apk.sha256"

    def tearDown(self):
        self.dir.cleanup()

    def check(self, content):
        self.sha.write_text(content, encoding="utf-8")
        return vr.check_sha256(str(self.apk), str(self.sha))

    def test_published_hash_passes(self):
        self.assertEqual(self.check(f"{self.digest}  raiz-0.5.0-beta.1.apk\n")[0], vr.OK)
        self.assertEqual(self.check(f"{self.digest.upper()} *raiz-0.5.0-beta.1.apk\n")[0], vr.OK)

    def test_changed_hash_fails(self):
        other = hashlib.sha256(b"otro").hexdigest()
        status, detail = self.check(f"{other}  raiz-0.5.0-beta.1.apk\n")
        self.assertEqual(status, vr.FAIL)
        self.assertIn(self.digest, detail)

    def test_changed_apk_fails(self):
        self.sha.write_text(f"{self.digest}  raiz-0.5.0-beta.1.apk\n", encoding="utf-8")
        self.apk.write_bytes(b"PK\x03\x04 otro APK")
        self.assertEqual(vr.check_sha256(str(self.apk), str(self.sha))[0], vr.FAIL)

    def test_hash_of_another_file_fails(self):
        status, detail = self.check(f"{self.digest}  raiz-0.4.0.apk\n")
        self.assertEqual(status, vr.FAIL)
        self.assertIn("raiz-0.4.0.apk", detail)

    def test_not_a_sha256sum_line_fails(self):
        self.assertEqual(self.check("hola\n")[0], vr.FAIL)
        self.assertEqual(self.check(f"{self.digest}  a.apk\n{self.digest}  b.apk\n")[0], vr.FAIL)

    def test_missing_file_fails(self):
        status, detail = vr.check_sha256(str(self.apk), str(self.sha))
        self.assertEqual(status, vr.FAIL)
        self.assertIn("no trae raiz-0.5.0-beta.1.apk.sha256", detail)


def mapbox_token(prefix, payload=None):
    claims = payload if payload is not None else json.dumps({"u": "alguien", "a": "c" * 24}).encode()
    middle = base64.urlsafe_b64encode(claims).rstrip(b"=")
    return prefix + b"." + middle + b"." + b"Q" * 22


class MapboxTokensTest(unittest.TestCase):
    def scan(self, files):
        rep = secrets.Report()
        for name, data in files.items():
            rep.scan(name, data)
        return rep

    def test_secret_token_is_found_in_dex_and_utf16(self):
        token = mapbox_token(b"sk")
        rep = self.scan({"classes.dex": b"\x00dexZ" + token + b"\x00",
                         "resources.arsc": token.decode().encode("utf-16-le")})
        self.assertEqual(sorted(name for name, _, _ in rep.mapbox_secret), ["classes.dex", "resources.arsc"])
        self.assertEqual(rep.mapbox_public, {})

    def test_public_token_is_counted_but_allowed(self):
        rep = self.scan({"classes.dex": b"\x00" + mapbox_token(b"pk") + b"\x00"})
        self.assertEqual(rep.mapbox_secret, [])
        self.assertEqual(rep.mapbox_public, {"classes.dex": 1})

    def test_shapes_that_are_not_tokens_are_ignored(self):
        rep = self.scan({"a.txt": mapbox_token(b"sk", b'{"x": 1}'),       # JSON sin usuario
                         "b.txt": mapbox_token(b"sk", b"no es json"),
                         "c.txt": b"desk.eyJhbGciOi.corto"})
        self.assertEqual(rep.mapbox_secret, [])

    def test_command_line_fails_with_a_secret_token_and_passes_with_a_public_one(self):
        with tempfile.TemporaryDirectory() as tmp:
            for prefix, expected in ((b"sk", 1), (b"pk", 0)):
                apk = Path(tmp) / f"{prefix.decode()}.apk"
                report = Path(tmp) / f"{prefix.decode()}.json"
                with zipfile.ZipFile(apk, "w") as z:
                    z.writestr("classes.dex", b"\x00dex" + mapbox_token(prefix) + b"\x00")
                out = io.StringIO()
                with contextlib.redirect_stdout(out):
                    code = secrets.main([str(apk), "--json", str(report)])
                self.assertEqual(code, expected, out.getvalue())
                # Y verify_release.py da el veredicto con lo que deja el buscador.
                status, detail = vr.check_secrets(0, code, report.read_text(encoding="utf-8"))
                self.assertEqual(status, vr.FAIL if expected else vr.OK, detail)

    def test_self_test_passes(self):
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(secrets.self_test(), 0)


def scan_result(keys=0, secret_tokens=0, public_tokens=1, files=1200):
    return json.dumps({"sha256": "aa" * 32, "bytes": 10, "files": files, "shaped": 3, "stellar_secret_keys": keys,
                       "mapbox_secret_tokens": secret_tokens, "mapbox_public_tokens": public_tokens,
                       "ok": not keys and not secret_tokens})


class SecretsTest(unittest.TestCase):
    def test_clean_apk_passes(self):
        status, detail = vr.check_secrets(0, 0, scan_result())
        self.assertEqual(status, vr.OK)
        self.assertIn("1200 archivos", detail)

    def test_secrets_found_fail(self):
        self.assertEqual(vr.check_secrets(0, 1, scan_result(secret_tokens=2))[0], vr.FAIL)
        self.assertEqual(vr.check_secrets(0, 1, scan_result(keys=1))[0], vr.FAIL)
        # Aunque el buscador saliera con 0, unas cifras con secretos no pasan.
        self.assertEqual(vr.check_secrets(0, 0, scan_result(keys=1))[0], vr.FAIL)

    def test_failed_self_test_could_not_be_done(self):
        self.assertEqual(vr.check_secrets(2, 0, scan_result())[0], vr.COULD_NOT)

    def test_scanner_error_or_no_result_could_not_be_done(self):
        self.assertEqual(vr.check_secrets(0, 2, None)[0], vr.COULD_NOT)
        self.assertEqual(vr.check_secrets(0, 0, "otra cosa")[0], vr.COULD_NOT)
        self.assertEqual(vr.check_secrets(0, 0, '{"files": 1}')[0], vr.COULD_NOT)
        self.assertEqual(vr.check_secrets(0, 2, scan_result())[0], vr.COULD_NOT)


def certs(*digests):
    lines = []
    for i, digest in enumerate(digests, 1):
        lines += [f"Signer #{i} certificate DN: CN=RAIZ, O=Protocolo RAIZ",
                  f"Signer #{i} certificate SHA-256 digest: {digest}",
                  f"Signer #{i} certificate SHA-1 digest: {'0' * 40}",
                  f"Signer #{i} certificate MD5 digest: {'0' * 32}"]
    return "\n".join(lines) + "\n"


def printed(digest, *signers):
    """Lo que escribe `apksigner verify --print-certs`, con el rótulo de cada firmante tal como sale."""
    return "".join(f"{signer} certificate DN: CN=RAIZ\n{signer} certificate SHA-256 digest: {d}\n"
                   f"{signer} certificate SHA-1 digest: {'0' * 40}\n"
                   for signer, d in zip(signers, [digest, "cd" * 32, "ef" * 32]))


# Los rótulos que dan de verdad las dos herramientas con el mismo APK: hasta las build-tools 35, y las 37.
ONE_SIGNER = ["Signer #1", "V1 Signer:", "V2 Signer:", "V3.0 Signer:"]
TWO_SIGNERS = [("Signer #1", "Signer #2"), ("V2 Signer #1:", "V2 Signer #2:")]
ROTATED = [("Signer (minSdkVersion=33, maxSdkVersion=2147483647)", "Signer (minSdkVersion=24, maxSdkVersion=32)"),
           ("V3.1 Signer: (minSdkVersion=33, maxSdkVersion=2147483647)",
            "V3.0 Signer: (minSdkVersion=24, maxSdkVersion=32)")]
STAMPED = [("Signer #1", "Source Stamp Signer"), ("V3.0 Signer:", "Source Stamp Signer:")]


def assetlinks(*fingerprints, package="com.raiz.app"):
    return json.dumps([{
        "relation": ["delegate_permission/common.handle_all_urls", "delegate_permission/common.get_login_creds"],
        "target": {"namespace": "android_app", "package_name": package,
                   "sha256_cert_fingerprints": list(fingerprints)},
    }])


DECLARED = f"# Huella de la llave de release\n# (comentario)\n{NEW_FP}\n"
NEW_HEX = NEW_FP.replace(":", "").lower()
URL = "https://raizapp.xyz/.well-known/assetlinks.json"


class FingerprintTest(unittest.TestCase):
    def check(self, certs_text=certs(NEW_HEX), declared=DECLARED, links=assetlinks(OLD_FP, NEW_FP), exit_code=0):
        return vr.check_fingerprint(exit_code, certs_text, declared, links, URL, "com.raiz.app")

    def test_declared_and_authorized_fingerprint_passes(self):
        status, detail = self.check()
        self.assertEqual(status, vr.OK, detail)
        self.assertIn(NEW_FP, detail)

    def test_different_fingerprint_fails(self):
        status, detail = self.check(certs_text=certs("ab" * 32))
        self.assertEqual(status, vr.FAIL)
        self.assertIn("la huella declarada en android/signing-cert.sha256 es", detail)

    def test_fingerprint_not_in_assetlinks_fails(self):
        # El assetlinks.json de hoy: solo la huella de la clave debug con la que se firmó la 0.4.0.
        status, detail = self.check(links=assetlinks(OLD_FP))
        self.assertEqual(status, vr.FAIL)
        self.assertIn("no autoriza", detail)

    def test_fingerprint_authorized_for_another_package_fails(self):
        status, detail = self.check(links=assetlinks(NEW_FP, package="com.otra.app"))
        self.assertEqual(status, vr.FAIL)
        self.assertIn("no tiene ninguna huella para com.raiz.app", detail)

    def test_without_declared_fingerprint_fails(self):
        for declared in ("# solo comentarios\n", None):
            status, detail = self.check(declared=declared)
            self.assertEqual(status, vr.FAIL, declared)
        self.assertIn("no declara ninguna huella", self.check(declared="# nada\n")[1])

    def test_malformed_declared_fingerprint_fails(self):
        for declared in (NEW_FP.lower(), NEW_FP.replace(":", ""), f"{NEW_FP}\n{OLD_FP}\n", f"SHA256: {NEW_FP}"):
            self.assertEqual(self.check(declared=declared)[0], vr.FAIL, declared)

    def test_two_signers_fail(self):
        status, detail = self.check(certs_text=certs(NEW_HEX, "cd" * 32))
        self.assertEqual(status, vr.FAIL)
        self.assertIn("2 firmantes", detail)

    def test_reads_what_every_apksigner_prints(self):
        for label in ONE_SIGNER:
            status, detail = self.check(certs_text=printed(NEW_HEX, label))
            self.assertEqual(status, vr.OK, f"{label}: {detail}")
            self.assertEqual(self.check(certs_text=printed("ab" * 32, label))[0], vr.FAIL, label)
        for labels in TWO_SIGNERS + ROTATED:
            status, detail = self.check(certs_text=printed(NEW_HEX, *labels))
            self.assertEqual(status, vr.FAIL, labels)
            self.assertIn("2 firmantes", detail)

    def test_the_source_stamp_is_not_a_signer(self):
        for labels in STAMPED:
            self.assertEqual(self.check(certs_text=printed(NEW_HEX, *labels))[0], vr.OK, labels)
            self.assertEqual(self.check(certs_text=printed(NEW_HEX, labels[1]))[0], vr.COULD_NOT, labels)

    def test_an_unknown_format_could_not_be_done(self):
        # Si apksigner vuelve a cambiar, esto no puede dar por bueno lo que no sabe leer.
        self.assertEqual(self.check(certs_text=f"Firmante: certificate SHA-256 digest: {NEW_HEX}\n")[0], vr.COULD_NOT)

    def test_signer_prints_the_only_fingerprint(self):
        # Lo usa android-release.yml para comparar la firma del APK con la llave del entorno.
        self.assertEqual(vr.only_signer(printed(NEW_HEX, "V2 Signer:")), (NEW_HEX, None))
        self.assertEqual(vr.only_signer(printed(NEW_HEX.upper(), "Signer #1")), (NEW_HEX, None))
        for text in ("", printed(NEW_HEX, "V2 Signer #1:", "V2 Signer #2:"), printed(NEW_HEX, "Source Stamp Signer:")):
            self.assertIsNone(vr.only_signer(text)[0], text)
        with tempfile.TemporaryDirectory() as folder:
            for text, code, out in ((printed(NEW_HEX, "V2 Signer:"), 0, NEW_HEX), ("DOES NOT VERIFY\n", 1, "")):
                file = Path(folder, "certificados.txt")
                file.write_text(text, encoding="utf-8")
                stdout, stderr = io.StringIO(), io.StringIO()
                with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
                    self.assertEqual(vr.main(["signer", str(file)]), code)
                self.assertEqual(stdout.getvalue().strip(), out)

    def test_bad_signature_fails(self):
        self.assertEqual(self.check(certs_text="DOES NOT VERIFY\nERROR: ...", exit_code=1)[0], vr.FAIL)

    def test_no_certificate_or_no_assetlinks_could_not_be_done(self):
        self.assertEqual(self.check(certs_text="")[0], vr.COULD_NOT)
        self.assertEqual(self.check(links=None)[0], vr.COULD_NOT)

    def test_broken_assetlinks_fails(self):
        self.assertEqual(self.check(links="<html>")[0], vr.FAIL)
        self.assertEqual(self.check(links='{"target": {}}')[0], vr.FAIL)
        broken = json.dumps([{"relation": "x", "target": {"namespace": "android_app", "package_name": "com.raiz.app",
                                                          "sha256_cert_fingerprints": NEW_FP}}])
        self.assertEqual(self.check(links=broken)[0], vr.FAIL)

    def test_declared_prints_the_fingerprint(self):
        self.assertEqual(vr.read_declared(DECLARED), (NEW_FP, None))

    def test_repo_file_declares_nothing_or_one_good_fingerprint(self):
        # Mientras la llave no exista, solo comentarios; después, una huella bien escrita. Un pull request
        # que la anote mal falla aquí, antes de llegar a un Release.
        text = (REPO / "android" / "signing-cert.sha256").read_text(encoding="utf-8")
        declared, error = vr.read_declared(text)
        if declared is None:
            self.assertIn("no declara ninguna huella", error)
        else:
            self.assertRegex(declared, r"^([0-9A-F]{2}:){31}[0-9A-F]{2}$")


class ReceiptKeysTest(unittest.TestCase):
    """Las claves con que el relayer firma los recibos: las de la app y las del entorno release."""

    ONE = "GDVH7VG3BRN7VS4B7EILLXF5R4J3LRMCW2ALQHG3H5J47SE6TTLND2BI"
    OTHER = "GCDHWMQ7GKW3T2BPULKHOP3VZB26T4P7FKH4G4NKS7RXCATN76VY7TRC"

    def test_one_per_line_in_any_order_and_with_any_line_ending(self):
        both = ([self.OTHER, self.ONE], None)
        for text in (f"{self.ONE}\n{self.OTHER}\n", f"{self.OTHER}\r\n{self.ONE}", f"\n  {self.ONE}\n\n{self.OTHER}  \n"):
            self.assertEqual(vr.read_receipt_keys(text), both, repr(text))

    def test_no_keys_repeated_keys_or_something_else_fails(self):
        self.assertIn("no existe", vr.read_receipt_keys(None)[1])
        for text in ("", "\n \n"):
            self.assertIn("no hay ninguna", vr.read_receipt_keys(text)[1])
        self.assertIn("repetida", vr.read_receipt_keys(f"{self.ONE}\n{self.ONE}\n")[1])
        for wrong in ("GABC", self.ONE.lower(), f"{self.ONE}A", f"{self.ONE} {self.OTHER}", f"# {self.ONE}", "C" + self.ONE[1:]):
            keys, error = vr.read_receipt_keys(f"{self.ONE}\n{wrong}\n")
            self.assertIsNone(keys, wrong)
            self.assertIn("línea 2", error)

    def test_a_secret_key_by_mistake_is_not_printed(self):
        # Quien pega la privada en la variable no la tiene que ver después en el registro del workflow.
        secret = "S" + self.ONE[1:]
        self.assertNotIn(secret, vr.read_receipt_keys(f"{secret}\n")[1])

    def test_the_file_of_the_app_has_good_keys(self):
        text = (REPO / "android/app/src/main/assets/pocket-receipt-keys.txt").read_text(encoding="utf-8")
        keys, error = vr.read_receipt_keys(text)
        self.assertIsNone(error)
        self.assertTrue(keys)


def git(repo, *args):
    return subprocess.run(["git", "-C", str(repo), "-c", "user.name=t", "-c", "user.email=t@t", *args],
                          capture_output=True, text=True, check=True).stdout


class LockfilesTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.repo = Path(self.dir.name)
        git(self.repo, "init", "-q")
        git(self.repo, "config", "core.autocrlf", "false")
        (self.repo / "android" / "app").mkdir(parents=True)
        self.lock = self.repo / "android" / "app" / "gradle.lockfile"
        self.lock.write_text("com.soneso.stellar:stellar-sdk:1.6.0=releaseRuntimeClasspath\n", encoding="utf-8")
        (self.repo / "android" / "settings-gradle.lockfile").write_text("empty=\n", encoding="utf-8")
        git(self.repo, "add", ".")
        git(self.repo, "commit", "-q", "-m", "lockfiles")

    def tearDown(self):
        self.dir.cleanup()

    def check(self, gradle_exit=0):
        return vr.check_lockfiles(str(self.repo), gradle_exit, COMMIT)

    def test_unchanged_lockfiles_pass(self):
        (self.repo / "android" / "app" / "build").mkdir()
        (self.repo / "android" / "app" / "build" / "otra-cosa.txt").write_text("x", encoding="utf-8")
        status, detail = self.check()
        self.assertEqual(status, vr.OK, detail)
        self.assertIn("los 2 lockfiles", detail)

    def test_changed_lockfile_fails(self):
        self.lock.write_text("com.soneso.stellar:stellar-sdk:1.7.0=releaseRuntimeClasspath\n", encoding="utf-8")
        status, detail = self.check()
        self.assertEqual(status, vr.FAIL)
        self.assertIn("android/app/gradle.lockfile", detail)

    def test_new_lockfile_fails(self):
        (self.repo / "android" / "buildSrc").mkdir()
        (self.repo / "android" / "buildSrc" / "gradle.lockfile").write_text("x=y\n", encoding="utf-8")
        status, detail = self.check()
        self.assertEqual(status, vr.FAIL)
        self.assertIn("?? android/buildSrc/gradle.lockfile", detail)

    def test_deleted_lockfile_fails(self):
        self.lock.unlink()
        self.assertEqual(self.check()[0], vr.FAIL)

    def test_commit_without_lockfiles_fails(self):
        git(self.repo, "rm", "-q", "-r", "android")
        git(self.repo, "commit", "-q", "-m", "sin lockfiles")
        status, detail = self.check()
        self.assertEqual(status, vr.FAIL)
        self.assertIn("no tiene ningún lockfile", detail)

    def test_gradle_failure_could_not_be_done(self):
        self.assertEqual(self.check(gradle_exit=1)[0], vr.COULD_NOT)

    def test_not_a_repository_could_not_be_done(self):
        with tempfile.TemporaryDirectory() as empty:
            self.assertEqual(vr.check_lockfiles(empty, 0, COMMIT)[0], vr.COULD_NOT)


TOML = """[versions]
stellarSdk = "1.6.0"

[libraries]
stellar-sdk = { module = "com.soneso.stellar:stellar-sdk", version.ref = "stellarSdk" }
"""


def sbom(*components, fmt="CycloneDX"):
    return json.dumps({"bomFormat": fmt, "specVersion": "1.6", "components": list(components)})


def component(group, name, version):
    return {"type": "library", "group": group, "name": name, "version": version,
            "purl": f"pkg:maven/{group}/{name}@{version}?type=jar"}


class SbomTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.path = Path(self.dir.name) / "raiz-0.5.0-beta.1.cdx.json"

    def tearDown(self):
        self.dir.cleanup()

    def check(self, content, toml=TOML):
        self.path.write_text(content, encoding="utf-8")
        return vr.check_sbom(str(self.path), toml)

    def test_sbom_with_the_sdk_version_passes(self):
        status, detail = self.check(sbom(component("com.soneso.stellar", "stellar-sdk-android", "1.6.0"),
                                         component("com.soneso.stellar", "stellar-sdk", "1.6.0"),
                                         component("io.ktor", "ktor-client-core", "3.1.0")))
        self.assertEqual(status, vr.OK, detail)
        self.assertIn("com.soneso.stellar:stellar-sdk 1.6.0", detail)

    def test_nested_component_counts(self):
        outer = component("com.raiz", "app", "0.5.0")
        outer["components"] = [component("com.soneso.stellar", "stellar-sdk", "1.6.0")]
        self.assertEqual(self.check(sbom(outer))[0], vr.OK)

    def test_sbom_without_the_sdk_fails(self):
        # El módulo Android del SDK no basta: el que pide libs.versions.toml es stellar-sdk.
        status, detail = self.check(sbom(component("com.soneso.stellar", "stellar-sdk-android", "1.6.0")))
        self.assertEqual(status, vr.FAIL)
        self.assertIn("no lista com.soneso.stellar:stellar-sdk", detail)

    def test_sbom_with_another_version_fails(self):
        status, detail = self.check(sbom(component("com.soneso.stellar", "stellar-sdk", "1.5.2")))
        self.assertEqual(status, vr.FAIL)
        self.assertIn("lista com.soneso.stellar:stellar-sdk 1.5.2 y libs.versions.toml pide 1.6.0", detail)

    def test_not_cyclonedx_or_missing_fails(self):
        self.assertEqual(self.check(sbom(fmt="SPDX"))[0], vr.FAIL)
        self.assertEqual(self.check("no es json")[0], vr.FAIL)
        self.path.unlink()
        self.assertEqual(vr.check_sbom(str(self.path), TOML)[0], vr.FAIL)

    def test_unreadable_toml_could_not_be_done(self):
        good = sbom(component("com.soneso.stellar", "stellar-sdk", "1.6.0"))
        self.assertEqual(self.check(good, toml="[libraries]\n")[0], vr.COULD_NOT)
        self.assertEqual(self.check(good, toml="esto = = no")[0], vr.COULD_NOT)

    def test_literal_version_in_the_catalog(self):
        toml = '[libraries]\nstellar-sdk = { module = "com.soneso.stellar:stellar-sdk", version = "1.6.0" }\n'
        self.assertEqual(vr.stellar_requirement(toml), ("com.soneso.stellar:stellar-sdk", "1.6.0"))

    def test_repo_catalog_names_the_sdk(self):
        toml = (REPO / "android" / "gradle" / "libs.versions.toml").read_text(encoding="utf-8")
        module, version = vr.stellar_requirement(toml)
        self.assertEqual(module, "com.soneso.stellar:stellar-sdk")
        self.assertRegex(version, r"^\d+\.\d+\.\d+$")


UI_WELCOME = ('<?xml version="1.0" encoding="UTF-8"?><hierarchy rotation="0">'
              '<node index="0" text="" resource-id="" class="android.widget.FrameLayout" package="com.raiz.app">'
              '<node index="0" text="" resource-id="raiz-welcome" class="android.view.View" package="com.raiz.app" '
              'content-desc="" bounds="[0,0][1080,2400]" /></node></hierarchy>')
UI_LAUNCHER = UI_WELCOME.replace("com.raiz.app", "com.google.android.apps.nexuslauncher").replace("raiz-welcome", "")
FATAL = ("12-16 10:00:01.000  1234  1234 E AndroidRuntime: FATAL EXCEPTION: main\n"
         "12-16 10:00:01.000  1234  1234 E AndroidRuntime: Process: com.raiz.app, PID: 1234\n"
         "12-16 10:00:01.000  1234  1234 E AndroidRuntime: java.lang.IllegalStateException: boom\n")


class SmokeTest(unittest.TestCase):
    def check(self, install_exit=0, install_log="Performing Streamed Install\nSuccess\n", ui=UI_WELCOME, crash="",
              log="", pid="4321\n"):
        return vr.check_smoke(install_exit, install_log, ui, crash, log, pid, "com.raiz.app", "raiz-welcome", 7, 10)

    def test_app_that_reaches_welcome_and_stays_alive_passes(self):
        status, detail = self.check()
        self.assertEqual(status, vr.OK, detail)
        self.assertIn("a los 7 s", detail)

    def test_app_that_crashes_on_open_fails(self):
        status, detail = self.check(crash=FATAL, ui=UI_LAUNCHER, pid="")
        self.assertEqual(status, vr.FAIL)
        self.assertIn("Process: com.raiz.app, PID: 1234", detail)

    def test_crash_after_welcome_fails(self):
        self.assertEqual(self.check(log=FATAL)[0], vr.FAIL)

    def test_native_crash_and_anr_fail(self):
        native = "F DEBUG   : pid: 1234, tid: 1234, name: com.raiz.app  >>> com.raiz.app <<<\n"
        anr = "E ActivityManager: ANR in com.raiz.app (com.raiz.app/.MainActivity)\n"
        self.assertEqual(self.check(crash=native)[0], vr.FAIL)
        self.assertEqual(self.check(log=anr)[0], vr.FAIL)

    def test_crash_of_another_app_does_not_count(self):
        other = FATAL.replace("com.raiz.app", "com.android.systemui")
        self.assertEqual(self.check(crash=other)[0], vr.OK)

    def test_never_reaching_welcome_fails(self):
        status, detail = self.check(ui=UI_LAUNCHER)
        self.assertEqual(status, vr.FAIL)
        self.assertIn("no llegó a la pantalla de bienvenida", detail)

    def test_marker_of_another_package_fails(self):
        self.assertEqual(self.check(ui=UI_WELCOME.replace('package="com.raiz.app"', 'package="com.otra"'))[0], vr.FAIL)

    def test_dead_process_fails(self):
        self.assertEqual(self.check(pid="")[0], vr.FAIL)

    def test_failed_install_fails(self):
        status, detail = self.check(install_exit=1, install_log="Failure [INSTALL_FAILED_NO_MATCHING_ABIS]\n")
        self.assertEqual(status, vr.FAIL)
        self.assertIn("INSTALL_FAILED_NO_MATCHING_ABIS", detail)

    def test_no_ui_dump_could_not_be_done(self):
        self.assertEqual(self.check(ui="")[0], vr.COULD_NOT)


class SummaryTest(unittest.TestCase):
    def results(self, ids, status=vr.OK):
        return {i: {"id": i, "status": status, "detail": f"detalle {i}"} for i in ids}

    def rows(self, markdown):
        return [line for line in markdown.splitlines() if line.startswith("| ") and line[2].isdigit()]

    def test_release_with_all_eight_passes(self):
        markdown, code = vr.build_summary(self.results(range(1, 9)), "release", TAG)
        self.assertEqual(code, 0)
        rows = self.rows(markdown)
        self.assertEqual(len(rows), 8)
        self.assertTrue(all("✅ pasa" in row for row in rows))

    def test_a_check_that_could_not_be_done_fails_the_run(self):
        results = self.results(range(1, 9))
        del results[8]
        markdown, code = vr.build_summary(results, "release", TAG)
        self.assertEqual(code, 1)
        self.assertIn("| 8 | Humo en emulador | ⚠️ no se pudo hacer |", markdown)
        self.assertIn("no es una comprobación pasada", markdown)

    def test_a_failed_check_fails_the_run(self):
        results = self.results(range(1, 9))
        results[5] = {"id": 5, "status": vr.FAIL, "detail": "otra huella"}
        self.assertEqual(vr.build_summary(results, "release", TAG)[1], 1)

    def test_legacy_only_needs_the_secret_scan_and_says_why_not_the_rest(self):
        markdown, code = vr.build_summary(self.results([4]), "legacy", "v0.4.0")
        self.assertEqual(code, 0)
        rows = self.rows(markdown)
        self.assertEqual(sum("➖ no aplica" in row for row in rows), 7)
        for cid, why in vr.NOT_APPLICABLE_WHY["legacy"].items():
            self.assertIn(why, rows[cid - 1])

    def test_legacy_without_the_scan_fails(self):
        self.assertEqual(vr.build_summary({}, "legacy", "v0.4.0")[1], 1)

    def test_pull_request_needs_4_6_7_8(self):
        self.assertEqual(vr.build_summary(self.results([4, 6, 7, 8]), "pr", "")[1], 0)
        self.assertEqual(vr.build_summary(self.results([4, 6, 7]), "pr", "")[1], 1)

    def test_not_applicable_where_it_applies_could_not_be_done(self):
        results = self.results([4, 6, 7, 8])
        results[8] = {"id": 8, "status": vr.NOT_APPLICABLE, "detail": "sin emulador"}
        markdown, code = vr.build_summary(results, "pr", "")
        self.assertEqual(code, 1)
        self.assertIn("aquí sí toca, y no se hizo", markdown)

    def test_release_without_apk_has_nothing_to_check(self):
        markdown, code = vr.build_summary({}, "sin-apk", "v0.5.0-alpha.1")
        self.assertEqual(code, 0)
        self.assertIn("no trae ningún APK", markdown)

    def test_unknown_mode_needs_all_eight(self):
        markdown, code = vr.build_summary({}, "", "")
        self.assertEqual(code, 1)
        self.assertEqual(sum("⚠️ no se pudo hacer" in row for row in self.rows(markdown)), 8)

    def test_failed_verifier_tests_fail_the_run(self):
        markdown, code = vr.build_summary(self.results(range(1, 9)), "release", TAG, tests="failure")
        self.assertEqual(code, 1)
        self.assertIn("Los tests de los verificadores", markdown)

    def test_pipes_in_details_do_not_break_the_table(self):
        results = self.results(range(1, 9))
        results[1]["detail"] = "a | b"
        markdown, _ = vr.build_summary(results, "release", TAG)
        self.assertIn("a \\| b", markdown)


class CommandLineTest(unittest.TestCase):
    def run_main(self, *args):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(io.StringIO()):
            code = vr.main(list(args))
        return code, out.getvalue()

    def test_results_go_to_the_folder_and_into_the_summary(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            apk = tmp / "raiz-0.5.0-beta.1.apk"
            apk.write_bytes(b"apk")
            sha = tmp / "raiz-0.5.0-beta.1.apk.sha256"
            sha.write_text(f"{hashlib.sha256(b'apk').hexdigest()}  {apk.name}\n", encoding="utf-8")
            results = tmp / "resultados"
            code, out = self.run_main("sha256", "--apk", str(apk), "--sha256-file", str(sha), "--out", str(results))
            self.assertEqual(code, 0, out)
            self.assertTrue(out.startswith("3. SHA-256: PASA"))
            self.assertEqual(json.loads((results / "3.json").read_text(encoding="utf-8"))["status"], vr.OK)

            summary = tmp / "resumen.md"
            code, _ = self.run_main("summary", "--dir", str(results), "--mode", "release", "--tag", TAG,
                                    "--summary", str(summary))
            self.assertEqual(code, 1)  # faltan las otras siete
            self.assertIn("| 3 | SHA-256 | ✅ pasa |", summary.read_text(encoding="utf-8"))

    def test_missing_apk_could_not_be_done(self):
        with tempfile.TemporaryDirectory() as tmp:
            code, out = self.run_main("provenance", "--gh-exit", "0", "--gh-json", os.path.join(tmp, "a.json"),
                                      "--repo", REPO_NAME, "--tag", TAG, "--commit", COMMIT,
                                      "--apk", os.path.join(tmp, "no-existe.apk"))
            self.assertEqual(code, 2, out)
            self.assertIn("NO SE PUDO HACER", out)

    def test_declared_prints_the_fingerprint_or_exits_1(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "signing-cert.sha256"
            path.write_text("# todavía nada\n", encoding="utf-8")
            self.assertEqual(self.run_main("declared", str(path))[0], 1)
            path.write_text(DECLARED, encoding="utf-8")
            self.assertEqual(self.run_main("declared", str(path)), (0, f"{NEW_FP}\n"))
            self.assertEqual(self.run_main("declared", str(Path(tmp) / "no-existe"))[0], 1)

    def test_receipt_keys_are_printed_in_order_from_a_file_or_from_the_input(self):
        one, other = ReceiptKeysTest.ONE, ReceiptKeysTest.OTHER
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "pocket-receipt-keys.txt"
            path.write_text(f"{one}\n{other}\n", encoding="utf-8")
            self.assertEqual(self.run_main("receipt-keys", str(path)), (0, f"{other}\n{one}\n"))
            self.assertEqual(self.run_main("receipt-keys", str(Path(tmp) / "no-existe"))[0], 1)
        for given, expected in ((f"{other}\r\n{one}", (0, f"{other}\n{one}\n")), ("", (1, ""))):
            with mock.patch("sys.stdin", io.StringIO(given)):
                self.assertEqual(self.run_main("receipt-keys", "-"), expected)

    def test_mode_rejects_what_is_not_a_tag(self):
        self.assertEqual(self.run_main("mode", "v0.4.0"), (0, "legacy\n"))
        self.assertEqual(self.run_main("mode", "$(id)")[0], 2)


if __name__ == "__main__":
    unittest.main()
