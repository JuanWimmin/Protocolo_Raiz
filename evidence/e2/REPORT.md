# Evidencia del despliegue de RAÍZ v2

Generado por `tools/evidence` (`npm run verify`) a partir de `manifest.json`, `deployments.json` y los archivos de `evidence/e2/`, sin red. verify solo lo escribe si pasan todas sus comprobaciones; cada frase dice algo que comprobó verify, y lo que no se puede comprobar sin red va rotulado como no verificado. No se edita a mano: `npm run verify -- --check` falla si no coincide con lo que generan esos archivos.

## Red y versión

| Campo | Valor | Comprobación |
|---|---|---|
| Red | testnet | verify solo acepta testnet; deployments.json dice lo mismo |
| Passphrase | `Test SDF Network ; September 2015` | la de testnet; con ella se recalcula el hash de cada sobre y se derivan los IDs; deployments.json dice lo mismo |
| Release | `v0.5.0-alpha.1` | los salts de los cinco contratos salen de él; deployments.json dice lo mismo |
| Commit | `a22ea099f012b031b03a79e3d44cf14308c3a671` | no verificado por verify: evidence.yml compila ese commit y compara los Wasm con los del manifiesto |
| Imagen de compilación | `docker.io/stellar/stellar-cli@sha256:64719baf40d73d2eaada518b3e8e71612324716fb199966a4d82ee602af05fe3` | no verificado por verify: evidence.yml exige que `contracts/scripts/build-wasm.sh` de ese commit la dé, y compila con ella |
| stellar-cli | `30.0.1` | no verificado por verify: evidence.yml exige que `contracts/scripts/build-wasm.sh` de ese commit dé esa versión |
| Comando de compilación | `cd contracts && stellar contract build --locked --image docker.io/stellar/stellar-cli@sha256:64719baf40d73d2eaada518b3e8e71612324716fb199966a4d82ee602af05fe3 --out-dir wasm-out` | no verificado por verify: evidence.yml exige que `contracts/scripts/build-wasm.sh` de ese commit dé esa orden |
| Desplegador (cuenta de un solo uso) | `GCNYHF7YUCNKK5HCNPWFOM4OC2FUNIEDETSW4BA2ZA4KL54WARHRZH6P` | origina las subidas y los despliegues, con una sola firma, la suya, y los cinco IDs se derivan de él; que sea de un solo uso no se puede comprobar (no verificado) |
| Administrador | `GA7MJL66BUIV7YFCAFHCIXMZXCTMITH4DBZXOOOOJRMKSDEHEKHX73IC` | es el argumento admin de los cinco constructores en los sobres de despliegue; deployments.json dice lo mismo |
| Operador | `GAQRE4SSI23EZZ7VXRNCSYOXAHPKFJWZIYUG775HSGIELBGU7C3TMSEX` | es el argumento operator de los constructores del Pool, Governance y Rewards en los sobres, y origina el registro del territorio y de los comercios; deployments.json dice lo mismo |
| SHA-256 de `contracts/key-classes.json` | `df85ee26fa27a96f6c2dc9d846d62a111ecbc9e56dc75caf3bc6119a7a85137b` | no verificado: lo anota deploy |

## Contratos

Cada ID se deriva del desplegador, de su salt (SHA-256("raiz/v2/<contrato>/<release>")) y de la passphrase, y es la dirección que devolvió su transacción de despliegue. El SHA-256 y el tamaño son los de los bytes del Wasm que van en el sobre de su subida, que devolvió ese hash; el despliegue usa ese Wasm, y los argumentos de cada constructor en el sobre son los del manifiesto, que enlazan los cinco contratos entre sí, con el admin, el operador, el activo y el pool de Blend, como pide la sección 4. deployments.json dice los mismos IDs y hashes.

| Contrato | ID | SHA-256 del Wasm | Tamaño |
|---|---|---|---|
| pool | [`CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N`](https://stellar.expert/explorer/testnet/contract/CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N) | `9ffbcce1dd6047bafc6400ec05b5afd3d880697c12a31b160e014b49a1ce6068` | 19 290 bytes |
| governance | [`CAH4G6PX3GIKUJ5XQ3XOCQ5SV4VL4VFFUQXPDESCDIU5MQDWSAESFYVS`](https://stellar.expert/explorer/testnet/contract/CAH4G6PX3GIKUJ5XQ3XOCQ5SV4VL4VFFUQXPDESCDIU5MQDWSAESFYVS) | `7f0694d1dc80245f77e11314e08717df7312ea0efc32ad6eb9b9c8da788a5ff9` | 15 292 bytes |
| treasury | [`CC5KGCOMIRC4CM5V4BBOAEJ2D2W4A3WQNI7KUZPMTTYKC436XJZVRAUA`](https://stellar.expert/explorer/testnet/contract/CC5KGCOMIRC4CM5V4BBOAEJ2D2W4A3WQNI7KUZPMTTYKC436XJZVRAUA) | `58cfd5697333b022c506174f9653874a5942651599f43af4d2aff63f2310acf0` | 8 682 bytes |
| rewards | [`CAVS33D7LB56FXQBHMVLNKSOKMZBOTHNFC2QXGXWNJXPE2OSKJXHULWQ`](https://stellar.expert/explorer/testnet/contract/CAVS33D7LB56FXQBHMVLNKSOKMZBOTHNFC2QXGXWNJXPE2OSKJXHULWQ) | `019515863a531000c0b2f18b822e50b556e31236877b15a9e0f336c041bb1ec7` | 11 084 bytes |
| yield_adapter | [`CACGUKZJXGLKJGUHAIVIP24MCK3AH56G5RRXXNHP6WKUQNV4454G5QRX`](https://stellar.expert/explorer/testnet/contract/CACGUKZJXGLKJGUHAIVIP24MCK3AH56G5RRXXNHP6WKUQNV4454G5QRX) | `6ee27b00c98f007193620347bf330ad3c76da5daff302c4bacc6d204d70ba470` | 15 375 bytes |

## Activo y Blend

- Contrato del activo: [`CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU`](https://stellar.expert/explorer/testnet/contract/CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU), código `USDC`, emisor `GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56`. La dirección del contrato se deriva de `USDC:GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56` y la passphrase; es el argumento asset del Pool y del adaptador, y el asset de cada evento `payment_v2`.
- Pool de Blend: `CCEBVDYM32YNYCVNRXQKDFFPISJJCV557CDZEIRBEE4NCV4KHPQ44HGF`. Es el argumento blend_pool del constructor del adaptador; que sea el pool de Blend no se puede comprobar sin red (no verificado).
- Procedencia de las direcciones de Blend: https://github.com/blend-capital/blend-utils, archivo `testnet.contracts.json`, commit `3e719416a3c8c3ada8cc1e82ac088953c087205d` (https://github.com/blend-capital/blend-utils/blob/3e719416a3c8c3ada8cc1e82ac088953c087205d/testnet.contracts.json). verify solo comprueba que la URL es la de ese repositorio, ese commit y ese archivo; que las direcciones salgan de ahí no se puede comprobar sin red (no verificado).

## Siembra

- Territorio `e2-evidencia` ("Evidencia E2"), id `acada1e77fe236a686887b36bd14d022a342767cded2d678840ba9225b445006` = SHA-256("raiz/territory/e2-evidencia"). Lo registra `register_territory` del Pool con ese id y ese nombre en la transacción `register-territory`, que origina el operador.
- Comercio A: "Comercio de prueba A", `GCDHWMQ7GKW3T2BPULKHOP3VZB26T4P7FKH4G4NKS7RXCATN76VY7TRC`, categoría `test`, lat_e3 4597, lng_e3 -74075, consentimiento `f05792c1136808a951eac19c6005b6cb9fc9a7fd435223109f434626dda4bcc4` (el SHA-256 del texto de consentimiento de la evidencia). Su línea de confianza de USDC nace a 0 en `trustline-merchant-a`, que origina y firma solo el comercio, y `register_merchant` del Pool lo registra con esos datos en `register-merchant-a`, que origina el operador.
- Comercio B: "Comercio de prueba B", `GD7ZF65BJGOCGCDV7IUEQQGBTVP7MYJZC2XC25EBLB5OPTKHCCXRU5DM`, categoría `test`, lat_e3 4597, lng_e3 -74075, consentimiento `f05792c1136808a951eac19c6005b6cb9fc9a7fd435223109f434626dda4bcc4` (el SHA-256 del texto de consentimiento de la evidencia). Su línea de confianza de USDC nace a 0 en `trustline-merchant-b`, que origina y firma solo el comercio, y `register_merchant` del Pool lo registra con esos datos en `register-merchant-b`, que origina el operador.
- Pagador: `GBU2NJOM6NOIKVRQA7Q5LWQ5JSYDGYB3PSPEBZGVATZKFUZCEY6VNJJU`; que sea una cuenta de un solo uso no se puede comprobar (no verificado). Termina con 10 000 000 000 (1 000,0000000 USDC) en su línea de confianza en la transacción `faucet-payer`, que origina y paga la cuenta `GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56`, no el pagador; en ella las únicas operaciones del pagador son sus líneas de confianza, en ninguna operación baja un saldo suyo y el sobre lleva su firma. Que esa cuenta sea la del faucet de Blend no se puede comprobar sin red (no verificado). Su XLM inicial viene de friendbot, que no deja transacción en esta evidencia (no verificado).

## Pagos

### 1. Comercio de prueba A, aporte encendido

- Transacción: [`9f02fee8dd2be3db099c86ffb316f45f1cdc2e14a99dfcb7e1c584f86df6da6c`](https://stellar.expert/explorer/testnet/tx/9f02fee8dd2be3db099c86ffb316f45f1cdc2e14a99dfcb7e1c584f86df6da6c) (archivo `17-payment-a-contribute-on.json`)
- Ledger 6292037, cerrado el 2026-12-17 05:03:59 UTC: los que devolvió getTransaction (no verificado).
- Llamada: `pay_merchant(payer, merchant, price = 123456789, contribute = true)` del Pool, firmada por el pagador, que es la cuenta origen y la única firma del sobre; devolvió el aporte `2469135`.
- Comisión en XLM: 945 181 stroops (feeCharged del resultado), mayor que 0 y no mayor que la comisión máxima del sobre (1 099 526). La paga el pagador, que es la cuenta origen de la transacción, sin fee bump; en la operación no cambia ningún saldo de XLM.
- Evento `payment_v2` del Pool:
  - temas: `payment_v2`, territorio `acada1e77fe236a686887b36bd14d022a342767cded2d678840ba9225b445006`, comercio `GCDHWMQ7GKW3T2BPULKHOP3VZB26T4P7FKH4G4NKS7RXCATN76VY7TRC`
  - datos: asset `CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU`, price `123456789`, contribution `2469135`, contribute `true`
  - D-21: ningún evento de tipo contract de los contratos de RAÍZ lleva al pagador, esté en la operación, en los eventos de la transacción o en los diagnósticos (verify mira igual los de tipo system, y en todas las transacciones de la evidencia): ni su dirección G…, ni una dirección muxed (M…) con su clave, ni su G… o una M… suya dentro de un texto, un símbolo o unos bytes (en mayúsculas o en minúsculas), ni su clave en hexadecimal, ni los 32 bytes de su clave seguidos dentro de cualquier valor; se buscan en los temas y los datos, también dentro de vectores y mapas. Los diagnósticos de tipo diagnostic (la traza de llamadas del nodo: fn_call, fn_return…) quedan fuera de D-21: los auténticos llevan los argumentos de pay_merchant, y el pagador va en ellos. Las transferencias del contrato del activo sí lo nombran: no son de RAÍZ.
  - En la operación solo hay eventos de tipo contract: este `payment_v2` y transferencias del contrato del activo (temas [transfer, from, to, "USDC:GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56"] y datos i128) entre el pagador, el comercio y el Pool, y lo que dan a cada uno es lo que cambia su saldo. En los eventos de la transacción solo hay eventos de comisión del contrato del XLM (temas [fee, la cuenta origen] y datos i128; sus importes no se comparan con la comisión). Cada diagnóstico que no es de tipo diagnostic y es de una llamada que terminó bien es copia exacta de un evento de la operación o de la transacción.

En la operación solo cambian las líneas de confianza de USDC del pagador y del comercio, el Balance persistente del Pool en el contrato del activo, los datos y la instancia de los contratos de RAÍZ y entradas TTL: ningún otro saldo (XLM, otro activo, otra cuenta, un claimable balance, un pool de liquidez, una oferta) ni ninguna otra entrada. Antes y después de la operación solo cambia la cuenta origen, y solo en su XLM (antes, después y en total, como mucho en la comisión máxima del sobre) y su secuencia.

Saldos de USDC en unidades mínimas (7 decimales), leídos de los metadatos de la transacción:

| Cuenta | Dirección | Antes | Después | Cambio |
|---|---|---|---|---|
| Pagador | `GBU2NJOM6NOIKVRQA7Q5LWQ5JSYDGYB3PSPEBZGVATZKFUZCEY6VNJJU` | 10 000 000 000 (1 000,0000000 USDC) | 9 874 074 076 (987,4074076 USDC) | −125 925 924 |
| Comercio | `GCDHWMQ7GKW3T2BPULKHOP3VZB26T4P7FKH4G4NKS7RXCATN76VY7TRC` | 0 (0,0000000 USDC) | 123 456 789 (12,3456789 USDC) | +123 456 789 |
| Pool | `CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N` | 0 (la entrada no existía) | 2 469 135 (0,2469135 USDC) | +2 469 135 |

El «antes» de cada saldo es el «después» de la última transacción anterior de la evidencia que lo tocó; si ninguna lo tocó, su entrada no existía todavía.

Aritmética: c = floor(123 456 789 × 200 / 10 000) = 2 469 135. El pagador paga P + c = 125 925 924; el comercio recibe P = 123 456 789; el Pool recibe c = 2 469 135.

### 2. Comercio de prueba B, aporte apagado

- Transacción: [`8f200af1757cc0d5e66b09ab650c5dd169b97777ab18459ae4dfb662b553b60d`](https://stellar.expert/explorer/testnet/tx/8f200af1757cc0d5e66b09ab650c5dd169b97777ab18459ae4dfb662b553b60d) (archivo `18-payment-b-contribute-off.json`)
- Ledger 6292038, cerrado el 2026-12-17 05:04:04 UTC: los que devolvió getTransaction (no verificado).
- Llamada: `pay_merchant(payer, merchant, price = 123456789, contribute = false)` del Pool, firmada por el pagador, que es la cuenta origen y la única firma del sobre; devolvió el aporte `0`.
- Comisión en XLM: 403 236 stroops (feeCharged del resultado), mayor que 0 y no mayor que la comisión máxima del sobre (477 016). La paga el pagador, que es la cuenta origen de la transacción, sin fee bump; en la operación no cambia ningún saldo de XLM.
- Evento `payment_v2` del Pool:
  - temas: `payment_v2`, territorio `acada1e77fe236a686887b36bd14d022a342767cded2d678840ba9225b445006`, comercio `GD7ZF65BJGOCGCDV7IUEQQGBTVP7MYJZC2XC25EBLB5OPTKHCCXRU5DM`
  - datos: asset `CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU`, price `123456789`, contribution `0`, contribute `false`
  - D-21: ningún evento de tipo contract de los contratos de RAÍZ lleva al pagador, esté en la operación, en los eventos de la transacción o en los diagnósticos (verify mira igual los de tipo system, y en todas las transacciones de la evidencia): ni su dirección G…, ni una dirección muxed (M…) con su clave, ni su G… o una M… suya dentro de un texto, un símbolo o unos bytes (en mayúsculas o en minúsculas), ni su clave en hexadecimal, ni los 32 bytes de su clave seguidos dentro de cualquier valor; se buscan en los temas y los datos, también dentro de vectores y mapas. Los diagnósticos de tipo diagnostic (la traza de llamadas del nodo: fn_call, fn_return…) quedan fuera de D-21: los auténticos llevan los argumentos de pay_merchant, y el pagador va en ellos. Las transferencias del contrato del activo sí lo nombran: no son de RAÍZ.
  - En la operación solo hay eventos de tipo contract: este `payment_v2` y transferencias del contrato del activo (temas [transfer, from, to, "USDC:GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56"] y datos i128) entre el pagador, el comercio y el Pool, y lo que dan a cada uno es lo que cambia su saldo. En los eventos de la transacción solo hay eventos de comisión del contrato del XLM (temas [fee, la cuenta origen] y datos i128; sus importes no se comparan con la comisión). Cada diagnóstico que no es de tipo diagnostic y es de una llamada que terminó bien es copia exacta de un evento de la operación o de la transacción.

En la operación solo cambian las líneas de confianza de USDC del pagador y del comercio, el Balance persistente del Pool en el contrato del activo, los datos y la instancia de los contratos de RAÍZ y entradas TTL: ningún otro saldo (XLM, otro activo, otra cuenta, un claimable balance, un pool de liquidez, una oferta) ni ninguna otra entrada. Antes y después de la operación solo cambia la cuenta origen, y solo en su XLM (antes, después y en total, como mucho en la comisión máxima del sobre) y su secuencia.

Saldos de USDC en unidades mínimas (7 decimales), leídos de los metadatos de la transacción:

| Cuenta | Dirección | Antes | Después | Cambio |
|---|---|---|---|---|
| Pagador | `GBU2NJOM6NOIKVRQA7Q5LWQ5JSYDGYB3PSPEBZGVATZKFUZCEY6VNJJU` | 9 874 074 076 (987,4074076 USDC) | 9 750 617 287 (975,0617287 USDC) | −123 456 789 |
| Comercio | `GD7ZF65BJGOCGCDV7IUEQQGBTVP7MYJZC2XC25EBLB5OPTKHCCXRU5DM` | 0 (0,0000000 USDC) | 123 456 789 (12,3456789 USDC) | +123 456 789 |
| Pool | `CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N` | — | — | 0 (su entrada de saldo no aparece en los metadatos) |

El «antes» de cada saldo es el «después» de la última transacción anterior de la evidencia que lo tocó; si ninguna lo tocó, su entrada no existía todavía.

Aritmética: con el aporte apagado c = 0. El pagador paga P = 123 456 789; el comercio recibe P = 123 456 789; el saldo del Pool no cambia.

## Transacciones

Cada hash es el que verify recalcula del sobre con la passphrase, y cada transacción se aplicó (txSuccess). En todas, los metadatos tienen la forma que da stellar-core: una lista de cambios antes de las operaciones, una por cada operación del sobre y una después; en cada lista, cada entrada aparece una sola vez, como un `created`, un `state` seguido justo detrás de su `updated` o su `removed`, o un `restored` (solo datos persistentes o código de un contrato y sus entradas TTL) solo o seguido de su `updated` o su `removed`; y el `state` o el `restored` de una entrada es el valor en que la dejó la última lista anterior que la tocó, y un `created` no sigue a una lista que la dejó existiendo. Lo que cambia se mide contra ese valor de partida. La secuencia del sobre es la que los metadatos dejan en su cuenta origen y crece de una transacción a la siguiente de la misma cuenta; fuera de la operación solo cambia la cuenta origen, y solo en su XLM (antes, después y en total, como mucho en la comisión máxima del sobre) y su secuencia; y fuera de los pagos y del faucet ningún saldo cambia en la operación: solo nace, a 0, la línea de confianza de cada comercio. Ledger y cierre: los que devolvió getTransaction; verify solo comprueba que van en el orden del despliegue y que dos transacciones del mismo ledger tienen el mismo cierre (no verificado).

| # | Paso | Hash | Ledger | Cierre |
|---|---|---|---|---|
| 01 | upload-pool | [`725dcec702b4bb10a94d5936c9d3fa2ac3fd198736ef57959a38ae6046a899b3`](https://stellar.expert/explorer/testnet/tx/725dcec702b4bb10a94d5936c9d3fa2ac3fd198736ef57959a38ae6046a899b3) | 6292017 | 2026-12-17 05:02:19 UTC |
| 02 | upload-governance | [`d54ab95572d5d87fc38380ad6702128878d0d7711e6b5769eb8308f8364130db`](https://stellar.expert/explorer/testnet/tx/d54ab95572d5d87fc38380ad6702128878d0d7711e6b5769eb8308f8364130db) | 6292018 | 2026-12-17 05:02:24 UTC |
| 03 | upload-treasury | [`270edc0550921e6540e02265d7af3815f0af482436b26bbce0692c8472f4b11d`](https://stellar.expert/explorer/testnet/tx/270edc0550921e6540e02265d7af3815f0af482436b26bbce0692c8472f4b11d) | 6292019 | 2026-12-17 05:02:29 UTC |
| 04 | upload-rewards | [`9d47aa8a8093f6675f0d4825fb8d3be6e2f02449739b3941886b15395a361ab2`](https://stellar.expert/explorer/testnet/tx/9d47aa8a8093f6675f0d4825fb8d3be6e2f02449739b3941886b15395a361ab2) | 6292020 | 2026-12-17 05:02:34 UTC |
| 05 | upload-yield_adapter | [`8794b48a03611b4b2493491973a9a8bfae52b5f2d0cb8e60002334fd3b804636`](https://stellar.expert/explorer/testnet/tx/8794b48a03611b4b2493491973a9a8bfae52b5f2d0cb8e60002334fd3b804636) | 6292021 | 2026-12-17 05:02:39 UTC |
| 06 | deploy-pool | [`0f396d23ebcc56e762e0bbc6d393232d37efd762c524f62828868ae2f310bfee`](https://stellar.expert/explorer/testnet/tx/0f396d23ebcc56e762e0bbc6d393232d37efd762c524f62828868ae2f310bfee) | 6292023 | 2026-12-17 05:02:49 UTC |
| 07 | deploy-governance | [`23b83b7cfcbafc7e9dbfeb8841951e53dc590992fa28fc50ccc30395a3f7ca75`](https://stellar.expert/explorer/testnet/tx/23b83b7cfcbafc7e9dbfeb8841951e53dc590992fa28fc50ccc30395a3f7ca75) | 6292024 | 2026-12-17 05:02:54 UTC |
| 08 | deploy-treasury | [`8c1c9b7432f137992e442eecb32f2e35ae7652003d3848692c8be8fd982c886a`](https://stellar.expert/explorer/testnet/tx/8c1c9b7432f137992e442eecb32f2e35ae7652003d3848692c8be8fd982c886a) | 6292025 | 2026-12-17 05:02:59 UTC |
| 09 | deploy-rewards | [`4fc5c9b0076e60002db16b84bf6e158e4db222e1edc82b07bf4c08e666752c08`](https://stellar.expert/explorer/testnet/tx/4fc5c9b0076e60002db16b84bf6e158e4db222e1edc82b07bf4c08e666752c08) | 6292026 | 2026-12-17 05:03:04 UTC |
| 10 | deploy-yield_adapter | [`2016d87acedd78665843b7466daf398f71dc9dacdcc46d1e816dae196312541c`](https://stellar.expert/explorer/testnet/tx/2016d87acedd78665843b7466daf398f71dc9dacdcc46d1e816dae196312541c) | 6292027 | 2026-12-17 05:03:09 UTC |
| 11 | register-territory | [`eaeca1577fa08851b740549074b6feef2181f5c5c33a684d7f6d71a235216dda`](https://stellar.expert/explorer/testnet/tx/eaeca1577fa08851b740549074b6feef2181f5c5c33a684d7f6d71a235216dda) | 6292028 | 2026-12-17 05:03:14 UTC |
| 12 | trustline-merchant-a | [`f2d2e6f92b1ebe66ce47e60a614aebd0048a2d1ea021744ec11ecc9d505af4f5`](https://stellar.expert/explorer/testnet/tx/f2d2e6f92b1ebe66ce47e60a614aebd0048a2d1ea021744ec11ecc9d505af4f5) | 6292030 | 2026-12-17 05:03:24 UTC |
| 13 | register-merchant-a | [`305d68399234ad64b53729cd4db359554f928334f2e38ecd70483a96c61e1a80`](https://stellar.expert/explorer/testnet/tx/305d68399234ad64b53729cd4db359554f928334f2e38ecd70483a96c61e1a80) | 6292031 | 2026-12-17 05:03:29 UTC |
| 14 | trustline-merchant-b | [`f5a219392c77c9e304e0598276f41f4061b126265768f1d9a661cf6f84ebfbd4`](https://stellar.expert/explorer/testnet/tx/f5a219392c77c9e304e0598276f41f4061b126265768f1d9a661cf6f84ebfbd4) | 6292033 | 2026-12-17 05:03:39 UTC |
| 15 | register-merchant-b | [`e0c0e4bce028d5d7bfd69f6ee7771d32e1d6b513dffe4ec01a6e621664f3d45b`](https://stellar.expert/explorer/testnet/tx/e0c0e4bce028d5d7bfd69f6ee7771d32e1d6b513dffe4ec01a6e621664f3d45b) | 6292034 | 2026-12-17 05:03:44 UTC |
| 16 | faucet-payer | [`9248181277b89642da6821df0ccac2e7bfa58bccfaacd6f758160f6e8ecd79cb`](https://stellar.expert/explorer/testnet/tx/9248181277b89642da6821df0ccac2e7bfa58bccfaacd6f758160f6e8ecd79cb) | 6292036 | 2026-12-17 05:03:54 UTC |
| 17 | payment-a-contribute-on | [`9f02fee8dd2be3db099c86ffb316f45f1cdc2e14a99dfcb7e1c584f86df6da6c`](https://stellar.expert/explorer/testnet/tx/9f02fee8dd2be3db099c86ffb316f45f1cdc2e14a99dfcb7e1c584f86df6da6c) | 6292037 | 2026-12-17 05:03:59 UTC |
| 18 | payment-b-contribute-off | [`8f200af1757cc0d5e66b09ab650c5dd169b97777ab18459ae4dfb662b553b60d`](https://stellar.expert/explorer/testnet/tx/8f200af1757cc0d5e66b09ab650c5dd169b97777ab18459ae4dfb662b553b60d) | 6292038 | 2026-12-17 05:04:04 UTC |

## Comisiones cobradas (comprobadas contra la evidencia)

Comisión cobrada (feeCharged del resultado) y parte de alquiler (rentFeeCharged de los metadatos, si viene) de las transacciones de subida y despliegue, en stroops. verify los lee de cada archivo de evidencia y comprueba que el manifiesto dice lo mismo. En todas las transacciones de la evidencia exige además 0 < feeCharged ≤ la comisión máxima del sobre y 0 ≤ rentFeeCharged ≤ feeCharged.

- La transacción upload-pool cobró 68 365 193 stroops en total, de los que 68 307 085 fueron alquiler (rent) del almacenamiento. ([`725dcec702b4bb10a94d5936c9d3fa2ac3fd198736ef57959a38ae6046a899b3`](https://stellar.expert/explorer/testnet/tx/725dcec702b4bb10a94d5936c9d3fa2ac3fd198736ef57959a38ae6046a899b3))
- La transacción upload-governance cobró 53 759 624 stroops en total, de los que 53 712 950 fueron alquiler (rent) del almacenamiento. ([`d54ab95572d5d87fc38380ad6702128878d0d7711e6b5769eb8308f8364130db`](https://stellar.expert/explorer/testnet/tx/d54ab95572d5d87fc38380ad6702128878d0d7711e6b5769eb8308f8364130db))
- La transacción upload-treasury cobró 36 163 415 stroops en total, de los que 36 135 632 fueron alquiler (rent) del almacenamiento. ([`270edc0550921e6540e02265d7af3815f0af482436b26bbce0692c8472f4b11d`](https://stellar.expert/explorer/testnet/tx/270edc0550921e6540e02265d7af3815f0af482436b26bbce0692c8472f4b11d))
- La transacción upload-rewards cobró 42 337 084 stroops en total, de los que 42 302 439 fueron alquiler (rent) del almacenamiento. ([`9d47aa8a8093f6675f0d4825fb8d3be6e2f02449739b3941886b15395a361ab2`](https://stellar.expert/explorer/testnet/tx/9d47aa8a8093f6675f0d4825fb8d3be6e2f02449739b3941886b15395a361ab2))
- La transacción upload-yield_adapter cobró 54 923 208 stroops en total, de los que 54 876 294 fueron alquiler (rent) del almacenamiento. ([`8794b48a03611b4b2493491973a9a8bfae52b5f2d0cb8e60002334fd3b804636`](https://stellar.expert/explorer/testnet/tx/8794b48a03611b4b2493491973a9a8bfae52b5f2d0cb8e60002334fd3b804636))
- La transacción deploy-pool cobró 1 695 228 881 stroops en total, de los que 1 695 223 956 fueron alquiler (rent) del almacenamiento. ([`0f396d23ebcc56e762e0bbc6d393232d37efd762c524f62828868ae2f310bfee`](https://stellar.expert/explorer/testnet/tx/0f396d23ebcc56e762e0bbc6d393232d37efd762c524f62828868ae2f310bfee))
- La transacción deploy-governance cobró 1 331 551 954 stroops en total, de los que 1 331 546 234 fueron alquiler (rent) del almacenamiento. ([`23b83b7cfcbafc7e9dbfeb8841951e53dc590992fa28fc50ccc30395a3f7ca75`](https://stellar.expert/explorer/testnet/tx/23b83b7cfcbafc7e9dbfeb8841951e53dc590992fa28fc50ccc30395a3f7ca75))
- La transacción deploy-treasury cobró 897 090 305 stroops en total, de los que 897 084 599 fueron alquiler (rent) del almacenamiento. ([`8c1c9b7432f137992e442eecb32f2e35ae7652003d3848692c8be8fd982c886a`](https://stellar.expert/explorer/testnet/tx/8c1c9b7432f137992e442eecb32f2e35ae7652003d3848692c8be8fd982c886a))
- La transacción deploy-rewards cobró 1 049 598 117 stroops en total, de los que 1 049 590 942 fueron alquiler (rent) del almacenamiento. ([`4fc5c9b0076e60002db16b84bf6e158e4db222e1edc82b07bf4c08e666752c08`](https://stellar.expert/explorer/testnet/tx/4fc5c9b0076e60002db16b84bf6e158e4db222e1edc82b07bf4c08e666752c08))
- La transacción deploy-yield_adapter cobró 1 361 647 954 stroops en total, de los que 1 361 643 521 fueron alquiler (rent) del almacenamiento. ([`2016d87acedd78665843b7466daf398f71dc9dacdcc46d1e816dae196312541c`](https://stellar.expert/explorer/testnet/tx/2016d87acedd78665843b7466daf398f71dc9dacdcc46d1e816dae196312541c))

## TTL (medido por deploy, no verificado)

Estos números los midió `deploy` contra la red durante el despliegue (simulaciones y lecturas de entradas) y no están en ninguna transacción, así que sin red no se pueden comprobar. verify solo exige que sean coherentes: cada número es del contrato, el Wasm y el ID del manifiesto; las simulaciones se leyeron en el ledger de la subida de su contrato o después, y antes del primer despliegue; las lecturas tras el despliegue, en el ledger del último despliegue o después, y antes de la siembra; cada vencimiento es posterior al ledger en que se leyó, y el del código no es menor que el que vio ninguna simulación de ese contrato.

Coste de extender el TTL del código de cada contrato, simulado entre la subida y el despliegue: 1 día (17 280 ledgers) y 7 días por encima de su vencimiento de ese momento. minResourceFee en stroops; null y el error si la simulación falló.

- Extender el TTL del código de pool 1 día (17 280 ledgers) por encima de su vencimiento (ledger 6412976, leído en el ledger 6292021) costaría 11 229 063 stroops de recursos, según la simulación.
- Extender el TTL del código de pool 7 días (120 960 ledgers) por encima de su vencimiento (ledger 6412976, leído en el ledger 6292021) costaría 78 559 079 stroops de recursos, según la simulación.
- Extender el TTL del código de governance 1 día (17 280 ledgers) por encima de su vencimiento (ledger 6412977, leído en el ledger 6292021) costaría 8 831 455 stroops de recursos, según la simulación.
- Extender el TTL del código de governance 7 días (120 960 ledgers) por encima de su vencimiento (ledger 6412977, leído en el ledger 6292021) costaría 61 775 824 stroops de recursos, según la simulación.
- Extender el TTL del código de treasury 1 día (17 280 ledgers) por encima de su vencimiento (ledger 6412978, leído en el ledger 6292021) costaría 5 943 753 stroops de recursos, según la simulación.
- Extender el TTL del código de treasury 7 días (120 960 ledgers) por encima de su vencimiento (ledger 6412978, leído en el ledger 6292021) costaría 41 561 908 stroops de recursos, según la simulación.
- Extender el TTL del código de rewards 1 día (17 280 ledgers) por encima de su vencimiento (ledger 6412979, leído en el ledger 6292021) costaría 6 956 871 stroops de recursos, según la simulación.
- Extender el TTL del código de rewards 7 días (120 960 ledgers) por encima de su vencimiento (ledger 6412979, leído en el ledger 6292021) costaría 48 653 736 stroops de recursos, según la simulación.
- Extender el TTL del código de yield_adapter 1 día (17 280 ledgers) por encima de su vencimiento (ledger 6412980, leído en el ledger 6292021) costaría 9 022 576 stroops de recursos, según la simulación.
- Extender el TTL del código de yield_adapter 7 días (120 960 ledgers) por encima de su vencimiento (ledger 6412980, leído en el ledger 6292021) costaría 63 113 670 stroops de recursos, según la simulación.

Ledger hasta el que viven la instancia y el código de cada contrato justo después del despliegue.

- Tras el despliegue, la instancia de pool vive hasta el ledger 9402422 (3 110 395 ledgers por delante) y su código hasta el ledger 9402422 (3 110 395 por delante), leídos en el ledger 6292027.
- Tras el despliegue, la instancia de governance vive hasta el ledger 9402423 (3 110 396 ledgers por delante) y su código hasta el ledger 9402423 (3 110 396 por delante), leídos en el ledger 6292027.
- Tras el despliegue, la instancia de treasury vive hasta el ledger 9402424 (3 110 397 ledgers por delante) y su código hasta el ledger 9402424 (3 110 397 por delante), leídos en el ledger 6292027.
- Tras el despliegue, la instancia de rewards vive hasta el ledger 9402425 (3 110 398 ledgers por delante) y su código hasta el ledger 9402425 (3 110 398 por delante), leídos en el ledger 6292027.
- Tras el despliegue, la instancia de yield_adapter vive hasta el ledger 9402426 (3 110 399 ledgers por delante) y su código hasta el ledger 9402426 (3 110 399 por delante), leídos en el ledger 6292027.
