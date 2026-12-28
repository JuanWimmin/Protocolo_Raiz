"""Tests de scripts/list_offline_tests.py: la lista de los tests del pago sin señal que sale en la página del CI."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from xml.sax.saxutils import quoteattr

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))

import list_offline_tests as lot  # noqa: E402

SOURCES = SCRIPTS.parent / "android/app/src/test/java/com/raiz/app"


def classes() -> list[str]:
    """Las clases de test de la app, como las nombra Gradle pero sin el paquete común."""
    return [".".join(f.relative_to(SOURCES).with_suffix("").parts) for f in SOURCES.rglob("*Test.kt")]


class ListOfflineTestsTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.results = Path(self._tmp.name)
        for name in classes():
            self.ran(name, "pasa")

    def ran(self, name: str, *cases: str, inside: str = "") -> None:
        """Una clase, con sus tests, como la deja Gradle. [inside] va dentro del último."""
        body = "</testcase>".join(f"<testcase name={quoteattr(case)}>" for case in cases) + inside + "</testcase>"
        (self.results / f"TEST-com.raiz.app.{name}.xml").write_text(f'<?xml version="1.0" encoding="UTF-8"?><testsuite>{body}</testsuite>', encoding="utf-8")

    def run_it(self) -> tuple[int, str, str]:
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = lot.main([str(self.results)])
        return code, out.getvalue(), err.getvalue()

    def test_una_clase_nueva_del_pago_sin_senal_no_se_queda_fuera_en_silencio(self):
        self.ran("data.pocket.NuevaTest", "algo")
        code, out, err = self.run_it()
        self.assertEqual((1, "", "sin grupo en GROUPS: data.pocket.NuevaTest\n"), (code, out, err))

    def test_lo_que_no_es_del_pago_sin_senal_no_sale(self):
        self.ran("ui.welcome.OtraTest", "algo que no es de aquí")
        code, out, _ = self.run_it()
        self.assertEqual(0, code)
        self.assertNotIn("algo que no es de aquí", out)

    def test_nombra_cada_test_en_su_grupo_y_dice_cuantos_hay(self):
        self.ran("data.pocket.PocketJourneyTest", "abrir y pagar", "con <passkey> y *aporte*")
        code, out, err = self.run_it()
        self.assertEqual((0, ""), (code, err))
        journey = out.split("<details>")[1]
        self.assertIn("El recorrido entero", journey)
        self.assertIn("2 tests", journey)
        self.assertIn("- abrir y pagar\n", journey)
        self.assertIn("- con &lt;passkey&gt; y \\*aporte\\*\n", journey)
        total = sum(lot.group_of(name) is not None for name in classes()) + 1
        self.assertTrue(out.startswith(f"### Tests del pago sin señal en la app: {total}, todos en verde\n"), out[:120])

    def test_un_test_con_varios_casos_sale_una_vez_con_su_cuenta(self):
        self.ran("data.pocket.PocketJourneyTest", "va entero[passkey, con aporte]", "va entero[semilla, sin aporte]")
        _, out, _ = self.run_it()
        self.assertIn("- va entero (2 casos)\n", out)
        self.assertEqual(1, out.count("va entero"))

    def test_si_falta_una_clase_no_hay_lista(self):
        (self.results / "TEST-com.raiz.app.privacy.EnvelopePrivacyTest.xml").unlink()
        code, out, err = self.run_it()
        self.assertEqual((1, ""), (code, out))
        self.assertIn("privacy.EnvelopePrivacyTest", err)

    def test_un_test_que_fallo_o_no_corrio_no_sale_como_bueno(self):
        for inside in ("<failure>no</failure>", "<error>no</error>", "<skipped/>"):
            self.ran("data.pocket.PocketStoreTest", "se guarda", "no se pierde", inside=inside)
            code, out, err = self.run_it()
            self.assertEqual((1, ""), (code, out), inside)
            self.assertIn("no se pierde", err)
            self.assertNotIn("se guarda", err)

    def test_sin_resultados_falla(self):
        with tempfile.TemporaryDirectory() as empty:
            self.results = Path(empty)
            self.assertEqual(1, self.run_it()[0])


if __name__ == "__main__":
    unittest.main()
