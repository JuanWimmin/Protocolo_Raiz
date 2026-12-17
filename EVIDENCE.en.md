<!-- Generado de evidence/index.json por tools/acceptance (`node src/cli.ts render`). No se edita a mano. -->

# RAÍZ SOW 2 evidence

[Español](EVIDENCE.md)

> Testnet only, unaudited, not fit for real money.

One row per check in the SOW 2 acceptance table (section 6.1). CI re-checks the “Automatic” rows with the commands listed under each table. The “Person” rows need someone to look at them.

## E1 · Durable relayer state and residency by invitation code

Repository [JuanWimmin/raiz-relayer](https://github.com/JuanWimmin/raiz-relayer) · version `v0.4.0` (not published yet)

| | What is checked | Where it is | How it is checked |
|---|---|---|---|
| E1.1 | The signed tag resolves to the commit's SHA |  | **Pending**: the tag is still to be signed; the code is commit `aed197e` |
| E1.2 | CI is green on that commit: types, tests and image build | [`ci` run](https://github.com/JuanWimmin/raiz-relayer/actions/runs/48396322478) | Automatic |
| E1.3 | Every threat-model claim has a named test that passes, including the four durability tests |  | **Pending**: the report is attached to the Release, which comes with the tag |
| E1.4 | The Compose boot test against testnet is green | [`compose-boot` run](https://github.com/JuanWimmin/raiz-relayer/actions/runs/48396322452)<br>[Compose file](https://github.com/JuanWimmin/raiz-relayer/blob/aed197e02c4694351f30f71f8d2cb6e7bf2ac507/compose.yaml)<br>[Deployment interface](https://github.com/JuanWimmin/raiz-relayer/blob/aed197e02c4694351f30f71f8d2cb6e7bf2ac507/docs/deployment.md) | Automatic |
| E1.5 | The container image is published with its digest and provenance |  | **Pending**: the tag's workflow publishes the image |
| E1.6 | A credential issued on testnet with a redeemed code *(complementary)* |  | **Pending**: the tag's workflow does it, using the published image |
| E1.7 | License, notices, security policy and reproducible build in `main` of both repositories | [Relayer: LICENSE](https://github.com/JuanWimmin/raiz-relayer/blob/main/LICENSE)<br>[NOTICE](https://github.com/JuanWimmin/raiz-relayer/blob/main/NOTICE)<br>[SECURITY.md](https://github.com/JuanWimmin/raiz-relayer/blob/main/SECURITY.md)<br>[Reproducible build](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/build.md)<br>[App and contracts: LICENSE](LICENSE)<br>[NOTICE](NOTICE)<br>[SECURITY.md](SECURITY.md) | Automatic: the links open |

<details>
<summary>Commands to repeat it</summary>

**E1.2**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/raiz-relayer --id 48396322478 --workflow ci.yml --commit aed197e02c4694351f30f71f8d2cb6e7bf2ac507 --job 'typecheck + test' --job 'docker build'
```

Expected result: the run is green and belongs to that commit

**E1.4**, from `Protocolo_Raiz/tools/acceptance`:

```bash
node src/cli.ts run --repo JuanWimmin/raiz-relayer --id 48396322452 --workflow compose-boot.yml --commit aed197e02c4694351f30f71f8d2cb6e7bf2ac507 --job 'arranque con Compose (testnet, sin secretos)'
```

Expected result: the run is green and belongs to that commit

</details>

## E2 · v2 contracts

Repository [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · version `v0.5.0-alpha.1` (not published yet)

| | What is checked | Where it is | How it is checked |
|---|---|---|---|
| E2.1 | The signed tag resolves to the commit's SHA |  | **Pending**: the tag is signed on the commit that brings the deployment |
| E2.2 | The manifest and `deployments.json` are at their path, with the v2 contract IDs | [Manifest](manifest.json)<br>[`deployments.json`](deployments.json)<br>[Deployment report (in Spanish)](evidence/e2/REPORT.md) | Automatic |
| E2.3 | CI is green: payment vectors, contribution binding, revocation, upgrade and TTL |  | **Pending**: the run on the tagged commit will be linked |
| E2.4 | Two testnet payments, without a contribution and with 2%: the merchant receives P and the fund receives c, in the events and in the balances | [Both payments, with their events and balances (in Spanish)](evidence/e2/REPORT.md)<br>[Payment with the 2%](https://stellar.expert/explorer/testnet/tx/9f02fee8dd2be3db099c86ffb316f45f1cdc2e14a99dfcb7e1c584f86df6da6c)<br>[Payment without a contribution](https://stellar.expert/explorer/testnet/tx/8f200af1757cc0d5e66b09ab650c5dd169b97777ab18459ae4dfb662b553b60d) | Automatic |
| E2.5 | Every storage key is listed with its durability and life cycle | [Keys and TTL](docs/contracts/keys.md)<br>[Classes declared by the code](contracts/key-classes.json) | Automatic: the links open |

**v2 contracts on testnet** (`Test SDF Network ; September 2015`):

- pool: [`CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N`](https://stellar.expert/explorer/testnet/contract/CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N)
- governance: [`CAH4G6PX3GIKUJ5XQ3XOCQ5SV4VL4VFFUQXPDESCDIU5MQDWSAESFYVS`](https://stellar.expert/explorer/testnet/contract/CAH4G6PX3GIKUJ5XQ3XOCQ5SV4VL4VFFUQXPDESCDIU5MQDWSAESFYVS)
- treasury: [`CC5KGCOMIRC4CM5V4BBOAEJ2D2W4A3WQNI7KUZPMTTYKC436XJZVRAUA`](https://stellar.expert/explorer/testnet/contract/CC5KGCOMIRC4CM5V4BBOAEJ2D2W4A3WQNI7KUZPMTTYKC436XJZVRAUA)
- rewards: [`CAVS33D7LB56FXQBHMVLNKSOKMZBOTHNFC2QXGXWNJXPE2OSKJXHULWQ`](https://stellar.expert/explorer/testnet/contract/CAVS33D7LB56FXQBHMVLNKSOKMZBOTHNFC2QXGXWNJXPE2OSKJXHULWQ)
- yield_adapter: [`CACGUKZJXGLKJGUHAIVIP24MCK3AH56G5RRXXNHP6WKUQNV4454G5QRX`](https://stellar.expert/explorer/testnet/contract/CACGUKZJXGLKJGUHAIVIP24MCK3AH56G5RRXXNHP6WKUQNV4454G5QRX)

<details>
<summary>Commands to repeat it</summary>

**E2.2**, from `Protocolo_Raiz/tools/evidence`:

```bash
node src/cli.ts verify --check
```

Expected result: the IDs derive from the deployer and its salt, and the hashes from each Wasm's bytes; offline (`todo cuadra`)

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

## E3 · Territory-ready app

Repository [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · version `v0.5.0-beta.1` (not published yet)

| | What is checked | Where it is | How it is checked |
|---|---|---|---|
| E3.1 | The signed tag resolves to the commit's SHA |  | **Pending**: the beta tag is still to come |
| E3.2 | The Release passes `verify-apk`: provenance, signed tag, SHA-256, no secrets, lockfiles, SBOM, install and smoke test |  | **Pending**: comes with the beta Release |
| E3.3 | CI is green: privacy boundary, contribution binding, and Spanish and English texts |  | **Pending**: the run on the tagged commit will be linked |
| E3.4 | The metric script gives, from the chain, the same value as the panel |  | **Pending**: measured once v2 is deployed |
| E3.5 | Synthetic La Candelaria fixture and the protocol to onboard a territory | [Fixture](fixtures/la-candelaria.testnet.json)<br>[Onboarding protocol (Spanish)](docs/onboarding-territorio.md) | Automatic: the links open |
| E3.6 | The app runs on a physical phone: model, Android version, script, results and limits |  | **Pending**: recorded with the beta installed |
| E3.7 | Screenshots of the invitation, the consent, the contribution control and the receipt |  | **Pending**: taken with the beta installed |

## E4 · Documentation, TTL tool and release candidate

Repository [JuanWimmin/Protocolo_Raiz](https://github.com/JuanWimmin/Protocolo_Raiz) · version `v0.5.0-rc.1` (not published yet)

| | What is checked | Where it is | How it is checked |
|---|---|---|---|
| E4.1 | The documentation is in `main` |  | **Pending**: the `docs/` index is still to come |
| E4.2 | The TTL tool's CI is green, including the failure cases and the manifest completeness test |  | **Pending**: the run on the tagged commit will be linked |
| E4.3 | Its testnet run has extension transactions |  | **Pending**: runs once v2 is deployed |
| E4.4 | The release candidate, with its signed tag and notes, passes `verify-apk` |  | **Pending**: the release candidate is still to come |
| E4.5 | The release candidate passes the end-to-end checklist on a phone: payment, invitation, proposal, vote and execution |  | **Pending**: the release candidate is still to come |
| E4.6 | Video of the checklist, with Spanish and English subtitles *(complementary)* |  | **Pending**: recorded along with the checklist |

## How to repeat all of it

You need Node 24, Python 3, `git`, `bash` and a signed-in `gh`.
Clone both repositories into the same folder, with their tags, and run this from `Protocolo_Raiz`:

```bash
for tool in evidence metric ttl; do (cd tools/$tool && npm ci --ignore-scripts); done
node tools/acceptance/src/cli.ts verify --relayer ../raiz-relayer
```
