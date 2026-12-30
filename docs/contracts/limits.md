# Límites de los contratos v2

Primero, los límites generales de RAÍZ que tocan a los contratos. Después, los que salen del código, cada uno con su sitio y, si lo hay, su test.

## Los generales

Son ocho de los quince de [limits.md](../limits.md), con las mismas palabras.

- Solo testnet, sin auditoría de seguridad, no apto para dinero real.
- Quien tenga la clave del admin puede cambiar el código de los cinco contratos. No hay retardo ni segunda firma.
- La cuenta del operador registra comercios y emite y revoca credenciales. Quien emite las credenciales decide quién vota en las propuestas futuras.
- El pago no es privado. El evento de RAÍZ no lleva al pagador, pero el sobre de la transacción y los eventos del token sí.
- El consentimiento del comercio lo afirma el operador; no lo prueba una firma del comercio. El comercio puede darse de baja por sí mismo; lo ya publicado en cadena no se borra.
- Las coordenadas son una celda de una milésima de grado, unos 111 m de lado en latitud. El nombre, si se da, es público.
- Mantener vivos los contratos cuesta alquiler, sobre todo por su Wasm. Los números de este plan son de testnet el 8-dic-2026; en otra red hay que medirlos.
- Si nadie paga ese alquiler, las entradas se archivan y la siguiente transacción que las toque paga su restauración.

Lo que hay detrás de cada una:

- la clave del admin, que también puede cambiar el código de `pocket`, y el operador, en [roles.md](roles.md);
- el alquiler y el archivado, en [ttl.md](../ttl.md) y en [keys.md](keys.md);
- los eventos, en [reference.md](reference.md).

## Del código

Los montos van en stroops del activo; con USDC, 10 000 000 stroops son 1 USDC.

### Pool

`contracts/pool/src/lib.rs`, `PoolContract`.

| Límite | Valor | Dónde | Test |
|---|---|---|---|
| Nombre de territorio | Obligatorio, de 2 a 40 caracteres | `register_territory`, `check_name` | `ct_ter_01_a_territory_name_has_two_to_forty_characters` |
| Nombre de comercio | Vacío, o de 2 a 40 caracteres | `register_merchant`, `check_name` | `ct_mer_01_rejects_zero_consent_bad_coordinates_and_bad_names` |
| Cómo se cuentan los caracteres | Puntos de código UTF-8, contados como los bytes que no son de continuación; como mucho 160 bytes. No se comprueba que el UTF-8 esté bien formado | `check_name`; `NAME_MIN_CHARS`, `NAME_MAX_CHARS`, `NAME_MAX_BYTES` | — |
| Categoría del comercio | Un `Symbol`: el límite es el del tipo en Soroban, no uno del contrato | `register_merchant` | — |
| Coordenadas | `lat_e3` en [−90 000, 90 000] y `lng_e3` en [−180 000, 180 000], en milésimas de grado | `register_merchant`; `MAX_LAT_E3`, `MAX_LNG_E3` | `ct_mer_01_…` |
| Consentimiento | 32 bytes que no sean todos cero. El contrato no comprueba qué representan | `register_merchant` | `ct_mer_01_…` |
| Un comercio, un territorio | La dirección es la clave: no puede ser comercio en dos territorios a la vez. Para cambiar sus datos, se da de baja y se registra de nuevo | `register_merchant` (`MerchantExists`) | `ct_mer_02_registering_twice_is_an_error_and_changes_nothing` |
| Página de `list_merchants` | 50 como mucho | `MAX_PAGE` | `ct_mer_04_list_merchants_pages_without_gaps_or_repeats` |
| Comercios por territorio | Como mucho 1 486 con direcciones de cuenta (`G…`). El índice es una sola entrada que cada alta y cada baja reescriben entera, y una entrada no pasa de 64 KiB. El alta siguiente aborta por límite de recursos. Con 1 000 comercios el índice ocupa 44 012 B y cada alta escribe unos 45 KB | Comentario en `register_merchant`, medido con los límites de red de soroban-sdk 30 | Ningún test del repo lo fija; en testnet no se comprobó |
| Aporte | 200 bps, una constante: `c = piso(precio × 200 / 10 000)`. No hay función que lo cambie (D-20) | `pay_merchant`; `CONTRIBUTION_BPS` | `ct_pay_02_with_the_contribution_on_two_percent_goes_to_the_fund` |
| Precios pequeños | Con aporte y un precio de 1 a 49 stroops, `c = 0`: el pago vale y no hay segunda transferencia | `pay_merchant` | `ct_pay_03_below_fifty_stroops_the_contribution_rounds_to_zero` |
| Precios enormes | Un precio cuyo `precio × 200` no cabe en `i128` se rechaza con `InvalidAmount` | `pay_merchant` | `ct_pay_04_conservation_holds_at_the_edges_of_i128` |
| Comisión | No hay: ningún pago transfiere al admin ni al operador | `pay_merchant` | `ct_pay_09_there_is_no_fee` |
| El emisor del activo | Con el emisor del activo como pagador o como comercio, las variaciones de saldo no suman 0: gastar desde el emisor acuña y recibir en él quema. El comercio y el Pool reciben lo mismo de siempre. CT-PAY-04 vale para toda dirección que no sea el emisor | `pay_merchant` | `adv_pay04_with_the_issuer_as_payer_or_merchant_the_sum_is_not_zero` |
| El territorio del aporte | La firma del pagador cubre comercio, precio y bandera, no el territorio: el aporte va al territorio en que está registrado el comercio cuando se ejecuta el pago. Entre la firma y el envío, el operador puede darlo de baja y registrarlo en otro (D-26) | `pay_merchant` | `adv_pay05_the_signature_does_not_fix_which_fund_gets_the_contribution` |
| Colchón | Por defecto 2 000 bps (20 %); el admin lo fija entre 0 y 10 000. Se comprueba al invertir: `(saldo − monto) × 10 000 ≥ (saldo + invertido) × cushion_bps` | `__constructor`, `set_cushion_bps`, `deposit_idle_to_vault`; `DEFAULT_CUSHION_BPS` | `test_deposit_idle_to_vault_rejects_when_cushion_violated`, `test_deposit_idle_to_vault_exactly_at_cushion_boundary_ok`, `test_set_cushion_bps_rejects_over_10000` |

### Governance

`contracts/governance/src/lib.rs`, `GovernanceContract`.

| Límite | Valor | Dónde | Test |
|---|---|---|---|
| Duración de una propuesta | De 3 a 14 días, en días de 86 400 s de la hora del ledger | `create_proposal`; `MIN_DURATION_DAYS`, `MAX_DURATION_DAYS` | `test_create_proposal_invalid_duration` |
| Quórum | 30 % del censo que tenía el territorio al crear la propuesta, contando votos a favor y en contra. Con censo 0 no hay quórum | `tally`; `QUORUM_PCT` | `test_tally_quorum_is_30_percent_and_not_less`, `test_tally_votes_against_count_for_the_quorum`, `ct_cred_05_*` |
| Mayoría | Simple y estricta: más votos a favor que en contra. Un empate no pasa | `tally` | `test_tally_rejects_with_quorum_but_majority_against` |
| Credenciales | Una por dirección, en un solo territorio | `issue_credential` (`AlreadyResident`) | `test_issue_credential_no_reissue` |
| Una credencial y los demás territorios | `AlreadyResident` vale para todos los territorios, e `issue_credential` no pide la firma del residente: la autoridad de un territorio puede emitir a una dirección y dejarla sin poder ser residente en otro. Solo la revoca la autoridad del territorio de la credencial | `issue_credential`, `revoke_credential` | `adv_role_a_territory_admin_takes_an_address_away_from_another_territory` |
| Quién vota | Solo una credencial que no sea posterior a la propuesta | `vote` (`NotEligible`) | `ct_cred_06_*`, `ct_cred_07_*` |
| El ledger de creación | La hora se compara en segundos, y todas las transacciones de un ledger llevan la misma. En el ledger en que se crea una propuesta, y solo en ese, la autoridad emisora puede emitir credenciales que votan en ella sin contar en su censo: tres bastan para aprobar sola una de censo 10. También puede revocar a quien votó y emitirle otra credencial, en otra dirección, que vota de nuevo. CT-CRED-06 y 07 se cumplen desde el ledger siguiente. Cerrarlo del todo no cabe en el presupuesto de Wasm de Governance | Comentario en `vote` | `limit_creation_ledger_a_credential_issued_after_the_proposal_votes_in_it`, `limit_creation_ledger_new_credentials_pass_a_proposal_alone`, `limit_creation_ledger_reissuing_to_another_address_votes_again` |
| Monto | Mayor que 0. Al crear no se compara con el fondo; si al ejecutar no alcanza, la ejecución falla y nada cambia | `create_proposal`; `TreasuryContract::execute_proposal` | `ct_err_02_an_error_from_the_pool_arrives_with_the_number_of_the_pool` |
| `description` | El código no le pone tope, aunque la regla del proyecto pide textos acotados | `create_proposal` | — |
| Anular | No hay función para anular una propuesta ni para borrar un voto | Interfaz exportada | — |
| Recuento | Lo pide cualquiera, tras `closes_at`. Hasta entonces la propuesta sigue `Active` y aparece en `list_active_proposals` | `tally`, `list_active_proposals` | `test_tally_before_close_returns_active`, `test_list_active_proposals_excludes_closed` |
| Propuestas de un territorio | El índice `TerritoryProposals(T)` es una sola entrada que cada propuesta reescribe entera: 148 B fijos y 12 B por propuesta, y nada lo poda. Con 5 449 propuestas llega a los 64 KiB de una entrada, y desde ahí nadie más puede proponer en ese territorio. Cualquier residente puede llenarlo, sin ningún rol | `create_proposal` | `adv_dos_the_proposal_index_grows_twelve_bytes_per_proposal_and_never_shrinks`; a escala real, `adv_dos_one_resident_fills_the_proposal_index_of_a_territory`, ignorado porque tarda unos diez minutos (`cargo test -p governance adv_dos_one_resident -- --ignored`) |
| `list_active_proposals` | Lee todas las propuestas del índice, también las cerradas. Con el Wasm que se despliega responde hasta 397 y falla desde 398: lee más de 400 entradas, el máximo de una transacción. En el entorno de test nativo el tope es una más, porque el código no ocupa una entrada. Con propuestas archivadas el tope baja | `list_active_proposals` | `adv_dos_on_the_deployed_wasm_list_active_proposals_stops_at_398_proposals`, `adv_dos_list_active_proposals_stops_answering_at_399_proposals` |
| Territorios | Governance no comprueba que el territorio exista en el Pool: no guarda su dirección | `GovernanceConfig` | — |

### Treasury

`contracts/treasury/src/lib.rs`, `TreasuryContract`.

| Límite | Valor | Dónde | Test |
|---|---|---|---|
| Quién ejecuta | Cualquiera, una sola vez por propuesta: una ya ejecutada da `ProposalNotPassed` | `execute_proposal` | `ct_role_01_executing_needs_nobodys_authorization` |
| Inversión | Antes de pagar rescata todas las shares del territorio en el adaptador, aunque el saldo líquido alcance | `execute_proposal` | — |
| `ref_hash` | No es el hash de la transacción de Stellar, que el contrato no conoce | `compute_ref_hash` | — |
| Plazo de ejecución | No hay: una propuesta aprobada se puede ejecutar cuando el fondo alcance, meses después y fuera de orden. Si la ejecución falla por falta de fondos, la propuesta ni siquiera queda contada y sigue `Active` | `execute_proposal`, `tally` | `adv_exec_a_passed_proposal_stays_executable_forever` |

### Rewards

`contracts/rewards/src/lib.rs`, `RewardsContract`.

| Límite | Valor | Dónde | Test |
|---|---|---|---|
| Puntos | Uno por cada 100 000 stroops de aporte (0,01 USDC), con redondeo hacia abajo en cada pago. Un pago de menos de 5 000 000 stroops (0,5 USDC) da un aporte de menos de 100 000 y no suma puntos. Los puntos saturan en `u64::MAX`: una suma que no cabe no hace fallar el pago | `accrue_points`; `POINTS_PER_STROOP_DIVISOR` | `test_accrue_points_from_pool`, `adv_pay04_rewards_saturates_points_and_never_blocks_a_payment` |
| Premios | `points_cost` y `stock` mayores que 0. No se pueden editar ni borrar. El código no pone tope a `name` ni a `image_ref`, ni comprueba el territorio | `register_reward` | `test_register_reward_invalid_params` |
| Canje | Gasta los puntos y una unidad de stock; lo reclama solo el artesano del premio, una vez | `redeem`, `claim_redemption` | `test_redeem_out_of_stock`, `test_claim_redemption_no_double_claim`, `test_claim_redemption_rejects_non_artisan` |

### Adaptador

`contracts/yield_adapter/src/lib.rs`.

| Límite | Valor | Dónde | Test |
|---|---|---|---|
| Rendimiento | Lo da Blend, fuera del código de RAÍZ. `apy_hint` es una estimación informativa | `apy_hint` | — |
| Valor de las shares | `shares × b_rate / 10¹²`, con redondeo hacia abajo | `value_of`, `withdraw` | — |
| Blend | Los tests usan un Blend de prueba (`MockBlendPool`). Contra Blend en testnet, v2 no se comprobó | `contracts/yield_adapter/src/test.rs` | — |

### Pocket

`contracts/pocket/src/lib.rs`, `PocketContract`. Lo que el pago diferido no garantiza, contado para quien lo usa, está en [su especificación](../protocol/pocket-envelope-v1.md#10-lo-que-no-garantiza).

| Límite | Valor | Dónde | Test |
|---|---|---|---|
| Llaves por bolsillo | De 1 a 16. Cada una paga un sobre | `open`; `MAX_KEYS` | `a_pocket_has_from_1_to_16_keys` |
| Plazos | Uno para pagar y otro para cobrar, de 1 a 120 960 ledgers cada uno (7 días a 5 s). El contrato solo hace cumplir el segundo | `open`; `MAX_WINDOW` | `each_window_has_from_1_to_120960_ledgers`, `delayed_inside_window_paid` |
| Tope por sobre | Mayor que 0. Se bloquea entero, con su aporte máximo, por cada llave | `open` | `zero_negative_overflow_amounts_and_caps` |
| Las llaves | `open` no comprueba que sean puntos de la curva. Con una que no lo sea no se puede pagar, y su parte vuelve con el reembolso | `open` | `a_key_off_the_curve_never_pays` |
| Dos sobres de la misma llave | Cobra el primero que llega. El otro comercio pierde su pago | `redeem` | `two_merchants_one_paid_status_shows_winner` |
| Los puntos | Son del contrato `pocket`, que es el pagador que ve el Pool. No tiene una función para canjearlos, así que nadie puede | `redeem` | `points_accrue_to_pocket_contract` |

### Listas sin paginar

Estas lecturas devuelven todo de una vez, y algunas leen una entrada por elemento:

- `list_territories` (Pool);
- `list_active_proposals` (Governance), que lee todas las propuestas del territorio;
- `get_execution_log` (Treasury);
- `list_rewards` (Rewards).

Los índices que las sostienen son una sola entrada que crece con cada alta: `AllTerritories`, `TerritoryProposals(id)`, `TerritoryExecutions(id)` y `TerritoryRewards(id)`. Los topes de `list_active_proposals` y de `TerritoryProposals(id)` están medidos, en [Governance](#governance). Para las demás no se ha medido a partir de cuántos elementos chocan con los límites de la red. Los de una transacción en testnet, medidos el 8-dic-2026, son 132 096 B de escritura, 200 000 B de lectura de disco y 200 entradas de escritura.

### Privacidad, más allá del evento de pago

Lo dice el código; los eventos y las entradas son públicos.

- **El canje guarda la dirección del pagador** (`Redemption.payer`, en Rewards). El evento `redeem` no la lleva, pero sí el número del canje, y con ese número cualquiera lee el canje con `get_redemption`.
- **Los puntos quedan bajo la dirección del pagador.** `accrue_points` escribe `Points(payer)` en cada pago con aporte, también cuando suma 0 puntos. Cualquiera lo lee con `get_points`. El Pool, en cambio, no guarda quién pagó (`ct_rem_01_the_pool_keeps_no_record_of_who_paid`).
- **El voto es público.** `vote_cast` lleva la dirección del residente y el sentido de su voto, y `credential_issued` y `credential_revoked` llevan la dirección del residente.

### Wasm

| Límite | Valor | Dónde |
|---|---|---|
| Tamaño | Ningún Wasm de v2 puede pesar más que su equivalente de v1 más un 15 % (D-46). El más justo es Governance: en d5edb8e, el que se despliega mide 15 292 B de un límite de 15 410 B, y le quedan 118 B. `pocket` no tiene v1: su base es lo que midió al terminarlo | `contracts/wasm-budget.txt`; `contracts/scripts/wasm-size.sh`, en el job `wasm` de CI y en `deploy-testnet` |
