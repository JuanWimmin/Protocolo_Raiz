"""Tests de scripts/threat_model_report.py: qué salió de cada test que nombra el modelo de amenazas.

Solo biblioteca estándar:

    python3 -I -m unittest discover -s scripts/tests -p test_threat_model_report.py -v
"""
import contextlib
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock
from xml.sax.saxutils import quoteattr

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))

import check_docs  # noqa: E402
import threat_model_report as tmr  # noqa: E402

COMMIT = "a" * 40
RELAYER = f"https://github.com/JuanWimmin/raiz-relayer/blob/{COMMIT}"
RUN = "https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/7"
APP = "android/app/src/test/java/com/raiz/app"
MODEL = f"""# Modelo

## Qué se afirma y con qué test

### El sobre

| Qué se afirma | Test | Corrida |
|---|---|---|
| Nadie cambia el [monto](limits.md) | [`tampered_amount`](../contracts/pocket/src/test/attacks.rs), [`TM-PKT-23`]({RELAYER}/test/pockets/gateway.test.ts) | [corrida] |
| Una llave firma una vez | [`una llave no firma dos pagos`](../{APP}/data/SignerTest.kt) | [corrida] |

### Los contratos

| Id | Qué se afirma | Test |
|---|---|---|
| CT-PAY-01 | El precio llega entero | [`ct_pay_*`](../contracts/pool/src/test.rs) |

En un teléfono, a mano: [`la segunda firma falla`](../android/app/src/androidTest/java/com/raiz/app/PhoneTest.kt). Y suelto, [`limit_x`](../contracts/pool/src/test.rs).

### El relayer

| Id | Qué se afirma | Archivos de test |
|---|---|---|
| TM-PKT-21 | Se cobra una vez | [`test/pockets/gateway.test.ts`]({RELAYER}/test/pockets/gateway.test.ts) |

[corrida]: {RUN}
"""
FILES = {
    "docs/threat-model.md": MODEL,
    "docs/relayer-threat-model.claims.json": json.dumps({"source": {"repository": "https://github.com/JuanWimmin/raiz-relayer", "version": "9.9.9", "commit": COMMIT}, "claims": []}),
    "contracts/pocket/src/test/attacks.rs": "#[test]\nfn tampered_amount() {\n}\n",
    "contracts/pool/src/test.rs": "#[test]\nfn ct_pay_01() {\n}\n\n#[test]\nfn ct_pay_02() {\n}\n\n#[test]\nfn limit_x() {\n}\n",
    f"{APP}/data/SignerTest.kt": "class SignerTest {\n    @Test\n    fun `una llave no firma dos pagos`() {}\n}\n",
    "android/app/src/androidTest/java/com/raiz/app/PhoneTest.kt": "class PhoneTest {\n    @Test\n    fun `la segunda firma falla`() {}\n}\n",
}
CARGO = """     Running unittests src/lib.rs (target/debug/deps/pocket-daa8087a6e8cd1c9)

running 1 test
test test::attacks::tampered_amount ... ok

     Running unittests src/lib.rs (target/debug/deps/pool-788bc83e0dfd6e15)
test test::ct_pay_01 ... ok
test test::ct_pay_02 has been running for over 60 seconds
test test::ct_pay_02 ... ok
test test::limit_x ... ok
"""


def suite(cases) -> str:
    """Un JUnit con [cases]: (clase, test, lo que lleva dentro)."""
    body = "".join(f"<testcase classname={quoteattr(c)} name={quoteattr(n)}>{inside}</testcase>" for c, n, inside in cases)
    return f'<?xml version="1.0" encoding="UTF-8"?><testsuite>{body}</testsuite>'


class ThreatModelReportTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.root, self.results = Path(self._tmp.name, "repo"), Path(self._tmp.name, "resultados")
        for path, text in FILES.items():
            self.write(path, text)
        self.results.mkdir()
        self.cargo(CARGO)
        self.app(("una llave no firma dos pagos", ""))
        self.relayer(("[TM-PKT-21] a la vez", ""), ("[TM-PKT-21] después", ""), ("[TM-PKT-23] malformado", ""))

    def write(self, path: str, text: str) -> None:
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(text, encoding="utf-8")

    def cargo(self, text: str) -> None:
        (self.results / "tests.log").write_text(text, encoding="utf-8")

    def app(self, *cases) -> None:
        (self.results / "TEST-com.raiz.app.data.SignerTest.xml").write_text(suite(("com.raiz.app.data.SignerTest", n, i) for n, i in cases), encoding="utf-8")

    def relayer(self, *cases) -> None:
        (self.results / "junit.xml").write_text(suite(("test/pockets/gateway.test.ts", n, i) for n, i in cases), encoding="utf-8")

    def run_it(self, *args) -> tuple[int, str]:
        out = io.StringIO()
        env = {"GITHUB_SERVER_URL": "https://github.com", "GITHUB_REPOSITORY": "JuanWimmin/Protocolo_Raiz", "GITHUB_RUN_ID": "7", "COMMIT": "c" * 40}
        with contextlib.redirect_stdout(out), mock.patch.dict("os.environ", env):
            return tmr.main(["--root", str(self.root), *map(str, args)]), out.getvalue()

    def report(self) -> tuple[int, str, dict, str]:
        code, out = self.run_it("report", "--cargo", self.results / "tests.log", "--app", self.results, "--relayer", self.results / "junit.xml", "--out", self.results / "informe")
        folder = self.results / "informe"
        return code, out, json.loads((folder / "report.json").read_text(encoding="utf-8")), (folder / "report.md").read_text(encoding="utf-8")

    def assert_wrong(self, expected: str) -> None:
        code, out, report, page = self.report()
        self.assertEqual((1, False), (code, report["ok"]))
        self.assertIn(expected, out)
        self.assertIn(expected, page)

    def test_cada_afirmacion_sale_con_sus_tests_y_lo_que_salio(self):
        code, out, report, page = self.report()
        self.assertEqual((0, "4 afirmaciones, 7 tests: todos en verde\n"), (code, out))
        self.assertEqual({"claims": 4, "tests": 7, "contracts": 4, "app": 1, "relayer": 2}, report["totals"])
        self.assertEqual((RUN, "c" * 40, []), (report["run"], report["commit"], report["problems"]))
        self.assertIn("| Nadie cambia el monto | `tampered_amount`: pasó<br>`TM-PKT-23` de test/pockets/gateway.test.ts: pasó |", page)
        self.assertIn("| CT-PAY-01 · El precio llega entero | `ct_pay_01`: pasó<br>`ct_pay_02`: pasó |", page)
        self.assertIn("| TM-PKT-21 · Se cobra una vez | `TM-PKT-21` de test/pockets/gateway.test.ts: pasó, 2 casos |", page)

    def test_los_que_se_nombran_fuera_de_las_tablas_tambien_cuentan_y_los_del_telefono_van_aparte(self):
        _, _, _, page = self.report()
        self.assertIn("| Nombrados fuera de las tablas | `la segunda firma falla`: se corre a mano, en un teléfono<br>`limit_x`: pasó |", page)
        self.cargo(CARGO.replace("limit_x ... ok", "limit_x ... FAILED"))
        self.assert_wrong("`limit_x` (contracts/pool/src/test.rs): falló")

    def test_un_test_de_los_contratos_que_no_corrio_fallo_o_se_salto_no_respalda_nada(self):
        for line, expected in (("", "no corrió"), ("test test::attacks::tampered_amount ... FAILED", "falló"), ("test test::attacks::tampered_amount ... ignored", "se saltó")):
            self.cargo(CARGO.replace("test test::attacks::tampered_amount ... ok", line))
            self.assert_wrong(f"`tampered_amount` (contracts/pocket/src/test/attacks.rs): {expected}")

    def test_no_vale_un_test_con_el_mismo_nombre_en_otro_contrato(self):
        self.cargo(CARGO.replace("test test::attacks::tampered_amount ... ok\n", "") + "test test::attacks::tampered_amount ... ok\n")
        self.assert_wrong("`tampered_amount` (contracts/pocket/src/test/attacks.rs): no corrió")

    def test_un_test_con_varios_casos_solo_pasa_si_pasan_todos(self):
        self.app(("una llave no firma dos pagos[passkey]", ""), ("una llave no firma dos pagos[semilla]", ""))
        self.assertIn("`una llave no firma dos pagos`: pasó, 2 casos", self.report()[3])
        for inside, expected in (("<failure/>", "falló"), ("<error/>", "falló"), ("<skipped/>", "se saltó")):
            self.app(("una llave no firma dos pagos[passkey]", inside), ("una llave no firma dos pagos[semilla]", ""))
            self.assert_wrong(f"`una llave no firma dos pagos` ({APP}/data/SignerTest.kt): {expected}")

    def test_una_afirmacion_del_relayer_necesita_un_test_con_su_identificador(self):
        self.relayer(("[TM-PKT-21] a la vez", ""), ("malformado", ""))
        self.assert_wrong("`TM-PKT-23` (test/pockets/gateway.test.ts): no corrió")
        self.relayer(("[TM-PKT-21] a la vez", ""), ("[TM-PKT-21] después", "<skipped/>"), ("[TM-PKT-23] malformado", ""))
        self.assert_wrong("`TM-PKT-21` (test/pockets/gateway.test.ts): se saltó")

    def test_un_test_del_relayer_en_otro_commit_no_vale(self):
        self.write("docs/threat-model.md", MODEL.replace(COMMIT, "b" * 40, 1))
        self.assert_wrong("`TM-PKT-23` enlaza otro commit del relayer")

    def test_una_afirmacion_sin_test_en_el_ci_no_pasa(self):
        for cell in ("—", "[`la segunda firma falla`](../android/app/src/androidTest/java/com/raiz/app/PhoneTest.kt)"):
            self.write("docs/threat-model.md", MODEL.replace("[`ct_pay_*`](../contracts/pool/src/test.rs)", cell))
            self.assert_wrong("esta afirmación no nombra ningún test que corra en el CI: «El precio llega entero»")

    def test_un_nombre_que_no_existe_se_dice(self):
        self.write("docs/threat-model.md", MODEL.replace("`ct_pay_*`", "`ct_pai_*`"))
        self.assert_wrong("ningún test de `contracts/pool/src/test.rs` se llama `ct_pai_*`")

    def test_una_cita_que_no_se_puede_buscar_no_pasa_aunque_la_fila_nombre_otro_test(self):
        gateway = f"{RELAYER}/test/pockets/gateway.test.ts"
        for name, cited in (
            ("la de una etiqueta", f"[`la de una etiqueta`]({gateway.replace(COMMIT, 'v9.9.9')})"),
            ("la de una línea", f"[`la de una línea`]({gateway}#L3)"),
            ("sin enlace", "`sin enlace`"),
            ("test/pockets/gateway.test.ts", f"[`test/pockets/gateway.test.ts`]({gateway})"),   # el archivo entero, sin Id
        ):
            self.write("docs/threat-model.md", MODEL.replace("[`TM-PKT-23`]", f"{cited}, [`TM-PKT-23`]", 1))
            self.assert_wrong(f"docs/threat-model.md:9: `{name}` no es un test que se pueda buscar")

    def test_fuera_de_la_columna_de_los_tests_se_puede_escribir_codigo(self):
        self.write("docs/threat-model.md", MODEL.replace("Una llave firma una vez", "Una `llave` firma una vez").replace("En un teléfono", "Con `adb`, en un teléfono"))
        self.assertEqual(0, self.report()[0])

    def test_check_acepta_la_copia_de_la_ejecucion_que_enlaza_el_documento(self):
        self.report()
        self.assertEqual((0, f"Los 7 tests que nombra docs/threat-model.md pasan en {RUN}\n"), self.run_it("check", self.results / "informe"))

    def test_check_nota_un_test_nuevo_otro_enlace_y_una_copia_tocada(self):
        self.report()
        folder = self.results / "informe"
        self.write("contracts/pool/src/test.rs", FILES["contracts/pool/src/test.rs"] + "\n#[test]\nfn ct_pay_03() {\n}\n")
        self.assertIn("`ct_pay_03` (contracts/pool/src/test.rs) no está en el informe guardado", self.run_it("check", folder)[1])
        self.write("contracts/pool/src/test.rs", FILES["contracts/pool/src/test.rs"])
        self.write("docs/threat-model.md", MODEL.replace("runs/7", "runs/8"))
        self.assertEqual((1, f"docs/threat-model.md: `[corrida]` lleva a {RUN[:-1]}8 y el informe guardado es de {RUN}\n"), self.run_it("check", folder))
        self.write("docs/threat-model.md", MODEL)
        (folder / "report.md").write_text("todo bien\n", encoding="utf-8")
        self.assertIn("no es lo que sale de report.json", self.run_it("check", folder)[1])

    def test_check_nota_que_la_copia_es_de_otra_version_del_relayer(self):
        self.report()
        for path in ("docs/threat-model.md", "docs/relayer-threat-model.claims.json"):
            self.write(path, FILES[path].replace(COMMIT, "b" * 40))
        self.assertEqual((1, "el informe guardado corrió los tests de otro commit del relayer que docs/relayer-threat-model.claims.json\n"), self.run_it("check", self.results / "informe"))

    def test_check_no_acepta_un_informe_con_fallos(self):
        self.cargo(CARGO.replace("limit_x ... ok", "limit_x ... FAILED"))
        self.report()
        code, out = self.run_it("check", self.results / "informe")
        self.assertEqual(1, code)
        self.assertIn("el informe guardado tiene tests que no pasaron", out)
        self.assertIn("`limit_x` (contracts/pool/src/test.rs) no está en el informe guardado", out)


class RealModelTest(unittest.TestCase):
    """El documento de verdad, como si pasaran todos los tests que hay en el código."""

    def test_se_encuentra_cada_test_que_nombra(self):
        tree = check_docs.Tree(str(SCRIPTS.parent))
        relayer = json.loads(tree.read(check_docs.CLAIMS))
        claims, wrong = tmr.read_model(tree, relayer)
        cargo = {tmr.rust_key(file, name): "passed" for file in tree.files if file.startswith("contracts/") and file.endswith(".rs") for name in tree.tests(file)}
        app = {(file.removeprefix(tmr.APP_TESTS).removesuffix(".kt").replace("/", "."), name): ["passed"] for file in tree.files if file.startswith(tmr.APP_TESTS) for name in tree.tests(file)}
        # Los del relayer están en su repositorio: que existan de verdad se ve en la ejecución.
        service = {}
        for test in (test for claim in claims for test in claim.tests if test.suite == "relayer"):
            name = f"[{test.name}]" if tmr.CLAIM_ID.fullmatch(test.name) else test.name
            service.setdefault(test.file, []).append((name, "passed"))
        tmr.fill(claims, cargo, app, service)
        report = tmr.build(claims, wrong, {}, relayer, {})
        self.assertEqual([], report["problems"])
        self.assertGreater(report["totals"]["contracts"], 200)
        self.assertGreater(report["totals"]["app"], 100)
        self.assertGreater(report["totals"]["relayer"], 100)


if __name__ == "__main__":
    unittest.main()
