"""Tests de scripts/sync_risks.py: los riesgos del pago sin señal se dicen igual en la app, en el README y en los límites."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))

import sync_risks as sr  # noqa: E402

RISKS = """<resources>
    <!-- Un comentario -->
    <string name="risks_title">El título de la pantalla</string>
    <string name="risk_one_title">Uno</string>
    <string name="risk_one_text">Can\\'t be «undone», \\"ever\\".</string>
    <string name="risks_paying">Si pagas</string>
    <string name="risk_two_title">¿Dos?</string>
    <string name="risk_two_text">Texto de dos.</string>
    <string name="risks_back">Volver</string>
</resources>"""
COPY = "- **Uno.** Can't be «undone», \"ever\".\n\n**Si pagas**\n\n- **¿Dos?** Texto de dos."


class SyncRisksTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.root = Path(self._tmp.name)
        for path in sr.STRINGS.values():
            self.write(path, RISKS)
        for path in {path for path, _ in sr.COPIES}:
            marks = [f"{sr.BEGIN.format(language)}\nlo de antes\n{sr.END}\n" for file, language in sr.COPIES if file == path]
            self.write(path, "Arriba.\n\n" + "\nEn medio.\n\n".join(marks) + "\nAbajo.\n")

    def write(self, path: str, text: str) -> None:
        (self.root / path).parent.mkdir(parents=True, exist_ok=True)
        (self.root / path).write_text(text, encoding="utf-8")

    def read(self, path: str) -> str:
        return (self.root / path).read_text(encoding="utf-8")

    def change(self, path: str, old: str, new: str) -> None:
        self.assertIn(old, self.read(path))
        self.write(path, self.read(path).replace(old, new))

    def run_it(self, *args: str) -> tuple[int, str]:
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            return sr.main(list(args), self.root), out.getvalue()

    def test_escribe_los_textos_de_la_app_y_no_toca_lo_demas(self):
        self.assertEqual(0, self.run_it()[0])
        block = f"{sr.BEGIN}\n\n{COPY}\n\n{sr.END}\n"
        self.assertEqual(f"Arriba.\n\n{block.format('es')}\nEn medio.\n\n{block.format('en')}\nAbajo.\n", self.read("README.md"))
        self.assertEqual(f"Arriba.\n\n{block.format('es')}\nAbajo.\n", self.read("docs/limits.md"))
        self.assertEqual(f"Arriba.\n\n{block.format('en')}\nAbajo.\n", self.read("docs/limits.en.md"))
        self.assertEqual(0, self.run_it("--check")[0])

    def test_una_copia_cambiada_falla_y_dice_cual(self):
        self.run_it()
        for path, language in sr.COPIES[1:]:
            with self.subTest(path):
                before = self.read(path)
                head, mark, tail = before.partition(sr.BEGIN.format(language))
                self.write(path, head + mark + tail.replace("undone", "done", 1))
                code, said = self.run_it("--check")
                self.assertEqual((1, True), (code, f"la app: {path} ({language}). " in said), said)
                self.assertNotEqual(before, self.read(path), "comprobar no arregla nada")
                self.write(path, before)

    def test_cambiar_la_app_pide_copiarlo_otra_vez(self):
        self.run_it()
        self.change(sr.STRINGS["en"], "Texto de dos", "Another text")
        code, said = self.run_it("--check")
        self.assertEqual((1, True), (code, "README.md (en), docs/limits.en.md (en)." in said), said)
        self.assertEqual(0, self.run_it()[0])
        self.assertEqual(0, self.run_it("--check")[0])
        self.assertIn("Another text", self.read("README.md"))
        self.assertNotIn("Another text", self.read("docs/limits.md"))

    def test_lo_que_no_se_puede_copiar_tal_cual_falla_sin_escribir_nada(self):
        before = self.read("README.md")
        path = sr.STRINGS["es"]
        for old, new in (
            ("Texto de dos", "Texto *de* dos"), ("Texto de dos", "Texto &lt;b&gt; de dos"), ("Texto de dos", "Texto\\nde dos"),
            # Con una etiqueta, la copia se quedaría a medias. Y las comillas sin barra, la app no las enseña.
            ("Texto de dos", "Texto«<b>de</b>» dos"), ("Texto de dos", 'Texto "de" dos'), ("Texto de dos.", '"Texto de dos."'),
            ("Texto de dos", "Texto  de dos"), ("Texto de dos.", ""), ("risk_two_text", "risk_three_text"), ("risk_two_title", "risk_two_name"),
            ("risks_paying", "risks_new_group"), ('<string name="risks_back">Volver</string>', '<string name="risk_last_title">Sin texto</string>'),
            ("</resources>", ""),
        ):
            with self.subTest(new):
                self.change(path, old, new)
                self.assertEqual(2, self.run_it()[0])
                self.assertEqual(before, self.read("README.md"))
                self.write(path, RISKS)

    def test_sin_sus_marcas_un_documento_falla_y_no_se_escribe_ninguno(self):
        begin = sr.BEGIN.format("es")
        for path, old, new in (
            ("docs/limits.md", begin, ""), ("docs/limits.md", begin, begin + begin), ("docs/limits.md", sr.END, ""),
            # Sin la primera, el hueco del español acabaría en la del inglés, y se llevaría lo de en medio.
            ("README.md", f"lo de antes\n{sr.END}\n\nEn medio", "lo de antes\n\nEn medio"),
        ):
            with self.subTest(path=path, new=new):
                before = self.read(path)
                self.change(path, old, new)
                broken = {file: self.read(file) for file, _ in sr.COPIES}
                code, said = self.run_it()
                self.assertEqual((2, True), (code, said.startswith(f"ERROR: {path}: ")), said)
                self.assertEqual(broken, {file: self.read(file) for file, _ in sr.COPIES})
                self.write(path, before)

    def test_otra_orden_enseña_como_se_usa(self):
        self.assertEqual(2, self.run_it("--chek")[0])


if __name__ == "__main__":
    unittest.main()
