#!/usr/bin/env python3
"""Los tests del pago sin señal, por grupos, para la página de la ejecución del CI: Gradle no nombra los que pasan.

    python3 -I scripts/list_offline_tests.py android/app/build/test-results/testDebugUnitTest

Escribe Markdown. Si falta una clase, si hay una sin grupo, o si algún test falló o se saltó, no escribe la lista y sale con 1.
"""
import html
import re
import sys
import xml.etree.ElementTree as ET
from collections import Counter
from fnmatch import fnmatchcase
from pathlib import Path

ROOT = "com.raiz.app."
# Lo que solo existe para el pago sin señal: ninguna clase suya se queda fuera de la lista.
PACKAGES = ("data.pocket.", "ui.pocket.", "ui.cobros.")
# Cada clase va en el primer grupo que la nombra. Todos los nombres tienen que encontrar alguna.
GROUPS: tuple[tuple[str, tuple[str, ...]], ...] = (
    ("El recorrido entero: separar el dinero, pagar, cobrar y recuperar lo que sobra", ("data.pocket.PocketJourneyTest",)),
    (
        "Quien paga: separa el dinero, firma una sola vez con cada llave y recupera lo que sobra",
        (
            "data.pocket.PocketOpenerTest", "data.pocket.PocketKeeperTest", "data.pocket.EnvelopeSignerTest", "data.pocket.EnvelopeTrackerTest",
            "data.pocket.ContributionTest", "data.pocket.Key*Test", "ui.pocket.*ViewModelTest",
        ),
    ),
    (
        "Quien cobra: comprueba sin señal, guarda la promesa y la cobra al volver la señal",
        (
            "data.pocket.EnvelopeReceiverTest", "data.pocket.OfflineReaderPhoneTest", "data.pocket.LedgerClockTest", "data.pocket.AndroidPhoneClockTest", "data.pocket.OnlineReaderTest",
            "data.pocket.MerchantCheckTest", "data.pocket.EnvelopeSettlerTest", "data.pocket.OneUseAccountsTest", "data.pocket.HelpCollectTest",
            "data.pocket.Settle*Test", "ui.cobros.*ViewModelTest", "ui.cobros.EnvelopeInboxTest",
        ),
    ),
    ("Los estados, y lo que se guarda en el teléfono", ("data.pocket.PocketStatesTest", "data.pocket.PocketStoreTest", "data.pocket.OfflineMoneyTest", "data.pocket.PocketSyncTest")),
    (
        "El sobre y el recibo, byte a byte, y lo que se habla con el contrato y con el relayer",
        ("data.pocket.PocketVectorsTest", "data.pocket.ReceiptCheckTest", "data.pocket.PocketDeploymentTest", "data.chain.PocketClientTest", "data.relayer.RelayerPocketTest"),
    ),
    ("Privacidad: qué lleva el QR, qué sale del teléfono y qué permisos pide la app", ("privacy.EnvelopePrivacyTest", "privacy.LogAddressesTest", "privacy.ManifestTest")),
    ("Las pantallas y sus textos, en español y en inglés", ("ui.pocket.*Test", "ui.cobros.*Test", "ui.i18n.StringResourcesTest")),
    ("Las pantallas, con un lector de pantalla", ("a11y.PocketA11yTest", "a11y.EnvelopeInboxA11yTest", "a11y.ReceiveEnvelopeA11yTest")),
)


def group_of(name: str) -> int | None:
    """El grupo de una clase, nombrada sin [ROOT], o `None` si no está en ninguno."""
    return next((n for n, (_, patterns) in enumerate(GROUPS) if any(fnmatchcase(name, p) for p in patterns)), None)


def read(folder: Path) -> tuple[list[Counter], list[str]]:
    """Los tests de cada grupo, con cuántos casos tiene cada uno, y lo que impide dar la lista por buena."""
    groups, wrong, seen = [Counter() for _ in GROUPS], [], set()
    for file in sorted(folder.glob("TEST-*.xml")):
        name = file.stem.removeprefix("TEST-").removeprefix(ROOT)
        group = group_of(name)
        if group is None:
            if name.startswith(PACKAGES):
                wrong.append(f"sin grupo en GROUPS: {name}")
            continue
        seen.add(name)
        for case in ET.parse(file).getroot().iter("testcase"):
            if any(case.find(what) is not None for what in ("failure", "error", "skipped")):
                wrong.append(f"no pasó: {name}, «{case.get('name')}»")
            # Un test con varios casos lleva cada uno entre corchetes.
            groups[group][re.sub(r"\[.*\]$", "", case.get("name", ""))] += 1
    wrong += [f"no corrió: {p}" for _, patterns in GROUPS for p in patterns if not any(fnmatchcase(name, p) for name in seen)]
    return groups, wrong


def text(name: str, cases: int) -> str:
    shown = re.sub(r"([*_`\\])", r"\\\1", html.escape(name, quote=False))
    return f"- {shown}" + (f" ({cases} casos)" if cases > 1 else "")


def main(args: list[str]) -> int:
    if len(args) != 1:
        print(__doc__, file=sys.stderr)
        return 2
    groups, wrong = read(Path(args[0]))
    if wrong:
        print("\n".join(wrong), file=sys.stderr)
        return 1
    print(f"### Tests del pago sin señal en la app: {sum(g.total() for g in groups)}, todos en verde\n")
    for (title, _), tests in zip(GROUPS, groups):
        print(f"<details><summary>{title}: {tests.total()} tests</summary>\n")
        print("\n".join(text(name, cases) for name, cases in tests.items()))
        print("\n</details>\n")
    return 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main(sys.argv[1:]))
