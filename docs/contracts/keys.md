# Claves de almacenamiento y TTL

Esta página cierra el inventario de claves del Anexo D del plan (sección 7.2.7) con lo que hace el código de `main`; los contratos no cambian desde b828ee0. Dice, por contrato y por clase de clave:

- dónde vive (durabilidad);
- si el contrato la mantiene viva o puede archivarse (ciclo de vida);
- cómo la enumerará la CLI de TTL del E4;
- qué llamadas la extienden.

Las mismas 43 clases, con su durabilidad y su ciclo de vida, están en [`contracts/key-classes.json`](../../contracts/key-classes.json). La tabla de [Clases de clave](#clases-de-clave) tiene una fila por clase de ese archivo, ni más ni menos. Lo comprueba el test `keys_md_has_one_row_per_class` de `contracts/vectors`.

Los números son de testnet. En otra red cambian en proporción: ver [Las tres reglas de D-24](#las-tres-reglas-de-d-24).

## Cómo se lee

- **Durabilidad.**
  - `instance`: la clave vive dentro de la entrada de instancia del contrato y se extiende con ella.
  - `persistent`: una entrada propia, con su TTL.
  - v2 no usa almacenamiento temporal (7.2.7, línea 864 del plan; no hay `temporary()` fuera de los tests).
- **Ciclo de vida** (las definiciones son las de `contracts/key-classes.json`):
  - `debe-vivir`: el contrato la extiende un paso en cada llamada que termina bien y la lee o la escribe. Pasa por `raiz_common::get_entry`, `set_entry` y `bump_entry` (`contracts/raiz-common/src/lib.rs`).
  - `puede-archivarse`: ninguna llamada la extiende. Archivada, la restaura la transacción que la toque, y la paga quien firma.
- **Enumeración.** Cómo encontrará la CLI de TTL del E4 cada entrada de la clase. Las reglas son las de la sección 10.2 del plan:
  - `static`: la clave no tiene argumentos;
  - `forEach`: una clave por cada elemento de una lista que vive en otra entrada, del mismo contrato o de otro;
  - `range`: una clave por cada entero por debajo de un contador;
  - `list`: una clave por cada elemento de un archivo que entrega quien opera;
  - `optional`: es legítimo que la entrada no exista;
  - `when`: una condición sobre un campo de la entrada.

  La columna es la propuesta del Anexo D, con el cambio de C5 en `Proposal(n)`. El manifiesto lo escribe el E4: ver [Relación con key-classes.json y con la CLI de TTL](#relación-con-key-classesjson-y-con-la-cli-de-ttl).
- **La extienden.** Las funciones del contrato que extienden la entrada cuando van dentro de una transacción que termina bien. Entre paréntesis, el test que lo fija; los de cada contrato están en `contracts/<contrato>/src/test/ttl.rs`.
  - Una lectura extiende lo que lee solo dentro de una transacción. Simulada, no escribe nada: ver [Lo que no extiende nada](#lo-que-no-extiende-nada).
  - Una entrada se extiende una vez por llamada como mucho: al leerla con `get_entry` o al escribirla con `set_entry`.

## Instancia y Wasm

Cada contrato tiene dos entradas más, que no son claves de su `DataKey`:

- la de su instancia, `ContractData` con la clave `LedgerKeyContractInstance`;
- la de su código, `ContractCode` por el hash del Wasm.

`key-classes.json` las lista aparte, como `instance` y `wasm`, con durabilidad `persistent` y ciclo `debe-vivir`. No cuentan entre las 43 clases.

| Contrato | Entrada | Durabilidad | Ciclo de vida | Enumeración | La extienden |
|---|---|---|---|---|---|
| Los cinco | instancia | `persistent` | `debe-vivir` | Por contrato, con su ID | El constructor, al máximo; cada llamada que cambia estado y termina bien, un paso al nivel de quien la paga; `upgrade` |
| Los cinco | Wasm | `persistent` | `debe-vivir` | Por contrato, por el hash de su ejecutable | Las mismas llamadas, a la vez que la instancia |

Todo pasa por `raiz_common::bump_shared_of`, que llama a `extend_ttl_with_limits` del host sobre las dos entradas a la vez.

El nivel de cada llamada que cambia estado:

| Contrato | Nivel de operador | Nivel de usuario | No extienden instancia ni Wasm |
|---|---|---|---|
| Pool | `set_operator`, `upgrade`, `set_cushion_bps`, `register_territory`, `register_merchant`; `deregister_merchant`, `deposit_idle_to_vault` y `redeem_from_vault` cuando llama el operador | `pay_merchant`, `withdraw_to`; `deregister_merchant` cuando llama el comercio; `deposit_idle_to_vault` y `redeem_from_vault` cuando llama el Treasury | Las lecturas (`ct_ttl_pool_reads_leave_instance_and_wasm_alone_in_the_pool_and_in_the_adapter`) |
| Governance | `set_operator`, `upgrade`, `set_territory_admin`, `issue_credential`, `revoke_credential` | `create_proposal`, `vote`, `tally` cuando cierra la propuesta, `mark_executed` | `tally` sobre una propuesta abierta o ya contada; las lecturas (`ct_ttl_governance_reads_and_calls_that_change_nothing_leave_instance_and_wasm_alone`) |
| Treasury | `upgrade` | `execute_proposal` | Las lecturas (`ct_ttl_treasury_reads_leave_instance_and_wasm_alone`) |
| Rewards | `set_operator`, `upgrade`, `register_reward` | `accrue_points` con aporte mayor que 0, `redeem`, `claim_redemption` | `accrue_points` con aporte 0 o menos; las lecturas (`ct_ttl_rewards_reads_and_calls_that_change_nothing_leave_instance_and_wasm_alone`) |
| Adaptador | `upgrade`, `claim_blnd` | Ninguna propia | Sus `deposit`, `withdraw` y lecturas (`ct_ttl_yield_adapter_deposit_withdraw_and_reads_leave_instance_and_wasm_to_the_pool`) |

Notas a la tabla:

- **El adaptador no sabe quién empezó el flujo** que lo llama: su interfaz no lo dice. Por eso su instancia y su Wasm los sube el Pool, al nivel de quien llamó al Pool. Lo hace en `deposit_idle_to_vault` y `redeem_from_vault`, con `PoolContract::bump_with_adapter` (`contracts/pool/src/lib.rs`).
- **Las funciones con dos autoridades suben al nivel de quien llama de verdad.** Lo decide `PoolContract::require_operator_or`.
- **Lo que otro contrato llama dentro de su flujo es nivel de usuario.** Por ejemplo, `withdraw_to` y `mark_executed` dentro de `execute_proposal`, o `accrue_points` dentro de `pay_merchant`. Ver el comentario de `Level::User` en `raiz-common`.

## Clases de clave

Una fila por clase de `contracts/key-classes.json`, en su orden: primero las variantes de `raiz_common::Role` que guarda el contrato, después las de su `DataKey`. `id` es el `BytesN<32>` de un territorio.

| Contrato | Clave | Durabilidad | Ciclo de vida | Enumeración | La extienden |
|---|---|---|---|---|---|
| `pool` | `Admin` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `pool` | `Operator` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `pool` | `Asset` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `pool` | `Treasury` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `pool` | `Rewards` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `pool` | `YieldAdapter` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `pool` | `CushionBps` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `pool` | `Territory(BytesN<32>)` | `persistent` | `debe-vivir` | `forEach AllTerritories` | `register_territory` (la crea), `register_merchant`, `pay_merchant`, `withdraw_to`, `deposit_idle_to_vault`, `redeem_from_vault`, `get_territory`, `get_pool_balance` (`ct_ttl_pool_territory`) |
| `pool` | `Merchant(Address)` | `persistent` | `debe-vivir` | `forEach TerritoryMerchants(id)` | `register_merchant` (la crea), `pay_merchant`, `get_merchant`, `list_merchants`. `deregister_merchant` la borra sin extenderla (`ct_ttl_pool_merchant`) |
| `pool` | `TerritoryMerchants(BytesN<32>)` | `persistent` | `debe-vivir` | `forEach AllTerritories` | `register_territory` (nace vacía), `register_merchant`, `deregister_merchant`, `list_merchants` (`ct_ttl_pool_territory_merchants`) |
| `pool` | `AllTerritories` | `persistent` | `debe-vivir` | `static` | `register_territory`, `list_territories` (`ct_ttl_pool_all_territories`) |
| `governance` | `Admin` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `governance` | `Operator` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `governance` | `Treasury` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `governance` | `TerritoryAdmin(BytesN<32>)` | `persistent` | `debe-vivir` | `forEach` territorios del Pool, `optional` | `set_territory_admin` (la crea o la cambia), `issue_credential`, `revoke_credential` (`ct_ttl_governance_territory_admin`) |
| `governance` | `Credential(Address)` | `persistent` | `debe-vivir` | `list` (la exporta el relayer) | `issue_credential` (la crea), `create_proposal`, `vote`, `get_credential`. `revoke_credential` la borra sin extenderla (`ct_ttl_governance_credential`) |
| `governance` | `Proposal(u64)` | `persistent` | `debe-vivir` | `range ProposalCount`, sin `when` | `create_proposal` (la crea), `vote`, `tally` (también con la propuesta abierta o ya contada), `mark_executed`, `get_proposal`, `list_active_proposals` (todas las del territorio, no solo las activas) (`ct_ttl_governance_proposal`) |
| `governance` | `ProposalCount` | `persistent` | `debe-vivir` | `static` | El constructor (la crea), `create_proposal` (`ct_ttl_governance_proposal_count`) |
| `governance` | `Census(BytesN<32>)` | `persistent` | `debe-vivir` | `forEach` territorios del Pool, `optional` | `set_territory_admin` e `issue_credential` (la crean si falta), `revoke_credential`, `create_proposal`, `get_census` (`ct_ttl_governance_census`) |
| `governance` | `TerritoryProposals(BytesN<32>)` | `persistent` | `debe-vivir` | `forEach` territorios del Pool, `optional` | `create_proposal` (la crea), `list_active_proposals` (`ct_ttl_governance_territory_proposals`) |
| `governance` | `Vote(u64, Address)` | `persistent` | `puede-archivarse` | No se enumera | Ninguna (`ct_ttl_governance_vote`) |
| `treasury` | `Admin` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `treasury` | `Pool` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `treasury` | `Governance` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `treasury` | `Execution(u64)` | `persistent` | `debe-vivir` | `range TotalExecutions` | `execute_proposal` (la crea), `get_execution`, `get_execution_log` (`ct_ttl_treasury_execution`) |
| `treasury` | `ExecutionCount(BytesN<32>)` | `persistent` | `debe-vivir` | `forEach` territorios del Pool, `optional` | `execute_proposal` (la crea), `get_execution_count` (`ct_ttl_treasury_execution_count`) |
| `treasury` | `TerritoryExecutions(BytesN<32>)` | `persistent` | `debe-vivir` | `forEach` territorios del Pool, `optional` | `execute_proposal` (la crea), `get_execution_log` (`ct_ttl_treasury_territory_executions`) |
| `treasury` | `TotalExecutions` | `persistent` | `debe-vivir` | `static` | El constructor (la crea), `execute_proposal` (`ct_ttl_treasury_total_executions`) |
| `rewards` | `Admin` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `rewards` | `Operator` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `rewards` | `Pool` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `rewards` | `Points(Address)` | `persistent` | `puede-archivarse` | No se enumera | Ninguna (`ct_ttl_rewards_points`) |
| `rewards` | `Reward(u64)` | `persistent` | `debe-vivir` | `range RewardCount` | `register_reward` (la crea), `redeem`, `claim_redemption`, `get_reward`, `list_rewards` (`ct_ttl_rewards_reward`) |
| `rewards` | `RewardCount` | `persistent` | `debe-vivir` | `static` | El constructor (la crea), `register_reward` (`ct_ttl_rewards_reward_count`) |
| `rewards` | `Redemption(u64)` | `persistent` | `puede-archivarse` | No se enumera | Ninguna (`ct_ttl_rewards_redemption`) |
| `rewards` | `RedemptionCount` | `persistent` | `debe-vivir` | `static` | El constructor (la crea), `redeem` (`ct_ttl_rewards_redemption_count`) |
| `rewards` | `TerritoryRewards(BytesN<32>)` | `persistent` | `debe-vivir` | `forEach` territorios del Pool, `optional` | `register_reward` (la crea), `list_rewards` (`ct_ttl_rewards_territory_rewards`) |
| `yield_adapter` | `Admin` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `yield_adapter` | `Pool` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `yield_adapter` | `BlendPool` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `yield_adapter` | `Asset` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |
| `yield_adapter` | `Shares(BytesN<32>)` | `persistent` | `debe-vivir` | `forEach` territorios del Pool, `optional` | `deposit` (la crea), `withdraw`, `shares_of`, `value_of`; desde el Pool, a través de esas, `deposit_idle_to_vault`, `redeem_from_vault`, `get_vault_shares` y `get_vault_value` (`ct_ttl_yield_adapter_shares`) |
| `yield_adapter` | `TotalShares` | `instance` | `debe-vivir` | Con la instancia | Con la instancia |

Cuenta: 21 de instancia, 19 persistentes que deben vivir y 3 que pueden archivarse (`Vote`, `Points` y `Redemption`).

Notas a la enumeración, para el E4:

- **Territorios que el Pool no conoce.** Governance no guarda la dirección del Pool (`GovernanceConfig` tiene `admin`, `operator` y `treasury`). Por eso `set_territory_admin`, `issue_credential` y `create_proposal` aceptan cualquier `BytesN<32>`. `register_reward` de Rewards tampoco comprueba el territorio. Una entrada con un `id` que no está en `AllTerritories` del Pool no la encuentra un `forEach` sobre los territorios del Pool:
  - `TerritoryAdmin`, `Census` y `TerritoryProposals` de Governance;
  - `ExecutionCount` y `TerritoryExecutions` del Treasury, que salen de una propuesta;
  - `TerritoryRewards` de Rewards.

  `Proposal(n)` y `Reward(n)` sí se encuentran con su `range`, y llevan el territorio dentro.
- **`TerritoryRewards(id)` y `optional`.** El Anexo D (línea 1365) no la marca `optional`, pero la entrada no existe hasta el primer `register_reward` del territorio.
- **`TerritoryMerchants(id)`** nace vacía con el territorio (`register_territory`): existe para todo `id` de `AllTerritories`, y no necesita `optional`.

## Las dos dudas del Anexo D

El Anexo D (línea 1371) dejó dos dudas. C5 (PR #15) las cerró así.

**`Proposal(n)` debe vivir siempre, también cerrada o ejecutada.** El comentario de `DataKey::class` en `contracts/governance/src/lib.rs` da la razón: "cuesta poco y la CLI de TTL la enumera con `range ProposalCount` sin condición".

- Es lo mismo que el Anexo D ponía a favor de mantenerla ("cuesta poco y simplifica la CLI").
- Con eso la regla `when` no hace falta para ninguna clase de v2.
- `tally` la extiende en todos los casos, también cuando solo devuelve el estado: lee con `get_entry` (`GovernanceContract::tally`).
- El PR #15 anota que el Anexo D (línea 1357) y 7.2.7 (línea 863) quedan desactualizados: los dos dejan archivar las propuestas cerradas.

**`Points` y `Redemption` pueden archivarse y no se extienden nunca.** El comentario de `DataKey::class` en `contracts/rewards/src/lib.rs` da la razón: "archivados no se pierden, los restaura la transacción que los toque y la paga quien firma".

- Mantener vivos los puntos mientras tengan saldo exigiría enumerarlos, y Rewards no guarda la lista de pagadores: su `DataKey` no tiene un índice de `Points`.
- Un canje es un registro de un pago ya hecho. Se lee en `claim_redemption` y en `get_redemption`.
- `Vote(u64, Address)` sigue la misma regla. Según el comentario de su clase, "solo sirve para no votar dos veces: archivado, lo restaura la transacción que lo toque". Un voto archivado no es un voto que falta.
- Que una entrada archivada vuelve con el TTL mínimo cuando una llamada la toca lo fija `ct_ttl_common_09_an_archived_entry_comes_back_with_the_minimum_when_a_call_touches_it` (`contracts/raiz-common/src/test.rs`), en el entorno de test del SDK. En testnet no se comprobó.

## Las tres reglas de D-24

Las calcula `raiz_common::bump_shared_of` y `raiz_common::bump_entry` como fracciones de `env.storage().max_ttl()`, sin constantes en días ni en ledgers. Los números de abajo son consecuencia de la configuración de testnet, no constantes del contrato. El Anexo C midió el 8-dic-2026 un máximo de 3 110 400 ledgers (180 días), un mínimo persistente de 120 960 (7 días) y 5 s por ledger, es decir, 17 280 ledgers por día. Si la red cambia la cadencia o el máximo, los umbrales cambian en proporción (7.2.7, línea 858 del plan).

`ct_ttl_common_01_the_numbers_on_testnet` fija los números en el entorno de test del SDK, que usa esos mismos parámetros. `max_ttl()` no cuenta el ledger actual: vale 3 110 399.

| Regla | Paso | Cuándo sube | Techo | Test |
|---|---|---|---|---|
| El operador: el admin, el operador o el admin de un territorio, sobre instancia y Wasm | max/26 = 119 630 ledgers, unos 6,9 días (el plan redondea a 7) | Si al TTL le falta al menos un paso para el máximo: 2 990 769 ledgers o menos | max, 3 110 399 ledgers (180 días menos un ledger) | `ct_ttl_common_03_an_operator_call_raises_instance_and_wasm_one_step_towards_the_max`; `ct_ttl_op_*` del Pool, Governance, Rewards y el adaptador |
| El usuario: un pagador, un comercio, un residente, cualquiera, o un contrato dentro del flujo de otro, sobre instancia y Wasm | max/180 = 17 279 ledgers, un día menos un ledger | Solo si quedan 501 120 ledgers (29 días) o menos | max/6 = 518 399 ledgers (30 días menos un ledger) | `ct_ttl_common_04_a_user_call_raises_one_day_only_with_29_days_or_less`; `ct_ttl_user_*` del Pool, Governance, Treasury y Rewards |
| Las entradas `debe-vivir` | max/26 = 119 630 ledgers, unos 6,9 días | Si al TTL le falta al menos un paso para el máximo | max | `ct_ttl_common_05_an_entry_rises_one_step_per_call_towards_the_max`; uno por clase (tabla de arriba) |

Además:

- **El constructor deja instancia y Wasm en el máximo**, de una vez (`raiz_common::bump_shared_to_max`; `ct_ttl_*_constructor_leaves_instance_and_wasm_at_the_max`). Un contrato recién desplegado nacería con el mínimo de 7 días.
- **Una entrada nueva nace con el mínimo de la red**, 120 959 ledgers (7 días menos un ledger).
  - Las `debe-vivir` se crean con `set_entry`, que les suma un paso: nacen con 240 589 ledgers, unos 13,9 días.
  - Las `puede-archivarse` nacen con 120 959 y no suben nunca.
- **Cada regla sube exactamente un paso o nada.** `extend_ttl_with_limits` se llama con mínimo y máximo iguales al paso. Lo que una llamada hace pagar de alquiler tiene cota.
- **La cota es por llamada, no por transacción.** Una transacción que llama varias veces al mismo contrato le suma un paso por cada llamada que cambia estado. El caso mayor es `execute_proposal` (`ct_ttl_treasury_execute_proposal_extends_each_contract_once_per_call`):
  - Governance sube dos pasos de usuario: `tally`, que cierra la propuesta, y `mark_executed`;
  - el Pool, uno o dos: `withdraw_to`, y `redeem_from_vault` si antes rescata del adaptador;
  - el adaptador, uno si hay inversión;
  - el Treasury, uno.

## upgrade y el Wasm nuevo

Lo que hace hoy `raiz_common::upgrade` (`contracts/raiz-common/src/lib.rs`), que llaman los cinco contratos:

1. exige la firma del admin;
2. cambia el ejecutable con `update_current_contract(ContractExecutable::Wasm(..))`; la llamada en curso sigue con el código anterior;
3. publica `upgraded`;
4. sube instancia y Wasm un paso de operador, con `bump_shared_operator`.

Después del cambio, el Wasm que sube es el nuevo. Ese Wasm nació al subirlo, con el mínimo de la red (120 959 ledgers en testnet). Queda con 120 959 + 119 630 = 240 589 ledgers, unos 14 días, si `upgrade` va en el mismo ledger que la subida, y con menos cuanto más tiempo pase entre las dos. El Wasm anterior no se toca. Lo fija `ct_upg_ttl_upgrade_extends_the_instance_and_the_new_wasm_one_operator_step` (`contracts/upgrade/tests/upgrade/main.rs`), en el entorno de test; en testnet no se comprobó.

Consecuencia: si en unos 14 días ninguna llamada de operador lo sube, el código nuevo se archiva. La siguiente transacción que lo toque paga su restauración. Por eso el procedimiento de [roles.md](roles.md#b-actualizar-un-contrato) termina vigilando ese TTL.

Para decidir: el PR #16 plantea al dueño si `upgrade` debería dejar instancia y Wasm en el máximo, como el constructor. Sería una línea: `bump_shared_to_max` en lugar de `bump_shared_operator`. Hasta que se decida, el código es el descrito arriba.

## Lo que no extiende nada

- **Una lectura simulada.** La simulación no escribe nada: lo que la app lee simulando no extiende ni cobra. La misma lectura dentro de una transacción sí extiende las entradas que lee. Lo dicen el comentario del bloque de TTL de `raiz-common` y el de las lecturas del Pool (`contracts/pool/src/lib.rs`, antes de `version`). Es comportamiento del host. No hay test con la app ni con el relayer, y en testnet no se comprobó (lo anota el PR #15).
- **Las lecturas, sobre la instancia y el Wasm.** Ninguna lectura los sube, ni dentro de una transacción. Ver los tests de la columna "No extienden" en [Instancia y Wasm](#instancia-y-wasm).
- **Una llamada que termina en error.** El host deshace todo lo que hizo, extensiones incluidas (`ct_ttl_common_08_a_call_that_ends_in_error_extends_nothing` y `ct_ttl_*_a_call_that_ends_in_error_extends_nothing*` de cada contrato).
- **Una llamada que no cambia nada:** `tally` sobre una propuesta abierta o ya contada, y `accrue_points` con aporte 0. No suben la instancia ni el Wasm; `tally` sí extiende la propuesta que lee.
- **Leer una entrada que no existe** no extiende nada y no falla (`ct_ttl_common_06_reading_a_missing_entry_extends_nothing_and_does_not_fail`).
- **Las tres clases `puede-archivarse`:** `Vote`, `Points` y `Redemption`.
- **Lo que se borra:** `Merchant` en `deregister_merchant` y `Credential` en `revoke_credential`.
- **Las entradas de otros contratos.** La única excepción es la instancia y el Wasm del adaptador, que sube el Pool. Quedan fuera:
  - los saldos del Pool y del adaptador en el contrato del activo;
  - la posición del adaptador en Blend.

  El Anexo D (línea 1369) deja los saldos del activo a la CLI, marcados como ajenos. La posición en Blend no está en el Anexo D.

## Coste

Nada de esta sección se midió sobre v2. Son estimaciones del plan, con las tarifas de testnet del 8-dic-2026 (UTC). 1 XLM son 10 000 000 stroops.

- **7.2.7 (línea 869).** Un paso del operador sobre un Wasm de 21 KB cuesta unos 3 XLM (30 000 000 stroops). Un paso de usuario, unos 0,44 XLM (4 400 000 stroops).
- **Anexo C (línea 1333), alquiler por byte.** Es un ajuste de tres parámetros sobre tres extensiones medidas en v1:
  - Wasm, 0,0212 XLM (212 000 stroops) por KB y día;
  - datos, 0,0031 XLM (31 000 stroops) por KB y día;
  - unas 0,0012 XLM (12 000 stroops) fijas por entrada.

  De ahí, el Wasm del Pool de v1 (21 072 B) cuesta unos 0,44 XLM al día. Los cinco Wasm de v1 cuestan 1,50 XLM al día y unas 270 XLM por 180 días. Restaurar cuesta casi lo mismo que pagar los 7 días con los que vuelve la entrada. El plan lo da "como orden de magnitud, no como tarifa".
- **Anexo C, medidas sobre v1** el 8-dic-2026, que dan el orden de lo que cuesta dejar archivar:
  - una lectura con el Pool archivado, 33 282 297 stroops (3,33 XLM); la misma después, 6 868 stroops (0,0007 XLM);
  - restaurar los 5 Wasm (72 564 B), 10,5111 XLM;
  - extender a 45 días los 5 Wasm y las 25 entradas más grandes, 58,2851 XLM.
- **Con los tamaños de v2**, el mismo ajuste daría unos 1,4 XLM al día por los cinco. Los cinco Wasm suman 69 781 B, según el informe del job `wasm` de CI sobre b828ee0 (ejecución 48448955996); en v1 eran 72 564 B. Es la misma estimación, no una medida. Los Wasm que despliega C7 se compilan de otra forma (ver [roles.md](roles.md#b-actualizar-un-contrato)) y sus tamaños no se compararon.

Las medidas reales las publicará el despliegue de C7, que llegó a `main` después de la base de esta rama y el 9-dic-2026 no se había ejecutado. Es lo que pide 7.2.7 (línea 869), y lo hace `deploy` de `tools/evidence` (`src/fees.ts`):
- entre la subida y el despliegue, simula extender el TTL del código de cada contrato 1 y 7 días por encima de su vencimiento, y anota el `minResourceFee` de cada simulación en `fees.ttlExtension`;
- después del despliegue, anota hasta qué ledger viven la instancia y el código de cada uno, en `fees.ttlAfterDeploy`.

Según `tools/evidence/README.md`, `verify` no comprueba ninguna de las dos. El E4 las llevará a esta carpeta (sección 10.3: "coste medido de mantenerlos vivos").

## Relación con key-classes.json y con la CLI de TTL

- **`contracts/key-classes.json`** (esquema `raiz-key-classes/1`) es la versión para máquinas de la tabla de [Clases de clave](#clases-de-clave): contrato, variante, argumentos, durabilidad y ciclo de vida, y aparte `instance` y `wasm`.
  - Lo escribe el test `key_classes_json` de `contracts/vectors`, a partir de `DataKey::class()` de cada crate. Ese `match` es exhaustivo: una variante nueva sin clase no compila.
  - Se regenera con `UPDATE_VECTORS=1 cargo test -p raiz-vectors`, desde `contracts/`. Sin esa variable, el test falla si el archivo no coincide.
  - No lleva la enumeración ni las llamadas que extienden: eso está aquí.
- **`keys_md_has_one_row_per_class`**, en el mismo crate, comprueba que la tabla de esta página tiene una fila por cada clase del archivo, con la misma durabilidad y el mismo ciclo de vida, y ninguna más. Si cambia una clase, hay que cambiar las dos cosas.
- **La CLI de TTL del E4** (sección 10.2) leerá su manifiesto contra `key-classes.json`: una entrada por cada clase, y ninguna más. Las reglas de enumeración de esta página son su punto de partida.
  - Los contratos extienden lo que se usa, una llamada cada vez. La CLI cubre la inactividad: lo que debe vivir y nadie toca, como la instancia y el Wasm de un contrato sin llamadas, el Wasm nuevo tras `upgrade` o los datos de un territorio sin actividad.
  - Lo archivado lo reporta y no lo restaura.
