#!/usr/bin/env python3
"""Lee el código QR de una imagen y escribe su texto.

    python scripts/read_qr.py CAPTURA.png

Lo usa scripts/pocket-devices.ps1 con la pantalla de un pago sin señal. Requiere OpenCV 4.8 o posterior
(pip install opencv-python-headless). La app hace y lee los QR con ZXing: que otro programa entienda
el mismo código dice también que está bien hecho.
"""
import sys

import cv2
import numpy


def main(path: str) -> int:
    try:
        # En Windows, cv2.imread no abre una ruta con tildes, y la carpeta temporal lleva el nombre de la persona.
        image = cv2.imdecode(numpy.fromfile(path, numpy.uint8), cv2.IMREAD_COLOR)
    except (OSError, cv2.error):
        image = None
    if image is None:
        print(f"no se puede leer {path}", file=sys.stderr)
        return 1
    # QRCodeDetector, el otro lector de OpenCV, no entiende parte de los códigos buenos de este tamaño: uno de cada quince, o más.
    text, _, _ = cv2.QRCodeDetectorAruco().detectAndDecode(image)
    if not text:
        print("no hay ningún QR que se pueda leer", file=sys.stderr)
        return 1
    print(text)
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("uso: read_qr.py CAPTURA.png")
    sys.exit(main(sys.argv[1]))
