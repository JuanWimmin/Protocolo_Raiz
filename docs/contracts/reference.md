# Referencia de los contratos v2

Las funciones, los eventos y los errores de los cinco contratos, según el código de `main`. Donde el código y el plan del SOW 2 no coinciden, manda el código, y la diferencia queda en [Diferencias con el plan](#diferencias-con-el-plan). La referencia de `pocket` es [su especificación](../protocol/pocket-envelope-v1.md#5-el-contrato), y aquí está solo [lo que hace distinto](#pocket).

Las firmas, los tipos, los eventos y los números de error de esta página se pueden comprobar contra la interfaz que exporta cada Wasm. Con el Wasm compilado como en [roles.md](roles.md#b-actualizar-un-contrato):

```bash
cd contracts
stellar contract info interface --wasm target/wasm/pool.wasm --output json-formatted
```

Los nombres y números de error están también en `contracts/vectors/errors.json`, y en `contracts/vectors/events.json`, un ejemplo de cada evento salvo los cuatro propios de Rewards y del adaptador.

## Convenciones

- **Firmas.** Sin `env: Env`, como en la interfaz exportada.
- **Quién puede llamar:**
  - **admin** y **operador**: los roles guardados en el constructor. Lo comprueban `raiz_common::require_admin` y `raiz_common::require_operator`, que leen la dirección guardada y le exigen la firma. Ver [roles.md](roles.md).
  - **autoridad emisora**: el admin del territorio si lo tiene; si no, el operador (`GovernanceContract::require_issuing_authority`).
  - **el Pool** y **el Treasury**: el contrato guardado en el constructor, con `raiz_common::require_auth_of`. La llamada tiene que venir de ese contrato.
  - **firma `x`**: la dirección que se pasa en el argumento `x` tiene que autorizar la llamada (`require_auth`).
  - **cualquiera**: sin firma.
- **Falta de firma.** No es un error del contrato. El host aborta con `Error(Auth, InvalidAction)`; así lo comprueban los tests CT-UPG-01 a 05 (`contracts/upgrade/tests/upgrade/main.rs`).
- **Errores.** Llegan como `Error(Contract, #n)`. Cada contrato numera en su centena: Pool 1xx, Governance 2xx, Treasury 3xx, Rewards 4xx y adaptador 5xx (`ct_err_01_error_numbers_are_in_the_*_series` de cada contrato). `pocket`, 6xx (`error_numbers_are_in_the_600_series`).
  - Un error de otro contrato, en una llamada cruzada, llega con el número del contrato que lo dio, y la transacción entera se deshace. Lo comprueban `ct_err_02_an_error_from_the_pool_arrives_with_the_number_of_the_pool` (Treasury) y `test_redeem_from_vault_rejects_cross_territory_raid_through_pool` (el 502 del adaptador a través del Pool).
- **Montos.** `i128` en stroops del activo, su unidad mínima. Con USDC, 7 decimales: 10 000 000 stroops son 1 USDC.
- **Tiempos.** Segundos de la hora del ledger (`env.ledger().timestamp()`).
- **Eventos.** Todos con `#[contractevent]`. El tema 0 es el nombre del evento, como `Symbol`.
  - Los datos van en mapa, que se lee por nombre.
  - Rewards y el adaptador son la excepción: sus eventos llevan los datos en vector, como en v1.
- **TTL.** Toda función que cambia estado extiende instancia, Wasm y entradas según [keys.md](keys.md).

## Común a los cinco

| Función | Quién | Qué hace | Errores |
|---|---|---|---|
| `__constructor(..) -> Result<(), Error>` | Quien despliega, una sola vez | Guarda roles y referencias. Valida que cada referencia sea una dirección de contrato, sin mirar si existe (`raiz_common::ensure_contract`). Donde hay operador, valida que no sea el admin. Deja instancia y Wasm en el máximo de TTL. No hay `initialize` (`ct_ctor_04_*`) ni función que cambie las referencias | `NotAContract` en los cinco; `InvalidOperator` donde hay operador. Los números, en cada contrato |
| `upgrade(new_wasm_hash: BytesN<32>) -> Result<(), Error>` | admin | `raiz_common::upgrade`: cambia el código del contrato por el Wasm de ese hash, que ya tiene que estar subido. El estado, las referencias y los roles siguen (`ct_upg_06_after_upgrading_the_five_references_and_roles_stay`). Publica `upgraded` | Ninguno del contrato. Con un Wasm no subido, el host da `Error(Storage, MissingValue)` y nada cambia (`ct_upg_a_wasm_that_was_never_uploaded_changes_nothing`) |
| `version() -> u32` | cualquiera | Devuelve 2 (D-49). Solo el Wasm de pruebas que compila la feature `upgrade-fixture` devuelve 3 | — |
| `config() -> <Contrato>Config` | cualquiera | Devuelve los roles y las referencias guardados (`ct_ctor_01_config_returns_what_the_constructor_received`) | — |

`set_operator(new_operator: Address) -> Result<(), Error>` existe solo en el Pool, en Governance y en Rewards, y solo la llama el admin:

- cambia el operador (`raiz_common::set_operator`);
- rechaza al admin como operador, con `InvalidOperator`;
- publica `operator_set` (`ct_role_03_set_operator_moves_the_role_and_says_so`).

El Treasury y el adaptador no tienen operador.

Eventos comunes:

| Tema 0 | Temas siguientes | Datos | Lo publica |
|---|---|---|---|
| `upgraded` | — | `wasm_hash: BytesN<32>` | `upgrade`, en los cinco y en `pocket` |
| `operator_set` | — | `operator: Address` | `set_operator`, en el Pool, Governance y Rewards |

## Pool

Cobra los pagos a los comercios, guarda el fondo de cada territorio y lo invierte a través del adaptador. Código: `contracts/pool/src/lib.rs`, `PoolContract`.

```rust
fn __constructor(admin: Address, operator: Address, asset: Address, treasury: Address, rewards: Address, yield_adapter: Address) -> Result<(), Error>
fn set_operator(new_operator: Address) -> Result<(), Error>
fn upgrade(new_wasm_hash: BytesN<32>) -> Result<(), Error>
fn set_cushion_bps(bps: u32) -> Result<(), Error>
fn register_territory(id: BytesN<32>, name: String) -> Result<(), Error>
fn register_merchant(merchant: Address, territory_id: BytesN<32>, name: String, category: Symbol, lat_e3: i32, lng_e3: i32, consent: BytesN<32>) -> Result<(), Error>
fn deregister_merchant(caller: Address, merchant: Address) -> Result<(), Error>
fn pay_merchant(payer: Address, merchant: Address, price: i128, contribute: bool) -> Result<i128, Error>
fn withdraw_to(territory_id: BytesN<32>, recipient: Address, amount: i128) -> Result<(), Error>
fn deposit_idle_to_vault(caller: Address, territory_id: BytesN<32>, amount: i128) -> Result<(), Error>
fn redeem_from_vault(caller: Address, territory_id: BytesN<32>, shares: i128) -> Result<(), Error>
fn version() -> u32
fn config() -> PoolConfig
fn get_pool_balance(territory_id: BytesN<32>) -> i128
fn get_vault_shares(territory_id: BytesN<32>) -> i128
fn get_vault_value(territory_id: BytesN<32>) -> i128
fn get_territory(id: BytesN<32>) -> Result<TerritoryData, Error>
fn get_merchant(merchant: Address) -> Result<MerchantData, Error>
fn list_merchants(territory_id: BytesN<32>, start: u32, limit: u32) -> Vec<MerchantData>
fn list_territories() -> Vec<BytesN<32>>
```

| Función | Quién | Qué hace | Errores |
|---|---|---|---|
| `__constructor` | Quien despliega | Ver [Común a los cinco](#común-a-los-cinco). `asset`, `treasury`, `rewards` y `yield_adapter` tienen que ser direcciones de contrato. Fija el colchón en 2 000 bps | `InvalidOperator` (113), `NotAContract` (114) |
| `set_operator` | admin | Ver [Común a los cinco](#común-a-los-cinco) | `InvalidOperator` (113) |
| `upgrade` | admin | Ver [Común a los cinco](#común-a-los-cinco) | — |
| `set_cushion_bps` | admin | Fija el colchón líquido, en bps: la parte del fondo de un territorio que no se invierte. No publica evento | `InvalidBps` (111): más de 10 000 |
| `register_territory` | operador | Crea el territorio con saldo, acumulado y pagos a 0, lo añade al final de la lista de territorios y le crea un índice de comercios vacío. Publica `territory_registered` | `InvalidName` (107): nombre vacío o fuera de 2 a 40 caracteres; `TerritoryExists` (103) |
| `register_merchant` | operador | Registra el comercio, con `registered_at` igual a la hora del ledger, y lo añade al final del índice del territorio. Publica `merchant_registered`, que no lleva el nombre | `InvalidName` (107): no vacío y fuera de 2 a 40 caracteres; `InvalidCoordinates` (108); `ConsentRequired` (109): `consent` en 32 ceros; `TerritoryNotFound` (102); `MerchantExists` (105): la dirección ya es comercio, de ese u otro territorio |
| `deregister_merchant` | El operador o el propio comercio, como `caller`, con su firma | Borra el comercio y lo quita del índice sin cambiar el orden de los demás. Después no se le puede pagar, no aparece en la lista y se puede volver a registrar (`ct_mer_03_the_merchant_or_the_operator_deregister_and_then_it_cannot_be_paid`). Publica `merchant_removed`, con `by_merchant` verdadero si `caller` es el comercio | `Unauthorized` (101): `caller` no es el operador ni el comercio; `MerchantNotFound` (104) |
| `pay_merchant` | firma `payer`: una cuenta o un contrato (`ct_pay_07_a_contract_account_pays_like_any_payer`) | Calcula el aporte `c`: 0 si `contribute` es falso; si es verdadero, `c = piso(price × 200 / 10 000)`. Transfiere `price` del pagador al comercio y, si `c > 0`, `c` del pagador al Pool; ninguna otra transferencia (`ct_pay_06_…`, `ct_pay_09_there_is_no_fee`). Suma `c` al saldo y al acumulado del territorio en que está registrado el comercio al ejecutarse el pago (la firma del pagador no fija el territorio: [límites](limits.md#pool)), y cuenta el pago, también con `c = 0`. Si `c > 0`, llama a `Rewards.accrue_points(payer, c)`. Publica `payment_v2`. Devuelve `c` | `InvalidAmount` (106): `price` de 0 o menos, o un cálculo que no cabe en `i128`; `MerchantNotFound` (104), también si se dio de baja; `TerritoryNotFound` (102). Un saldo insuficiente del pagador lo rechaza el contrato del activo |
| `withdraw_to` | el Treasury | Paga `amount` del saldo líquido del territorio a `recipient`. No publica evento: la ejecución la anuncia el Treasury con `execution_v2` | `TerritoryNotFound` (102); `InvalidAmount` (106): `amount` de 0 o menos, o mayor que el saldo líquido |
| `deposit_idle_to_vault` | El operador o el Treasury, como `caller`, con su firma. El Treasury no la llama hoy | Comprueba el colchón: tras invertir, `(saldo − amount) × 10 000` tiene que ser al menos `(saldo + valor invertido) × cushion_bps`. Transfiere `amount` al adaptador, que lo deposita en Blend, y lo resta del saldo líquido. Publica `vault_deposit` con las shares que devuelve el adaptador | `Unauthorized` (101); `TerritoryNotFound` (102); `InvalidAmount` (106): `amount` de 0 o menos, o mayor que el saldo líquido; `InsufficientLiquidity` (110); los del adaptador |
| `redeem_from_vault` | El operador o el Treasury, como `caller`, con su firma | Rescata `shares` del territorio en el adaptador hacia el Pool y suma lo recibido al saldo líquido. Publica `vault_redeem` con lo recibido y las shares | `Unauthorized` (101); `TerritoryNotFound` (102); `InvalidAmount` (106): `shares` de 0 o menos; los del adaptador, como `InsufficientShares` (502) si pide más shares de las que tiene el territorio |
| `version`, `config` | cualquiera | Ver [Común a los cinco](#común-a-los-cinco) | — |
| `get_pool_balance` | cualquiera | El saldo líquido del territorio; 0 si no existe | — |
| `get_vault_shares`, `get_vault_value` | cualquiera | Las shares del territorio en el adaptador y su valor actual en el activo: `shares_of` y `value_of` del adaptador | — |
| `get_territory` | cualquiera | El territorio | `TerritoryNotFound` (102) |
| `get_merchant` | cualquiera | El comercio | `MerchantNotFound` (104) |
| `list_merchants` | cualquiera | Los comercios del territorio en orden de registro, desde la posición `start`, hasta `limit`. Una página más corta que `limit` es la última; pasado el final, o con un territorio sin comercios o inexistente, la lista viene vacía (`ct_mer_04_list_merchants_pages_without_gaps_or_repeats`) | `InvalidPage` (112): `limit` mayor que 50. La firma no devuelve `Result`: el error sale con `panic_with_error!` y quien llama lo ve igual, como el error 112 |
| `list_territories` | cualquiera | Los territorios registrados, en orden de registro | — |

Tipos:

- **`PoolConfig { admin, operator, asset, treasury, rewards, yield_adapter, contribution_bps: u32, cushion_bps: u32 }`.** `contribution_bps` vale siempre 200: es la constante `CONTRIBUTION_BPS`, y cambiarla exige actualizar el contrato (D-20).
- **`TerritoryData { id: BytesN<32>, name: String, pool_balance: i128, total_collected: i128, payment_count: u64 }`:**
  - `pool_balance` es el saldo líquido; lo invertido se ve con `get_vault_value`;
  - `total_collected` es la suma de los aportes;
  - `payment_count` cuenta los pagos a comercios del territorio, con aporte o sin él.
- **`MerchantData { address: Address, territory_id: BytesN<32>, name: String, category: Symbol, lat_e3: i32, lng_e3: i32, consent: BytesN<32>, registered_at: u64 }`.** `name` puede ir vacío.

Eventos:

| Tema 0 | Temas siguientes | Datos | Lo publica | Test |
|---|---|---|---|---|
| `payment_v2` | `territory: BytesN<32>`, `merchant: Address` | `asset: Address`, `price: i128`, `contribution: i128`, `contribute: bool` | `pay_merchant` | `ct_evt_01_…` |
| `territory_registered` | `territory: BytesN<32>` | `name: String` | `register_territory` | `ct_evt_03_…` |
| `merchant_registered` | `territory: BytesN<32>`, `merchant: Address` | `category: Symbol`, `lat_e3: i32`, `lng_e3: i32`, `consent: BytesN<32>` | `register_merchant` | `ct_evt_04_…` |
| `merchant_removed` | `territory: BytesN<32>`, `merchant: Address` | `by_merchant: bool` | `deregister_merchant` | `ct_evt_05_…` |
| `vault_deposit` | `territory: BytesN<32>` | `amount: i128`, `shares: i128` | `deposit_idle_to_vault` | `ct_evt_06_…` |
| `vault_redeem` | `territory: BytesN<32>` | `amount: i128` (lo recibido), `shares: i128` | `redeem_from_vault` | `ct_evt_07_…` |
| `operator_set`, `upgraded` | Ver [Común a los cinco](#común-a-los-cinco) | | | |

Ningún evento del Pool lleva al pagador: lo comprueba `ct_evt_02_no_raiz_event_of_a_payment_names_the_payer_but_the_token_ones_do`, que afirma también que los eventos del token sí lo llevan.

Errores (`contracts/pool/src/lib.rs`, `enum Error`):

| Nombre | Número | Cuándo |
|---|---|---|
| `Unauthorized` | 101 | `caller` no es quien la función admite (`deregister_merchant`, `deposit_idle_to_vault`, `redeem_from_vault`) |
| `TerritoryNotFound` | 102 | El territorio no existe |
| `TerritoryExists` | 103 | `register_territory` de un territorio que ya existe |
| `MerchantNotFound` | 104 | El comercio no existe o se dio de baja |
| `MerchantExists` | 105 | `register_merchant` de una dirección que ya es comercio |
| `InvalidAmount` | 106 | Precio, monto o shares de 0 o menos; monto mayor que el saldo líquido; un cálculo que no cabe en `i128` |
| `InvalidName` | 107 | Nombre fuera de 2 a 40 caracteres, o vacío en un territorio |
| `InvalidCoordinates` | 108 | `lat_e3` fuera de [−90 000, 90 000] o `lng_e3` fuera de [−180 000, 180 000] |
| `ConsentRequired` | 109 | `consent` en 32 ceros |
| `InsufficientLiquidity` | 110 | La inversión dejaría el saldo líquido por debajo del colchón |
| `InvalidBps` | 111 | `set_cushion_bps` con más de 10 000 |
| `InvalidPage` | 112 | `list_merchants` con `limit` mayor que 50 |
| `InvalidOperator` | 113 | El operador sería el admin (constructor, `set_operator`) |
| `NotAContract` | 114 | Una referencia del constructor no es una dirección de contrato |

## Governance

Credenciales de residente, propuestas, votos y recuento. Código: `contracts/governance/src/lib.rs`, `GovernanceContract`.

```rust
fn __constructor(admin: Address, operator: Address, treasury: Address) -> Result<(), Error>
fn set_operator(new_operator: Address) -> Result<(), Error>
fn upgrade(new_wasm_hash: BytesN<32>) -> Result<(), Error>
fn set_territory_admin(territory_id: BytesN<32>, territory_admin: Address) -> Result<(), Error>
fn issue_credential(issuer: Address, resident: Address, territory_id: BytesN<32>) -> Result<(), Error>
fn revoke_credential(issuer: Address, resident: Address) -> Result<(), Error>
fn create_proposal(proposer: Address, territory_id: BytesN<32>, description: String, amount: i128, recipient: Address, duration_days: u32) -> Result<u64, Error>
fn vote(resident: Address, proposal_id: u64, support: bool) -> Result<(), Error>
fn tally(proposal_id: u64) -> Result<ProposalStatus, Error>
fn mark_executed(proposal_id: u64) -> Result<(), Error>
fn version() -> u32
fn config() -> GovernanceConfig
fn get_proposal(proposal_id: u64) -> Result<Proposal, Error>
fn get_credential(resident: Address) -> Result<Credential, Error>
fn get_census(territory_id: BytesN<32>) -> u32
fn list_active_proposals(territory_id: BytesN<32>) -> Vec<Proposal>
```

| Función | Quién | Qué hace | Errores |
|---|---|---|---|
| `__constructor` | Quien despliega | Ver [Común a los cinco](#común-a-los-cinco). `treasury` tiene que ser una dirección de contrato. Pone a 0 el contador de propuestas | `InvalidOperator` (211), `NotAContract` (212) |
| `set_operator` | admin | Ver [Común a los cinco](#común-a-los-cinco) | `InvalidOperator` (211) |
| `upgrade` | admin | Ver [Común a los cinco](#común-a-los-cinco) | — |
| `set_territory_admin` | admin | Nombra o cambia al admin del territorio, que pasa a ser su autoridad emisora en lugar del operador. Pone a 0 el censo del territorio si no existía. No publica evento (`ct_evt_18_…`). No hay función para quitarlo, solo para cambiarlo. No comprueba que el territorio exista en el Pool: Governance no guarda la dirección del Pool | — |
| `issue_credential` | La autoridad emisora del territorio, como `issuer`, con su firma | Crea la credencial de `resident` en el territorio, con `issued_at` igual a la hora del ledger, y sube el censo en uno. Publica `credential_issued` | `Unauthorized` (201): `issuer` no es la autoridad emisora; `AlreadyResident` (202): la dirección ya tiene credencial, de ese u otro territorio |
| `revoke_credential` | La autoridad emisora que tiene ahora el territorio de la credencial, como `issuer`, con su firma | Borra la credencial y baja el censo vigente en uno. No toca los votos ya emitidos ni el censo de las propuestas ya creadas (`ct_cred_04_…`, `ct_cred_05_…`). Después se puede emitir otra, a la misma dirección o a otra (`ct_cred_03_…`). Publica `credential_revoked` con el `issued_at` de la credencial borrada | `NotAResident` (203): no hay credencial; va antes que la autorización, porque sin credencial no se sabe el territorio; `Unauthorized` (201) |
| `create_proposal` | firma `proposer`, residente del territorio | Crea la propuesta con número `ProposalCount` (desde 0), estado `Active`, el censo del territorio en ese momento, `created_at` igual a la hora del ledger y `closes_at = created_at + duration_days × 86 400`. No comprueba que el fondo tenga `amount`. Publica `proposal_created`. Devuelve el número | `InvalidAmount` (207): `amount` de 0 o menos; `InvalidDuration` (206): fuera de 3 a 14 días; `NotAResident` (203): sin credencial, o de otro territorio |
| `vote` | firma `resident` | Registra el voto, a favor o en contra, y lo suma a la propuesta. Publica `vote_cast` | `ProposalNotFound` (205); `ProposalNotActive` (210): ya contada; `ProposalClosed` (209): pasó `closes_at`; `NotAResident` (203): sin credencial, o de otro territorio; `NotEligible` (204): credencial con `issued_at` posterior a `created_at` de la propuesta; `AlreadyVoted` (208) |
| `tally` | cualquiera | Si la propuesta ya no está `Active`, devuelve su estado sin cambiar nada. Si no ha llegado `closes_at`, devuelve `Active`. Si cerró, decide: `Passed` si hay quórum (`census > 0` y `(votes_for + votes_against) × 100 ≥ 30 × census`) y `votes_for > votes_against`; si no, `Rejected`. Al decidir publica `proposal_tallied` | `ProposalNotFound` (205) |
| `mark_executed` | el Treasury | Pasa la propuesta de `Passed` a `Executed`. No publica evento: la ejecución la anuncia el Treasury | `ProposalNotFound` (205); `ProposalNotActive` (210): la propuesta no está `Passed` |
| `version`, `config` | cualquiera | Ver [Común a los cinco](#común-a-los-cinco) | — |
| `get_proposal` | cualquiera | La propuesta | `ProposalNotFound` (205) |
| `get_credential` | cualquiera | La credencial de la dirección | `NotAResident` (203) |
| `get_census` | cualquiera | El censo vigente del territorio; 0 si no existe | — |
| `list_active_proposals` | cualquiera | Las propuestas del territorio en estado `Active`, incluidas las que ya pasaron `closes_at` y nadie contó | — |

Tipos:

- **`GovernanceConfig { admin, operator, treasury }`.**
- **`Credential { resident: Address, territory_id: BytesN<32>, issued_at: u64 }`.**
- **`ProposalStatus`:** `Active`, `Passed`, `Rejected` o `Executed`.
- **`Proposal { id: u64, territory_id: BytesN<32>, proposer: Address, description: String, amount: i128, recipient: Address, votes_for: u32, votes_against: u32, created_at: u64, closes_at: u64, status: ProposalStatus, census: u32 }`.** `census` es el censo del territorio al crearla, y el quórum se calcula sobre él.

Eventos:

| Tema 0 | Temas siguientes | Datos | Lo publica | Test |
|---|---|---|---|---|
| `credential_issued` | `territory: BytesN<32>`, `resident: Address` | `issued_at: u64` | `issue_credential` | `ct_evt_13_…` |
| `credential_revoked` | `territory: BytesN<32>`, `resident: Address` | `issued_at: u64` | `revoke_credential` | `ct_evt_14_…` |
| `proposal_created` | `territory: BytesN<32>` | `proposal_id: u64`, `proposer: Address`, `amount: i128`, `recipient: Address`, `closes_at: u64`, `census: u32` | `create_proposal` | `ct_evt_15_…` |
| `vote_cast` | `territory: BytesN<32>` | `proposal_id: u64`, `resident: Address`, `support: bool` | `vote` | `ct_evt_16_…` |
| `proposal_tallied` | `territory: BytesN<32>` | `proposal_id: u64`, `status: ProposalStatus` | `tally`, al decidir | `ct_evt_17_…` |
| `operator_set`, `upgraded` | Ver [Común a los cinco](#común-a-los-cinco) | | | |

`ct_evt_18_governance_emits_the_events_of_section_4_and_no_other` comprueba qué publica cada función que cambia estado, `operator_set` incluido. `set_territory_admin` y `mark_executed` no publican nada.

Errores (`contracts/governance/src/lib.rs`, `enum Error`):

| Nombre | Número | Cuándo |
|---|---|---|
| `Unauthorized` | 201 | `issuer` no es la autoridad emisora del territorio |
| `AlreadyResident` | 202 | La dirección ya tiene credencial |
| `NotAResident` | 203 | Sin credencial, o con credencial de otro territorio |
| `NotEligible` | 204 | La credencial es posterior a la creación de la propuesta |
| `ProposalNotFound` | 205 | La propuesta no existe |
| `InvalidDuration` | 206 | `duration_days` fuera de 3 a 14 |
| `InvalidAmount` | 207 | `amount` de 0 o menos |
| `AlreadyVoted` | 208 | La dirección ya votó esa propuesta |
| `ProposalClosed` | 209 | Votar cuando ya pasó `closes_at` |
| `ProposalNotActive` | 210 | Votar una propuesta ya contada; marcar ejecutada una que no está `Passed` |
| `InvalidOperator` | 211 | El operador sería el admin |
| `NotAContract` | 212 | `treasury` no es una dirección de contrato |

## Treasury

Ejecuta las propuestas aprobadas: cualquiera puede pedirlo, y el contrato paga del fondo del territorio. Código: `contracts/treasury/src/lib.rs`, `TreasuryContract`.

```rust
fn __constructor(admin: Address, pool: Address, governance: Address) -> Result<(), Error>
fn upgrade(new_wasm_hash: BytesN<32>) -> Result<(), Error>
fn execute_proposal(proposal_id: u64) -> Result<(), Error>
fn version() -> u32
fn config() -> TreasuryConfig
fn get_execution_log(territory_id: BytesN<32>) -> Vec<Execution>
fn get_execution(execution_id: u64) -> Option<Execution>
fn get_execution_count(territory_id: BytesN<32>) -> u64
```

| Función | Quién | Qué hace | Errores |
|---|---|---|---|
| `__constructor` | Quien despliega | Ver [Común a los cinco](#común-a-los-cinco). `pool` y `governance` tienen que ser direcciones de contrato. No hay operador. Pone a 0 el contador de ejecuciones | `NotAContract` (302) |
| `upgrade` | admin | Ver [Común a los cinco](#común-a-los-cinco) | — |
| `execute_proposal` | cualquiera (`ct_role_01_executing_needs_nobodys_authorization`) | En este orden: (1) llama a `Governance.tally`, y sigue solo si da `Passed`; (2) lee la propuesta; (3) si el territorio tiene shares en el adaptador, las rescata todas con `Pool.redeem_from_vault`; (4) paga con `Pool.withdraw_to` el monto al destinatario; (5) guarda la ejecución con su `ref_hash` y la cuenta en el territorio; (6) llama a `Governance.mark_executed`; (7) publica `execution_v2` | `ProposalNotPassed` (301): la propuesta no está `Passed`, también si ya se ejecutó. Los de Governance y el Pool llegan con su número; por ejemplo, un fondo sin saldo suficiente da el 106 del Pool y nada cambia (`ct_err_02_…`) |
| `version`, `config` | cualquiera | Ver [Común a los cinco](#común-a-los-cinco) | — |
| `get_execution_log` | cualquiera | Las ejecuciones del territorio, en orden | — |
| `get_execution` | cualquiera | La ejecución con ese número, o nada | — |
| `get_execution_count` | cualquiera | Cuántas ejecuciones tiene el territorio; 0 si ninguna | — |

Tipos:

- **`TreasuryConfig { admin, pool, governance }`.**
- **`Execution { proposal_id: u64, territory_id: BytesN<32>, amount: i128, recipient: Address, executed_at: u64, ref_hash: BytesN<32> }`.** `ref_hash` es `SHA-256(proposal_id ‖ territory_id ‖ executed_at)`, con los dos enteros en 8 bytes big-endian (`compute_ref_hash`). No es el hash de la transacción de Stellar, que el contrato no conoce.

Eventos:

| Tema 0 | Temas siguientes | Datos | Lo publica | Test |
|---|---|---|---|---|
| `execution_v2` | `territory: BytesN<32>` | `proposal_id: u64`, `amount: i128`, `recipient: Address` | `execute_proposal` | `ct_evt_12_…` |
| `upgraded` | Ver [Común a los cinco](#común-a-los-cinco) | | | |

Errores (`contracts/treasury/src/lib.rs`, `enum Error`):

| Nombre | Número | Cuándo |
|---|---|---|
| `ProposalNotPassed` | 301 | `tally` no devuelve `Passed` |
| `NotAContract` | 302 | `pool` o `governance` no es una dirección de contrato |

## Rewards

Puntos de los pagadores, premios de cada territorio y canjes. Código: `contracts/rewards/src/lib.rs`, `RewardsContract`.

```rust
fn __constructor(admin: Address, operator: Address, pool: Address) -> Result<(), Error>
fn set_operator(new_operator: Address) -> Result<(), Error>
fn upgrade(new_wasm_hash: BytesN<32>) -> Result<(), Error>
fn register_reward(territory_id: BytesN<32>, name: String, artisan: Address, points_cost: u64, stock: u32, image_ref: String) -> Result<u64, Error>
fn accrue_points(payer: Address, contribution: i128) -> Result<(), Error>
fn redeem(payer: Address, reward_id: u64) -> Result<u64, Error>
fn claim_redemption(artisan: Address, redemption_id: u64) -> Result<(), Error>
fn version() -> u32
fn config() -> RewardsConfig
fn get_points(payer: Address) -> u64
fn get_reward(reward_id: u64) -> Result<Reward, Error>
fn get_redemption(redemption_id: u64) -> Result<Redemption, Error>
fn list_rewards(territory_id: BytesN<32>) -> Vec<Reward>
```

| Función | Quién | Qué hace | Errores |
|---|---|---|---|
| `__constructor` | Quien despliega | Ver [Común a los cinco](#común-a-los-cinco). `pool` tiene que ser una dirección de contrato. Pone a 0 los contadores de premios y de canjes | `InvalidOperator` (408), `NotAContract` (409) |
| `set_operator` | admin | Ver [Común a los cinco](#común-a-los-cinco) | `InvalidOperator` (408) |
| `upgrade` | admin | Ver [Común a los cinco](#común-a-los-cinco) | — |
| `register_reward` | operador | Crea el premio con número `RewardCount` (desde 0) y lo añade a la lista del territorio. No comprueba que el territorio exista ni pone tope a `name` ni a `image_ref`. No publica evento. Devuelve el número | `InvalidParams` (407): `points_cost` o `stock` en 0 |
| `accrue_points` | el Pool | Con `contribution` de 0 o menos no hace nada. Si no, suma `piso(contribution / 100 000)` puntos al pagador: un punto por cada 100 000 stroops de aporte, redondeando hacia abajo en cada llamada. Satura en `u64::MAX`: nunca hace fallar el pago que la llama. No publica evento | — |
| `redeem` | firma `payer` | Canjea un premio: resta los puntos, baja el stock en uno y crea el canje, sin reclamar. Publica `redeem`. Devuelve el número del canje | `RewardNotFound` (402); `OutOfStock` (404); `InsufficientPoints` (403) |
| `claim_redemption` | firma `artisan`, el artesano del premio | Marca el canje como reclamado. Publica `claim` | `RedemptionNotFound` (405); `AlreadyClaimed` (406); `RewardNotFound` (402); `Unauthorized` (401): `artisan` no es el del premio |
| `version`, `config` | cualquiera | Ver [Común a los cinco](#común-a-los-cinco) | — |
| `get_points` | cualquiera | Los puntos del pagador; 0 si no tiene | — |
| `get_reward` | cualquiera | El premio | `RewardNotFound` (402) |
| `get_redemption` | cualquiera | El canje | `RedemptionNotFound` (405) |
| `list_rewards` | cualquiera | Los premios del territorio, también los que no tienen stock | — |

Tipos:

- **`RewardsConfig { admin, operator, pool }`.**
- **`Reward { id: u64, territory_id: BytesN<32>, name: String, artisan: Address, points_cost: u64, stock: u32, image_ref: String }`.**
- **`Redemption { id: u64, payer: Address, reward_id: u64, redeemed_at: u64, claimed: bool }`.**

Eventos. `redeem` y `claim` tienen la forma de v1, con los datos en vector, y la sección 4 no los lista. Lo comprueba `ct_evt_10_redeem_and_claim_travel_as_in_v1_without_the_payer`. `register_reward` y `accrue_points` no publican nada.

| Tema 0 | Temas siguientes | Datos, en vector | Lo publica |
|---|---|---|---|
| `redeem` | `territory: BytesN<32>` | `[reward_id: u64, redemption_id: u64]` | `redeem` |
| `claim` | `territory: BytesN<32>` | `[artisan: Address, redemption_id: u64]` | `claim_redemption` |
| `operator_set`, `upgraded` | Ver [Común a los cinco](#común-a-los-cinco) | | |

En v1 el primer dato de `redeem` era la dirección del pagador. En v2 no está, porque D-21 dice que ningún evento de RAÍZ lleva al pagador. El canje sí la guarda y cualquiera la lee con `get_redemption`: ver [limits.md](limits.md#privacidad-más-allá-del-evento-de-pago).

Errores (`contracts/rewards/src/lib.rs`, `enum Error`):

| Nombre | Número | Cuándo |
|---|---|---|
| `Unauthorized` | 401 | `claim_redemption` de quien no es el artesano del premio |
| `RewardNotFound` | 402 | El premio no existe |
| `InsufficientPoints` | 403 | El pagador no tiene los puntos del premio |
| `OutOfStock` | 404 | El premio no tiene stock |
| `RedemptionNotFound` | 405 | El canje no existe |
| `AlreadyClaimed` | 406 | El canje ya se reclamó |
| `InvalidParams` | 407 | `register_reward` con `points_cost` o `stock` en 0 |
| `InvalidOperator` | 408 | El operador sería el admin |
| `NotAContract` | 409 | `pool` no es una dirección de contrato |

## Adaptador de rendimiento

`yield_adapter` (`BlendAdapter`): deposita en Blend el fondo que el Pool invierte y lleva las shares de cada territorio. Código: `contracts/yield_adapter/src/lib.rs`. Lo que hace contra Blend no se comprobó en testnet con v2; los tests usan un Blend de prueba (`MockBlendPool`, en `contracts/yield_adapter/src/test.rs`).

```rust
fn __constructor(admin: Address, pool: Address, blend_pool: Address, asset: Address) -> Result<(), Error>
fn upgrade(new_wasm_hash: BytesN<32>) -> Result<(), Error>
fn deposit(territory_id: BytesN<32>, amount: i128) -> Result<i128, Error>
fn withdraw(territory_id: BytesN<32>, shares: i128, to: Address) -> Result<i128, Error>
fn claim_blnd(to: Address) -> Result<i128, Error>
fn version() -> u32
fn config() -> AdapterConfig
fn shares_of(territory_id: BytesN<32>) -> i128
fn total_shares() -> i128
fn value_of(territory_id: BytesN<32>) -> i128
fn apy_hint() -> u32
```

| Función | Quién | Qué hace | Errores |
|---|---|---|---|
| `__constructor` | Quien despliega | Ver [Común a los cinco](#común-a-los-cinco). `pool`, `blend_pool` y `asset` tienen que ser direcciones de contrato. No hay operador | `NotAContract` (503) |
| `upgrade` | admin | Ver [Común a los cinco](#común-a-los-cinco) | — |
| `deposit` | el Pool, que antes le transfiere `amount` | Deposita `amount` en Blend. Acredita al territorio las shares que Blend le da de verdad, medidas como la diferencia de su posición. Publica `supply`. Devuelve esas shares | `InvalidAmount` (501): `amount` de 0 o menos |
| `withdraw` | el Pool | Calcula `amount = shares × b_rate / 10¹²` con el `b_rate` de Blend y lo retira de Blend hacia `to`. Resta al territorio las shares que Blend quema de verdad. Publica `withdrw`. Devuelve `amount` | `InsufficientShares` (502): `shares` de 0 o menos, o más de las que tiene el territorio; `InvalidAmount` (501): `amount` de 0 o menos |
| `claim_blnd` | admin | Reclama a Blend las emisiones de BLND del lado de depósito del adaptador y las envía a `to`. Devuelve lo reclamado. Según el comentario de la función, sin emisiones la llamada no hace nada | — |
| `version`, `config` | cualquiera | Ver [Común a los cinco](#común-a-los-cinco) | — |
| `shares_of` | cualquiera | Las shares del territorio; 0 si no tiene | — |
| `total_shares` | cualquiera | La suma de las shares de todos los territorios | — |
| `value_of` | cualquiera | El valor actual de las shares del territorio en el activo: `shares × b_rate / 10¹²` | — |
| `apy_hint` | cualquiera | Una estimación informativa del rendimiento anual de depositar en Blend, en bps, calculada con `get_reserve` y `get_config` de Blend | — |

Tipos: **`AdapterConfig { admin, pool, blend_pool, asset }`.**

Eventos. `supply` y `withdrw` siguen como en v1, con los datos en vector, y la sección 4 no los lista. Lo comprueba `ct_evt_11_supply_and_withdraw_travel_as_in_v1`.

| Tema 0 | Temas siguientes | Datos, en vector | Lo publica |
|---|---|---|---|
| `supply` | `territory: BytesN<32>` | `[amount: i128, shares: i128]` | `deposit` |
| `withdrw` | `territory: BytesN<32>` | `[shares: i128, amount: i128]` | `withdraw` |
| `upgraded` | Ver [Común a los cinco](#común-a-los-cinco) | | |

Errores (`contracts/yield_adapter/src/lib.rs`, `enum Error`):

| Nombre | Número | Cuándo |
|---|---|---|
| `InvalidAmount` | 501 | `deposit` con `amount` de 0 o menos; un retiro que vale 0 o menos |
| `InsufficientShares` | 502 | `withdraw` de 0 o menos shares, o de más de las que tiene el territorio |
| `NotAContract` | 503 | `pool`, `blend_pool` o `asset` no es una dirección de contrato |

## Pocket

`pocket` es el contrato del pago diferido: quien paga bloquea fondos con señal, firma sobres sin ella, y cualquiera los trae después para que cobre el comercio. Código: `contracts/pocket/src/lib.rs`, `PocketContract`. Su dirección es la de [`deployments.pocket.json`](../../deployments.pocket.json).

Sus funciones, sus errores y sus eventos están en [la especificación](../protocol/pocket-envelope-v1.md#5-el-contrato). Esto es lo que hace distinto de los cinco:

- **`__constructor(admin, pool)` llama al Pool** para saber cuál es el activo, así que el Pool tiene que estar desplegado. No devuelve un error propio: si `pool` no es un Pool, el despliegue falla.
- **No hay operador**, y lo único reservado al admin es `upgrade`.
- **`upgrade` deja la instancia y el Wasm nuevo en el máximo**, y no un paso más arriba ([por qué](keys.md#upgrade-y-el-wasm-nuevo)).
- **`version()` devuelve 1.** El Wasm de pruebas de `upgrade-fixture`, 2.

## Diferencias con el plan

El plan del SOW 2 fijó la interfaz en su sección 4 antes de escribir los contratos. No está en el repositorio. Esta tabla dice en qué se aparta el código; en todos los casos manda el código.

| Dónde | Qué dice el plan | Qué hace el código |
|---|---|---|
| 4.2, 4.3 y 4.4 | Los constructores no devuelven nada | Devuelven `Result<(), Error>` |
| 4.2 y 4.3 | Las listas de errores del Pool y de Governance | Además, `InvalidOperator` y `NotAContract`: 113 y 114 en el Pool, 211 y 212 en Governance. Rewards tiene los suyos, 408 y 409 |
| 4.3 | La tabla de eventos de Governance | Governance publica además `operator_set` y `upgraded` |
| 4.4 | No da errores del Treasury, de Rewards ni del adaptador. De eventos, solo `execution_v2` | Los errores son los de esta página. Se publican además `upgraded` (los cinco), `operator_set` (Rewards), `redeem` y `claim` (Rewards) y `supply` y `withdrw` (adaptador), los cuatro últimos con la forma de v1 |
| 4.1 | El admin tiene "`upgrade` y `set_operator` en cada contrato" | `set_operator` solo existe en el Pool, Governance y Rewards. El Treasury y el adaptador no tienen operador |
| 4.1 | Pagador, comercio y residente: "Pagar; darse de baja; proponer y votar" | Además, el pagador canjea premios (`redeem`) y el artesano de un premio reclama el canje (`claim_redemption`) |
| D-26 | El operador: "territorios, comercios y credenciales" | El operador también registra premios y mueve fondos entre el Pool y el adaptador. Ver [roles.md](roles.md#un-relayer-comprometido) |
| 4.3 | `vote` rechaza una credencial con `issued_at` posterior a `created_at` | Se compara en segundos de la hora del ledger: una credencial emitida en el mismo ledger que la propuesta, aunque sea después, vota. Ver [limits.md](limits.md#governance) |

Las de TTL y de claves están en [keys.md](keys.md#dos-decisiones-sobre-qué-debe-vivir).
