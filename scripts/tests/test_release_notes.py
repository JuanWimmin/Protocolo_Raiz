"""Tests de scripts/release_notes.py: las notas del Release de la app (plan del SOW 2, 10.4).

Solo biblioteca estándar:

    python3 -I -m unittest discover -s scripts/tests -v
"""
import contextlib
import hashlib
import io
import re
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]
REPO = SCRIPTS.parent
sys.path.insert(0, str(SCRIPTS))

import release_notes as rn  # noqa: E402

REPO_NAME = "JuanWimmin/Protocolo_Raiz"
TAG = "v0.5.0-rc.1"
COMMIT = "0123456789abcdef0123456789abcdef01234567"
BLOB = f"https://github.com/{REPO_NAME}/blob/{COMMIT}"
FINGERPRINT = "ab" * 32


class ReleaseNotesTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.files = Path(self._tmp.name) / "adjuntos"
        self.files.mkdir()
        for name in rn.FILES:
            (self.files / name.format(v="0.5.0-rc.1")).write_bytes(name.encode())

    def compose(self, tag=TAG, commit=COMMIT, root=REPO, files=None):
        return rn.compose(tag, commit, REPO_NAME, files or self.files, FINGERPRINT, {"Java": "17.0.17"}, root)

    def every_version(self):
        """Las notas del Release de cada versión que tiene las suyas en docs/, por versión."""
        notes = {}
        for path in (REPO / "docs").glob("notas-*.md"):
            version = path.stem.removeprefix("notas-")
            files = Path(self._tmp.name) / version
            files.mkdir()
            for name in rn.FILES:
                (files / name.format(v=version)).write_bytes(name.encode())
            notes[version] = self.compose(tag=f"v{version}", files=files)
        self.assertIn("0.6.0", list(notes))
        return notes

    def test_el_rotulo_va_lo_primero_y_dice_las_cuatro_cosas_en_los_dos_idiomas(self):
        first, _, rest = self.compose().partition("\n\n")
        for text in ("no lista para producción", "no apta para pagos con valor real", "sin auditoría de seguridad", "solo testnet"):
            self.assertIn(text, first.lower())
        for text in ("not production-ready", "not suitable for payments with real value", "no security audit", "testnet only"):
            self.assertIn(text, first.lower())
        self.assertTrue(rest.strip())

    def test_lleva_la_instalacion_la_prueba_y_los_limites_de_la_version_en_los_dos_idiomas(self):
        titles = ("## Cómo se instala", "## Prueba rápida", "## Límites conocidos", "### How to install it", "### Quick test", "### Known limits")
        for version, notes in self.every_version().items():
            for title in titles:
                self.assertIn(f"\n{title}\n", notes, version)
            self.assertNotIn(f"Notas de RAÍZ {version}", notes)  # el título del archivo, que el Release ya dice

    def test_cada_adjunto_sale_con_su_sha256(self):
        notes = self.compose()
        for name in rn.FILES:
            digest = hashlib.sha256(name.encode()).hexdigest()
            self.assertRegex(notes, rf"\| `{re.escape(name.format(v='0.5.0-rc.1'))}` \| [^|]+ \| `{digest}` \|")

    def test_el_contrato_de_los_pagos_sin_senal_va_entre_los_adjuntos(self):
        # Con él, quien recibe el APK comprueba con qué contrato habla (docs/release.md).
        self.assertRegex(self.compose(), r"\| `deployments\.pocket\.json` \| [^|]*`pocket`[^|]* \|")

    def test_un_adjunto_que_falta_o_que_sobra_para_el_release(self):
        (self.files / "sorpresa.txt").write_text("x")
        with self.assertRaisesRegex(rn.NotesError, "sin describir.*sorpresa.txt"):
            self.compose()
        (self.files / "sorpresa.txt").unlink()
        (self.files / "manifest.json").unlink()
        with self.assertRaisesRegex(rn.NotesError, "faltan adjuntos: manifest.json"):
            self.compose()

    def test_ningun_enlace_queda_relativo_y_los_del_repositorio_van_al_commit(self):
        for notes in self.every_version().values():
            targets = re.findall(r"\]\(([^()\s]+)\)", notes)
            self.assertEqual([], [t for t in targets if not t.startswith("https://")])
            self.assertIn(f"]({BLOB}/docs/limits.md)", notes)

    def test_los_archivos_del_repositorio_que_enlaza_existen(self):
        for notes in self.every_version().values():
            for path in re.findall(rf"\]\({re.escape(BLOB)}/([^)#]+)", notes):
                self.assertTrue((REPO / path).is_file(), path)

    def test_enlaces_relativos(self):
        def link(text):
            return rn.absolute_links(text, "docs/notas-9.9.9.md", "B")

        self.assertEqual("[a](B/docs/limits.md#uno)", link("[a](limits.md#uno)"))
        self.assertEqual("[a](B/README.md)", link("[a](../README.md)"))
        self.assertEqual("[a](B/docs/notas-9.9.9.md#abajo)", link("[a](#abajo)"))
        self.assertEqual("[a](https://x.org/y)", link("[a](https://x.org/y)"))
        with self.assertRaisesRegex(rn.NotesError, "sale del repositorio"):
            link("[a](../../otro.md)")

    def test_la_beta_la_candidata_y_la_final_comparten_notas(self):
        self.assertEqual({"docs/notas-0.5.0.md"}, {rn.notes_path(t) for t in ("v0.5.0-beta.1", "v0.5.0-rc.2", "v0.5.0")})

    def test_un_alpha_u_otro_tag_no_lleva_estas_notas(self):
        for tag in ("v0.5.0-alpha.1", "0.5.0", "v0.5", "v0.5.0-rc", "v0.5.0\n"):
            with self.assertRaises(rn.NotesError):
                self.compose(tag=tag)

    def test_sin_archivo_de_notas_no_hay_release(self):
        with tempfile.TemporaryDirectory() as empty, self.assertRaisesRegex(rn.NotesError, "falta docs/notas-0.5.0.md"):
            self.compose(root=Path(empty))

    def test_dice_con_que_se_compilo_con_las_versiones_del_repositorio(self):
        notes = self.compose()
        self.assertIn("| Java | 17.0.17 |", notes)
        for name, value in rn.pinned_versions(REPO).items():
            self.assertRegex(value, r"\d")
            self.assertIn(f"| {name} | {value} |", notes)

    def test_la_huella_sale_como_la_da_keytool(self):
        self.assertIn(f"`{':'.join(['AB'] * 32)}`", self.compose())
        with self.assertRaises(rn.NotesError):
            rn.fingerprint("ab")

    def test_la_linea_de_ordenes_escribe_el_archivo_o_dice_por_que_no(self):
        out = Path(self._tmp.name) / "notas.md"
        argv = ["--tag", TAG, "--commit", COMMIT, "--repo", REPO_NAME, "--files", str(self.files),
                "--signing-sha256", FINGERPRINT, "--build", "Java=17", "--out", str(out)]
        self.assertEqual(0, rn.main(argv))
        self.assertTrue(out.read_bytes().startswith(b"> **No lista para producci"))
        self.assertNotIn(b"\r", out.read_bytes())
        errors = io.StringIO()
        with contextlib.redirect_stderr(errors):
            self.assertEqual(1, rn.main([*argv[:3], "abc", *argv[4:]]))
        self.assertIn("SHA completo", errors.getvalue())


if __name__ == "__main__":
    unittest.main()
