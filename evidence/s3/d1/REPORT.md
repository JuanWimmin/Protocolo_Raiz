# Un bolsillo de principio a fin, en testnet

**Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

`pocket` es el contrato del [pago diferido](../../../docs/protocol/pocket-envelope-v1.md): quien paga bloquea fondos y firma promesas de pago sin señal, y cualquiera las trae después para que cobre el comercio. Esta es la vuelta entera de un bolsillo:

| Paso | Quién lo firma | Qué pasa | Transacción |
|---|---|---|---|
| 1. Abrir el bolsillo | El pagador | Bloquea 40,8 USDC: 2 sobres de hasta 20 USDC, cada uno con su aporte del 2 % | [`10e98dd3…`](https://stellar.expert/explorer/testnet/tx/10e98dd3a993f81e1a3e209440c81c753fb8aa111c2f796c73eb574a596e9162) |
| 2. Cobrar un sobre | Una tercera cuenta | El comercio recibe 12,3456789 USDC, y el fondo de su territorio, 0,2469135 USDC | [`ba18111e…`](https://stellar.expert/explorer/testnet/tx/ba18111ee8301d52a56fa805cf8b90c2a5d7c360127bcee7e0c60486a975e4c7) |
| 3. Reembolsar lo que queda | La misma tercera cuenta | Pasado el plazo para cobrar, 28,2074076 USDC vuelven al pagador | [`9331390a…`](https://stellar.expert/explorer/testnet/tx/9331390a33648c2bd8ede615f92fa12ce4aa989196dd85decf12ece67068c389) |

Un **bolsillo** es el dinero que el pagador deja bloqueado en el contrato, y un **sobre**, cada promesa de pago que firma contra él. El **aporte** es el 2 % que añade para el **fondo** del territorio, que guarda otro contrato, el **Pool**.

La tercera cuenta no es ni el pagador ni el comercio. Cualquiera puede cobrar un sobre o pedir un reembolso, porque el dinero solo puede ir al comercio que dice el sobre, a su fondo o de vuelta a quien abrió.

Este informe lo escribe `npm run verify-pocket`, en `tools/evidence`, con los archivos de esta carpeta y sin red. Solo lo escribe si [todo cuadra](#qué-está-comprobado). No se edita a mano.

## El contrato

| Dato | Valor |
|---|---|
| Contrato | [`CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3`](https://stellar.expert/explorer/testnet/contract/CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3) |
| Versión | `v0.6.0-alpha.1`, del commit `bdb6d4f74935f32d9065586a6f6164fcd7ca97a7` |
| Wasm | 15 121 bytes, SHA-256 `fa130dcf73fe06884b23425442614f4a520a454cb3a2c263025c739120bdff04` |
| Pool por el que paga | [`CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N`](https://stellar.expert/explorer/testnet/contract/CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N), el de la versión `v0.5.0-alpha.1` |
| Activo | USDC de prueba: contrato [`CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU`](https://stellar.expert/explorer/testnet/contract/CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU), emisor `GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56` |
| Admin | `GA7MJL66BUIV7YFCAFHCIXMZXCTMITH4DBZXOOOOJRMKSDEHEKHX73IC` |

## Quién es quién

| Papel | Cuenta |
|---|---|
| Pagador | `GACMMKIYN5RJIIMHQ4XV7EGVBSQXZISAH7UZQ3M5S4VJ3XV6RYTHQ3TB` |
| Comercio, uno de los registrados en el Pool | `GCDHWMQ7GKW3T2BPULKHOP3VZB26T4P7FKH4G4NKS7RXCATN76VY7TRC` |
| Tercera cuenta, la que cobra y pide el reembolso | `GDMZ5EKWPE4YTMKK244AXSBK5X4XIIHS6KITV7TIV4XVLEHJJO7TF3HS` |
| Quien desplegó el contrato | `GDOE2I6OWOWH6BRIOLXT67MZFVJB373YIWGLVMZRVYXNTCYVDY2PKOLY` |

El fondo del territorio está en el saldo del Pool. Antes de abrir el bolsillo, el pagador recibió 1 000 USDC del faucet de prueba, desde la cuenta `GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56`, y otros activos de prueba que aquí no se usan: BLND, wETH, wBTC.

En los datos en JSON, los montos van en unidades mínimas: 1 USDC son 10 000 000.

## 1. Abrir el bolsillo

- **Transacción:** [`10e98dd3a993f81e1a3e209440c81c753fb8aa111c2f796c73eb574a596e9162`](https://stellar.expert/explorer/testnet/tx/10e98dd3a993f81e1a3e209440c81c753fb8aa111c2f796c73eb574a596e9162), en el ledger 6462605, el 2026-12-27 01:58:05 UTC.
- **La firma:** el pagador, `GACMMKIYN5RJIIMHQ4XV7EGVBSQXZISAH7UZQ3M5S4VJ3XV6RYTHQ3TB`, y nadie más. Le costó 0,0536766 XLM.
- **Llama a** `open`, que devolvió `408000000`.
- **Plazos:** se puede pagar hasta el ledger 6462664 y cobrar hasta el 6462676. Son cortos para poder enseñar el reembolso.

Saldos, en USDC:

| De quién | Antes | Después | Cambio | De dónde sale |
|---|---:|---:|---:|---|
| Pagador | 1 000,0000000 | 959,2000000 | −40,8000000 | los metadatos de la transacción |
| Comercio | 12,3456789 | 12,3456789 | 0 | no cambia: leído en el ledger 6462605 (no verificado) |
| Fondo (Pool) | 0,9829135 | 0,9829135 | 0 | no cambia: leído en el ledger 6462605 (no verificado) |
| Contrato `pocket` | 0,0000000 | 40,8000000 | +40,8000000 | los metadatos de la transacción |

Argumentos:

```json
{
  "payer": "GACMMKIYN5RJIIMHQ4XV7EGVBSQXZISAH7UZQ3M5S4VJ3XV6RYTHQ3TB",
  "pocket_id": "b17a3af203b493ca36de7570b06009a721768ee63bbc7224535515ea8ed97ad5",
  "public_keys": [
    "046b1565147e6c3cf3b0711035daedb6afbc0278921dc15832c5ca6e4cd170de8ff76dd65591722ffb046486fe05018c8a7dd269080cac9a16dda237b804ec73f1",
    "044155af9c61f7ff431b227269064e1fa7884185422195e58d7366db9be86603159a7bb413df7c943ef8341d88a96b7a6ba3c9534f01bf55c49e2c282549a155da"
  ],
  "cap": "200000000",
  "valid_until": 6462664,
  "redeem_until": 6462676,
  "attestation_hash": "53ff2349f52a8bbe88854b98b7f1b53c0c7866516af56bd67a277ed94f0bce22"
}
```

Eventos, en su orden:

```json
[
  {
    "contract": "CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU",
    "topics": [
      "transfer",
      "GACMMKIYN5RJIIMHQ4XV7EGVBSQXZISAH7UZQ3M5S4VJ3XV6RYTHQ3TB",
      "CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3",
      "USDC:GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56"
    ],
    "data": "408000000"
  },
  {
    "contract": "CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3",
    "topics": [
      "pocket_opened",
      "b17a3af203b493ca36de7570b06009a721768ee63bbc7224535515ea8ed97ad5"
    ],
    "data": {
      "asset": "CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU",
      "cap": "200000000",
      "keys": 2,
      "locked": "408000000",
      "redeem_until": 6462676,
      "valid_until": 6462664
    }
  }
]
```

Lo que devuelve `status` después ([`6108606b…`](https://stellar.expert/explorer/testnet/tx/6108606bf1edf85ce3eebb908f03518c47036d100a6025be5772cd3a3eeaed6c)):

```json
{
  "asset": "CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU",
  "attestation_hash": "53ff2349f52a8bbe88854b98b7f1b53c0c7866516af56bd67a277ed94f0bce22",
  "cap": "200000000",
  "keys": [
    {
      "public_key": "046b1565147e6c3cf3b0711035daedb6afbc0278921dc15832c5ca6e4cd170de8ff76dd65591722ffb046486fe05018c8a7dd269080cac9a16dda237b804ec73f1",
      "state": "Unused"
    },
    {
      "public_key": "044155af9c61f7ff431b227269064e1fa7884185422195e58d7366db9be86603159a7bb413df7c943ef8341d88a96b7a6ba3c9534f01bf55c49e2c282549a155da",
      "state": "Unused"
    }
  ],
  "redeem_until": 6462676,
  "remaining": "408000000",
  "state": "Open",
  "valid_until": 6462664
}
```

## 2. Cobrar un sobre

- **Transacción:** [`ba18111ee8301d52a56fa805cf8b90c2a5d7c360127bcee7e0c60486a975e4c7`](https://stellar.expert/explorer/testnet/tx/ba18111ee8301d52a56fa805cf8b90c2a5d7c360127bcee7e0c60486a975e4c7), en el ledger 6462607, el 2026-12-27 01:58:15 UTC.
- **La firma:** una tercera cuenta, `GDMZ5EKWPE4YTMKK244AXSBK5X4XIIHS6KITV7TIV4XVLEHJJO7TF3HS`, y nadie más. Le costó 0,0129443 XLM.
- **Llama a** `redeem`, que devolvió `2469135`.

Saldos, en USDC:

| De quién | Antes | Después | Cambio | De dónde sale |
|---|---:|---:|---:|---|
| Pagador | 959,2000000 | 959,2000000 | 0 | no cambia: es el que dejó la apertura y del que parte el reembolso |
| Comercio | 12,3456789 | 24,6913578 | +12,3456789 | los metadatos de la transacción |
| Fondo (Pool) | 0,9829135 | 1,2298270 | +0,2469135 | los metadatos de la transacción |
| Contrato `pocket` | 40,8000000 | 28,2074076 | −12,5925924 | los metadatos de la transacción |

Argumentos:

```json
{
  "pocket_id": "b17a3af203b493ca36de7570b06009a721768ee63bbc7224535515ea8ed97ad5",
  "key_index": 0,
  "merchant": "GCDHWMQ7GKW3T2BPULKHOP3VZB26T4P7FKH4G4NKS7RXCATN76VY7TRC",
  "amount": "123456789",
  "contribute": true,
  "signature": "e29ffc355e1e42997b05986c095bd8c6f16562d98a615bfcaedb966e5fe40968494077a15d6ef120fb8d94aeab3a5581fb15f18d9160d0754ed2b6e01cd224f6"
}
```

Eventos, en su orden:

```json
[
  {
    "contract": "CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU",
    "topics": [
      "transfer",
      "CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3",
      "GCDHWMQ7GKW3T2BPULKHOP3VZB26T4P7FKH4G4NKS7RXCATN76VY7TRC",
      "USDC:GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56"
    ],
    "data": "123456789"
  },
  {
    "contract": "CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU",
    "topics": [
      "transfer",
      "CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3",
      "CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N",
      "USDC:GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56"
    ],
    "data": "2469135"
  },
  {
    "contract": "CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N",
    "topics": [
      "payment_v2",
      "acada1e77fe236a686887b36bd14d022a342767cded2d678840ba9225b445006",
      "GCDHWMQ7GKW3T2BPULKHOP3VZB26T4P7FKH4G4NKS7RXCATN76VY7TRC"
    ],
    "data": {
      "asset": "CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU",
      "contribute": true,
      "contribution": "2469135",
      "price": "123456789"
    }
  },
  {
    "contract": "CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3",
    "topics": [
      "pocket_redeemed",
      "b17a3af203b493ca36de7570b06009a721768ee63bbc7224535515ea8ed97ad5",
      "GCDHWMQ7GKW3T2BPULKHOP3VZB26T4P7FKH4G4NKS7RXCATN76VY7TRC"
    ],
    "data": {
      "amount": "123456789",
      "contribution": "2469135",
      "digest": "78c88270fe9c5c13634f4fb39f53f58f0f0ba511c7fcb3fcd348ce6f7fdde8ed",
      "key_index": 0
    }
  }
]
```

Lo que devuelve `status` después ([`1883dad5…`](https://stellar.expert/explorer/testnet/tx/1883dad54771c35c1e0576f90cb57e4ad825773141c90d7d2718ead7e91aad7a)):

```json
{
  "asset": "CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU",
  "attestation_hash": "53ff2349f52a8bbe88854b98b7f1b53c0c7866516af56bd67a277ed94f0bce22",
  "cap": "200000000",
  "keys": [
    {
      "public_key": "046b1565147e6c3cf3b0711035daedb6afbc0278921dc15832c5ca6e4cd170de8ff76dd65591722ffb046486fe05018c8a7dd269080cac9a16dda237b804ec73f1",
      "state": [
        "Redeemed",
        "78c88270fe9c5c13634f4fb39f53f58f0f0ba511c7fcb3fcd348ce6f7fdde8ed"
      ]
    },
    {
      "public_key": "044155af9c61f7ff431b227269064e1fa7884185422195e58d7366db9be86603159a7bb413df7c943ef8341d88a96b7a6ba3c9534f01bf55c49e2c282549a155da",
      "state": "Unused"
    }
  ],
  "redeem_until": 6462676,
  "remaining": "282074076",
  "state": "Open",
  "valid_until": 6462664
}
```

## 3. Reembolsar lo que queda

- **Transacción:** [`9331390a33648c2bd8ede615f92fa12ce4aa989196dd85decf12ece67068c389`](https://stellar.expert/explorer/testnet/tx/9331390a33648c2bd8ede615f92fa12ce4aa989196dd85decf12ece67068c389), en el ledger 6462678, el 2026-12-27 02:04:10 UTC.
- **La firma:** la misma tercera cuenta, `GDMZ5EKWPE4YTMKK244AXSBK5X4XIIHS6KITV7TIV4XVLEHJJO7TF3HS`, y nadie más. Le costó 0,0010234 XLM.
- **Llama a** `refund`, que devolvió `282074076`.
- **Plazo:** el último ledger para cobrar era el 6462676.

Saldos, en USDC:

| De quién | Antes | Después | Cambio | De dónde sale |
|---|---:|---:|---:|---|
| Pagador | 959,2000000 | 987,4074076 | +28,2074076 | los metadatos de la transacción |
| Comercio | 24,6913578 | 24,6913578 | 0 | no cambia: leído en el ledger 6462678 (no verificado) |
| Fondo (Pool) | 1,2298270 | 1,2298270 | 0 | no cambia: leído en el ledger 6462678 (no verificado) |
| Contrato `pocket` | 28,2074076 | 0,0000000 | −28,2074076 | los metadatos de la transacción |

Argumentos:

```json
{
  "pocket_id": "b17a3af203b493ca36de7570b06009a721768ee63bbc7224535515ea8ed97ad5"
}
```

Eventos, en su orden:

```json
[
  {
    "contract": "CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU",
    "topics": [
      "transfer",
      "CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3",
      "GACMMKIYN5RJIIMHQ4XV7EGVBSQXZISAH7UZQ3M5S4VJ3XV6RYTHQ3TB",
      "USDC:GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56"
    ],
    "data": "282074076"
  },
  {
    "contract": "CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3",
    "topics": [
      "pocket_refunded",
      "b17a3af203b493ca36de7570b06009a721768ee63bbc7224535515ea8ed97ad5"
    ],
    "data": {
      "amount": "282074076"
    }
  }
]
```

Lo que devuelve `status` después ([`aae6d19c…`](https://stellar.expert/explorer/testnet/tx/aae6d19c023f4cee57f12b9a840d0d59fbcc1d55144f6859e2119317f2250e8b)):

```json
{
  "asset": "CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU",
  "attestation_hash": "53ff2349f52a8bbe88854b98b7f1b53c0c7866516af56bd67a277ed94f0bce22",
  "cap": "200000000",
  "keys": [
    {
      "public_key": "046b1565147e6c3cf3b0711035daedb6afbc0278921dc15832c5ca6e4cd170de8ff76dd65591722ffb046486fe05018c8a7dd269080cac9a16dda237b804ec73f1",
      "state": [
        "Redeemed",
        "78c88270fe9c5c13634f4fb39f53f58f0f0ba511c7fcb3fcd348ce6f7fdde8ed"
      ]
    },
    {
      "public_key": "044155af9c61f7ff431b227269064e1fa7884185422195e58d7366db9be86603159a7bb413df7c943ef8341d88a96b7a6ba3c9534f01bf55c49e2c282549a155da",
      "state": "Refunded"
    }
  ],
  "redeem_until": 6462676,
  "remaining": "0",
  "state": "Refunded",
  "valid_until": 6462664
}
```

## Todas las transacciones

| # | Nombre | Transacción | Ledger | Hora |
|---|---|---|---:|---|
| 1 | `upload-pocket` | [`ce1b5029026c27d948914545cd2569e93bb651b509c1d15174e6602967e532de`](https://stellar.expert/explorer/testnet/tx/ce1b5029026c27d948914545cd2569e93bb651b509c1d15174e6602967e532de) | 6462600 | 2026-12-27 01:57:40 UTC |
| 2 | `deploy-pocket` | [`bfc04ca7151d7477cd9bab5e6c38e4d1b5de3acc8b365b7b28f1f363a2bc281a`](https://stellar.expert/explorer/testnet/tx/bfc04ca7151d7477cd9bab5e6c38e4d1b5de3acc8b365b7b28f1f363a2bc281a) | 6462601 | 2026-12-27 01:57:45 UTC |
| 3 | `faucet-payer` | [`4ff88800c7a9aabb7a2c970df5085004208c565f406369263835580956bd9646`](https://stellar.expert/explorer/testnet/tx/4ff88800c7a9aabb7a2c970df5085004208c565f406369263835580956bd9646) | 6462604 | 2026-12-27 01:58:00 UTC |
| 4 | `open-pocket` | [`10e98dd3a993f81e1a3e209440c81c753fb8aa111c2f796c73eb574a596e9162`](https://stellar.expert/explorer/testnet/tx/10e98dd3a993f81e1a3e209440c81c753fb8aa111c2f796c73eb574a596e9162) | 6462605 | 2026-12-27 01:58:05 UTC |
| 5 | `status-open` | [`6108606bf1edf85ce3eebb908f03518c47036d100a6025be5772cd3a3eeaed6c`](https://stellar.expert/explorer/testnet/tx/6108606bf1edf85ce3eebb908f03518c47036d100a6025be5772cd3a3eeaed6c) | 6462606 | 2026-12-27 01:58:10 UTC |
| 6 | `redeem-envelope` | [`ba18111ee8301d52a56fa805cf8b90c2a5d7c360127bcee7e0c60486a975e4c7`](https://stellar.expert/explorer/testnet/tx/ba18111ee8301d52a56fa805cf8b90c2a5d7c360127bcee7e0c60486a975e4c7) | 6462607 | 2026-12-27 01:58:15 UTC |
| 7 | `status-redeemed` | [`1883dad54771c35c1e0576f90cb57e4ad825773141c90d7d2718ead7e91aad7a`](https://stellar.expert/explorer/testnet/tx/1883dad54771c35c1e0576f90cb57e4ad825773141c90d7d2718ead7e91aad7a) | 6462608 | 2026-12-27 01:58:20 UTC |
| 8 | `refund-pocket` | [`9331390a33648c2bd8ede615f92fa12ce4aa989196dd85decf12ece67068c389`](https://stellar.expert/explorer/testnet/tx/9331390a33648c2bd8ede615f92fa12ce4aa989196dd85decf12ece67068c389) | 6462678 | 2026-12-27 02:04:10 UTC |
| 9 | `status-refunded` | [`aae6d19c023f4cee57f12b9a840d0d59fbcc1d55144f6859e2119317f2250e8b`](https://stellar.expert/explorer/testnet/tx/aae6d19c023f4cee57f12b9a840d0d59fbcc1d55144f6859e2119317f2250e8b) | 6462679 | 2026-12-27 02:04:15 UTC |

## Qué está comprobado

**Por `verify-pocket`, sin red:** que el sobre, el resultado y los metadatos de cada transacción cuadran entre sí y con esta historia.

- Cada hash es el de su transacción, todas terminaron bien y cada una lleva solo las firmas que le tocan.
- En cada llamada corrió este Wasm: su SHA-256 va en lo que se firmó.
- Los argumentos, lo que devuelve, los eventos y los saldos de cada paso son los que tienen que ser. La tabla con la que se comparan se comprueba, a su vez, contra [lo que hace el contrato en sus tests](../../../contracts/vectors/pocket/contract-v1.json).
- En cada llamada cambian solo esos saldos y los datos de los contratos que usa. Las tres transacciones de antes guardan el Wasm, crean el contrato y dan fondos al pagador, y nada más.
- El sobre lo firmó la llave 0 del bolsillo, y se cobró dentro del plazo. El reembolso llegó después.
- Ningún evento de un contrato de RAÍZ lleva la dirección del pagador.
- El Pool, su contrato de puntos, el activo, el admin y el comercio son los del [manifiesto de v2](../../../manifest.json), mientras ese archivo siga siendo el de la `v0.5.0-alpha.1`.

**Por el CI,** en el workflow `evidence`: que el Wasm es el que sale de compilar ese commit, y que lo compiló GitHub Actions.

**Sin comprobar aquí:**

- Que estas transacciones estén en la red. El RPC no firma lo que devuelve, así que una evidencia inventada entera también cuadraría: para eso está el enlace de cada una.
- La hora de cada transacción, que también se ve en su enlace.
- Los saldos del comercio y del fondo al abrir y al reembolsar. Esas transacciones no los tocan, así que se leyeron aparte.
- Que la clave del pagador, la de la tercera cuenta y la de quien desplegó se descartaran al terminar.
- La atestación de las llaves. Las de este bolsillo son de software y no de un teléfono, y `attestation_hash` es el SHA-256 de una frase que lo dice.
