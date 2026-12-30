# Mantener vivos los contratos (TTL)

**Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

En Stellar, lo que guarda un contrato tiene un plazo de vida, el TTL, y alargarlo cuesta alquiler. Si el plazo vence, el dato no se pierde: se archiva, y la siguiente transacción que lo toque paga por restaurarlo. Vale también para el código del contrato, que es lo más caro de mantener.

RAÍZ lo evita de dos formas: los contratos alargan la vida de lo que se usa, y la herramienta `tools/ttl` alarga la de lo que nadie usa. Este documento explica cómo se reparten el trabajo, quién lo paga y cuánto costó en lo que se ha medido.

## Cómo se reparten el trabajo

| | Los contratos | La herramienta `tools/ttl` |
|---|---|---|
| Cuándo | En cada transacción que los usa | Cuando alguien la corre |
| Qué alargan | Lo que esa transacción usa | Todo lo que debe vivir y tiene menos días de los que se piden |
| Cuánto | Un paso cada vez | Hasta el objetivo, de una vez |
| Quién paga | Quien paga la transacción | La cuenta que se indique |

Hacen falta los dos. Un contrato no puede alargar la vida de algo que nadie toca, y consultar los datos desde la app no cuenta, porque una consulta no escribe nada en la red.

### Los contratos

Estas son las reglas de la decisión D-24 del plan del SOW 2, en los plazos de testnet, donde el máximo son 180 días:

| Qué | Cuándo sube | Cuánto | Hasta |
|---|---|---|---|
| Un contrato y su código, al desplegarlo | Siempre | De una vez | 180 días |
| Un contrato y su código, cuando llama el admin o el operador | Si le faltan 7 días o más para el máximo | Unos 7 días | 180 días |
| Un contrato y su código, cuando llama quien paga o quien reside | Si le quedan 29 días o menos | Un día | 30 días |
| Un dato que debe vivir, cuando una transacción lo usa | Si le faltan 7 días o más para el máximo | Unos 7 días | 180 días |

Así, el operador mantiene los contratos con su trabajo normal, y a nadie le toca pagar de golpe semanas de alquiler por hacer un pago. Si el operador desaparece, los pagos y los votos los sostienen de a un día.

Un dato nuevo, como un comercio o una credencial, nace con unos 14 días. Si en ese plazo nadie lo usa, se archiva. Los votos, los puntos y los canjes de premios son la excepción: nacen con 7 días y nadie los alarga, porque se pueden restaurar cuando hagan falta.

La lista completa, clase por clase y con sus tests, está en [contracts/keys.md](contracts/keys.md).

### La herramienta

`tools/ttl` busca en la red cada dato que debe vivir y trabaja en tres pasos:

1. `check` dice qué tiene menos días de los que se piden. Solo lee.
2. `plan` escribe las transacciones que lo alargan, sin firmar, con su coste máximo. Solo lee.
3. `submit` comprueba que el plan no ha cambiado, lo firma, lo envía y vuelve a leer la red.

Entre `plan` y `submit` hay una hora para revisar el plan; después caduca. La clave de la cuenta que paga solo la usa `submit`, y la toma de una variable de entorno.

La herramienta no restaura lo que ya está archivado. Lo señala y lo deja fuera del plan.

Los comandos, las opciones y los códigos de salida están en [tools/ttl/README.md](../tools/ttl/README.md).

### El manifiesto

[`ttl-manifest.json`](../tools/ttl/ttl-manifest.json) dice qué clases de datos tienen los cinco contratos y cómo encontrar cada dato. Son 43 clases, las mismas que [`key-classes.json`](../contracts/key-classes.json): 40 deben vivir y 3 pueden archivarse. Además cubre cada contrato, su código y los saldos del Pool y del adaptador en el contrato del activo. El contrato del pago sin señal, `pocket`, tiene [el suyo](#el-contrato-del-pago-sin-señal).

Casi todo se encuentra leyendo la red. Por ejemplo, los comercios salen de la lista de su territorio. Las credenciales no: ningún contrato guarda la lista de residentes, y quien corre la herramienta le da un archivo con las direcciones.

El manifiesto lleva la dirección de cada contrato y la huella de su código, y la herramienta exige que coincidan con [`deployments.json`](../deployments.json) y con la red. Si en su lugar lleva el texto `PENDIENTE-DESPLIEGUE-V2`, nadie ha copiado aún los de un despliegue, y la herramienta se niega a correr.

### El contrato del pago sin señal

`pocket` se despliega aparte, y la herramienta lo mantiene con otro manifiesto, [`pocket-manifest.json`](../tools/ttl/pocket-manifest.json), que tiene que coincidir con [`deployments.pocket.json`](../deployments.pocket.json) y con la red. Lo que guarda se reparte así:

| Qué | Quién lo mantiene vivo |
|---|---|
| El contrato y su código | El despliegue los deja en 180 días, y cada bolsillo los sube hasta su plazo si les falta. Si nadie lo usa, la herramienta |
| Un bolsillo y sus llaves | El propio contrato: al abrirlo los deja vivos hasta unos 30 días después del último cobro posible. La herramienta no los toca |
| Su saldo en el contrato del activo, que es el dinero de todos los bolsillos | Cada transferencia, pero solo hasta 30 días, el plazo que pone el contrato del activo. Si nadie abre ni cobra en ese tiempo, la herramienta |

Por eso, con `pocket` conviene pedir a `check` 14 días y no 30: el uso solo deja ese saldo en unos 30 días, así que con 30 saldría casi siempre, salvo que la herramienta lo haya alargado.

Si ese saldo se archiva, el dinero no se pierde: lo restaura la transacción que lo necesite, y lo paga quien la envía. Lo explica [la especificación](protocol/pocket-envelope-v1.md#57-cuánto-vive-lo-guardado).

```bash
cd tools/ttl
npm ci --ignore-scripts
node src/cli.ts check --manifest pocket-manifest.json --deployments ../../deployments.pocket.json \
  --key-classes ../../contracts/vectors/pocket/key-classes.json --threshold-days 14
```

## Quién lo paga

- **El despliegue**, con sus 180 días, lo paga la cuenta de un solo uso que despliega.
- **Cada paso dentro de un contrato** lo paga quien paga la comisión de esa transacción: el operador en las suyas, y quien paga o vota en las suyas. Con una wallet passkey, la comisión la pone el servicio que envía la transacción.
- **La herramienta** la paga la cuenta de la opción `--source`. Sirve cualquiera: alargar la vida de un dato no exige permiso del contrato ni ningún rol en RAÍZ.
- **Una restauración** la paga quien envía la transacción que toca lo archivado.

Ningún contrato aparta dinero para esto. Si nadie los usa y nadie corre la herramienta, se archivan.

## Cuánto cuesta

Todas las cifras son de testnet y salen de transacciones que se pueden abrir en el explorador. Un XLM son 10 000 000 stroops.

### Contratos v2

Los costes de desplegar y el primero de alargar son de un despliegue de ensayo, `v0.0.0-ensayo.1`. El último es del que se entrega.

**Desplegar.** Fue el 10 de diciembre de 2026 (UTC). El coste es casi todo alquiler: 319,51 de las 319,53 XLM. Subir un código lo deja con 7 días, y crear el contrato lo lleva a 180.

| Contrato | Subir el código (XLM) | Crear el contrato (XLM) |
|---|---|---|
| Pool | [3,3177](https://stellar.expert/explorer/testnet/tx/e4684b1fccf19c2080b37ce88da5fa583d0a453e5d6e353f0f1fa663ece91e04) | [82,1914](https://stellar.expert/explorer/testnet/tx/3001cf7205d603956c18422185b490a2e67efa662be975752e7a2dce46ff53c1) |
| Governance | [2,6074](https://stellar.expert/explorer/testnet/tx/bdbe08244bf9fc6e38bc0bcdf372226525e3ca8c0429d2c4826cffd4e2f60dce) | [64,5208](https://stellar.expert/explorer/testnet/tx/a96eb5b4cc23cd112958f073c858f2e1a86eaa47af64d446a4fde74f81c1d382) |
| Treasury | [1,7558](https://stellar.expert/explorer/testnet/tx/0563bb8f92e8295c87be087a1169699e2172e42ec2c371fb5bbdec5153561d45) | [43,5193](https://stellar.expert/explorer/testnet/tx/360508c1004c3a4ee76e02495f97bc9211b9db1033b61f463d520457aa80ee74) |
| Rewards | [2,0454](https://stellar.expert/explorer/testnet/tx/8b0c6e6d3df760374f6479fb6e7f01262c16371d742ac7e3c10583634f45f71e) | [50,6630](https://stellar.expert/explorer/testnet/tx/02a0afb8cccd70dfe3d34db506bbac7818b07d87aa7c4f5fefd33489d1f51984) |
| `yield_adapter` | [2,6742](https://stellar.expert/explorer/testnet/tx/fe15c3bd0742da82eb52a54eaa8d30975120854eec23dca8498ccadad7720aff) | [66,2365](https://stellar.expert/explorer/testnet/tx/35a67d599330aa1c7dc5fd834f7ed513f8915fd0121f15a73dc7d3ae4961d183) |
| Total | 12,4005 | 307,1309 |

Esas 307 XLM compraron 173 días: unas 1,8 XLM al día por los cinco contratos.

**Alargar los datos con la herramienta.** Fue el 16 de diciembre de 2026 (17 de diciembre en UTC), en el ledger 6 290 836. Una transacción llevó 10 datos, 2 216 bytes en total, de entre 30 y 35 días hasta 125. Costó [1,4961 XLM](https://stellar.expert/explorer/testnet/tx/11c1595ec155258e7645c594ea99c835d74ad9b4e3cccbdf82df98a7619ceb7c), exactamente 14 960 798 stroops. Los contratos y su código no entraron: les quedaban 173 días.

**Alargar los datos del despliegue que se entrega.** Fue el 30 de diciembre de 2026, en los ledgers 6 517 238 y 6 517 240. Todo quedó con al menos 120 días, hasta el 29 de abril de 2027, y lo pagó una cuenta de un solo uso. Los contratos y su código no entraron: les quedaban entre 167 y 180 días.

| Qué se alargó | Datos | Le quedaban | Coste (XLM) |
|---|---|---|---|
| Los datos de los cinco contratos, 12 284 bytes | 33 | De 1 a 114 días | [1,6750](https://stellar.expert/explorer/testnet/tx/6513b472e2aefc91ae7f98ce2ae361d8dc579482556797b188c7a3c88f2daec9) |
| El saldo de `pocket` en el contrato del activo | 1 | 29 días | [0,0523](https://stellar.expert/explorer/testnet/tx/386d46d8dd357b1903d416921031899185f75bd25bfab37be601e6abf3190e44) |

Cada despliegue mide sus propios costes. El workflow [`deploy-testnet`](../.github/workflows/deploy-testnet.yml) los deja en `manifest.json`, campo `fees`, y en `evidence/e2/REPORT.md`.

### Contratos v1

El 8 de diciembre de 2026, 60 de los 82 datos de v1 estaban archivados, porque sus contratos no alargan nada. Restaurarlos y llevarlos todos a 45 días costó 70,7788 XLM:

| Qué se hizo | Datos | Coste (XLM) |
|---|---|---|
| Restaurar los cinco códigos | 5 | [10,5111](https://stellar.expert/explorer/testnet/tx/5a0a2e18d12fcc9a2a2e2859959ff9d9ba57ba47dcd4fc08c7e12a1c834cdefe) |
| Restaurar lo demás | 55 | [0,4127](https://stellar.expert/explorer/testnet/tx/8647de63689ace96edc16e53a9b00392b6a922521f4e347fbbfe3793dc293f65) |
| Alargar los cinco códigos y los 25 datos más grandes | 30 | [58,2851](https://stellar.expert/explorer/testnet/tx/1ea0d572cf27bb58afba89badf128a19de89e41a13836979e9bfae96adc02164) |
| Alargar otros 30 datos | 30 | [1,1888](https://stellar.expert/explorer/testnet/tx/6342fcde820cce722e71e973718daaff47343b071491753dfaefa1401956179c) |
| Alargar los 22 restantes | 22 | [0,3810](https://stellar.expert/explorer/testnet/tx/564c1a075b0c5aa98fffc4c8a1408f2848dd6d00109846a7db2018f08add03e7) |

El relato completo está en [la evidencia del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/evidencia/ttl_demo_2026-12-08.md).

### El precio cambia

La red pone el precio del alquiler según cuánto estado guarda en ese momento. Con las comisiones de arriba, un KB de datos costaba unas 0,003 XLM al día el 8 de diciembre y unas 0,007 el 16. Antes de hacer un presupuesto hay que volver a medir, y más en otra red: `plan` da el coste máximo sin enviar nada.

## Lo que no cubre

- **Las wallets passkey.** Cada una es un contrato de su dueño, y RAÍZ no alarga su vida. En octubre de 2026 se vio que [nacen con 7 días](evidencia_sow/d3/README.md). Archivada, una wallet puede recibir. Para pagar hay que restaurarla, y no se ha probado que la app lo haga.
- **Los contratos de otros.** El de Blend y el del activo los mantiene quien los usa. Del activo, la herramienta solo alarga los saldos del Pool, del adaptador y de `pocket`.
