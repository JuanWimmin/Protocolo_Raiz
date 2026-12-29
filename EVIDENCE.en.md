<!-- Generado de evidence/index.json por tools/acceptance (`node src/cli.ts render`). No se edita a mano. -->

# RAÍZ evidence

[Español](EVIDENCE.md)

> Testnet only, unaudited, not fit for real money.

One row per check in the acceptance table of each SOW (section 6.1). CI re-checks the “Automatic” rows with the commands listed under each table. The “Person” rows need someone to look at them.

## SOW 2

### E1 · Durable relayer state and residency by invitation code

Repository [JuanWimmin/raiz-relayer](https://github.com/JuanWimmin/raiz-relayer) · version [`v0.4.0`](https://github.com/JuanWimmin/raiz-relayer/releases/tag/v0.4.0) · commit [`aed197e02c4694351f30f71f8d2cb6e7bf2ac507`](https://github.com/JuanWimmin/raiz-relayer/commit/aed197e02c4694351f30f71f8d2cb6e7bf2ac507)

| | What is checked | Where it is | How it is checked |
|---|---|---|---|
| E1.1 | The signed tag resolves to the commit's SHA | [Release `v0.4.0`](https://github.com/JuanWimmin/raiz-relayer/releases/tag/v0.4.0)<br>[`release` run](https://github.com/JuanWimmin/raiz-relayer/actions/runs/49982503356) | Automatic |
| E1.2 | CI is green on that commit: types, tests and image build | [`ci` run](https://github.com/JuanWimmin/raiz-relayer/actions/runs/48396322478) | Automatic |
| E1.3 | Every threat-model claim has a named test that passes, including the four durability tests | [Threat model, with its claims (in Spanish)](https://github.com/JuanWimmin/raiz-relayer/blob/aed197e02c4694351f30f71f8d2cb6e7bf2ac507/docs/threat-model.md)<br>[Claims report, with the test for each one (claims in Spanish)](https://github.com/JuanWimmin/raiz-relayer/releases/download/v0.4.0/claims-report.json)<br>[Test results, in JUnit format](https://github.com/JuanWimmin/raiz-relayer/releases/download/v0.4.0/junit.xml) | Automatic |
| E1.4 | The Compose boot test against testnet is green | [`compose-boot` run](https://github.com/JuanWimmin/raiz-relayer/actions/runs/48396322452)<br>[Compose file](https://github.com/JuanWimmin/raiz-relayer/blob/aed197e02c4694351f30f71f8d2cb6e7bf2ac507/compose.yaml)<br>[Deployment interface](https://github.com/JuanWimmin/raiz-relayer/blob/aed197e02c4694351f30f71f8d2cb6e7bf2ac507/docs/deployment.md) | Automatic |
| E1.5 | The container image is published with its digest and provenance | [`ghcr.io/juanwimmin/raiz-relayer` image](https://github.com/JuanWimmin/raiz-relayer/pkgs/container/raiz-relayer)<br>[Digest and SBOM in the Release](https://github.com/JuanWimmin/raiz-relayer/releases/tag/v0.4.0) | Automatic |
| E1.6 | A credential issued on testnet with a redeemed code *(complementary)* | [Transaction that issues the credential](https://stellar.expert/explorer/testnet/tx/8f8b8458cf6c058949c9c67e4f712eb84fdc23196d87b023e5de6206fd9e165d)<br>[Run that redeemed the code, with the published image](https://github.com/JuanWimmin/raiz-relayer/actions/runs/49982503356) | Automatic |
| E1.7 | License, notices, security policy and reproducible build in `main` of both repositories | [Relayer: LICENSE](https://github.com/JuanWimmin/raiz-relayer/blob/main/LICENSE)<br>[NOTICE](https://github.com/JuanWimmin/raiz-relayer/blob/main/NOTICE)<br>[SECURITY.md](https://github.com/JuanWimmin/raiz-relayer/blob/main/SECURITY.md)<br>[Reproducible build](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/build.md)<br>[App and contracts: LICENSE](LICENSE)<br>[NOTICE](NOTICE)<br>[SECURITY.md](SECURITY.md) | Automatic: the links open |

<details>
<summary>Commands to repeat it</summary>

**E1.1**, from `raiz-relayer`:

```bash
bash scripts/verify-tag.sh v0.4.0
```

Expected result: a key in `allowed_signers` signs it, and it points to that commit on `main` (`aed197e02c4694351f30f71f8d2cb6e7bf2ac507`)

**E1.2**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/raiz-relayer --id 48396322478 --workflow ci.yml --commit aed197e02c4694351f30f71f8d2cb6e7bf2ac507 --job 'typecheck + test' --job 'docker build'
```

Expected result: the run is green and belongs to that commit

**E1.3**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts claims --repo JuanWimmin/raiz-relayer --tag v0.4.0 --commit aed197e02c4694351f30f71f8d2cb6e7bf2ac507
```

Expected result: every claim in that commit's model has a test that passed

**E1.4**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/raiz-relayer --id 48396322452 --workflow compose-boot.yml --commit aed197e02c4694351f30f71f8d2cb6e7bf2ac507 --job 'arranque con Compose (testnet, sin secretos)'
```

Expected result: the run is green and belongs to that commit

**E1.5**, from `raiz-relayer`:

```bash
gh attestation verify oci://ghcr.io/juanwimmin/raiz-relayer@sha256:d66c25bdd2db4df85574d5dfdb8234d6af23ab8edf42480800dde2703f960427 --repo JuanWimmin/raiz-relayer --signer-workflow JuanWimmin/raiz-relayer/.github/workflows/release.yml --source-ref refs/tags/v0.4.0
```

Expected result: the `release` workflow built that digest from the tag

**E1.5**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts release --repo JuanWimmin/raiz-relayer --tag v0.4.0
```

Expected result: the Release is published and immutable, and its files match the SHA-256 sums it publishes

**E1.6**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx 8f8b8458cf6c058949c9c67e4f712eb84fdc23196d87b023e5de6206fd9e165d
```

Expected result: it is on testnet and succeeded

</details>

### E2 · v2 contracts

Repository [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · version [`v0.5.0-alpha.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.5.0-alpha.1) · commit [`a8cf664bb601bb912b1e3e5ac2107562a210f844`](https://github.com/JuanWimmin/Protocolo_Raiz/commit/a8cf664bb601bb912b1e3e5ac2107562a210f844)

| | What is checked | Where it is | How it is checked |
|---|---|---|---|
| E2.1 | The signed tag resolves to the commit's SHA | [Release `v0.5.0-alpha.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.5.0-alpha.1)<br>[`release` run](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/49982595949) | Automatic |
| E2.2 | The manifest and `deployments.json` are at their path, with the v2 contract IDs | [Manifest](manifest.json)<br>[`deployments.json`](deployments.json)<br>[Deployment report (in Spanish)](evidence/e2/REPORT.md) | Automatic |
| E2.3 | CI is green: payment vectors, contribution binding, revocation, upgrade and TTL | [`contracts` run](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/49982026750)<br>[`evidence` run, which rebuilds the Wasm files](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/49982026713)<br>[The vectors](contracts/vectors) | Automatic |
| E2.4 | Two testnet payments, without a contribution and with 2%: the merchant receives P and the fund receives c, in the events and in the balances | [Both payments, with their events and balances (in Spanish)](evidence/e2/REPORT.md)<br>[Payment with the 2%](https://stellar.expert/explorer/testnet/tx/9f02fee8dd2be3db099c86ffb316f45f1cdc2e14a99dfcb7e1c584f86df6da6c)<br>[Payment without a contribution](https://stellar.expert/explorer/testnet/tx/8f200af1757cc0d5e66b09ab650c5dd169b97777ab18459ae4dfb662b553b60d) | Automatic |
| E2.5 | Every storage key is listed with its durability and life cycle | [Keys and TTL](docs/contracts/keys.md)<br>[Classes declared by the code](contracts/key-classes.json) | Automatic: the links open |

**Contracts on testnet** (`Test SDF Network ; September 2015`):

- pool: [`CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N`](https://stellar.expert/explorer/testnet/contract/CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N)
- governance: [`CAH4G6PX3GIKUJ5XQ3XOCQ5SV4VL4VFFUQXPDESCDIU5MQDWSAESFYVS`](https://stellar.expert/explorer/testnet/contract/CAH4G6PX3GIKUJ5XQ3XOCQ5SV4VL4VFFUQXPDESCDIU5MQDWSAESFYVS)
- treasury: [`CC5KGCOMIRC4CM5V4BBOAEJ2D2W4A3WQNI7KUZPMTTYKC436XJZVRAUA`](https://stellar.expert/explorer/testnet/contract/CC5KGCOMIRC4CM5V4BBOAEJ2D2W4A3WQNI7KUZPMTTYKC436XJZVRAUA)
- rewards: [`CAVS33D7LB56FXQBHMVLNKSOKMZBOTHNFC2QXGXWNJXPE2OSKJXHULWQ`](https://stellar.expert/explorer/testnet/contract/CAVS33D7LB56FXQBHMVLNKSOKMZBOTHNFC2QXGXWNJXPE2OSKJXHULWQ)
- yield_adapter: [`CACGUKZJXGLKJGUHAIVIP24MCK3AH56G5RRXXNHP6WKUQNV4454G5QRX`](https://stellar.expert/explorer/testnet/contract/CACGUKZJXGLKJGUHAIVIP24MCK3AH56G5RRXXNHP6WKUQNV4454G5QRX)

<details>
<summary>Commands to repeat it</summary>

**E2.1**, from `Protocolo_Raiz`:

```bash
bash scripts/verify-tag.sh v0.5.0-alpha.1
```

Expected result: a key in `allowed_signers` signs it, it points to that commit on `main`, and it is the version in both JSON files (`a8cf664bb601bb912b1e3e5ac2107562a210f844`)

**E2.1**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts release --repo JuanWimmin/Protocolo_Raiz --tag v0.5.0-alpha.1
```

Expected result: the Release is published and immutable, and its files match the SHA-256 sums it publishes

**E2.2**, from `Protocolo_Raiz/tools/evidence`:

```bash
node src/cli.ts verify --check
```

Expected result: the IDs derive from the deployer and its salt, and the hashes from each Wasm's bytes; offline (`todo cuadra`)

**E2.3**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 49982026750 --workflow contracts.yml --commit a8cf664bb601bb912b1e3e5ac2107562a210f844 --job test --job 'wasm (tamaño y SHA-256)'
```

Expected result: the run is green and belongs to that commit

**E2.3**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 49982026713 --workflow evidence.yml --commit a8cf664bb601bb912b1e3e5ac2107562a210f844 --job evidence --job verify-build
```

Expected result: the deployed Wasm files come from the code of that commit

**E2.4**, from `Protocolo_Raiz/tools/evidence`:

```bash
node src/cli.ts verify --check
```

Expected result: P and c are recomputed from the archived transactions, in the events and in the balances; offline (`todo cuadra`)

**E2.4**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx 9f02fee8dd2be3db099c86ffb316f45f1cdc2e14a99dfcb7e1c584f86df6da6c 8f200af1757cc0d5e66b09ab650c5dd169b97777ab18459ae4dfb662b553b60d
```

Expected result: both are on testnet and succeeded

</details>

### E3 · Territory-ready app

Repository [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · version [`v0.5.0-beta.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.5.0-beta.1) · commit [`57d41a824d27ee029e9e4aececcc35aafb2a140a`](https://github.com/JuanWimmin/Protocolo_Raiz/commit/57d41a824d27ee029e9e4aececcc35aafb2a140a)

| | What is checked | Where it is | How it is checked |
|---|---|---|---|
| E3.1 | The signed tag resolves to the commit's SHA | [Release `v0.5.0-beta.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.5.0-beta.1)<br>[`android-release` run: it built, signed and attested the APK](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50100447349) | Automatic |
| E3.2 | The Release passes `verify-apk`: provenance, signed tag, SHA-256, no secrets, lockfiles, SBOM, install and smoke test | [`verify-apk` run on the Release](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50106392988)<br>[What it checks and how to repeat it (Spanish)](docs/release.md) | Automatic |
| E3.3 | CI is green: privacy boundary, contribution binding, and Spanish and English texts | [`android` run](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50037829896) | Automatic |
| E3.4 | The metric script gives, from the chain, the same value as the panel | [The archived metric: 3 of 6 payments](evidence/e3/metric/metric.json)<br>[Definition and how to recompute it (Spanish)](docs/metric.md)<br>[The script](tools/metric)<br>[Run that measured it on testnet and compared it with the relayer, which feeds the panel](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50014801182) | Automatic |
| E3.5 | Synthetic La Candelaria fixture and the protocol to onboard a territory | [Fixture](fixtures/la-candelaria.testnet.json)<br>[Onboarding protocol (Spanish)](docs/onboarding-territorio.md) | Automatic: the links open |
| E3.6 | The app runs on a physical phone: model, Android version, script, results and limits | [The phone, the script, the results and the limits (Spanish)](evidence/e3/device/README.md)<br>[What was read from the phone: model, Android, installed APK and signature](evidence/e3/device/device.json) | Automatic<br>Person: only a person can look at what the phone shows |
| E3.7 | Screenshots of the invitation, the consent, the contribution control and the receipt | [The screenshots, by flow (Spanish)](evidence/e3/device/README.md)<br>[The files](evidence/e3/device/capturas) | Person: only a person can look at what the phone shows |

<details>
<summary>Commands to repeat it</summary>

**E3.1**, from `Protocolo_Raiz`:

```bash
bash scripts/verify-tag.sh v0.5.0-beta.1
```

Expected result: a key in `allowed_signers` signs it, and it points to that commit on `main` (`57d41a824d27ee029e9e4aececcc35aafb2a140a`)

**E3.1**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts release --repo JuanWimmin/Protocolo_Raiz --tag v0.5.0-beta.1
```

Expected result: the Release is published and immutable, and its files match the SHA-256 sums it publishes

**E3.2**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 50106392988 --workflow verify-apk.yml --commit 57d41a824d27ee029e9e4aececcc35aafb2a140a --job 'Tests de los verificadores' --job 'Procedencia, tag, SHA-256, secretos, firma y SBOM' --job 'Humo en emulador' --job Lockfiles --job Resumen
```

Expected result: the `verify-apk` checks are green on that commit

**E3.3**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 50037829896 --workflow android.yml --commit 57d41a824d27ee029e9e4aececcc35aafb2a140a --job 'test (tests JVM)' --job 'privacy (frontera de privacidad)' --job 'i18n (textos ES/EN)' --job 'a11y (etiquetas de accesibilidad)'
```

Expected result: the run is green and belongs to that commit

**E3.4**, from `Protocolo_Raiz/tools/metric`:

```bash
node src/cli.ts verify --dir ../../evidence/e3/metric/ --deployments ../../deployments.json
```

Expected result: the value is recomputed from the archived events, which belong to the deployed Pool; offline

**E3.4**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 50014801182 --workflow metric.yml --commit 4468e5e58a7b61ae70b3384ddda752193cbbcad3 --job 'testnet (rango declarado, contra el relayer)'
```

Expected result: the run that compared it with the relayer is green

**E3.6**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx d69972df1fcdb344fde7bd6a805e9bcb65d06ee67d083197357ff9f350869f37 992a790ddee5e754ceb9c03c24dee7534381a532890d451973803f95561e7ad2 0efc581a0aed62d8031230778c29bed37aa1d1e9dab1ab06282e1b7994130edc 473336d1efd8b6004b7f0e634c7aafef65b9feff0c18955b76ef22d0ed3775ef da3939dadc9a4b09bcb52d47fdb53760fb4290a07894bf8d8b5ecff6ac488d64 3a82621352f7b58c0ceccdacfc2aa039eda0ea5fb5704a6f81369b3bb380c5d0 3c5ab27254b80c0e48421a0413ac5ee5473c22c8d5a2bf95b1ebc6d82095c5e7 eee0001c7f4190b96f373192e68fc6a69c466137b5dfc398bc29336d435f591d 1679c00c9f67bbfe5fe6ac0ca6aa7ea81121791b616c9aea3ed14891883a785c
```

Expected result: the script's transactions are on testnet and succeeded

</details>

### E4 · Documentation, TTL tool and release candidate

Repository [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · version [`v0.5.0-rc.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.5.0-rc.1) · commit [`6ae61b64c083825932f052b756cd07ff38c16605`](https://github.com/JuanWimmin/Protocolo_Raiz/commit/6ae61b64c083825932f052b756cd07ff38c16605)

| | What is checked | Where it is | How it is checked |
|---|---|---|---|
| E4.1 | The documentation is in `main` | [Documentation index (Spanish)](docs/README.md)<br>[Documentation index](docs/README.en.md)<br>[Architecture, with a diagram (Spanish)](docs/architecture.md)<br>[Contract reference (Spanish)](docs/contracts/reference.md)<br>[Relayer API (Spanish)](docs/relayer-api.md)<br>[Threat model (Spanish)](docs/threat-model.md)<br>[Data inventory (Spanish)](docs/data-inventory.md)<br>[SEP-10 and SEP-24 limits (Spanish)](docs/sep10-sep24-limits.md)<br>[Deployment and reproducibility (Spanish)](docs/deployment.md)<br>[How to onboard a territory (Spanish)](docs/onboarding-territorio.md)<br>[Limits (Spanish)](docs/limits.md)<br>[Limits](docs/limits.en.md) | Automatic |
| E4.2 | The TTL tool's CI is green, including the failure cases and the manifest completeness test | [`ttl` run, on the beta's commit](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50037830034)<br>[The tool and its tests (Spanish)](tools/ttl/README.md) | Automatic |
| E4.3 | Its testnet run has extension transactions | [Report: plan, submission and footprints (Spanish)](evidence/e4/ttl/REPORT.md)<br>[The transaction: 24 entries up to 120 days](https://stellar.expert/explorer/testnet/tx/c84c3533a1810a7dc1cc6c04994a653c6c94e4e08e00eca78e32924f720664c3)<br>[Key manifest](tools/ttl/ttl-manifest.json)<br>[The command, step by step (Spanish)](tools/ttl/README.md)<br>[`ttl-testnet` run](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50013691625) | Automatic |
| E4.4 | The release candidate, with its signed tag and notes, passes `verify-apk` | [Release `v0.5.0-rc.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.5.0-rc.1)<br>[`android-release` run: it built, signed and attested the APK](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50122311552)<br>[`verify-apk` run on the Release](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/50385199958) | Automatic |
| E4.5 | The release candidate passes the end-to-end checklist on a phone: payment, invitation, proposal, vote and execution | [The checklist, with the transaction of each step (Spanish)](docs/checklist-rc.md)<br>[The phone, the results and the screenshots (Spanish)](evidence/e4/device/README.md)<br>[The execution of the proposal](https://stellar.expert/explorer/testnet/tx/c5fb34abf9d13d5d14718b6bec03c6869e4aeac27b9b4463cefb8e583cc105c1) | Automatic<br>Person: only a person can look at what the phone shows |
| E4.6 | Video of the checklist, with Spanish and English subtitles *(complementary)* | [The video, 1 minute and 44 seconds](evidence/e4/device/lista-de-punta-a-punta.mp4)<br>[What is sped up and what is left out (Spanish)](evidence/e4/device/README.md) | Person: only a person can watch a video |

<details>
<summary>Commands to repeat it</summary>

**E4.1**, from `Protocolo_Raiz`:

```bash
python3 scripts/check_docs.py
```

Expected result: the links, commands and tests that the documents cite exist (`Documentación: OK`)

**E4.2**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 50037830034 --workflow ttl.yml --commit 57d41a824d27ee029e9e4aececcc35aafb2a140a --job ttl
```

Expected result: the run is green and belongs to that commit

**E4.3**, from `Protocolo_Raiz/tools/ttl`:

```bash
node src/cli.ts verify --dir ../../evidence/e4/ttl --deployments ../../deployments.json
```

Expected result: the plan, the submission and the report match each other and the deployment; offline (`el resultado de submit (complete) es de ese plan`)

**E4.3**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx c84c3533a1810a7dc1cc6c04994a653c6c94e4e08e00eca78e32924f720664c3
```

Expected result: the transaction is on testnet and succeeded

**E4.4**, from `Protocolo_Raiz`:

```bash
bash scripts/verify-tag.sh v0.5.0-rc.1
```

Expected result: a key in `allowed_signers` signs it, and it points to that commit on `main` (`6ae61b64c083825932f052b756cd07ff38c16605`)

**E4.4**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts release --repo JuanWimmin/Protocolo_Raiz --tag v0.5.0-rc.1
```

Expected result: the Release is published and immutable, and its files match the SHA-256 sums it publishes

**E4.4**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 50385199958 --workflow verify-apk.yml --commit 6ae61b64c083825932f052b756cd07ff38c16605 --job 'Tests de los verificadores' --job 'Procedencia, tag, SHA-256, secretos, firma y SBOM' --job 'Humo en emulador' --job Lockfiles --job Resumen
```

Expected result: the `verify-apk` checks are green on that commit

**E4.5**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx 7ff9b91ee7bc543f1186e0e89fe909fa11fce4e7c62475ac08df465517e4dfa2 9f2b26073e9c33053c0a6ee4b80b1d38066ad0d1c14c929fbc55c1e5021b56dc 9e3d0eb04c8df6a75a78750b3b8b0f7257bb608875decc7662ed1ff818c0b3df b77e9039f7bd50f6f4d6cc3e3efda54157da742c651e9a35eae3a97c34c884e9 be867bcff5de568dd03e6e3983edc8658fc5f54e14d5ef8df610d0405354d009 eba7f5d263a9e9c90908db9946078a4684bcf53d601138da93f3a37329eb57c4 e82eade3f669d03c813cbcf2452a6f3b2a8cd84a071eb693cd7f74245bbbb3af 56cd9a2a7e6358da27a346b43b5680058084a13962de9acc4994eb2dbfab727e c5fb34abf9d13d5d14718b6bec03c6869e4aeac27b9b4463cefb8e583cc105c1
```

Expected result: the transactions of the steps are on testnet and succeeded

</details>

## SOW 3

### D1 · Deferred payment contract and its specification

Repository [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · version [`v0.6.0-alpha.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.6.0-alpha.1) · commit [`82f32c067e970268537a4c69dbdd1c4345a9702f`](https://github.com/JuanWimmin/Protocolo_Raiz/commit/82f32c067e970268537a4c69dbdd1c4345a9702f)

| | What is checked | Where it is | How it is checked |
|---|---|---|---|
| D1.1 | The signed tag resolves to the commit's SHA | [Release `v0.6.0-alpha.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.6.0-alpha.1)<br>[`release` run](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52187536194) | Automatic |
| D1.2 | CI is green and lists the 52 `pocket` tests. Conservation: `conservation_over_random_sequences`. One redemption per key: `key_redeems_once`. Two merchants with envelopes of the same key: `two_merchants_one_paid_status_shows_winner`. Replay: `replay_other_pocket`, `replay_other_contract` and `replay_other_network`. Tampering: `tampered_merchant`, `tampered_amount`, `tampered_flag` and `tampered_key_index`. Cap: `amount_over_cap_rejected`. Expiry: `redeem_after_redeem_until` and `refund_at_redeem_until`. Contribution vectors: `contribution_vectors_v2` | [`contracts` run. Its summary lists the tests, and GitHub shows it to signed-in users](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52047009195)<br>[The code of the tests](contracts/pocket/src/test)<br>[How to run them (in Spanish)](docs/contracts/README.md) | Automatic |
| D1.3 | The specification is published, and its vectors give the same bytes in Node, in the contract (Rust, `envelope_fixture_v1_matches`) and in the app (Kotlin, `PocketVectorsTest`) | [Specification (in Spanish)](docs/protocol/pocket-envelope-v1.md)<br>[Vectors](contracts/vectors/pocket/envelope-v1.json)<br>[`pocket-vectors` run, in Node](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52047009240)<br>[`android` run, in Kotlin](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52047009199) | Automatic |
| D1.4 | The deployment manifest and the key inventory are at their path, and the deployed Wasm comes from the code | [`deployments.pocket.json`](deployments.pocket.json)<br>[Manifest](evidence/s3/d1/manifest.json)<br>[Key inventory](contracts/vectors/pocket/key-classes.json)<br>[What each contract stores and for how long (in Spanish)](docs/contracts/keys.md)<br>[`evidence` run, which rebuilds the Wasm](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52047009428) | Automatic |
| D1.5 | On testnet, an open pocket, an envelope redeemed by a third account and a refund after the deadline, with their events and the balances before and after of the payer, the merchant, the fund and the contract | [All three, with their events and balances (in Spanish)](evidence/s3/d1/REPORT.md)<br>[Opening the pocket](https://stellar.expert/explorer/testnet/tx/10e98dd3a993f81e1a3e209440c81c753fb8aa111c2f796c73eb574a596e9162)<br>[Redeeming an envelope](https://stellar.expert/explorer/testnet/tx/ba18111ee8301d52a56fa805cf8b90c2a5d7c360127bcee7e0c60486a975e4c7)<br>[Refunding the rest](https://stellar.expert/explorer/testnet/tx/9331390a33648c2bd8ede615f92fa12ce4aa989196dd85decf12ece67068c389) | Automatic |

**Contracts on testnet** (`Test SDF Network ; September 2015`):

- pocket: [`CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3`](https://stellar.expert/explorer/testnet/contract/CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3)

<details>
<summary>Commands to repeat it</summary>

**D1.1**, from `Protocolo_Raiz`:

```bash
bash scripts/verify-tag.sh v0.6.0-alpha.1
```

Expected result: a key in `allowed_signers` signs it, it points to that commit on `main`, and it is the version in `deployments.pocket.json` and in its manifest (`82f32c067e970268537a4c69dbdd1c4345a9702f`)

**D1.1**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts release --repo JuanWimmin/Protocolo_Raiz --tag v0.6.0-alpha.1
```

Expected result: the Release is published and immutable, and its files match the SHA-256 sums it publishes

**D1.2**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 52047009195 --workflow contracts.yml --commit 82f32c067e970268537a4c69dbdd1c4345a9702f --job test --job 'wasm (tamaño y SHA-256)'
```

Expected result: the run is green and belongs to that commit

**D1.3**, from `Protocolo_Raiz/tools/pocket-vectors`:

```bash
node src/cli.ts check
```

Expected result: the published file is, byte for byte, the one the code produces; offline

**D1.3**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 52047009240 --workflow pocket-vectors.yml --commit 82f32c067e970268537a4c69dbdd1c4345a9702f --job pocket-vectors
```

Expected result: the run is green and belongs to that commit

**D1.3**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 52047009199 --workflow android.yml --commit 82f32c067e970268537a4c69dbdd1c4345a9702f --job 'test (tests JVM)'
```

Expected result: the run is green and belongs to that commit

**D1.4**, from `Protocolo_Raiz/tools/evidence`:

```bash
node src/cli.ts verify-pocket --check
```

Expected result: the ID derives from the deployer and its salt, and the hash from the Wasm's bytes; offline (`todo cuadra`)

**D1.4**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 52047009428 --workflow evidence.yml --commit 82f32c067e970268537a4c69dbdd1c4345a9702f --job evidence --job 'verify-build de pocket / compilar y comparar'
```

Expected result: the Wasm, rebuilt in the pinned image, gives the hash in the manifest

**D1.5**, from `Protocolo_Raiz/tools/evidence`:

```bash
node src/cli.ts verify-pocket --check
```

Expected result: the events, the balances and the envelope's signature are recomputed from the archived transactions; offline (`todo cuadra`)

**D1.5**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx 10e98dd3a993f81e1a3e209440c81c753fb8aa111c2f796c73eb574a596e9162 ba18111ee8301d52a56fa805cf8b90c2a5d7c360127bcee7e0c60486a975e4c7 9331390a33648c2bd8ede615f92fa12ce4aa989196dd85decf12ece67068c389
```

Expected result: all three are on testnet and succeeded

</details>

### D2 · Gateway, attestation verifier and operator receipts

Repository [JuanWimmin/raiz-relayer](https://github.com/JuanWimmin/raiz-relayer) · version [`v0.6.0`](https://github.com/JuanWimmin/raiz-relayer/releases/tag/v0.6.0) · commit [`f68d3a1db6618879e5ee883b7557f222fb615070`](https://github.com/JuanWimmin/raiz-relayer/commit/f68d3a1db6618879e5ee883b7557f222fb615070)

| | What is checked | Where it is | How it is checked |
|---|---|---|---|
| D2.1 | The signed tag resolves to the commit's SHA, and the published image has its digest and its provenance | [Release `v0.6.0`](https://github.com/JuanWimmin/raiz-relayer/releases/tag/v0.6.0)<br>[`release` run](https://github.com/JuanWimmin/raiz-relayer/actions/runs/52201680945)<br>[Image digest](https://github.com/JuanWimmin/raiz-relayer/releases/download/v0.6.0/image-digest.txt) | Automatic |
| D2.2 | CI is green with the tests the SOW names. Restart in the middle of a settlement: `restart_mid_settlement_resumes_once`. The same envelope, repeated or at once: `duplicate_and_concurrent_same_envelope`. Another envelope of a redeemed key: `conflicting_envelope_reports_conflict`. Invalid envelopes, with no fee spent: `local_rejects_before_any_fee`. Race with another account: `race_with_other_submitter_single_payment`. Gateway without XLM: `fee_source_failure_then_other_gateway_settles`. Refused receipts: `receipt_refused_not_on_chain` and `receipt_refused_substitutions`. Verifier: `attest_vectors_*`, under a test root, and `attest_real_chain_*`, with the phones' chains | [`ci` run](https://github.com/JuanWimmin/raiz-relayer/actions/runs/52190246447)<br>[Test results, in JUnit format](https://github.com/JuanWimmin/raiz-relayer/releases/download/v0.6.0/junit.xml)<br>[Threat model, with the test for each claim (in Spanish)](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/threat-model.md)<br>[Claims report (claims in Spanish)](https://github.com/JuanWimmin/raiz-relayer/releases/download/v0.6.0/claims-report.json)<br>[Verifier vectors](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/vectors/raiz-attest-v1.json) | Automatic |
| D2.3 | On testnet, two envelopes of the same pocket: the relayer settled one, and the `raiz-relayer redeem` command settled the other, from a third account | [The one settled by the relayer](https://stellar.expert/explorer/testnet/tx/7a1b7907f584ff62afe59a0b40302b3c92cc87561cc763dff6d044934e19cbb9)<br>[The one settled by the CLI](https://stellar.expert/explorer/testnet/tx/d60afc20842a61f7808a52f425932626f24d6f5d150ccc235fbcbfcfa9d4ae53)<br>[The pocket, both envelopes and who paid each fee](evidence/s3/d2/settlements.json) | Automatic |
| D2.4 | The verifier's output, in JSON, for one key of each test phone: moto g04, level B; Samsung Galaxy Tab S10 FE, level B; OPPO CPH2759, level A | [How it was made and how to repeat it (in Spanish)](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/evidencia/attest_2026-12-26/README.md)<br>[moto g04](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/evidencia/attest_2026-12-26/moto-g04.json)<br>[Samsung Galaxy Tab S10 FE](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/evidencia/attest_2026-12-26/samsung-tab-s10-fe.json)<br>[OPPO CPH2759](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/evidencia/attest_2026-12-26/oppo-cph2759.json)<br>[What the verifier checks (in Spanish)](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/attestation.md) | Automatic |

<details>
<summary>Commands to repeat it</summary>

**D2.1**, from `raiz-relayer`:

```bash
bash scripts/verify-tag.sh v0.6.0
```

Expected result: a key in `allowed_signers` signs it, and it points to that commit on `main` (`f68d3a1db6618879e5ee883b7557f222fb615070`)

**D2.1**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts release --repo JuanWimmin/raiz-relayer --tag v0.6.0
```

Expected result: the Release is published and immutable, and its files match the SHA-256 sums it publishes

**D2.1**, from `raiz-relayer`:

```bash
gh attestation verify oci://ghcr.io/juanwimmin/raiz-relayer@sha256:53ae46672832a2c7aa6af7a88f861b0fc668f6925da272b2c109a5af3560bf4e --repo JuanWimmin/raiz-relayer --signer-workflow JuanWimmin/raiz-relayer/.github/workflows/release.yml --source-ref refs/tags/v0.6.0
```

Expected result: that workflow signs the image's provenance, for that tag

**D2.2**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/raiz-relayer --id 52190246447 --workflow ci.yml --commit f68d3a1db6618879e5ee883b7557f222fb615070 --job 'typecheck + test' --job 'docker build'
```

Expected result: the run is green and belongs to that commit

**D2.2**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts claims --repo JuanWimmin/raiz-relayer --tag v0.6.0 --commit f68d3a1db6618879e5ee883b7557f222fb615070
```

Expected result: every claim in that commit's model has a test that passed

**D2.3**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx 7a1b7907f584ff62afe59a0b40302b3c92cc87561cc763dff6d044934e19cbb9 d60afc20842a61f7808a52f425932626f24d6f5d150ccc235fbcbfcfa9d4ae53
```

Expected result: both are on testnet and succeeded

**D2.4**, from `raiz-relayer`:

```bash
node node_modules/tsx/dist/cli.mjs src/cli.ts attest verify docs/evidencia/attest_2026-12-26/moto-g04.bundle --challenge c4b9531e67444e89ff6c8e8cbd10cee993ca9fc4f7c3ecf8fb8320882e1079ca --app com.raiz.sondeo:5f86cdccf5b1b5436cb943c4431650c7d183943ae76ce30013e2e364268ba36a --at 2026-12-27T03:21:23.965Z --revocation-list docs/evidencia/attest_2026-12-26/revocation-list.json
```

Expected result: level B, with the report's date and revocation list; it needs "npm ci" in that folder (`"result": "B"`)

**D2.4**, from `raiz-relayer`:

```bash
node node_modules/tsx/dist/cli.mjs src/cli.ts attest verify docs/evidencia/attest_2026-12-26/samsung-tab-s10-fe.bundle --challenge c4b9531e67444e89ff6c8e8cbd10cee993ca9fc4f7c3ecf8fb8320882e1079ca --app com.raiz.sondeo:5f86cdccf5b1b5436cb943c4431650c7d183943ae76ce30013e2e364268ba36a --at 2026-12-27T03:21:23.948Z --revocation-list docs/evidencia/attest_2026-12-26/revocation-list.json
```

Expected result: level B, with the report's date and revocation list; it needs "npm ci" in that folder (`"result": "B"`)

**D2.4**, from `raiz-relayer`:

```bash
node node_modules/tsx/dist/cli.mjs src/cli.ts attest verify docs/evidencia/attest_2026-12-26/oppo-cph2759.bundle --challenge c4b9531e67444e89ff6c8e8cbd10cee993ca9fc4f7c3ecf8fb8320882e1079ca --app com.raiz.sondeo:5f86cdccf5b1b5436cb943c4431650c7d183943ae76ce30013e2e364268ba36a --at 2026-12-27T03:21:24.049Z --revocation-list docs/evidencia/attest_2026-12-26/revocation-list.json
```

Expected result: level A, with the report's date and revocation list; it needs "npm ci" in that folder (`"result": "A"`)

</details>

### D3 · Offline payment and collection in the app

Repository [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · version [`v0.6.0-beta.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.6.0-beta.1) · commit [`371c796a69f53d005ebb6db5880b2c7295628eef`](https://github.com/JuanWimmin/Protocolo_Raiz/commit/371c796a69f53d005ebb6db5880b2c7295628eef)

| | What is checked | Where it is | How it is checked |
|---|---|---|---|
| D3.1 | The signed tag resolves to the commit's SHA | [Release `v0.6.0-beta.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.6.0-beta.1)<br>[`android-release` run: it built, signed and attested the APK](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52449828006) | Automatic |
| D3.2 | The Release passes `verify-apk`: provenance, signed tag, SHA-256, no secrets, lockfiles, SBOM, install and smoke test | [`verify-apk` run on the Release](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52456670225)<br>[What it checks and how to repeat it (Spanish)](docs/release.md) | Automatic |
| D3.3 | CI is green with the 733 offline payment tests. States of a pocket and of a payment: `PocketStatesTest`. The envelope, byte for byte: `PocketVectorsTest`. A receipt for another pocket or key: `ReceiptCheckTest`. Envelopes already seen, also after a restart: `PocketStoreTest`. Expiry, and no ledger estimate: `OfflineReaderPhoneTest`. Spanish and English texts: `StringResourcesTest`. Accessibility labels: `PocketA11yTest`, `EnvelopeInboxA11yTest` and `ReceiveEnvelopeA11yTest`. What the QR carries: `EnvelopePrivacyTest` | [`android` run. Its summary lists the tests one by one, and GitHub shows it to signed-in users](https://github.com/JuanWimmin/Protocolo_Raiz/actions/runs/52443967615)<br>[The whole journey, with a fake network](android/app/src/test/java/com/raiz/app/data/pocket/PocketJourneyTest.kt)<br>[The vectors shared by the app, the contract and the relayer](contracts/vectors/pocket) | Automatic |
| D3.4 | Between a phone and a tablet, a payment signed in airplane mode was accepted offline and settled on testnet once the signal came back. A third account settled another from a terminal. Settling the first one again is rejected: its key has already paid. With a passkey wallet, on the phone alone, money was also set aside and a payment signed in airplane mode was settled | [The report: what happened at each step (Spanish)](evidence/s3/d3/device/README.md#guion-y-resultados)<br>[Setting the money aside](https://stellar.expert/explorer/testnet/tx/1e8474beba8d501fd0a4b802e691ac9fdbeb67a414b68371c894a3d4d2e6bd72)<br>[The payment that settled by itself once the signal came back](https://stellar.expert/explorer/testnet/tx/fb11115a56dfa75617e625dcaa37a41cba79d03cfc19712bffd6003ea1dd2323)<br>[The one settled by the third account](https://stellar.expert/explorer/testnet/tx/c9078bbbe3b7175ae82b86713b20e663c113ef9f906e6174b8ffc931a3183279)<br>[The contract rejects the second settlement (Spanish)](evidence/s3/d3/device/reuso.txt)<br>[The test that repeats that rejection, `key_redeems_once`](contracts/pocket/src/test/redeem.rs)<br>[Setting the money aside with a passkey](https://stellar.expert/explorer/testnet/tx/08c160610826d22075d21e11865d6c5a6f96144a0b16c96ffc18f57707ddb308)<br>[The payment made with that money](https://stellar.expert/explorer/testnet/tx/71c01474431b6ccfc70cfd91f795b41f9a099092a296adca2e70cc6479c3f4b2)<br>[Both devices, with no network](evidence/s3/d3/device/sin-red.json) | Automatic<br>Person: only a person can look at the airplane mode, the rejection and the screens |
| D3.5 | A report per device: model, Android version, Keystore feature flags, the verifier's decision on the payer's keys, the second-signature test and the limits. A Samsung tablet collected instead of the SOW's Redmi Note 13, which the team no longer has | [Both devices and their keys (Spanish)](evidence/s3/d3/device/README.md#los-aparatos-y-la-app)<br>[What was not tested, and limits (Spanish)](evidence/s3/d3/device/README.md#lo-que-no-se-probó-y-límites)<br>[The test script (Spanish)](docs/checklist-offline.md)<br>[The second-signature test](android/app/src/androidTest/java/com/raiz/app/data/pocket/SecondSignatureTest.kt)<br>[The QR of the first payment: it carries the signed receipt, with the level](evidence/s3/d3/device/pago-1.txt) | Automatic<br>Person: the rest came from two devices, and repeating it needs two as well |
| D3.6 | Screenshots of the pocket, payment and collection flows | [The screenshots, by flow (Spanish)](evidence/s3/d3/device/README.md#capturas)<br>[The files](evidence/s3/d3/device/capturas) | Person: only a person can look at what a screen shows |

<details>
<summary>Commands to repeat it</summary>

**D3.1**, from `Protocolo_Raiz`:

```bash
bash scripts/verify-tag.sh v0.6.0-beta.1
```

Expected result: a key in `allowed_signers` signs it, and it points to that commit on `main` (`371c796a69f53d005ebb6db5880b2c7295628eef`)

**D3.1**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts release --repo JuanWimmin/Protocolo_Raiz --tag v0.6.0-beta.1
```

Expected result: the Release is published and immutable, and its files match the SHA-256 sums it publishes

**D3.2**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 52456670225 --workflow verify-apk.yml --commit 371c796a69f53d005ebb6db5880b2c7295628eef --job 'Tests de los verificadores' --job 'Procedencia, tag, SHA-256, secretos, firma y SBOM' --job 'Humo en emulador' --job Lockfiles --job Resumen
```

Expected result: the `verify-apk` checks are green on that commit

**D3.3**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/Protocolo_Raiz --id 52443967615 --workflow android.yml --commit 371c796a69f53d005ebb6db5880b2c7295628eef --job 'test (tests JVM)' --job 'privacy (frontera de privacidad)' --job 'i18n (textos ES/EN)' --job 'a11y (etiquetas de accesibilidad)'
```

Expected result: the run is green and belongs to that commit

**D3.4**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts tx 1e8474beba8d501fd0a4b802e691ac9fdbeb67a414b68371c894a3d4d2e6bd72 fb11115a56dfa75617e625dcaa37a41cba79d03cfc19712bffd6003ea1dd2323 c9078bbbe3b7175ae82b86713b20e663c113ef9f906e6174b8ffc931a3183279 08c160610826d22075d21e11865d6c5a6f96144a0b16c96ffc18f57707ddb308 71c01474431b6ccfc70cfd91f795b41f9a099092a296adca2e70cc6479c3f4b2
```

Expected result: all of them are on testnet and succeeded

**D3.5**, from `Protocolo_Raiz/tools/pocket-vectors`:

```bash
node src/cli.ts read ../../evidence/s3/d3/device/pago-1.txt
```

Expected result: the receipt RAÍZ signed gives level B to the key that paid, and both signatures are good; offline. It needs `npm ci` in that folder (`nivel B`)

</details>

## How to repeat all of it

You need Node 24, Python 3, `git`, `bash` and a signed-in `gh`.
Clone both repositories into the same folder, with their tags, and run this from `Protocolo_Raiz`:

```bash
for tool in evidence metric ttl pocket-vectors; do (cd tools/$tool && npm ci --ignore-scripts); done
node tools/acceptance/src/cli.ts verify --relayer ../raiz-relayer
```
