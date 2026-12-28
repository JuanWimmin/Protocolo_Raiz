"""Tests de scripts/read_qr.py, el que lee el QR de un pago en la captura de un teléfono.

Piden OpenCV, que solo se instala en el workflow device-evidence. Sin él se saltan.

    python -I -m unittest discover -s scripts/tests -p test_read_qr.py -v
"""
import base64
import contextlib
import importlib.util
import io
import random
import tempfile
import unittest
from pathlib import Path

try:
    import cv2
    import numpy
except ImportError:
    cv2 = None

SCRIPT = Path(__file__).resolve().parent.parent / "read_qr.py"


@unittest.skipIf(cv2 is None, "no hay OpenCV")
class ReadQrTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        spec = importlib.util.spec_from_file_location("read_qr", SCRIPT)
        cls.script = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(cls.script)
        params = cv2.QRCodeEncoder_Params()
        params.version, params.correction_level, params.mode = 16, cv2.QRCodeEncoder_CORRECT_LEVEL_M, cv2.QRCodeEncoder_MODE_BYTE
        cls.encoder = cv2.QRCodeEncoder_create(params)

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)

    def screen(self, code, box, name="captura.png"):
        """La pantalla de un teléfono con ese código, a `box` píxeles por cuadro."""
        code = cv2.resize(code, None, fx=box, fy=box, interpolation=cv2.INTER_NEAREST)
        page = numpy.full((int(code.shape[0] * 2.4), code.shape[1] + 30), 245, numpy.uint8)
        page[200:200 + code.shape[0], 15:15 + code.shape[1]] = code
        return self.save(name, page)

    def save(self, name, page):
        path = self.folder / name
        path.parent.mkdir(exist_ok=True)
        path.write_bytes(cv2.imencode(".png", page)[1].tobytes())
        return str(path)

    def read(self, path):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = self.script.main(path)
        return code, out.getvalue().strip(), err.getvalue().strip()

    def test_reads_every_payment(self):
        """Un código que no se lee deja el guion a medias, y repetirlo no sirve: la pantalla no cambia."""
        source = random.Random(1)
        for number in range(6):
            text = "raiz:sobre:2:" + base64.urlsafe_b64encode(source.randbytes(324)).decode()
            code = self.encoder.encode(text)
            for box in (7, 10):
                self.assertEqual((0, text, ""), self.read(self.screen(code, box)), f"el {number}, a {box} píxeles por cuadro")

    def test_opens_a_path_with_accents(self):
        self.assertEqual((0, "hola", ""), self.read(self.screen(self.encoder.encode("hola"), 8, "José Peña/captura.png")))

    def test_says_when_there_is_nothing_to_read(self):
        blank = self.save("blanco.png", numpy.full((400, 400), 245, numpy.uint8))
        self.assertEqual((1, "", "no hay ningún QR que se pueda leer"), self.read(blank))
        broken = self.folder / "rota.png"
        broken.write_bytes(b"esto no es una imagen")
        for path in (broken, self.folder / "vacia.png", self.folder / "no-esta.png"):
            if path.name == "vacia.png":
                path.write_bytes(b"")
            self.assertEqual((1, "", f"no se puede leer {path}"), self.read(str(path)))


if __name__ == "__main__":
    unittest.main()
