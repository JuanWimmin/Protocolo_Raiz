# RAÍZ documentation

In Spanish: [README.md](README.md).

RAÍZ takes payments for merchants on the Stellar test network. Payers can add a 2 % contribution to the fund of the territory, and the residents who hold a credential decide how it is spent.

**Testnet only, no security audit, not suitable for real money.**

The project is two repositories. This one has the contracts, the app and the tools. The relayer, the service that signs for whoever operates RAÍZ, is in [raiz-relayer](https://github.com/JuanWimmin/raiz-relayer) and has its own documentation.

The documents are in Spanish, except where this page says otherwise.

## Where to start

- **If you review the delivery:** read [architecture.md](architecture.md) to learn what there is, and [limits.en.md](limits.en.md) (English) to learn what is not claimed. Then [EVIDENCE.en.md](../EVIDENCE.en.md) (English) says what is checked, where it is and with which command, and [threat-model.md](threat-model.md), what is promised and which test proves it.
- **If you want to set up a territory:** before you decide, read [limits.en.md](limits.en.md) (English) and [data-inventory.md](data-inventory.md), which says what becomes public. Then follow [onboarding-territorio.md](onboarding-territorio.md). To deploy your own contracts and your own relayer, see [deployment.md](deployment.md).
- **If you operate a deployment:** [contracts/roles.md](contracts/roles.md) has the admin procedures; [ttl.md](ttl.md), how to keep the contracts alive; and the [relayer manual](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md), the rest.
- **If you want to collect offline payments on your own:** [gateway.md](gateway.md) says how to run your own gateway and check the phones, without depending on RAÍZ's server.
- **If you are going to change the code:** start with [CONTRIBUTING.md](../CONTRIBUTING.md) and [architecture.md](architecture.md). For the contracts, [contracts/README.md](contracts/README.md). To build the app, [the README](../README.md#3-app-android).

## Current

These documents describe version 2.

| Document | What it is |
|---|---|
| [architecture.md](architecture.md) | The parts, who signs what, where each piece of data is kept and the main flows |
| [limits.en.md](limits.en.md) (English) and [limits.md](limits.md) | What RAÍZ does not do, does not guarantee or does not protect |
| [threat-model.md](threat-model.md) | Who can attack and how far they get, offline payments threat by threat, each promise with the test that proves it, and the ones without a test |
| [data-inventory.md](data-inventory.md) | What data is on the chain, in the relayer, on the phone and in other services, how long it lasts and how it is deleted |
| [contracts/README.md](contracts/README.md) | The contracts: what each one does, how they call each other and how to build them |
| [contracts/reference.md](contracts/reference.md) | Every function, event and error of the contracts |
| [contracts/keys.md](contracts/keys.md) | What each contract stores and for how long |
| [contracts/roles.md](contracts/roles.md) | What the admin and the operator can do, how to change the operator and how to upgrade a contract |
| [contracts/limits.md](contracts/limits.md) | The limits of the contracts, each with its value and its test |
| [protocol/pocket-envelope-v1.md](protocol/pocket-envelope-v1.md) | The specification of deferred payments: what is signed, what the `pocket` contract does and what a merchant checks without signal |
| [relayer-api.md](relayer-api.md) | The routes of the relayer, with their errors and quotas. It is a copy, pinned to a commit of its repository |
| [gateway.md](gateway.md) | How to collect an offline payment from a terminal, run your own gateway and find out the level of a phone |
| [onboarding-territorio.md](onboarding-territorio.md) | The steps to set up a territory, with its merchants and residents |
| [consent/README.md](consent/README.md) | The consent a merchant accepts and how a new version is published |
| [metric.md](metric.md) | What share of the payments carries a contribution, how it is measured and how to compute it again |
| [sep10-sep24-limits.md](sep10-sep24-limits.md) | The deposit with the test anchor: what the app does, what it does not do and what production would need |
| [ttl.md](ttl.md) | How the contracts are kept alive, who pays and how much it costs |
| [deployment.md](deployment.md) | From the commit to the deployment of the contracts, the relayer and the app, and how to check it |
| [release.md](release.md) | How a tag is signed and how a Release is published |
| [checklist-rc.md](checklist-rc.md) | The full walk through the app on a phone, step by step, with the transaction of each one |
| [checklist-offline.md](checklist-offline.md) | The offline payment with two phones in airplane mode, step by step |
| [notas-0.5.0.md](notas-0.5.0.md#in-english) (Spanish and English) | The notes of app 0.5.0: what is new, how to install it and a quick test |
| [notas-0.5.1.md](notas-0.5.1.md#in-english) (Spanish and English) | The notes of app 0.5.1, which fixes the location in merchant registration |
| [notas-0.6.0.md](notas-0.6.0.md#in-english) (Spanish and English) | The notes of app 0.6.0, which pays offline |
| [raiz_mapbox_setup.md](raiz_mapbox_setup.md) | How to get the Mapbox token needed to see the map in the app |

Each tool has its document next to the code or in this folder:

| Tool | What it does | Document |
|---|---|---|
| `tools/evidence` | Deploys the contracts and checks the evidence of the deployment | [tools/evidence/README.md](../tools/evidence/README.md) |
| `tools/ttl` | Extends the life of what the contracts store | [tools/ttl/README.md](../tools/ttl/README.md) |
| `tools/acceptance` | Builds the evidence index and checks it | [tools/acceptance/README.md](../tools/acceptance/README.md) |
| `tools/seed` | Registers a territory with its merchants | [onboarding-territorio.md](onboarding-territorio.md) |
| `tools/metric` | Computes the contribution metric from the chain | [metric.md](metric.md) |
| `tools/pocket-vectors` | Generates the test vectors of deferred payments and checks them. It also reads a payment and checks its signatures | [protocol/pocket-envelope-v1.md](protocol/pocket-envelope-v1.md#11-vectores) |

The links, the commands and the tests that these documents cite are checked on every pull request, with [`scripts/check_docs.py`](../scripts/check_docs.py).

## Historical

Kept as a record. It describes version 1 or earlier plans, **it is not updated and it does not help to understand version 2**.

| Document | What it is |
|---|---|
| [ARQUITECTURA_TECNICA.md](ARQUITECTURA_TECNICA.md) | The architecture of version 1 |
| [raiz_v2_spec_contratos.md](raiz_v2_spec_contratos.md) and [RaizModels.kt](RaizModels.kt) | The specification of the version 1 contracts and their Kotlin models. The "v2" in the name is older than today's version 2 |
| [evidencia_sow/](evidencia_sow/README.en.md) (English) | The evidence of the first SOW, with its screenshots and videos |
| [PLAN_CLAUDE_CODE_SOW.md](PLAN_CLAUDE_CODE_SOW.md) | The work plan of the first SOW |
| [ESTADO_PROYECTO_2026-07-31.md](ESTADO_PROYECTO_2026-07-31.md) and [REVISION_2026-08-27.md](REVISION_2026-08-27.md) | Two reviews of version 1 |
| [NuevaPropuesta/](NuevaPropuesta) | Proposals from July and August 2026 for what would come next |
| [raiz_prompt_claude_code.md](raiz_prompt_claude_code.md) | The brief the project started with, at a hackathon |
| [pre_vistas/](pre_vistas) and [passport_design_reference.png](passport_design_reference.png) | Screen sketches |
| [presentacion/](presentacion) | Presentations of the project |

## When a document cites "el plan"

Numbers such as 9.4 or D-24 belong to the SOW 2 work plan, which is not in the repository. You do not need it to understand these documents.
