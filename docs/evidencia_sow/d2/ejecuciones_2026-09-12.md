# D2 — Ejecuciones con transacción real enlazada (2026-09-12)

Objetivo SOW D2: cada Execution del dashboard enlaza a su transacción real en Stellar Expert
(el `tx_hash` que guarda el contrato es un sha256 determinístico — un ID de auditoría — y no un
hash de transacción). Continúa la siembra de `siembra_2026-09-06.md`.

Red: **testnet** · Treasury `CACZWU3BXMCHI23CFN2GTPWCGSQKABMYF7EOMA2J63RMGAEZVXDFPATB` ·
Governance `CBBYI45J3VWQ53QATRWTARCFWNIG7EEZTFCS5OXJWS7KRCPOHQXHAL32`.

## Ejecuciones con evento `execution` en la ventana del RPC (4 el 12-sep)

> **Actualización 2026-09-19 23:08 UTC:** estos 4 eventos ya NO están en la ventana de retención
> del RPC (`oldestLedger` = 4646180; #3 y #4 son de los ledgers 4644673 / 4644679, #1 y #2 salieron
> el 13-sep). `getEvents` del Treasury devuelve 0. Los hashes y los links de Stellar Expert de la
> tabla siguen siendo válidos y permanentes, pero la app y la landing muestran hoy estas cuatro
> ejecuciones como "histórica" (la landing, con su snapshot estático). Para capturas con filas
> verificadas hacen falta ejecuciones nuevas dentro de una misma ventana de 7 días: #5 y #6
> (ejecutables, ver abajo) más una tercera.

| # | Barrio | Propuesta | Monto | Ejecutada (UTC) | Ledger | tx `execute_proposal` | Stellar Expert |
|---|---|---|---|---|---|---|---|
| 1 | Norte | Bancas para el parque | 0.15 USDC | 2026-09-06 16:48:57 | 4537950 | `91c1c35c0a796970bbb5bf59da1c79d23339969eb0325c3d00206219cf04596d` | https://stellar.expert/explorer/testnet/tx/91c1c35c0a796970bbb5bf59da1c79d23339969eb0325c3d00206219cf04596d |
| 2 | Costa | Limpieza de la playa | 0.30 USDC | 2026-09-06 16:49:07 | 4537952 | `9ca0628758b556ea05eb89780cc44ec06d22a822853ce206fb41e630753b4a18` | https://stellar.expert/explorer/testnet/tx/9ca0628758b556ea05eb89780cc44ec06d22a822853ce206fb41e630753b4a18 |
| 3 | Centro | Luces para el parque infantil | 0.05 USDC | 2026-09-12 21:02:32 | 4644673 | `aa303a0f7ed6459994650d28c426a0fda02389085fe80853208b3dc09290f5f1` | https://stellar.expert/explorer/testnet/tx/aa303a0f7ed6459994650d28c426a0fda02389085fe80853208b3dc09290f5f1 |
| 4 | Norte | Kit de reciclaje comunitario | 0.05 USDC | 2026-09-12 21:03:02 | 4644679 | `db0bcd5f7d2eab2cab0aa6dc60d0277161353c3392e497af3d8f2e67ee94eac3` | https://stellar.expert/explorer/testnet/tx/db0bcd5f7d2eab2cab0aa6dc60d0277161353c3392e497af3d8f2e67ee94eac3 |

#3 y #4 se ejecutaron hoy por CLI (`stellar contract invoke … -- execute_proposal`, firmante
`raiz-admin`; la llamada es trustless) porque no había dispositivo conectado para dispararlas desde
la app. Al ejecutar #3 el Treasury rescató primero toda la posición de Blend del Centro
(1 894 174 bTokens → 2 000 572 stroops USDC, hallazgo H9 conocido) y luego pagó 0.05 USDC al comercio.

Los 4 eventos se leyeron con `getEvents` (contrato Treasury, `topic[0] = execution`) y el campo
`txHash` de cada evento es el de la tabla. Verificación reproducible sin la app
(`@stellar/stellar-sdk` 17, misma lógica que la landing): ver "Cómo verificar" abajo.

## Sembradas hoy — ejecutables desde el 2026-09-15 ≈ 21:03 UTC (duración 3 días)

Para capturar el **camino feliz** (hash mostrado por la propia app al pulsar "Ejecutar trustless")
en dispositivo, y para que haya ejecuciones con evento en ventana cuando se arme el paquete WP4:

| # | Barrio | Propuesta | Monto | Votos | tx `create_proposal` |
|---|---|---|---|---|---|
| 5 | Centro | Bancas y sombra para la plaza | 0.05 USDC | 3/5 (60 %) | `b2a0791fe1dbbfbd2306099dd6828b180847fa9921a571a9a4752ded4195c544` |
| 6 | Norte | Huerta comunitaria del barrio | 0.05 USDC | 2/3 (66 %) | `f8d8bf4f769a82d7a017fe895692b11f7772c9c7874afdf1929c4cd01bfbf8d1` |

Votos #5: `2c39fd6f…f8d6`, `83f392d5…0a95a`, `0e9a9a51…8697d`. Votos #6: `3af5107e…bdcc4`, `01e8bf79…dab4c`.

## Actualización 2026-09-19 — estado real y segunda siembra

Comprobado a las 23:08 UTC: **0 eventos `execution` en la ventana del RPC** (los de #1–#4 ya
salieron). #5 Centro y #6 Norte siguen `Active`, cerradas desde el 15-sep ≈ 21:03 UTC y con quórum
contra el censo vivo (Centro 6 → 3/6 = 50 %; Norte 3 → 2/3 = 66 %): son ejecutables desde la app.

Para llegar a ≥3 filas verificadas dentro de una misma ventana de 7 días se sembraron dos más
(duración 3 días, **ejecutables desde el 2026-09-22 ≈ 23:10 UTC**):

| # | Barrio | Propuesta | Monto | Votos | tx `create_proposal` |
|---|---|---|---|---|---|
| 7 | Centro | Pintura para la fachada del mercado | 0.05 USDC | 3/6 (50 %) | `344a4cca0f3fd68684533be6893b4b60ca425f9f0a873cb174486ca5d2b38a1f` |
| 8 | Costa | Senalizacion del sendero costero | 0.05 USDC | 3/3 (100 %) | `7ee4d9960458b6b6064469b54a0529cde6c3d60dcbd07eeef9dc98b0588a7c87` |

Votos #7: `46c309cf…6703d`, `73347329…16059`, `f8df59f1…42144`. Votos #8: `42540517…02eb4`,
`dbee5e05…1b316`, `a7e98881…eecd2`. Verificados con `get_proposal` (3 a favor, 0 en contra cada una).

**Saldo de los fondos.** El fondo de Norte había quedado en 0.0199999 USDC tras #4 y nada en Blend:
#6 (0.05 USDC) habría fallado por saldo insuficiente. Se repuso con un pago normal del turista demo
a un comercio de Norte: `pay_merchant` de 5 USDC con Tip Barrio del 2 % → +0.10 USDC al fondo
(tx `861bab9250b77eb584a9e61bbed65f7f2dd532d393dc762afd3d8e0553a7a2e8`). Centro tiene 0.2500572 USDC
(cubre #5 y #7) y Costa 0.08 USDC (cubre #8).

**Ventana para las capturas con ≥3 verificadas:** si #5 y #6 se ejecutan desde la app el 19/20-sep,
sus eventos viven hasta el 26/27-sep; #7 y #8 se pueden ejecutar desde el 22-sep ≈ 23:10 UTC. Las
capturas con tres o cuatro filas verificadas hay que tomarlas **entre el 22-sep 23:10 UTC y el 26-sep**.

## Primera prueba en dispositivo y revisión adversarial (2026-09-19)

Motorola G04 (`ZY22K5FHRL`), APK debug de la rama instalado sobre la 0.2.0. Resultados:

- `executionEvents` en el teléfono real: 13 páginas en ≈15 s, parada correcta, 0 eventos (lo esperado hoy).
- **"Ejecuciones 0" en Centro aunque #3 existe.** Causa: una entrada de ledger archivada en el camino
  de `get_execution_log`. En Protocol 28 el RPC la mete como auto-restore en el footprint
  (`readWrite`) y el SDK Soneso, que lee sin firmante, lo rechaza; la app lo convertía en lista vacía
  y pintaba "0 ejecuciones / Ejecutado 0 %" como si fuera un dato. Al reproducirlo por CLI, la CLI
  **envió** la lectura como transacción firmada por `raiz-admin`
  (`ed851a40d905ceb9d3f6181f2f7d44c0b8fd99e3194004609d25a00303bf7ac8`), lo que restauró la entrada; tras
  eso el teléfono leyó la ejecución de #3. No se identificó qué entrada estaba archivada. Arreglo en
  la app: el fallo de lectura se muestra como error ("No se pudo leer el registro…", contador "—").
- Revisión adversarial del código (4 revisores + 1 escéptico por hallazgo; 10 confirmados, 1 rechazado).
  Los que cambiaban el resultado de la evidencia, ya corregidos:
  1. **"Ejecutar trustless" era inalcanzable**: solo se ofrecía con estado `Passed`, pero la lista
     viene de `list_active_proposals` (solo `Active`); pulsar "Cerrar votación" hacía desaparecer la
     propuesta. Ahora se ofrece en propuestas cerradas y aún `Active` (el Treasury hace el `tally`
     dentro de `execute_proposal`), y la card de la propuesta ejecutada se conserva con su hash.
  2. Si el sondeo posterior al envío fallaba (timeout de 30 s del SDK, corte de red), se perdía un hash
     ya conocido y se reportaba como fallida una tx que podía confirmarse. Ahora el hash se fija al
     firmar (`hashHex`) y hay sondeo propio de hasta 60 s.
  3. Carreras entre cargas del dashboard (cambio rápido de barrio) podían dejar ejecuciones y hashes
     de un barrio bajo el nombre de otro — justo el flujo de las capturas. Token de generación +
     limpieza del estado al cambiar de barrio.
  4. El barrido de eventos retenía todo el dashboard (~14 llamadas) y se lanzaba aunque ninguna
     ejecución pudiera tener evento. Ahora: estado en dos fases, barrido solo para ejecuciones
     recientes sin hash en caché, arrancando cerca de su `executed_at` (1 llamada en vez de 13).
  5. Landing: la lista en vivo **reemplazaba** el snapshot (al ejecutar #5 habrían desaparecido #1–#4
     de la página pública). Ahora fusiona por `proposal_id`. Corregida además una errata en la etiqueta
     del hash de #2 (`…3a4a18` → `…3b4a18`; el enlace era correcto).
  Menores aplicados: caché de hashes con clave por contrato Treasury (un redeploy reinicia los
  `proposal_id`), reintento por página, guarda de reentrada en la landing, fechas en UTC, mensaje
  específico para wallets passkey.

## Camino feliz desde la app — #5 y #6 ejecutadas en el Motorola (2026-09-19)

Ejecutadas pulsando "Ejecutar trustless" en el Dashboard, firmadas por la wallet semilla del
dispositivo `GAIRZRSHCMBHAYZFNB5PJLJE3IRBVWUDH2PCKU36RRANVE5EO6WG274H`. El hash lo muestra la propia
app al confirmar; cada uno se verificó después fuera de la app (Horizon + evento `execution` del RPC).

| # | Barrio | Propuesta | Monto | Ejecutada (UTC) | Ledger | tx `execute_proposal` | Stellar Expert |
|---|---|---|---|---|---|---|---|
| 5 | Centro | Bancas y sombra para la plaza | 0.05 USDC | 2026-09-19 23:37:02 | 4767487 | `c891ec26b29d686912175b162e7f9acd0b462c21969e6f555fbdf02514e24ddc` | https://stellar.expert/explorer/testnet/tx/c891ec26b29d686912175b162e7f9acd0b462c21969e6f555fbdf02514e24ddc |
| 6 | Norte | Huerta comunitaria del barrio | 0.05 USDC | 2026-09-19 23:45:27 | 4767588 | `76452c3a5262d3c16c196888b5186990d1dec703c451acdb0c9a8019ba3cf6e1` | https://stellar.expert/explorer/testnet/tx/76452c3a5262d3c16c196888b5186990d1dec703c451acdb0c9a8019ba3cf6e1 |

Sus eventos están en la ventana del RPC hasta el **26-sep ≈ 23:40 UTC**. Como la app guarda ya el hash
en el dispositivo (también el que llega por evento), en ESE teléfono el enlace sobrevive a la ventana.

Capturas (`capturas/`, Moto G04 720×1612):

| Archivo | Qué muestra |
|---|---|
| `01_centro_antes_de_ejecutar_5.png` | #5 "Votación cerrada · lista para ejecutar" con el botón Ejecutar trustless |
| `02_centro_5_ejecutada_hash_en_card.png` | Card de #5 con "✓ Ejecutada on-chain · tx c891ec26…e24ddc" y el chip (hash devuelto a la app) |
| `03_centro_card_5_ejecutada.png` | Tras recargar: la card se conserva como "● Ejecutada" con su hash |
| `04_centro_ejecuciones_3_historica_5_verificada.png` | Lista de Centro: #3 "Histórica" sin enlace, #5 "Transacción verificada" + chip (un aviso personal de otra app, tapado el 8-dic-2026, cubre la parte alta) |
| `05_norte_antes_de_ejecutar_6.png` | Norte antes de ejecutar #6 |
| `06_norte_6_ejecutada_y_lista.png` | Card de #6 ejecutada con hash + lista: #1 y #4 históricas, #6 verificada |
| `07_norte_ejecuciones_1_4_historicas_6_verificada.png` | Detalle de la lista de Norte |
| `08_stellar_expert_tx_6_abierta_desde_la_app.png` | Stellar Expert abierto DESDE el chip de la app: tx 76452c3a…, Successful, `execute_proposal(6)` |
| `09_costa_2_historica_8_pendiente.png` | Costa: #2 histórica, #8 aún en votación |

**Estado frente al SOW (≥3 ejecuciones enlazadas):** hoy hay **2 filas verificadas en la app**
(#5, #6) y 6 ejecuciones con link real documentado (#1–#6). La tercera y cuarta fila verificadas
llegan con #7 Centro y #8 Costa, ejecutables desde el **22-sep ≈ 23:10 UTC**.

## Hallazgo: el Treasury crea sus entradas con TTL de 7 días y nunca lo extiende (H2)

Medido con `getContractData` el 19-sep: toda entrada persistente nueva del Treasury nace con
`liveUntil = ledger + 120 960` (≈7 días, el mínimo de la red) y el contrato no tiene gestión de TTL.
Las que se extendieron el 6-sep vivían ≈74 días; las creadas después (#3, #4 y sus contadores) ya
estaban **archivadas**: `Execution(3)`, `ExecutionCount(Norte)`, `ExecutionCount(Costa)`. Con una
entrada archivada en el camino, `get_execution_log` deja de ser lectura pura (auto-restore de P28) y
la app falla con `Signer required for write call to 'get_execution_log'` → el Dashboard de ese barrio
se queda sin ejecuciones **una semana después de cada ejecución**.

Remedio aplicado (firmado por `raiz-admin`):
- `stellar contract restore` de las 3 archivadas — tx `ba0e3f9af3c24a2431fcaa821039c2f0c53f49ac49800adcffda77ab633c03dd`.
- `stellar contract extend --ledgers-to-extend 1500000` de las 12 claves de datos del Treasury
  (`TotalExecutions`, `Execution(0..4)`, `ExecutionCount` y `BarrioExecutions` de los 3 barrios) —
  tx `fe0e9788173cb3d53156de568ef6577240d3aa1e846204dc9f833a3371bab0f6`. Verificado clave a clave:
  todas vivas hasta el ledger 6267571 (≈87 días, hasta ~15-dic-2026).

- `Execution(5)` (la de #6) se creó DESPUÉS de esa extensión, con TTL de 7 días: extendida aparte —
  tx `0a9d821d2fae14b2c0b0864fa92cbfcf09a842e5af271236ad6eedcb94918508` (viva hasta el ledger 6267635).

**Tarea recurrente** (hecha el 4-oct para #7 y #8, ver "Actualización 2026-10-04"): lo mismo pasa
con cada ejecución nueva, como `Execution(6)` de #7 y `Execution(7)` de #8. Tras cada
ejecución hay que extender la `Execution(n)` nueva, hasta que el contrato gestione su TTL (redeploy, H2):

```bash
# n = índice global de la ejecución (TotalExecutions - 1). Clave XDR = ScVal Vec[Symbol("Execution"), U64(n)]
stellar contract extend --network testnet --source-account raiz-admin \
  --id CACZWU3BXMCHI23CFN2GTPWCGSQKABMYF7EOMA2J63RMGAEZVXDFPATB --durability persistent \
  --ledgers-to-extend 1500000 --key-xdr "<XDR de Execution(n)>"
```

## Hallazgos del RPC que condicionan el diseño (medidos hoy, Protocol 28)

1. **Retención ≈ 7 días, no 24 h**: `getHealth` → `ledgerRetentionWindow = 120 960` ledgers. Los
   eventos del 6-sep siguen visibles el 12-sep. El cliente arranca en `oldestLedger` (+200 de
   margen porque la ventana avanza mientras se pagina), no en una ventana fija.
2. **`getEvents` escanea ~10 000 ledgers por llamada** y devuelve `cursor` aunque la página venga
   vacía; al llegar al último ledger el cursor **se repite** en vez de volver `null`. Cubrir la
   retención completa son ~13 páginas. Cortar en la primera página vacía (como hace
   `tourPaymentEvents`) habría devuelto 0 ejecuciones: el nuevo `executionEvents` para cuando el
   cursor deja de avanzar o cuando su ledger (32 bits altos del TOID) alcanza el último conocido.
3. Ejecuciones más viejas que la ventana → `get_execution_log` las sigue listando pero sin hash
   real: la UI las marca "histórica · sin evento en la ventana del RPC" y **no inventa enlaces**.
   Las que dispara la propia app quedan cacheadas por `proposal_id` en el dispositivo
   (`ExecutionHashStore`) y conservan el enlace pasada la ventana.

## Qué cambió en el código (rama `worktree-wp2-tx-hash-real`)

- App: `SorobanClient.executionEvents(barrioId)` (getEvents del Treasury, paginación completa) y
  `executeProposal` devuelve el hash real (`buildInvoke` + `signAndSubmit` → `getTransactionResponse.txHash`).
  `Execution.realTxHash` / `verified`; `ExecutionHashStore` (caché local del camino feliz).
  Dashboard: chip "Ver en Stellar Expert" por ejecución verificada, contador "N con transacción
  verificable", estado "histórica" sin link; la card de la propuesta muestra el hash al instante
  tras ejecutar. El sha256 del contrato ya no se usa en la UI (solo como espejo del struct).
- Landing (`landing/index.html`, sección "05 / La prueba"): bloque "Ejecuciones del fondo · Treasury"
  con snapshot estático de las 4 filas y reemplazo en vivo por `getEvents` (misma paginación).
  Publicada en el repo Pages (`JuanWimmin/JuanWimmin.github.io`) el 19-sep y de nuevo el 4-oct.
- Spec (`docs/raiz_v2_spec_contratos.md`, Contrato 3) y `docs/RaizModels.kt`: nota sobre
  `tx_hash` = ID de auditoría; `realTxHash` y `ExecutionEvent` documentados como solo-cliente.

## Cómo verificar (sin la app)

```bash
# Lista los eventos `execution` del Treasury en toda la ventana del RPC con su txHash
node - <<'EOF'
const SDK = require('@stellar/stellar-sdk');            // ≥ 17
const s = new SDK.rpc.Server('https://soroban-testnet.stellar.org');
const f = { type: 'contract', contractIds: ['CACZWU3BXMCHI23CFN2GTPWCGSQKABMYF7EOMA2J63RMGAEZVXDFPATB'] };
(async () => {
  const h = await s.getHealth(); let acc = [], prev = null;
  let r = await s.getEvents({ startLedger: Number(h.oldestLedger) + 200, filters: [f], limit: 100 });
  for (let n = 1; n < 30; n++) {
    acc.push(...r.events); const c = r.cursor;
    if (!c || c === prev || Number(BigInt(c.split('-')[0]) / 4294967296n) >= Number(h.latestLedger)) break;
    prev = c; r = await s.getEvents({ filters: [f], cursor: c, limit: 100 });
  }
  for (const e of acc) console.log(e.ledgerClosedAt, SDK.scValToNative(e.value)[0], e.txHash);
})();
EOF
```

Salida del 2026-09-12: 4 filas (#1, #2, #3, #4) con los hashes de la tabla.

## Actualización 2026-10-04 — #7 y #8 ejecutadas desde la app; cola de D2 cerrada

Ejecutadas pulsando "Ejecutar trustless" en el Dashboard del Motorola G04 (APK debug de `main`
`c2a6291`), firmadas por la wallet semilla del dispositivo
`GABZUFA64FJOIO5MFOZGQ4CBIOPHN47U7CXTSM4NXEPCIKUJ2BGTISJ3` (la misma de la evidencia D3; cualquier cuenta
puede ejecutar una propuesta aprobada: es trustless). Cada hash lo mostró la app al confirmar y se
verificó después en Horizon y contra el evento `execution` del RPC.

| # | Barrio | Propuesta | Monto | Ejecutada (UTC) | Ledger | Destinatario | tx `execute_proposal` | Stellar Expert |
|---|---|---|---|---|---|---|---|---|
| 7 | Centro | Pintura para la fachada del mercado | 0.05 USDC | 2026-10-04 19:12:42 | 5023515 | `GAGVM6AT…` | `b188f6d72ec36d82ab40b5d2521b95d4318a57dc78d7eeeb28383cda7818dd89` | https://stellar.expert/explorer/testnet/tx/b188f6d72ec36d82ab40b5d2521b95d4318a57dc78d7eeeb28383cda7818dd89 |
| 8 | Costa | Señalización del sendero costero | 0.05 USDC | 2026-10-04 19:14:07 | 5023532 | `GDOBC2KF…` | `811f6d080a8110fc67c82583c34dcd8b756f8d3f860661d137e9a9069228ba3b` | https://stellar.expert/explorer/testnet/tx/811f6d080a8110fc67c82583c34dcd8b756f8d3f860661d137e9a9069228ba3b |

Con esto hay **8 ejecuciones con hash real** (#1–#8); #5–#8 ejecutadas desde la app. Los eventos de #7 y
#8 están en la ventana del RPC hasta el **11-oct ≈ 19:10 UTC**; pasada esa fecha enlazan por el archivo
versionado (`execution_hashes.json`, ya con las dos líneas nuevas) y por el snapshot de la landing.

Capturas nuevas (`capturas/`):

| Archivo | Qué muestra |
|---|---|
| `12_centro_antes_de_ejecutar_7.png` | Centro: #7 "Votación cerrada · lista para ejecutar" con el botón Ejecutar trustless |
| `13_centro_7_ejecutada_hash_en_card.png` | Card de #7 con "✓ Ejecutada on-chain · tx b188f6d7…18dd89" y el chip |
| `14_centro_ejecuciones_3_5_7.png` | Centro: 3 ejecuciones registradas, **las 3 con transacción verificable** (#3 archivo, #5 y #7 verificadas) |
| `15_costa_antes_de_ejecutar_8.png` | Costa: #8 lista para ejecutar |
| `16_costa_8_ejecutada_hash_en_card.png` | Card de #8 con "✓ Ejecutada on-chain · tx 811f6d08…28ba3b" |
| `17_costa_ejecuciones_2_8.png` | Costa: #2 "Verificada (archivo)" y #8 "Transacción verificada" |
| `18_landing_viva_raizapp_xyz_8_ejecuciones_con_tx_links.png` | raizapp.xyz en vivo (4-oct): bloque "Ejecuciones del fondo · Treasury" con las 8 filas y "en vivo · 2 confirmadas por el RPC" |

### Antes de poder ejecutar: `Proposal(n)` de Governance estaba archivada

El Dashboard no habría mostrado #7 ni #8: al simular `list_active_proposals` de los tres barrios, el
footprint traía entradas en `readWrite` (auto-restore de Protocol 23+), y la app, que lee sin firmante,
falla con `Signer required for write call`. Las archivadas eran cuatro entradas persistentes de
Governance: `Proposal(5)`, `Proposal(6)`, `Proposal(7)` y `Proposal(8)`. **Governance, igual que el
Treasury, crea sus entradas con el TTL mínimo (7 días) y no lo extiende** (H2). Las propuestas se
sembraron el 12 y el 19-sep; el 4-oct ya estaban archivadas.

Cómo se detectó (solo lectura): simular la llamada y mirar `sim.transactionData.getReadWrite()`; si no
está vacío, cada `LedgerKey` del footprint es una entrada que hay que restaurar.

Remedio aplicado (firmado por `raiz-admin`):

- `stellar contract restore --id <governance> --durability persistent --key-xdr …` de las cuatro —
  tx `6d4edecf406188d2372db3f50373652cf930155ef74e269c861e72877fdf33a5`.
- `stellar contract extend --ledgers-to-extend 1500000` de las cuatro —
  tx `ffdade2f9fb9ab092b0185f83e90d66f2d8d3c4e035f8c03e4abe2422d7606a9` (vivas hasta el ledger 6523485,
  ≈ fin de dic-2026).

Claves (`--key-xdr`, ScVal `Vec[Symbol("Proposal"), U64(n)]`): `Proposal(5)`
`AAAAEAAAAAEAAAACAAAADwAAAAhQcm9wb3NhbAAAAAUAAAAAAAAABQ==`, `(6)` `…AAAAAAAABg==`, `(7)` `…AAAAAAAABw==`,
`(8)` `…AAAAAAAACA==` (solo cambia el último byte).

### TTL de las ejecuciones nuevas

`Execution(6)` (la de #7) y `Execution(7)` (la de #8) nacieron con 7 días de vida. Extendidas a
+1 500 000 ledgers (≈ 87 días) — tx `b1654327d26b4c6835a83ca06322312f68647128c9f9aa4727dd4075aa76c03c`.
Verificado con `node scripts/treasury_ttl.js`: las 15 claves del Treasury están VIVAS (≥ 72 días) y,
tras ejecutar, `list_active_proposals` y `get_execution_log` de los tres barrios vuelven a ser lecturas
puras (`readWrite = 0`).

### Estado de la landing

`landing/index.html` del monorepo lleva ya #7 y #8 en el snapshot ("snapshot 4·oct·2026", 8 filas).
**Publicada el 4-oct** en el repo Pages (`JuanWimmin/JuanWimmin.github.io`, commit `455adce`, solo
`index.html`; se comprobó antes que lo publicado era idéntico a la versión previa del monorepo).
raizapp.xyz muestra las 8 filas enlazadas y confirma #7 y #8 en vivo por el RPC — captura
`18_landing_viva_raizapp_xyz_8_ejecuciones_con_tx_links.png`.

## Enlaces comprobados en incógnito (2026-10-04, WP4)

Cada enlace de Stellar Expert se abrió en un Chrome sin sesión ni cookies (perfil nuevo, modo
incógnito, sin extensiones), que es lo que verá un revisor. Los 8 cargan y muestran la transacción
como exitosa con la llamada `execute_proposal(n)` sobre el Treasury `CACZ…PATB`. Además, cada hash
se contrastó con Horizon (`successful: true`, mismo ledger y fecha).

| # | tx | Lo que muestra Stellar Expert | Ledger | Captura |
|---|---|---|---|---|
| 1 | `91c1c35c…04596d` | Successful · `GBLS…YC2P invoked contract CACZ…PATB execute_proposal(1)` | 4537950 | — |
| 2 | `9ca06287…3b4a18` | Successful · `execute_proposal(2)` | 4537952 | — |
| 3 | `aa303a0f…90f5f1` | Successful · `execute_proposal(3)` | 4644673 | — |
| 4 | `db0bcd5f…94eac3` | Successful · `execute_proposal(4)` | 4644679 | `21_stellar_expert_tx_4_incognito.png` |
| 5 | `c891ec26…e24ddc` | Successful · `GAIR…274H invoked contract CACZ…PATB execute_proposal(5)` | 4767487 | `19_stellar_expert_tx_5_incognito.png` |
| 6 | `76452c3a…3cf6e1` | Successful · `execute_proposal(6)` | 4767588 | `20_stellar_expert_tx_6_incognito.png` |
| 7 | `b188f6d7…18dd89` | Successful · `GABZ…ISJ3 invoked contract CACZ…PATB execute_proposal(7)` | 5023515 | — |
| 8 | `811f6d08…28ba3b` | Successful · `execute_proposal(8)` | 5023532 | — |

Las capturas `19`, `20` y `21` son los tres enlaces que van en el campo "Stellar Expert TX Links"
del portal (#5, #6 y #4). Ese mismo día se comprobó que la landing publicada es idéntica a
`landing/index.html` del repo y que sirve las 8 filas enlazadas.

## Lista de cierre de D2 (completa)

- [x] Instalar el APK de la rama en el Motorola G04 y capturar el Dashboard (Centro y Norte) con
      los chips "Ver en Stellar Expert" y el contador de verificadas → `capturas/`.
- [x] Ejecutar #5 (Centro) y #6 (Norte) desde la app (ya ejecutables) → captura de la card con
      "✓ Ejecutada on-chain · tx …" y el chip (camino feliz).
- [x] (hecho el 4-oct, capturas 12–17) Desde el **22-sep ≈ 23:10 UTC**: ejecutar #7 (Centro) y #8 (Costa) desde la app y, antes del
      26-sep, capturar el Dashboard de los tres barrios con ≥3 filas verificadas en total.
- [x] (capturas `11` del 19-sep y `18` del 4-oct) Captura de la landing (sección "05 / La prueba" con
      el tag "en vivo · N con tx verificable ●") tras copiarla al repo Pages.
- [x] (hecho el 4-oct en WP4, los 8; ver "Enlaces comprobados en incógnito") Probar los links de
      Stellar Expert en incógnito.
- [x] (hecho el 4-oct, repo Pages `455adce`, captura `18`) Copiar `landing/index.html` (snapshot con #7 y #8) al repo Pages y capturar raizapp.xyz con las 8 filas.
